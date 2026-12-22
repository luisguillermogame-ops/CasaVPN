package com.example.casavpn.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.example.casavpn.bridge.TunPacketProxy
import com.example.casavpn.bridge.WebRtcBridge

class PhoneVpnService : VpnService() {
    companion object {
        const val ACTION_START = "phone.START"
        const val ACTION_STOP = "phone.STOP"
        const val EXTRA_ROOM = "room"
        @Volatile var status: String = "Detenido"
    }

    private var bridge: WebRtcBridge? = null
    private var proxy: TunPacketProxy? = null
    private var vpnInterface: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val room = intent.getStringExtra(EXTRA_ROOM) ?: "casa"
                startForeground(1, buildNotification("Conectando..."))
                startTunnel(room)
            }
            ACTION_STOP -> stopTunnel()
        }
        return START_STICKY
    }

    private fun startTunnel(room: String) {
        stopTunnel()
        status = "Iniciando Celular..."
        bridge = WebRtcBridge(
            context = this,
            roomId = room,
            isInitiator = true,
            onChannelOpen = { _ ->
                status = "Túnel abierto. Levantando VPN..."
                setupVpn()
            },
            onFrame = { bytes -> proxy?.onFrame(bytes) },
            onStatus = { status = it }
        ).also { it.start() }
    }

    private fun setupVpn() {
        try {
            val builder = Builder()
                .setSession("CasaVPN")
                .setMtu(1500)
                .addAddress("10.0.0.2", 32)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("8.8.8.8")
                .setBlocking(true)
            try {
                builder.addDisallowedApplication(packageName)
            } catch (_: Exception) {}
            val pfd = builder.establish() ?: run {
                status = "VpnService.establish() devolvió null"
                return
            }
            vpnInterface = pfd
            proxy = TunPacketProxy(pfd.fileDescriptor) { bytes -> bridge?.send(bytes) }
            proxy?.start()
            status = "VPN ACTIVA — tráfico por la tablet"
            updateNotification("VPN activa")
        } catch (e: Exception) {
            status = "Error VPN: ${e.message}"
        }
    }

    private fun stopTunnel() {
        proxy?.stop()
        proxy = null
        try { vpnInterface?.close() } catch (_: Exception) {}
        vpnInterface = null
        bridge?.stop()
        bridge = null
        status = "Detenido"
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(1, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val channelId = "casavpn_phone"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(channelId) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(channelId, "CasaVPN Celular", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("CasaVPN — Celular")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .build()
    }
}
