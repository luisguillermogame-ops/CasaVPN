package com.example.casavpn.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.casavpn.bridge.RemoteSocketMux
import com.example.casavpn.bridge.WebRtcBridge
import com.example.casavpn.bridge.WifiAutoStartHelper

class TabletHomeService : Service() {
    companion object {
        const val ACTION_START = "tablet.START"
        const val ACTION_STOP = "tablet.STOP"
        const val ACTION_ARM_WIFI = "tablet.ARM_WIFI"
        const val EXTRA_ROOM = "room"
        const val EXTRA_WIFI_SSID = "wifi_ssid"

        @Volatile var status: String = "Detenido"
        @Volatile var isRunning: Boolean = false
    }

    private var bridge: WebRtcBridge? = null
    private var mux: RemoteSocketMux? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiHelper: WifiAutoStartHelper? = null
    private var currentRoom: String = "micasa-1234"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                currentRoom = intent.getStringExtra(EXTRA_ROOM) ?: "micasa-1234"
                isRunning = true
                status = "Iniciando Tablet..."
                startForegroundCompat("Iniciando Tablet...")
                acquireWakeLock()
                startBridge(currentRoom)
            }
            ACTION_ARM_WIFI -> {
                currentRoom = intent.getStringExtra(EXTRA_ROOM) ?: "micasa-1234"
                val ssid = intent.getStringExtra(EXTRA_WIFI_SSID) ?: "MiCasa"
                isRunning = true
                status = "Esperando Wi-Fi «$ssid»..."
                startForegroundCompat("Esperando Wi-Fi de casa...")
                acquireWakeLock()
                armWifiAutoStart(ssid)
            }
            ACTION_STOP -> stopBridgeAndSelf()
        }
        return START_STICKY
    }

    private fun armWifiAutoStart(ssid: String) {
        cleanupBridgeOnly()
        wifiHelper?.stop()
        wifiHelper = WifiAutoStartHelper(
            context = this,
            targetSsid = ssid,
            delayMillis = 60_000L,
            onReadyToStart = {
                if (isRunning) startBridge(currentRoom)
            },
            onStatus = { s -> status = s }
        ).also { it.start() }
    }

    private fun startBridge(room: String) {
        cleanupBridgeOnly()

        status = "Iniciando Tablet..."
        mux = RemoteSocketMux { bytes -> bridge?.send(bytes) }
        bridge = WebRtcBridge(
            context = this,
            roomId = room,
            isInitiator = false,
            onChannelOpen = { _ ->
                status = "Conectado al celular"
                updateNotification("Conectado al celular")
            },
            onFrame = { bytes -> mux?.onFrame(bytes) },
            onStatus = { s -> status = s }
        ).also { it.start() }
    }

    private fun cleanupBridgeOnly() {
        try { bridge?.stop() } catch (_: Exception) {}
        bridge = null
        try { mux?.stop() } catch (_: Exception) {}
        mux = null
    }

    private fun stopBridgeAndSelf() {
        wifiHelper?.stop()
        wifiHelper = null
        cleanupBridgeOnly()
        releaseWakeLock()
        status = "Detenido"
        isRunning = false
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        stopSelf()
    }

    override fun onDestroy() {
        stopBridgeAndSelf()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CasaVPN:TabletWakeLock").apply {
            setReferenceCounted(false)
            acquire(12 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        wakeLock = null
    }

    private fun startForegroundCompat(text: String) {
        val notif = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this, 2, notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(2, notif)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(2, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val channelId = "casavpn_tablet"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(channelId) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(channelId, "CasaVPN Tablet", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("CasaVPN — Tablet en casa")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setOngoing(true)
            .build()
    }
}
