package com.example.casavpn.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.example.casavpn.bridge.RemoteSocketMux
import com.example.casavpn.bridge.WebRtcBridge

class TabletHomeService : Service() {
    companion object {
        const val ACTION_START = "tablet.START"
        const val ACTION_STOP = "tablet.STOP"
        const val EXTRA_ROOM = "room"
        @Volatile var status: String = "Detenido"
    }

    private var bridge: WebRtcBridge? = null
    private var mux: RemoteSocketMux? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val room = intent.getStringExtra(EXTRA_ROOM) ?: "casa"
                startForeground(2, buildNotification("Tablet Casa activa"))
                startBridge(room)
            }
            ACTION_STOP -> stopBridge()
        }
        return START_STICKY
    }

    private fun startBridge(room: String) {
        stopBridge()
        status = "Iniciando Tablet..."
        mux = RemoteSocketMux { bytes -> bridge?.send(bytes) }
        bridge = WebRtcBridge(
            context = this,
            roomId = room,
            isInitiator = false,
            onChannelOpen = { _ -> status = "Conectado al celular" },
            onFrame = { bytes -> mux?.onFrame(bytes) },
            onStatus = { status = it }
        ).also { it.start() }
    }

    private fun stopBridge() {
        bridge?.stop()
        bridge = null
        mux?.stop()
        mux = null
        status = "Detenido"
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopBridge()
        super.onDestroy()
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
