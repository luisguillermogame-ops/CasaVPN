package com.example.casavpn.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.casavpn.bridge.NetAutoStartHelper
import com.example.casavpn.bridge.TunPacketProxy
import com.example.casavpn.bridge.WebRtcBridge

class PhoneVpnService : VpnService() {
    companion object {
        const val ACTION_START = "phone.START"
        const val ACTION_STOP = "phone.STOP"
        const val ACTION_ARM = "phone.ARM"
        const val EXTRA_ROOM = "room"
        @Volatile var status: String = "Detenido"
        @Volatile var isRunning: Boolean = false
    }

    private var bridge: WebRtcBridge? = null
    private var proxy: TunPacketProxy? = null
    private var vpnInterface: ParcelFileDescriptor? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var netHelper: NetAutoStartHelper? = null
    private var currentRoom: String = "micasa-1234"

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                currentRoom = intent.getStringExtra(EXTRA_ROOM) ?: "micasa-1234"
                isRunning = true
                status = "Iniciando Celular..."
                startForegroundCompat("Iniciando Celular...")
                acquireWakeLock()
                startTunnel(currentRoom)
            }
            ACTION_ARM -> {
                currentRoom = intent.getStringExtra(EXTRA_ROOM) ?: "micasa-1234"
                if (prepare(this) != null) {
                    isRunning = false
                    status = "Falta permiso VPN: abre la app y pulsa Iniciar una vez"
                } else {
                    isRunning = true
                    startForegroundCompat("Esperando datos móviles...")
                    acquireWakeLock()
                    armNetAutoStart()
                }
            }
            ACTION_STOP -> stopTunnelAndSelf()
        }
        return START_STICKY
    }

    private fun armNetAutoStart() {
        try {
            cleanupTunnelOnly()
            netHelper?.stop()
            netHelper = NetAutoStartHelper(
                context = this,
                requireSsid = false,
                targetSsid = "",
                delayMillis = 15_000L,
                onReadyToStart = {
                    try {
                        if (isRunning) startTunnel(currentRoom)
                    } catch (t: Throwable) {
                        status = "Error auto-inicio: ${t.message ?: t.javaClass.simpleName}"
                    }
                },
                onStatus = { s -> status = s }
            ).also { it.start() }
        } catch (t: Throwable) {
            status = "Error red auto: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun startTunnel(room: String) {
        cleanupTunnelOnly()
        status = "Iniciando Celular..."
        bridge = WebRtcBridge(
            context = this,
            roomId = room,
            isInitiator = true,
            onChannelOpen = { _ ->
                status = "Túnel abierto. Levantando VPN..."
                Handler(Looper.getMainLooper()).post { setupVpn() }
            },
            onFrame = { bytes -> proxy?.onFrame(bytes) },
            onStatus = { s -> status = s }
        ).also { it.start() }
    }

    private fun setupVpn() {
        try {
            if (vpnInterface != null) return
            val builder = Builder()
                .setSession("CasaVPN")
                .setMtu(1280)
                .addAddress("10.0.0.2", 32)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("8.8.8.8")
                .setBlocking(true)
            try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}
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

    private fun cleanupTunnelOnly() {
        try { proxy?.stop() } catch (_: Exception) {}
        proxy = null
        try { vpnInterface?.close() } catch (_: Exception) {}
        vpnInterface = null
        try { bridge?.stop() } catch (_: Exception) {}
        bridge = null
    }

    private fun stopTunnelAndSelf() {
        try { netHelper?.stop() } catch (_: Exception) {}
        netHelper = null
        cleanupTunnelOnly()
        releaseWakeLock()
        status = "Detenido"
        isRunning = false
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        stopSelf()
    }

    override fun onRevoke() {
        stopTunnelAndSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnelAndSelf()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CasaVPN:PhoneWakeLock").apply {
            setReferenceCounted(false)
            acquire(12 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
    }

    private fun startForegroundCompat(text: String) {
        val notif = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(this, 1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notif)
        }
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
