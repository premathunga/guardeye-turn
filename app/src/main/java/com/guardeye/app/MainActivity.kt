package com.guardeye.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.guardeye.app.alerts.AlertsScreen
import com.guardeye.app.auth.AuthScreen
import com.guardeye.app.auth.ConsentScreen
import com.guardeye.app.camera.CameraScreen
import com.guardeye.app.model.GuardDevice
import com.guardeye.app.pairing.PairingScreen
import com.guardeye.app.viewer.ViewerScreen

private sealed interface GuardEyeDestination {
    data object Pairing : GuardEyeDestination
    data class Camera(val device: GuardDevice) : GuardEyeDestination
    data class Viewer(val viewerDevice: GuardDevice, val cameraDevice: GuardDevice) : GuardEyeDestination
    data object Alerts : GuardEyeDestination
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as GuardEyeApplication
        val openAlertsInitially = intent?.getBooleanExtra("open_alerts", false) == true

        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    if (!app.isFirebaseConfigured) {
                        FirebaseSetupRequiredScreen()
                    } else {
                        GuardEyeAppContent(
                            app = app,
                            openAlertsInitially = openAlertsInitially
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GuardEyeAppContent(
    app: GuardEyeApplication,
    openAlertsInitially: Boolean
) {
    val currentUser by app.authRepository.observeAuthState()
        .collectAsState(initial = app.authRepository.currentUser)
    var consentAccepted by remember { mutableStateOf(app.authRepository.hasAcceptedConsent()) }
    var destination by remember {
        mutableStateOf<GuardEyeDestination>(
            if (openAlertsInitially) GuardEyeDestination.Alerts else GuardEyeDestination.Pairing
        )
    }

    val user = currentUser
    when {
        user == null -> {
            AuthScreen(
                authRepository = app.authRepository,
                onAuthenticated = {}
            )
        }
        !consentAccepted -> {
            ConsentScreen(
                onAccept = {
                    app.authRepository.setConsentAccepted(true)
                    consentAccepted = true
                },
                onSignOut = { app.authRepository.signOut() }
            )
        }
        else -> {
            when (val current = destination) {
                is GuardEyeDestination.Pairing -> {
                    PairingScreen(
                        ownerUid = user.uid,
                        ownerEmail = user.email ?: user.uid,
                        pairingRepository = app.pairingRepository,
                        onStartCameraMode = { cam ->
                            destination = GuardEyeDestination.Camera(cam)
                        },
                        onConnectToCamera = { viewer, camera ->
                            destination = GuardEyeDestination.Viewer(viewer, camera)
                        },
                        onOpenAlerts = { destination = GuardEyeDestination.Alerts },
                        onSignOut = { app.authRepository.signOut() }
                    )
                }
                is GuardEyeDestination.Camera -> {
                    CameraScreen(
                        cameraDevice = current.device,
                        onBack = { destination = GuardEyeDestination.Pairing }
                    )
                }
                is GuardEyeDestination.Viewer -> {
                    ViewerScreen(
                        viewerDevice = current.viewerDevice,
                        targetCamera = current.cameraDevice,
                        onBack = { destination = GuardEyeDestination.Pairing }
                    )
                }
                is GuardEyeDestination.Alerts -> {
                    AlertsScreen(
                        ownerUid = user.uid,
                        onBack = { destination = GuardEyeDestination.Pairing }
                    )
                }
            }
        }
    }
}

@Composable
private fun FirebaseSetupRequiredScreen() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Firebase Configuration Required", style = MaterialTheme.typography.headlineSmall)
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "Add your Firebase project's google-services.json into app/google-services.json and rebuild GuardEye.",
            style = MaterialTheme.typography.bodyMedium
        )
    }
}
