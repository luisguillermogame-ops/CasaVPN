package com.example.casavpn

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.casavpn.service.PhoneVpnService
import com.example.casavpn.service.TabletHomeService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class Mode { TABLET, PHONE }

data class UiState(
    val mode: Mode = Mode.TABLET,
    val room: String = "micasa-1234",
    val wifiSsid: String = "MiCasa",
    val autoStart: Boolean = false,
    val running: Boolean = false,
    val waitingVpnPermission: Boolean = false,
    val status: String = "Listo"
)

class VpnViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    fun setMode(m: Mode) {
        if (!_state.value.running && !_state.value.waitingVpnPermission) {
            _state.value = _state.value.copy(mode = m)
        }
    }

    fun setRoom(r: String) {
        if (!_state.value.running) _state.value = _state.value.copy(room = r)
    }

    fun setWifiSsid(s: String) {
        if (!_state.value.running) _state.value = _state.value.copy(wifiSsid = s)
    }

    fun setAutoStart(enabled: Boolean) {
        if (!_state.value.running) _state.value = _state.value.copy(autoStart = enabled)
    }

    fun setWaitingPermission(waiting: Boolean) {
        _state.value = _state.value.copy(
            waitingVpnPermission = waiting,
            status = if (waiting) "Solicitando permiso VPN..." else _state.value.status
        )
    }

    fun iniciar() {
        val s = _state.value
        if (s.room.isBlank()) {
            _state.value = s.copy(status = "El código de sala no puede estar vacío")
            return
        }
        val ctx = getApplication<Application>()
        _state.value = s.copy(running = true, waitingVpnPermission = false, status = "Iniciando...")
        val intent = if (s.mode == Mode.PHONE) {
            Intent(ctx, PhoneVpnService::class.java).apply {
                action = PhoneVpnService.ACTION_START
                putExtra(PhoneVpnService.EXTRA_ROOM, s.room)
            }
        } else {
            Intent(ctx, TabletHomeService::class.java).apply {
                action = TabletHomeService.ACTION_START
                putExtra(TabletHomeService.EXTRA_ROOM, s.room)
            }
        }
        ContextCompat.startForegroundService(ctx, intent)
        observeService()
    }

    fun armarAutoInicio() {
        val s = _state.value
        if (s.room.isBlank()) {
            _state.value = s.copy(status = "El código de sala no puede estar vacío")
            return
        }
        if (s.mode == Mode.TABLET && s.wifiSsid.isBlank()) {
            _state.value = s.copy(status = "Completa el SSID del Wi-Fi de casa")
            return
        }
        val ctx = getApplication<Application>()
        _state.value = s.copy(
            running = true,
            status = if (s.mode == Mode.PHONE) "Esperando datos móviles..." else "Esperando Wi-Fi «${s.wifiSsid}»..."
        )
        val intent = if (s.mode == Mode.PHONE) {
            Intent(ctx, PhoneVpnService::class.java).apply {
                action = PhoneVpnService.ACTION_ARM
                putExtra(PhoneVpnService.EXTRA_ROOM, s.room)
            }
        } else {
            Intent(ctx, TabletHomeService::class.java).apply {
                action = TabletHomeService.ACTION_ARM_WIFI
                putExtra(TabletHomeService.EXTRA_ROOM, s.room)
                putExtra(TabletHomeService.EXTRA_WIFI_SSID, s.wifiSsid)
            }
        }
        ContextCompat.startForegroundService(ctx, intent)
        observeService()
    }

    private fun observeService() {
        viewModelScope.launch {
            val mode = _state.value.mode
            var seenActive = false
            var ticks = 0
            while (_state.value.running) {
                ticks++
                val runningSvc: Boolean
                val st: String
                if (mode == Mode.PHONE) {
                    runningSvc = PhoneVpnService.isRunning
                    st = PhoneVpnService.status
                } else {
                    runningSvc = TabletHomeService.isRunning
                    st = TabletHomeService.status
                }
                if (runningSvc || st != "Detenido") seenActive = true
                _state.value = _state.value.copy(status = st)
                if (seenActive && !runningSvc && st == "Detenido") {
                    _state.value = _state.value.copy(running = false)
                    break
                }
                if (ticks > 20 && !runningSvc && st == "Detenido") {
                    _state.value = _state.value.copy(running = false)
                    break
                }
                delay(500)
            }
        }
    }

    fun detener() {
        val s = _state.value
        val ctx = getApplication<Application>()
        val intent = if (s.mode == Mode.PHONE) {
            Intent(ctx, PhoneVpnService::class.java).apply { action = PhoneVpnService.ACTION_STOP }
        } else {
            Intent(ctx, TabletHomeService::class.java).apply { action = TabletHomeService.ACTION_STOP }
        }
        ctx.startService(intent)
        _state.value = s.copy(running = false, waitingVpnPermission = false, status = "Detenido")
    }
}
