package com.guardeye.app.webrtc

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.guardeye.app.BuildConfig
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.webrtc.PeerConnection
import java.util.concurrent.TimeUnit

class TurnCredentialsProvider(
    private val context: Context,
    private val brokerBaseUrl: String = BuildConfig.BROKER_BASE_URL
) {
    private val mutex = Mutex()
    private var cachedServers: List<PeerConnection.IceServer> = emptyList()
    private var expiresAtMillis: Long = 0L

    suspend fun fetchIceServers(forceRefresh: Boolean = false): List<PeerConnection.IceServer> =
        mutex.withLock {
            val now = System.currentTimeMillis()
            if (!forceRefresh && cachedServers.isNotEmpty() && now < expiresAtMillis - REFRESH_BUFFER_MS) {
                return@withLock cachedServers
            }

            val json = BrokerHttpClient.postJson(
                baseUrl = brokerBaseUrl,
                path = "/getTurnCredentials",
                body = JSONObject().put("ttl", DEFAULT_TTL_SECONDS)
            )
            val parsed = parseIceServersJson(json.toString())
            if (parsed.isEmpty()) {
                error("TURN broker returned empty ICE servers list.")
            }

            cachedServers = parsed
            expiresAtMillis = now + DEFAULT_TTL_SECONDS * 1000L
            parsed
        }

    fun schedulePeriodicRefresh() {
        val request = PeriodicWorkRequestBuilder<TurnRefreshWorker>(45, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            TurnRefreshWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    fun cancelPeriodicRefresh() {
        WorkManager.getInstance(context).cancelUniqueWork(TurnRefreshWorker.WORK_NAME)
    }

    companion object {
        const val DEFAULT_TTL_SECONDS = 3600
        private const val REFRESH_BUFFER_MS = 5 * 60 * 1000L

        fun parseIceServersJson(rawJson: String?): List<PeerConnection.IceServer> {
            if (rawJson.isNullOrBlank()) return emptyList()
            val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
            val rawArray = root.optJSONArray("iceServers") ?: return emptyList()

            val servers = mutableListOf<PeerConnection.IceServer>()
            for (i in 0 until rawArray.length()) {
                val entry = rawArray.optJSONObject(i) ?: continue
                val urls = mutableListOf<String>()
                val urlsArray = entry.optJSONArray("urls")
                if (urlsArray != null) {
                    for (j in 0 until urlsArray.length()) {
                        val u = urlsArray.optString(j)
                        if (u.isNotBlank()) urls.add(u)
                    }
                } else {
                    val singleUrl = entry.optString("urls")
                    if (singleUrl.isNotBlank()) urls.add(singleUrl)
                }
                if (urls.isEmpty()) continue

                val builder = PeerConnection.IceServer.builder(urls)
                val username = entry.optString("username")
                val credential = entry.optString("credential")
                if (username.isNotBlank()) builder.setUsername(username)
                if (credential.isNotBlank()) builder.setPassword(credential)
                servers.add(builder.createIceServer())
            }
            return servers
        }
    }
}
