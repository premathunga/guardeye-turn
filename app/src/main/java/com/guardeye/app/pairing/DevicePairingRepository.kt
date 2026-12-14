package com.guardeye.app.pairing

import android.content.Context
import android.os.Build
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.guardeye.app.model.DeviceLocation
import com.guardeye.app.model.DeviceRole
import com.guardeye.app.model.GuardDevice
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.security.SecureRandom
import java.util.UUID

class DevicePairingRepository(
    context: Context,
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    private val prefs = context.getSharedPreferences("guardeye_prefs", Context.MODE_PRIVATE)

    fun getOrCreateLocalDeviceId(): String {
        val existing = prefs.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_DEVICE_ID, created).apply()
        return created
    }

    fun getOrCreatePairingCode(): String {
        val existing = prefs.getString(KEY_PAIRING_CODE, null)
        if (!existing.isNullOrBlank()) return existing
        val code = generatePairingCode()
        prefs.edit().putString(KEY_PAIRING_CODE, code).apply()
        return code
    }

    fun getSavedDeviceName(): String =
        prefs.getString(KEY_DEVICE_NAME, null)?.takeIf { it.isNotBlank() } ?: Build.MODEL

    fun getSavedRole(): DeviceRole =
        DeviceRole.fromWire(prefs.getString(KEY_DEVICE_ROLE, DeviceRole.VIEWER.wireValue))

    fun isCameraAutoStartEnabled(): Boolean =
        prefs.getBoolean(KEY_CAMERA_AUTO_START, false)

    fun setCameraAutoStartEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CAMERA_AUTO_START, enabled).apply()
    }

    suspend fun registerDevice(
        ownerUid: String,
        role: DeviceRole,
        deviceName: String,
        fcmToken: String? = null
    ): Result<GuardDevice> = runCatching {
        val deviceId = getOrCreateLocalDeviceId()
        val pairingCode = getOrCreatePairingCode()
        val normalizedName = deviceName.trim().ifBlank { Build.MODEL }

        prefs.edit()
            .putString(KEY_DEVICE_NAME, normalizedName)
            .putString(KEY_DEVICE_ROLE, role.wireValue)
            .apply()

        val payload = mutableMapOf<String, Any>(
            "ownerUid" to ownerUid,
            "role" to role.wireValue,
            "name" to normalizedName,
            "status" to "online",
            "pairingCode" to pairingCode,
            "lastSeen" to FieldValue.serverTimestamp()
        )
        if (!fcmToken.isNullOrBlank()) {
            payload["fcmToken"] = fcmToken
        }

        firestore.collection("devices").document(deviceId)
            .set(payload, SetOptions.merge())
            .await()

        firestore.collection("users").document(ownerUid)
            .set(
                mapOf("devices" to FieldValue.arrayUnion(deviceId)),
                SetOptions.merge()
            )
            .await()

        GuardDevice(
            deviceId = deviceId,
            ownerUid = ownerUid,
            role = role,
            name = normalizedName,
            status = "online",
            lastSeenMillis = System.currentTimeMillis(),
            pairingCode = pairingCode,
            fcmToken = fcmToken
        )
    }

    suspend fun updateDeviceStatus(deviceId: String, status: String) {
        runCatching {
            firestore.collection("devices").document(deviceId)
                .update(
                    mapOf(
                        "status" to status,
                        "lastSeen" to FieldValue.serverTimestamp()
                    )
                )
                .await()
        }
    }

    suspend fun updateFcmToken(ownerUid: String, fcmToken: String) {
        val deviceId = getOrCreateLocalDeviceId()
        runCatching {
            firestore.collection("devices").document(deviceId)
                .set(
                    mapOf(
                        "ownerUid" to ownerUid,
                        "fcmToken" to fcmToken,
                        "lastSeen" to FieldValue.serverTimestamp()
                    ),
                    SetOptions.merge()
                )
                .await()
        }
    }

    suspend fun updateLocation(deviceId: String, location: DeviceLocation) {
        runCatching {
            firestore.collection("devices").document(deviceId)
                .update(
                    mapOf(
                        "location" to mapOf(
                            "latitude" to location.latitude,
                            "longitude" to location.longitude,
                            "accuracyMeters" to location.accuracyMeters,
                            "updatedAtMillis" to location.updatedAtMillis
                        ),
                        "lastSeen" to FieldValue.serverTimestamp()
                    )
                )
                .await()
        }
    }

    fun observeOwnedDevices(ownerUid: String): Flow<List<GuardDevice>> = callbackFlow {
        val registration = firestore.collection("devices")
            .whereEqualTo("ownerUid", ownerUid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    return@addSnapshotListener
                }
                val devices = snapshot?.documents.orEmpty().mapNotNull { doc ->
                    val locationMap = doc.get("location") as? Map<*, *>
                    val location = locationMap?.let {
                        val lat = (it["latitude"] as? Number)?.toDouble()
                        val lon = (it["longitude"] as? Number)?.toDouble()
                        if (lat != null && lon != null) {
                            DeviceLocation(
                                latitude = lat,
                                longitude = lon,
                                accuracyMeters = (it["accuracyMeters"] as? Number)?.toFloat() ?: 0f,
                                updatedAtMillis = (it["updatedAtMillis"] as? Number)?.toLong() ?: 0L
                            )
                        } else null
                    }
                    GuardDevice(
                        deviceId = doc.id,
                        ownerUid = doc.getString("ownerUid") ?: "",
                        role = DeviceRole.fromWire(doc.getString("role")),
                        name = doc.getString("name") ?: "GuardEye Device",
                        status = doc.getString("status") ?: "offline",
                        lastSeenMillis = doc.getTimestamp("lastSeen")?.toDate()?.time ?: 0L,
                        pairingCode = doc.getString("pairingCode") ?: "",
                        fcmToken = doc.getString("fcmToken"),
                        location = location
                    )
                }
                trySend(devices)
            }
        awaitClose { registration.remove() }
    }

    suspend fun findCameraByInput(ownerUid: String, rawInput: String): Result<GuardDevice> = runCatching {
        val parsed = parsePairingInput(rawInput)
        val snapshot = firestore.collection("devices")
            .whereEqualTo("ownerUid", ownerUid)
            .get()
            .await()

        val match = snapshot.documents.firstOrNull { doc ->
            val role = DeviceRole.fromWire(doc.getString("role"))
            if (role != DeviceRole.CAMERA) return@firstOrNull false
            val matchesId = parsed.deviceId != null && doc.id == parsed.deviceId
            val matchesCode = parsed.pairingCode != null &&
                doc.getString("pairingCode").equals(parsed.pairingCode, ignoreCase = true)
            matchesId || matchesCode
        } ?: error("No camera device found matching that pairing code or QR.")

        GuardDevice(
            deviceId = match.id,
            ownerUid = match.getString("ownerUid") ?: ownerUid,
            role = DeviceRole.CAMERA,
            name = match.getString("name") ?: "GuardEye Camera",
            status = match.getString("status") ?: "offline",
            lastSeenMillis = match.getTimestamp("lastSeen")?.toDate()?.time ?: 0L,
            pairingCode = match.getString("pairingCode") ?: ""
        )
    }

    data class ParsedPairingInput(
        val deviceId: String?,
        val pairingCode: String?
    )

    companion object {
        private const val KEY_DEVICE_ID = "local_device_id"
        private const val KEY_PAIRING_CODE = "local_pairing_code"
        private const val KEY_DEVICE_NAME = "local_device_name"
        private const val KEY_DEVICE_ROLE = "local_device_role"
        private const val KEY_CAMERA_AUTO_START = "camera_auto_start_enabled"
        private const val PAIRING_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private val random = SecureRandom()

        fun generatePairingCode(length: Int = 6): String =
            buildString(length) {
                repeat(length) {
                    append(PAIRING_ALPHABET[random.nextInt(PAIRING_ALPHABET.length)])
                }
            }

        fun buildPairingUri(deviceId: String, pairingCode: String): String =
            "guardeye://pair?deviceId=$deviceId&code=$pairingCode"

        fun parsePairingInput(raw: String): ParsedPairingInput {
            val trimmed = raw.trim()
            if (trimmed.startsWith("guardeye://pair", ignoreCase = true)) {
                val query = runCatching { java.net.URI(trimmed).rawQuery }.getOrNull().orEmpty()
                val params = query.split("&")
                    .mapNotNull { part ->
                        val idx = part.indexOf('=')
                        if (idx <= 0) null
                        else part.substring(0, idx) to java.net.URLDecoder.decode(
                            part.substring(idx + 1),
                            "UTF-8"
                        )
                    }
                    .toMap()
                return ParsedPairingInput(
                    deviceId = params["deviceId"]?.takeIf { it.isNotBlank() },
                    pairingCode = params["code"]?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
                )
            }
            return ParsedPairingInput(
                deviceId = null,
                pairingCode = trimmed.uppercase().takeIf { it.isNotBlank() }
            )
        }
    }
}
