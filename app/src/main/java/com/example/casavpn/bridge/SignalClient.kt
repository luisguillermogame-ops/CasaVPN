package com.example.casavpn.bridge

import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallback
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import java.util.UUID

class SignalClient(
    private val roomId: String,
    private val role: String, // "phone" o "tablet"
    private val onMessage: (JSONObject) -> Unit
) {
    private val broker = "tcp://broker.hivemq.com:1883"
    private val topic = "casavpn/v1/$roomId/signal"
    private val clientId = "casavpn_${role}_${UUID.randomUUID().toString().take(8)}"
    private var client: MqttClient? = null

    fun connect(onReady: () -> Unit, onError: (String) -> Unit) {
        try {
            val c = MqttClient(broker, clientId, MemoryPersistence())
            c.setCallback(object : MqttCallback {
                override fun connectionLost(cause: Throwable?) {}
                override fun messageArrived(t: String?, message: MqttMessage?) {
                    handleMessage(message)
                }
                override fun deliveryComplete(token: IMqttDeliveryToken?) {}
            })
            val opts = MqttConnectOptions().apply {
                isCleanSession = true
                connectionTimeout = 15
                keepAliveInterval = 30
            }
            c.connect(opts)
            c.subscribe(topic) { _, msg -> handleMessage(msg) }
            client = c
            onReady()
        } catch (e: Exception) {
            onError("MQTT: ${e.message}")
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
            json.put("from", role)
            client?.publish(topic, MqttMessage(json.toString().toByteArray()))
        } catch (_: Exception) {}
    }

    fun close() {
        try { client?.disconnect() } catch (_: Exception) {}
        try { client?.close() } catch (_: Exception) {}
    }
}
