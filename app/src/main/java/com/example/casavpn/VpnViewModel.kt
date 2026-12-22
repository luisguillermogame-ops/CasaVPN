package com.example.casavpn

import android.app.Application
import android.content.Intent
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
    val running: Boolean = false,
    val status: String = "Listo"
)

class VpnViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    fun setMode(m: Mode) {
        if (!_state.value.running) {
            _state.value = _state.value.copy(mode = m)
        }
    }

    fun setRoom(r: String) {
        if (!_state.value.running) {
            _state.value = _state.value.copy(room = r)
        }
    }

    fun iniciar() {
        val s = _state.value
        if (s.room.isBlank()) {
            _state.value = s.copy(status = "El código de sala no puede estar vacío")
            return
        }
        val ctx = getApplication<Application>()

        if (s.mode == Mode.PHONE) {
            val intent = Intent(ctx, PhoneVpnService::class.java).apply {
                action = PhoneVpnService.ACTION_START
                putExtra(PhoneVpnService.EXTRA_ROOM, s.room)
            }
            ctx.startForegroundService(intent)
        } else {
            val intent = Intent(ctx, TabletHomeService::class.java).apply {
                action = TabletHomeService.ACTION_START
                putExtra(TabletHomeService.EXTRA_ROOM, s.room)
            }
            ctx.startForegroundService(intent)
        }

        _state.value = s.copy(running = true, status = "Iniciando...")
        viewModelScope.launch {
            while (_state.value.running) {
                val st = if (_state.value.mode == Mode.PHONE) {
                    PhoneVpnService.status
                } else {
                    TabletHomeService.status
                }
                _state.value = _state.value.copy(status = st)
                if (st == "Detenido") {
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
        _state.value = s.copy(running = false, status = "Detenido")
    }
}
