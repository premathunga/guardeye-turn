package com.guardeye.app.webrtc

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.guardeye.app.GuardEyeApplication

class TurnRefreshWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? GuardEyeApplication ?: return Result.failure()
        if (!app.isFirebaseConfigured || app.authRepository.currentUser == null) {
            return Result.success()
        }
        return runCatching {
            app.turnCredentialsProvider.fetchIceServers(forceRefresh = true)
        }.fold(
            onSuccess = { Result.success() },
            onFailure = { Result.retry() }
        )
    }

    companion object {
        const val WORK_NAME = "guardeye_turn_refresh"
    }
}
