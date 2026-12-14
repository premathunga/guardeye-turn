package com.guardeye.app.model

enum class DeviceRole(val wireValue: String) {
    CAMERA("camera"),
    VIEWER("viewer");

    companion object {
        fun fromWire(value: String?): DeviceRole =
            entries.firstOrNull { it.wireValue == value } ?: VIEWER
    }
}

enum class AlertType(val wireValue: String) {
    MOTION("motion"),
    SOUND("sound");

    companion object {
        fun fromWire(value: String?): AlertType =
            entries.firstOrNull { it.wireValue == value } ?: MOTION
    }
}

data class DeviceLocation(
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val accuracyMeters: Float = 0f,
    val updatedAtMillis: Long = 0L
)

data class GuardDevice(
    val deviceId: String = "",
    val ownerUid: String = "",
    val role: DeviceRole = DeviceRole.VIEWER,
    val name: String = "",
    val status: String = "offline",
    val lastSeenMillis: Long = 0L,
    val pairingCode: String = "",
    val fcmToken: String? = null,
    val location: DeviceLocation? = null
)

data class SessionDescriptionData(
    val sdp: String = "",
    val type: String = ""
)

data class IceCandidateData(
    val sdpMid: String = "",
    val sdpMLineIndex: Int = 0,
    val candidate: String = ""
)

data class CallSession(
    val sessionId: String = "",
    val ownerUid: String = "",
    val callerDeviceId: String = "",
    val calleeDeviceId: String = "",
    val offer: SessionDescriptionData? = null,
    val answer: SessionDescriptionData? = null,
    val status: String = "pending",
    val createdAtMillis: Long = 0L
)

data class GuardAlert(
    val alertId: String = "",
    val ownerUid: String = "",
    val deviceId: String = "",
    val deviceName: String = "",
    val type: AlertType = AlertType.MOTION,
    val message: String = "",
    val timestampMillis: Long = 0L,
    val acknowledged: Boolean = false
)
