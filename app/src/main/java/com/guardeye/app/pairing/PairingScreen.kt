package com.guardeye.app.pairing

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.firebase.messaging.FirebaseMessaging
import com.guardeye.app.model.DeviceRole
import com.guardeye.app.model.GuardDevice
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.concurrent.Executors

@Composable
fun PairingScreen(
    ownerUid: String,
    ownerEmail: String,
    pairingRepository: DevicePairingRepository,
    onStartCameraMode: (GuardDevice) -> Unit,
    onConnectToCamera: (viewerDevice: GuardDevice, targetCamera: GuardDevice) -> Unit,
    onOpenAlerts: () -> Unit,
    onSignOut: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val localDeviceId = remember { pairingRepository.getOrCreateLocalDeviceId() }
    val pairingCode = remember { pairingRepository.getOrCreatePairingCode() }
    var selectedRole by remember { mutableStateOf(pairingRepository.getSavedRole()) }
    var deviceName by remember { mutableStateOf(pairingRepository.getSavedDeviceName()) }
    var registeredDevice by remember { mutableStateOf<GuardDevice?>(null) }
    var pairingInput by remember { mutableStateOf("") }
    var showQrScanner by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    val ownedDevices by pairingRepository.observeOwnedDevices(ownerUid)
        .collectAsState(initial = emptyList())

    LaunchedEffect(ownerUid, selectedRole) {
        val fcmToken = runCatching { FirebaseMessaging.getInstance().token.await() }.getOrNull()
        pairingRepository.registerDevice(
            ownerUid = ownerUid,
            role = selectedRole,
            deviceName = deviceName,
            fcmToken = fcmToken
        ).onSuccess { registeredDevice = it }
    }

    val cameraDevices = ownedDevices.filter {
        it.role == DeviceRole.CAMERA && it.deviceId != localDeviceId
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("GuardEye Devices", style = MaterialTheme.typography.headlineSmall)
                Text(
                    text = ownerEmail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row {
                IconButton(onClick = onOpenAlerts) {
                    Icon(Icons.Default.Notifications, contentDescription = "Alerts")
                }
                TextButton(onClick = onSignOut) {
                    Text("Sign Out")
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("This Device Role", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedRole == DeviceRole.VIEWER,
                        onClick = { selectedRole = DeviceRole.VIEWER },
                        label = { Text("Viewer (Parent)") }
                    )
                    FilterChip(
                        selected = selectedRole == DeviceRole.CAMERA,
                        onClick = { selectedRole = DeviceRole.CAMERA },
                        label = { Text("Camera (Child/Fixed)") }
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = deviceName,
                    onValueChange = { deviceName = it },
                    label = { Text("Device Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val token = runCatching {
                                FirebaseMessaging.getInstance().token.await()
                            }.getOrNull()
                            pairingRepository.registerDevice(
                                ownerUid = ownerUid,
                                role = selectedRole,
                                deviceName = deviceName,
                                fcmToken = token
                            ).onSuccess {
                                registeredDevice = it
                                statusMessage = "Device saved as ${it.role.wireValue}."
                            }.onFailure {
                                statusMessage = it.localizedMessage
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save Device Profile")
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (selectedRole == DeviceRole.CAMERA) {
            CameraPairingSection(
                deviceId = localDeviceId,
                pairingCode = pairingCode,
                onStartCamera = {
                    val active = registeredDevice ?: GuardDevice(
                        deviceId = localDeviceId,
                        ownerUid = ownerUid,
                        role = DeviceRole.CAMERA,
                        name = deviceName,
                        pairingCode = pairingCode
                    )
                    onStartCameraMode(active)
                },
                onRequestBatteryExemption = { requestBatteryOptimizationExemption(context) }
            )
        } else {
            ViewerPairingSection(
                pairingInput = pairingInput,
                onPairingInputChange = { pairingInput = it },
                showQrScanner = showQrScanner,
                onToggleQrScanner = { showQrScanner = !showQrScanner },
                onPairByCode = { code ->
                    scope.launch {
                        val viewer = registeredDevice ?: GuardDevice(
                            deviceId = localDeviceId,
                            ownerUid = ownerUid,
                            role = DeviceRole.VIEWER,
                            name = deviceName
                        )
                        pairingRepository.findCameraByInput(ownerUid, code)
                            .onSuccess { target ->
                                showQrScanner = false
                                onConnectToCamera(viewer, target)
                            }
                            .onFailure { statusMessage = it.localizedMessage }
                    }
                },
                cameraDevices = cameraDevices,
                onConnectCamera = { target ->
                    val viewer = registeredDevice ?: GuardDevice(
                        deviceId = localDeviceId,
                        ownerUid = ownerUid,
                        role = DeviceRole.VIEWER,
                        name = deviceName
                    )
                    onConnectToCamera(viewer, target)
                }
            )
        }

        if (statusMessage != null) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = statusMessage.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun CameraPairingSection(
    deviceId: String,
    pairingCode: String,
    onStartCamera: () -> Unit,
    onRequestBatteryExemption: () -> Unit
) {
    val qrBitmap = remember(deviceId, pairingCode) {
        QrCodeUtils.generateQrBitmap(
            DevicePairingRepository.buildPairingUri(deviceId, pairingCode),
            sizePx = 420
        )
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Pair This Camera", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(8.dp))
            Image(
                bitmap = qrBitmap.asImageBitmap(),
                contentDescription = "Camera Pairing QR Code",
                modifier = Modifier.size(190.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Pairing Code: $pairingCode",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onStartCamera,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Videocam, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Start Camera Monitoring")
            }
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onRequestBatteryExemption,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Disable Battery Optimization (Recommended)")
            }
        }
    }
}

@Composable
private fun ViewerPairingSection(
    pairingInput: String,
    onPairingInputChange: (String) -> Unit,
    showQrScanner: Boolean,
    onToggleQrScanner: () -> Unit,
    onPairByCode: (String) -> Unit,
    cameraDevices: List<GuardDevice>,
    onConnectCamera: (GuardDevice) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Connect via Pairing Code or QR", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = pairingInput,
                    onValueChange = onPairingInputChange,
                    label = { Text("6-char Pairing Code") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                IconButton(onClick = onToggleQrScanner) {
                    Icon(Icons.Default.QrCodeScanner, contentDescription = "Scan QR")
                }
            }
            if (showQrScanner) {
                Spacer(modifier = Modifier.height(8.dp))
                InlineQrScanner(
                    onQrScanned = { raw ->
                        onPairingInputChange(raw)
                        onPairByCode(raw)
                    }
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Button(
                onClick = { onPairByCode(pairingInput) },
                enabled = pairingInput.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Find & Connect Camera")
            }
        }
    }

    Spacer(modifier = Modifier.height(16.dp))
    Text("Linked Camera Devices", style = MaterialTheme.typography.titleMedium)
    Spacer(modifier = Modifier.height(8.dp))

    if (cameraDevices.isEmpty()) {
        Text(
            text = "No camera devices found on this account yet. Sign in on your camera phone and switch it to Camera mode.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        cameraDevices.forEach { camera ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(camera.name, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "Status: ${camera.status} • Code: ${camera.pairingCode}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        camera.location?.let { loc ->
                            Text(
                                text = "GPS: %.5f, %.5f".format(loc.latitude, loc.longitude),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                    Button(onClick = { onConnectCamera(camera) }) {
                        Text("View")
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineQrScanner(onQrScanned: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose { executor.shutdown() }
    }

    AndroidView(
        factory = { ctx ->
            val previewView = PreviewView(ctx)
            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
            cameraProviderFuture.addListener({
                val cameraProvider = cameraProviderFuture.get()
                val preview = Preview.Builder().build().apply {
                    setSurfaceProvider(previewView.surfaceProvider)
                }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .apply {
                        setAnalyzer(executor, QrScannerAnalyzer(onQrScanned))
                    }
                runCatching {
                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis
                    )
                }
            }, ContextCompat.getMainExecutor(ctx))
            previewView
        },
        modifier = Modifier
            .fillMaxWidth()
            .height(220.dp)
    )
}

private fun requestBatteryOptimizationExemption(context: Context) {
    val powerManager = context.getSystemService(PowerManager::class.java) ?: return
    if (!powerManager.isIgnoringBatteryOptimizations(context.packageName)) {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
        runCatching { context.startActivity(intent) }
    }
}
