package com.guardeye.app.camera

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.guardeye.app.model.GuardDevice

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraScreen(
    cameraDevice: GuardDevice,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val state by CameraForegroundService.serviceState.collectAsState()

    val permissions = buildList {
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.RECORD_AUDIO)
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val camGranted = grants[Manifest.permission.CAMERA] == true
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true
        if (camGranted && micGranted) {
            CameraForegroundService.start(context, cameraDevice.ownerUid, cameraDevice.deviceId)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Camera Mode • ${cameraDevice.name}") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = if (state.isRunning) "Camera Monitoring Active" else "Camera Standby",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("Status: ${state.statusText}", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Pairing Code: ${cameraDevice.pairingCode}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    state.lastLocation?.let { loc ->
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Location: %.5f, %.5f (±%.0fm)".format(
                                loc.latitude,
                                loc.longitude,
                                loc.accuracyMeters
                            ),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    state.lastAlertMessage?.let { msg ->
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(msg, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            if (!state.isRunning) {
                Button(
                    onClick = { permissionLauncher.launch(permissions) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Text(" Start Foreground Camera Service")
                }
            } else {
                Button(
                    onClick = {
                        CameraForegroundService.sendAction(context, CameraForegroundService.ACTION_STOP)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null)
                    Text(" Stop Camera Service")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            CameraForegroundService.sendAction(
                                context,
                                CameraForegroundService.ACTION_SWITCH_CAMERA
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Cameraswitch, contentDescription = null)
                        Text(if (state.useFrontCamera) " Front" else " Back")
                    }

                    OutlinedButton(
                        onClick = {
                            CameraForegroundService.sendAction(
                                context,
                                CameraForegroundService.ACTION_TOGGLE_MIC
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            if (state.micEnabled) Icons.Default.Mic else Icons.Default.MicOff,
                            contentDescription = null
                        )
                        Text(if (state.micEnabled) " Mic On" else " Mic Muted")
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("On-Device Motion Alerts", style = MaterialTheme.typography.bodyLarge)
                        Switch(
                            checked = state.motionAlertsEnabled,
                            onCheckedChange = {
                                CameraForegroundService.sendAction(
                                    context,
                                    CameraForegroundService.ACTION_TOGGLE_MOTION
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}
