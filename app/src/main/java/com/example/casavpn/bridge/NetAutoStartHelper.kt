package com.example.casavpn.bridge

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class NetAutoStartHelper(
    private val context: Context,
    private val requireSsid: Boolean,
    private val targetSsid: String,
    private val delayMillis: Long,
    private val onReadyToStart: () -> Unit,
    private val onStatus: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pendingJob: Job? = null
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = handleNetwork(network)
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = handleCaps(caps)
    }

    fun start() {
        try {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, callback)
            onStatus(
                if (requireSsid) "Esperando Wi-Fi «${targetSsid.trim('"')}»..."
                else "Esperando datos para auto-iniciar..."
            )
            tryArmNow()
        } catch (e: Exception) {
            onStatus("No se pudo registrar la red: ${e.message}")
        }
    }

    private fun tryArmNow() {
        try {
            val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return
            handleCaps(caps)
        } catch (_: Exception) {}
    }

    private fun handleNetwork(network: Network) {
        try {
            val caps = cm.getNetworkCapabilities(network) ?: return
            handleCaps(caps)
        } catch (_: Exception) {}
    }

    private fun handleCaps(caps: NetworkCapabilities) {
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return
        val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val isCell = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        if (!isWifi && !isCell) return

        if (requireSsid) {
            if (!isWifi) return
            val ssid = ssidOf(caps) ?: return
            if (!ssid.equals(targetSsid.trim('"'), ignoreCase = true)) return
            arm("Wi-Fi «$ssid» detectado")
        } else {
            arm(if (isCell) "Datos móviles detectados" else "Wi-Fi detectado")
        }
    }

    private fun arm(why: String) {
        if (pendingJob?.isActive == true) return
        val secs = (delayMillis / 1000).toInt()
        onStatus("$why. Auto-inicio en $secs s...")
        pendingJob = scope.launch {
            delay(delayMillis)
            if (requireSsid && !ssidStillMatches()) {
                onStatus("Wi-Fi cambiado. Auto-inicio cancelado.")
                return@launch
            }
            onStatus("Auto-inicio: arrancando túnel...")
            withContext(Dispatchers.Main) { onReadyToStart() }
        }
    }

    private fun ssidStillMatches(): Boolean {
        return try {
            val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
            ssidOf(caps)?.equals(targetSsid.trim('"'), ignoreCase = true) == true
        } catch (_: Exception) {
            false
        }
    }

    private fun ssidOf(caps: NetworkCapabilities): String? {
        return try {
            val info: WifiInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                caps.transportInfo as? WifiInfo
            } else {
                @Suppress("DEPRECATION")
                (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo
            }
            info?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
        } catch (_: SecurityException) {
            onStatus("Falta permiso de ubicación para leer el SSID")
            null
        } catch (_: Exception) {
            null
        }
    }

    fun stop() {
        pendingJob?.cancel()
        try { cm.unregisterNetworkCallback(callback) } catch (_: Exception) {}
        scope.cancel()
    }
}
