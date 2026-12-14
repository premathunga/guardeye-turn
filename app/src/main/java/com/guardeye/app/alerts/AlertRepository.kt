package com.guardeye.app.alerts

import com.google.firebase.firestore.FirebaseFirestore
import com.guardeye.app.BuildConfig
import com.guardeye.app.model.AlertType
import com.guardeye.app.model.GuardAlert
import com.guardeye.app.webrtc.BrokerHttpClient
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import org.json.JSONObject

class AlertRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val brokerBaseUrl: String = BuildConfig.BROKER_BASE_URL
) {
    suspend fun reportAlert(deviceId: String, type: AlertType, message: String? = null): Result<String> =
        runCatching {
            val payload = JSONObject()
                .put("deviceId", deviceId)
                .put("type", type.wireValue)
            if (!message.isNullOrBlank()) {
                payload.put("message", message)
            }
            val response = BrokerHttpClient.postJson(
                baseUrl = brokerBaseUrl,
                path = "/reportAlert",
                body = payload
            )
            response.optString("alertId", "")
        }

    suspend fun acknowledgeAlert(alertId: String): Result<Unit> = runCatching {
        BrokerHttpClient.postJson(
            baseUrl = brokerBaseUrl,
            path = "/acknowledgeAlert",
            body = JSONObject().put("alertId", alertId)
        )
    }

    fun observeAlerts(ownerUid: String): Flow<List<GuardAlert>> = callbackFlow {
        val registration = firestore.collection("alerts")
            .whereEqualTo("ownerUid", ownerUid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) return@addSnapshotListener
                val alerts = snapshot?.documents.orEmpty().map { doc ->
                    GuardAlert(
                        alertId = doc.id,
                        ownerUid = doc.getString("ownerUid") ?: "",
                        deviceId = doc.getString("deviceId") ?: "",
                        deviceName = doc.getString("deviceName") ?: "GuardEye Camera",
                        type = AlertType.fromWire(doc.getString("type")),
                        message = doc.getString("message") ?: "",
                        timestampMillis = doc.getTimestamp("timestamp")?.toDate()?.time ?: 0L,
                        acknowledged = doc.getBoolean("acknowledged") ?: false
                    )
                }.sortedByDescending { it.timestampMillis }
                trySend(alerts)
            }
        awaitClose { registration.remove() }
    }
}
