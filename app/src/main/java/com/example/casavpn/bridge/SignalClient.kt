package com.example.casavpn.bridge

import android.os.Handler
import android.os.Looper
import org.eclipse.paho.client.mqttv3.IMqttActionListener
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.IMqttToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory

class SignalClient(
    private val roomId: String,
    private val role: String,
    private val onMessage: (JSONObject) -> Unit
) {
    private val brokers = listOf(
        "ssl://broker.hivemq.com:8883",
        "ssl://broker.emqx.io:8883",
        "tcp://broker.hivemq.com:1883",
        "tcp://broker.emqx.io:1883"
    )
    private val topic = "casavpn/v1/$roomId/signal"
    private val clientId = "casavpn_${role}_${UUID.randomUUID().toString().take(8)}"
    private var client: MqttAsyncClient? = null
    private var attemptIndex = 0

    private val isConnected = AtomicBoolean(false)
    private val isSubscribed = AtomicBoolean(false)
    private val readyNotified = AtomicBoolean(false)

    fun connect(onReady: () -> Unit, onError: (String) -> Unit) {
        attemptIndex = 0
        attempt(onReady, onError)
    }

    private fun attempt(onReady: () -> Unit, onError: (String) -> Unit) {
        if (attemptIndex >= brokers.size) {
            onError("MQTT: ningún broker respondió. Revisa los datos móviles.")
            return
        }
        val uri = brokers[attemptIndex]
        try {
            val c = MqttAsyncClient(uri, clientId, MemoryPersistence())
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
                connectionTimeout = 12
                keepAliveInterval = 30
                isAutomaticReconnect = true
                isHttpsHostnameVerificationEnabled = true
                if (uri.startsWith("ssl")) socketFactory = sslFactory()
            }

            client = c
            c.connect(opts, null, object : IMqttActionListener {
                override fun onSuccess(asyncActionToken: IMqttToken?) {
                    isConnected.set(true)
                    subscribeTopic(c, onReady, onError)
                }
                override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                    try { c.close() } catch (_: Exception) {}
                    client = null
                    isConnected.set(false)
                    attemptIndex++
                    onError("MQTT ${uri.substringBefore(":", "").replace("ssl", "tls")} falló: ${exception?.message ?: "sin detalle"}")
                    Handler(Looper.getMainLooper()).postDelayed({
                        if (attemptIndex < brokers.size) attempt(onReady, onError) else attempt(onReady, onError)
                    }, 800)
                }
            })
        } catch (e: Exception) {
            attemptIndex++
            onError("MQTT init error: ${e.message}")
        }
    }

    private fun sslFactory(): SSLSocketFactory {
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, null, null)
        return ctx.socketFactory
    }

    private fun subscribeTopic(c: MqttAsyncClient, onReady: () -> Unit, onError: (String) -> Unit) {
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
        if (isConnected.get() && isSubscribed.get() && readyNotified.compareAndSet(false, true)) onReady()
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
        client = null
    }
}
