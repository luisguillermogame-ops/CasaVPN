package com.example.casavpn.bridge

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.*

class WifiAutoStartHelper(
    private val context: Context,
    private val targetSsid: String,
    private val delayMillis: Long = 60_000L,
    private val onReadyToStart: () -> Unit,
    private val onStatus: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pendingJob: Job? = null
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            handleNetwork(network)
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            handleNetwork(network)
        }

        override fun onLost(network: Network) {
            pendingJob?.cancel()
            onStatus("Wi-Fi perdido. Cancelando auto-inicio.")
        }
    }

    fun start() {
        try {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, callback)
            onStatus("Esperando Wi-Fi «$targetSsid»...")
        } catch (e: Exception) {
            onStatus("No se pudo registrar Wi-Fi: ${e.message}")
        }
    }

    private fun handleNetwork(network: Network) {
        val ssid = getSsid(network) ?: return
        val expected = targetSsid.trim('"')
        if (ssid.equals(expected, ignoreCase = true)) {
            if (pendingJob?.isActive == true) return
            onStatus("Wi-Fi «$ssid» detectado. Iniciando en 60 s...")
            pendingJob = scope.launch {
                delay(delayMillis)
                val current = getCurrentSsid()
                if (current.equals(expected, ignoreCase = true)) {
                    onStatus("Tiempo cumplido. Arrancando túnel...")
                    withContext(Dispatchers.Main) { onReadyToStart() }
                }
            }
        } else {
            pendingJob?.cancel()
        }
    }

    private fun getSsid(network: Network): String? {
        return try {
            val caps = cm.getNetworkCapabilities(network) ?: return null
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
            val info: WifiInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                caps.transportInfo as? WifiInfo
            } else {
                @Suppress("DEPRECATION")
                (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo
            }
            info?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
        } catch (_: SecurityException) {
            onStatus("Falta permiso de ubicación/Wi-Fi para leer el SSID")
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun getCurrentSsid(): String? {
        val network = cm.activeNetwork ?: return null
        return getSsid(network)
    }

    fun stop() {
        pendingJob?.cancel()
        try { cm.unregisterNetworkCallback(callback) } catch (_: Exception) {}
        scope.cancel()
    }
}
