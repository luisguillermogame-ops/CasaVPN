package com.example.casavpn.bridge

import org.eclipse.paho.client.mqttv3.IMqttActionListener
import org.eclipse.paho.client.mqttv3.IMqttToken
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class SignalClient(
    private val roomId: String,
    private val role: String, // "phone" o "tablet"
    private val onMessage: (JSONObject) -> Unit
) {
    private val broker = "tcp://broker.hivemq.com:1883"
    private val topic = "casavpn/v1/$roomId/signal"
    private val clientId = "casavpn_${role}_${UUID.randomUUID().toString().take(8)}"
    private var client: MqttAsyncClient? = null

    private val isConnected = AtomicBoolean(false)
    private val isSubscribed = AtomicBoolean(false)
    private val readyNotified = AtomicBoolean(false)

    fun connect(onReady: () -> Unit, onError: (String) -> Unit) {
        try {
            val c = MqttAsyncClient(broker, clientId, MemoryPersistence())
            c.setCallback(object : MqttCallbackExtended {
                override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                    isConnected.set(true)
                    subscribeTopic(c, onReady, onError)
                }
                override fun connectionLost(cause: Throwable?) {
                    isConnected.set(false)
                    isSubscribed.set(false)
                }
                override fun messageArrived(t: String?, message: MqttMessage?) {
                    handleMessage(message)
                }
                override fun deliveryComplete(token: IMqttDeliveryToken?) {}
            })

            val opts = MqttConnectOptions().apply {
                isCleanSession = true
                connectionTimeout = 15
                keepAliveInterval = 30
                isAutomaticReconnect = true
            }

            client = c
            c.connect(opts, null, object : IMqttActionListener {
                override fun onSuccess(asyncActionToken: IMqttToken?) {
                    isConnected.set(true)
                    subscribeTopic(c, onReady, onError)
                }
                override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                    onError("MQTT connect falló: ${exception?.message}")
                }
            })
        } catch (e: Exception) {
            onError("MQTT init error: ${e.message}")
        }
    }

    private fun subscribeTopic(
        c: MqttAsyncClient,
        onReady: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (isSubscribed.get()) {
            notifyReadyOnce(onReady)
            return
        }
        try {
            c.subscribe(topic, 1, null, object : IMqttActionListener {
                override fun onSuccess(asyncActionToken: IMqttToken?) {
                    isSubscribed.set(true)
                    notifyReadyOnce(onReady)
                }
                override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                    onError("MQTT subscribe falló: ${exception?.message}")
                }
            })
        } catch (e: Exception) {
            onError("MQTT subscribe error: ${e.message}")
        }
    }

    private fun notifyReadyOnce(onReady: () -> Unit) {
        if (isConnected.get() && isSubscribed.get() && readyNotified.compareAndSet(false, true)) {
            onReady()
        }
    }

    private fun handleMessage(message: MqttMessage?) {
        try {
            val json = JSONObject(String(message?.payload ?: return))
            if (json.optString("from") != role) onMessage(json)
        } catch (_: Exception) {}
    }

    fun send(json: JSONObject) {
        try {
            if (!isConnected.get()) return
            json.put("from", role)
            val msg = MqttMessage(json.toString().toByteArray()).apply { qos = 1 }
            client?.publish(topic, msg)
        } catch (_: Exception) {}
    }

    fun close() {
        readyNotified.set(false)
        isSubscribed.set(false)
        isConnected.set(false)
        try { client?.disconnect() } catch (_: Exception) {}
        try { client?.close() } catch (_: Exception) {}
    }
}
