package com.guardeye.app.viewer

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import com.guardeye.app.model.GuardDevice
import com.guardeye.app.recording.LocalClipRecorder
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(
    viewerDevice: GuardDevice,
    targetCamera: GuardDevice,
    onBack: () -> Unit,
    viewerViewModel: ViewerViewModel = viewModel()
) {
    val context = LocalContext.current
    val state by viewerViewModel.uiState.collectAsState()
    val recorder = remember(context) { LocalClipRecorder(context) }
    var rendererRef by remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    var snapshotStatus by remember { mutableStateOf<String?>(null) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && !state.isTalkEnabled) {
            viewerViewModel.toggleTwoWayTalk()
        }
    }

    LaunchedEffect(viewerDevice.deviceId, targetCamera.deviceId) {
        viewerViewModel.connect(viewerDevice, targetCamera)
    }

    DisposableEffect(Unit) {
        onDispose {
            rendererRef?.let {
                viewerViewModel.detachVideoSink(it)
                runCatching { it.release() }
            }
            viewerViewModel.disconnect()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(targetCamera.name) },
                navigationIcon = {
                    IconButton(onClick = {
                        viewerViewModel.disconnect()
                        onBack()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { viewerViewModel.triggerManualIceRestart() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Reconnect")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(Color.Black)
            ) {
                val eglContext = if (state.isRendererReady) viewerViewModel.getEglContext() else null
                if (eglContext != null) {
                    AndroidView(
                        factory = { ctx ->
                            SurfaceViewRenderer(ctx).apply {
                                init(eglContext, null)
                                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                                setEnableHardwareScaler(true)
                                rendererRef = this
                                viewerViewModel.attachVideoSink(this)
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                ) {
                    Text(
                        text = "${state.connectionState} • ${state.statusText}",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }

                state.remoteLocation?.let { loc ->
                    Surface(
                        onClick = {
                            val uri = Uri.parse("geo:${loc.latitude},${loc.longitude}?q=${loc.latitude},${loc.longitude}")
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                        },
                        color = Color.Black.copy(alpha = 0.65f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                Icons.Default.LocationOn,
                                contentDescription = null,
                                tint = Color.White
                            )
                            Text(
                                text = " %.4f, %.4f".format(loc.latitude, loc.longitude),
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                state.errorMessage?.let { err ->
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
                snapshotStatus?.let { msg ->
                    Text(
                        text = msg,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalIconButton(
                        onClick = {
                            if (!state.isTalkEnabled) {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            } else {
                                viewerViewModel.toggleTwoWayTalk()
                            }
                        }
                    ) {
                        Icon(
                            if (state.isTalkEnabled) Icons.Default.Mic else Icons.Default.MicOff,
                            contentDescription = "Two-way talk"
                        )
                    }

                    FilledTonalIconButton(onClick = { viewerViewModel.toggleSpeaker() }) {
                        Icon(
                            if (state.isSpeakerEnabled) Icons.AutoMirrored.Filled.VolumeUp
                            else Icons.AutoMirrored.Filled.VolumeOff,
                            contentDescription = "Speaker"
                        )
                    }

                    FilledTonalIconButton(
                        onClick = {
                            val renderer = rendererRef
                            if (renderer == null) {
                                snapshotStatus = "Video stream is not ready yet."
                            } else {
                                recorder.captureSnapshot(renderer, targetCamera.name) { result ->
                                    snapshotStatus = result.fold(
                                        onSuccess = { "Snapshot saved: ${it.name}" },
                                        onFailure = { "Snapshot failed: ${it.localizedMessage}" }
                                    )
                                }
                            }
                        }
                    ) {
                        Icon(Icons.Default.CameraAlt, contentDescription = "Save Snapshot")
                    }

                    Button(
                        onClick = {
                            viewerViewModel.disconnect()
                            onBack()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    ) {
                        Icon(Icons.Default.CallEnd, contentDescription = "End Call")
                        Text(" End")
                    }
                }
            }
        }
    }
}
