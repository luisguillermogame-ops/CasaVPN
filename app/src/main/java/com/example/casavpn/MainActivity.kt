package com.example.casavpn

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                PantallaCasaVpn()
            }
        }
    }
}

@Composable
fun PantallaCasaVpn(vm: VpnViewModel = viewModel()) {
    val s by vm.state.collectAsState()
    val context = LocalContext.current

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        vm.setWaitingPermission(false)
        if (result.resultCode == Activity.RESULT_OK) {
            vm.iniciar()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("CasaVPN", style = MaterialTheme.typography.headlineMedium)

        Text("Elige el modo en este dispositivo:")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = s.mode == Mode.TABLET,
                onClick = { vm.setMode(Mode.TABLET) },
                label = { Text("Tablet (Casa)") },
                enabled = !s.running && !s.waitingVpnPermission
            )
            FilterChip(
                selected = s.mode == Mode.PHONE,
                onClick = { vm.setMode(Mode.PHONE) },
                label = { Text("Celular (Fuera)") },
                enabled = !s.running && !s.waitingVpnPermission
            )
        }

        OutlinedTextField(
            value = s.room,
            onValueChange = vm::setRoom,
            label = { Text("Código de sala (igual en ambos)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !s.running
        )

        if (s.mode == Mode.TABLET) {
            OutlinedTextField(
                value = s.wifiSsid,
                onValueChange = vm::setWifiSsid,
                label = { Text("SSID Wi-Fi de casa (auto-inicio)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = !s.running
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = s.autoStartWifi,
                    onCheckedChange = { checked ->
                        vm.setAutoStartWifi(checked)
                        if (checked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                    },
                    enabled = !s.running
                )
                Spacer(Modifier.width(8.dp))
                Text("Auto-iniciar al conectar Wi-Fi (60 s)")
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("Estado: ${if (s.running) "ACTIVO" else "DETENIDO"}")
                Spacer(Modifier.height(6.dp))
                Text(s.status, style = MaterialTheme.typography.bodySmall)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = {
                    if (s.mode == Mode.PHONE) {
                        val prep = VpnService.prepare(context)
                        if (prep != null) {
                            vm.setWaitingPermission(true)
                            vpnPermissionLauncher.launch(prep)
                        } else {
                            vm.iniciar()
                        }
                    } else {
                        if (s.autoStartWifi) {
                            vm.armarAutoInicioWifi()
                        } else {
                            vm.iniciar()
                        }
                    }
                },
                enabled = !s.running && !s.waitingVpnPermission,
                modifier = Modifier.weight(1f)
            ) { Text(if (s.waitingVpnPermission) "Permiso..." else "Iniciar") }

            OutlinedButton(
                onClick = vm::detener,
                enabled = s.running,
                modifier = Modifier.weight(1f)
            ) { Text("Detener") }
        }

        OutlinedButton(
            onClick = {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                    context.startActivity(intent)
                } catch (_: Exception) {}
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Desactivar optimización de batería") }

        Text(
            "1) En la tablet en casa elige «Tablet (Casa)» e Iniciar.\n" +
            "2) En el celular de la calle elige «Celular (Fuera)», mismo código de sala, e Iniciar.\n" +
            "3) Acepta el permiso VPN en el celular.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}
