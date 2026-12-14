package com.guardeye.app.camera

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.guardeye.app.GuardEyeApplication
import com.guardeye.app.MainActivity
import com.guardeye.app.R
import com.guardeye.app.model.DeviceRole

class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val app = context.applicationContext as? GuardEyeApplication ?: return
        if (!app.isFirebaseConfigured) return

        val user = app.authRepository.currentUser ?: return
        if (app.pairingRepository.getSavedRole() != DeviceRole.CAMERA) return
        if (!app.pairingRepository.isCameraAutoStartEnabled()) return

        val deviceId = app.pairingRepository.getOrCreateLocalDeviceId()
        val started = runCatching {
            CameraForegroundService.start(context, user.uid, deviceId)
        }.isSuccess

        if (!started) {
            // Android 14+ restricts starting camera/microphone foreground services from BOOT_COMPLETED;
            // post a tap-to-resume notification so the user can resume in one tap if blocked by OS.
            showResumeNotification(context)
        }
    }

    private fun showResumeNotification(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            3,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(
            context,
            context.getString(R.string.camera_notification_channel_id)
        )
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("GuardEye Camera")
            .setContentText("Device restarted — tap to resume camera monitoring")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        NotificationManagerCompat.from(context).notify(4102, notification)
    }
}
