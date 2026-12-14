package com.guardeye.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.google.firebase.FirebaseApp
import com.guardeye.app.auth.AuthRepository
import com.guardeye.app.pairing.DevicePairingRepository
import com.guardeye.app.signaling.FirestoreSignalingClient
import com.guardeye.app.webrtc.TurnCredentialsProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class GuardEyeApplication : Application() {

    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    var isFirebaseConfigured: Boolean = false
        private set

    lateinit var authRepository: AuthRepository
        private set
    lateinit var pairingRepository: DevicePairingRepository
        private set
    lateinit var signalingClient: FirestoreSignalingClient
        private set
    lateinit var turnCredentialsProvider: TurnCredentialsProvider
        private set

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()

        isFirebaseConfigured = initializeFirebaseSafely()
        if (isFirebaseConfigured) {
            authRepository = AuthRepository(this)
            pairingRepository = DevicePairingRepository(this)
            signalingClient = FirestoreSignalingClient()
            turnCredentialsProvider = TurnCredentialsProvider(this)
        }
    }

    private fun initializeFirebaseSafely(): Boolean {
        return try {
            if (FirebaseApp.getApps(this).isEmpty()) {
                FirebaseApp.initializeApp(this) != null
            } else {
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return

        val cameraChannel = NotificationChannel(
            getString(R.string.camera_notification_channel_id),
            getString(R.string.camera_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Persistent notification while GuardEye camera is streaming"
        }

        val alertsChannel = NotificationChannel(
            getString(R.string.alerts_notification_channel_id),
            getString(R.string.alerts_notification_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Motion and sound alerts from GuardEye cameras"
        }

        manager.createNotificationChannel(cameraChannel)
        manager.createNotificationChannel(alertsChannel)
    }
}
