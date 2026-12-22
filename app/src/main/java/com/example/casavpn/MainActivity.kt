package com.example.casavpn

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
        if (result.resultCode == Activity.RESULT_OK) {
            vm.iniciar()
        } else {
            // Si el usuario niega el permiso, no arrancamos
            vm.detener()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("CasaVPN", style = MaterialTheme.typography.headlineMedium)

        Text("Elige el modo en este dispositivo:")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = s.mode == Mode.TABLET,
                onClick = { vm.setMode(Mode.TABLET) },
                label = { Text("Tablet (Casa)") },
                enabled = !s.running
            )
            FilterChip(
                selected = s.mode == Mode.PHONE,
                onClick = { vm.setMode(Mode.PHONE) },
                label = { Text("Celular (Fuera)") },
                enabled = !s.running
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
                            vpnPermissionLauncher.launch(prep)
                        } else {
                            vm.iniciar()
                        }
                    } else {
                        vm.iniciar()
                    }
                },
                enabled = !s.running,
                modifier = Modifier.weight(1f)
            ) { Text("Iniciar") }

            OutlinedButton(
                onClick = vm::detener,
                enabled = s.running,
                modifier = Modifier.weight(1f)
            ) { Text("Detener") }
        }

        Text(
            "1) En la tablet en casa elige «Tablet (Casa)» e Iniciar.\n" +
            "2) En el celular de la calle elige «Celular (Fuera)», mismo código de sala, e Iniciar.\n" +
            "3) Acepta el permiso VPN en el celular.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}
