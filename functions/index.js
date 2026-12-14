const { onCall, HttpsError } = require("firebase-functions/v2/https");
const { defineSecret } = require("firebase-functions/params");
const admin = require("firebase-admin");

if (!admin.apps.length) {
  admin.initializeApp();
}

const REGION = "asia-south1";
const TURN_TOKEN_ID = "bb924cc4c41fca6a000b6a881d2c3e08";
const DEFAULT_TURN_TTL_SECONDS = 3600;
const MIN_TURN_TTL_SECONDS = 60;
const MAX_TURN_TTL_SECONDS = 86400;
const ALLOWED_ALERT_TYPES = new Set(["motion", "sound"]);

const CF_TURN_API_TOKEN = defineSecret("CLOUDFLARE_TURN_API_TOKEN");

/**
 * Clamps requested TURN credential TTL within Cloudflare-supported bounds.
 * @param {unknown} rawTtl
 * @returns {number}
 */
function resolveTurnTtl(rawTtl) {
  if (typeof rawTtl !== "number" || !Number.isFinite(rawTtl)) {
    return DEFAULT_TURN_TTL_SECONDS;
  }
  const rounded = Math.floor(rawTtl);
  return Math.min(Math.max(rounded, MIN_TURN_TTL_SECONDS), MAX_TURN_TTL_SECONDS);
}

/**
 * Builds the Cloudflare Realtime TURN credential endpoint URL.
 * @param {string} tokenId
 * @returns {string}
 */
function buildTurnCredentialsUrl(tokenId = TURN_TOKEN_ID) {
  return `https://rtc.live.cloudflare.com/v1/turn/keys/${tokenId}/credentials/generate-ice-servers`;
}

/**
 * Fetches short-lived ICE server credentials from Cloudflare Realtime TURN.
 * @param {object} params
 * @param {string} params.apiToken
 * @param {number} [params.ttl]
 * @param {typeof fetch} [params.fetchImpl]
 * @returns {Promise<object>}
 */
async function requestCloudflareTurnCredentials({
  apiToken,
  ttl = DEFAULT_TURN_TTL_SECONDS,
  fetchImpl = fetch,
}) {
  if (!apiToken) {
    throw new HttpsError("failed-precondition", "TURN API token is not configured.");
  }

  const response = await fetchImpl(buildTurnCredentialsUrl(), {
    method: "POST",
    headers: {
      Authorization: `Bearer ${apiToken}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({ ttl: resolveTurnTtl(ttl) }),
  });

  if (!response.ok) {
    throw new HttpsError("internal", "Failed to retrieve TURN credentials.");
  }

  const payload = await response.json();
  if (!payload || !Array.isArray(payload.iceServers)) {
    throw new HttpsError("internal", "Invalid TURN credential response.");
  }
  return payload;
}

/**
 * Callable Cloud Function: returns short-lived Cloudflare TURN ICE servers
 * for authenticated GuardEye clients.
 */
exports.getTurnCredentials = onCall(
  { secrets: [CF_TURN_API_TOKEN], region: REGION },
  async (request) => {
    if (!request.auth) {
      throw new HttpsError("unauthenticated", "Authentication is required.");
    }

    const ttl = request.data && typeof request.data === "object" ? request.data.ttl : undefined;
    return requestCloudflareTurnCredentials({
      apiToken: CF_TURN_API_TOKEN.value(),
      ttl,
    });
  }
);

/**
 * Callable Cloud Function: records a motion or sound alert from a camera device
 * and sends an FCM push notification to the owner's viewer devices.
 */
exports.reportAlert = onCall({ region: REGION }, async (request) => {
  if (!request.auth) {
    throw new HttpsError("unauthenticated", "Authentication is required.");
  }

  const { deviceId, type, message } = request.data || {};
  if (typeof deviceId !== "string" || !deviceId.trim()) {
    throw new HttpsError("invalid-argument", "deviceId is required.");
  }
  if (!ALLOWED_ALERT_TYPES.has(type)) {
    throw new HttpsError("invalid-argument", "type must be 'motion' or 'sound'.");
  }

  const db = admin.firestore();
  const deviceRef = db.collection("devices").doc(deviceId.trim());
  const deviceSnap = await deviceRef.get();

  if (!deviceSnap.exists) {
    throw new HttpsError("not-found", "Camera device not found.");
  }

  const deviceData = deviceSnap.data();
  if (deviceData.ownerUid !== request.auth.uid) {
    throw new HttpsError("permission-denied", "You do not own this device.");
  }

  const timestamp = admin.firestore.FieldValue.serverTimestamp();
  const deviceName = deviceData.name || "GuardEye Camera";
  const alertText =
    typeof message === "string" && message.trim()
      ? message.trim().slice(0, 200)
      : `${type === "motion" ? "Motion" : "Sound"} detected on ${deviceName}`;

  const alertRef = await db.collection("alerts").add({
    ownerUid: request.auth.uid,
    deviceId: deviceId.trim(),
    deviceName,
    type,
    message: alertText,
    timestamp,
    acknowledged: false,
  });

  const viewersSnap = await db
    .collection("devices")
    .where("ownerUid", "==", request.auth.uid)
    .where("role", "==", "viewer")
    .get();

  const tokens = [];
  viewersSnap.forEach((doc) => {
    const token = doc.get("fcmToken");
    if (typeof token === "string" && token.trim()) {
      tokens.push(token.trim());
    }
  });

  let sentCount = 0;
  if (tokens.length > 0) {
    const uniqueTokens = [...new Set(tokens)];
    const title = type === "motion" ? "GuardEye: Motion Detected" : "GuardEye: Sound Detected";
    const result = await admin.messaging().sendEachForMulticast({
      tokens: uniqueTokens,
      notification: {
        title,
        body: alertText,
      },
      data: {
        alertId: alertRef.id,
        deviceId: deviceId.trim(),
        type,
      },
      android: {
        priority: "high",
      },
    });
    sentCount = result.successCount;
  }

  return {
    alertId: alertRef.id,
    notifiedDevices: sentCount,
  };
});

/**
 * Callable Cloud Function: marks an alert as acknowledged by its owner.
 */
exports.acknowledgeAlert = onCall({ region: REGION }, async (request) => {
  if (!request.auth) {
    throw new HttpsError("unauthenticated", "Authentication is required.");
  }

  const { alertId } = request.data || {};
  if (typeof alertId !== "string" || !alertId.trim()) {
    throw new HttpsError("invalid-argument", "alertId is required.");
  }

  const db = admin.firestore();
  const alertRef = db.collection("alerts").doc(alertId.trim());
  const alertSnap = await alertRef.get();

  if (!alertSnap.exists) {
    throw new HttpsError("not-found", "Alert not found.");
  }

  if (alertSnap.get("ownerUid") !== request.auth.uid) {
    throw new HttpsError("permission-denied", "You do not own this alert.");
  }

  await alertRef.update({ acknowledged: true });
  return { alertId: alertRef.id, acknowledged: true };
});

exports._internal = {
  REGION,
  TURN_TOKEN_ID,
  resolveTurnTtl,
  buildTurnCredentialsUrl,
  requestCloudflareTurnCredentials,
};
