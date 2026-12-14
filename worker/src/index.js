const GOOGLE_JWKS_URL =
  "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
const DEFAULT_TTL_SECONDS = 3600;
const MIN_TTL_SECONDS = 60;
const MAX_TTL_SECONDS = 86400;
const ALLOWED_ALERT_TYPES = new Set(["motion", "sound"]);

let cachedJwks = null;
let cachedJwksExpiresAt = 0;

export function resolveTurnTtl(rawTtl) {
  if (typeof rawTtl !== "number" || !Number.isFinite(rawTtl)) {
    return DEFAULT_TTL_SECONDS;
  }
  const rounded = Math.floor(rawTtl);
  return Math.min(Math.max(rounded, MIN_TTL_SECONDS), MAX_TTL_SECONDS);
}

export function buildTurnCredentialsUrl(tokenId) {
  return `https://rtc.live.cloudflare.com/v1/turn/keys/${tokenId}/credentials/generate-ice-servers`;
}

function jsonResponse(body, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json",
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Allow-Headers": "Authorization, Content-Type",
      "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
    },
  });
}

function base64UrlToUint8Array(input) {
  const normalized = input.replace(/-/g, "+").replace(/_/g, "/");
  const padding = "=".repeat((4 - (normalized.length % 4)) % 4);
  const binary = atob(normalized + padding);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

function uint8ArrayToBase64Url(bytes) {
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function decodeJwtPart(part) {
  const bytes = base64UrlToUint8Array(part);
  return JSON.parse(new TextDecoder().decode(bytes));
}

async function fetchGoogleJwks(fetchImpl = fetch) {
  const now = Date.now();
  if (cachedJwks && now < cachedJwksExpiresAt) {
    return cachedJwks;
  }
  const res = await fetchImpl(GOOGLE_JWKS_URL);
  if (!res.ok) {
    throw new Error("Failed to load Google public keys for Firebase token verification.");
  }
  const data = await res.json();
  cachedJwks = data.keys || [];
  cachedJwksExpiresAt = now + 60 * 60 * 1000;
  return cachedJwks;
}

export async function verifyFirebaseIdToken(token, projectId, fetchImpl = fetch) {
  const parts = String(token || "").split(".");
  if (parts.length !== 3) {
    throw new Error("Malformed bearer token.");
  }

  const header = decodeJwtPart(parts[0]);
  const payload = decodeJwtPart(parts[1]);
  if (header.alg !== "RS256" || !header.kid) {
    throw new Error("Unsupported JWT header.");
  }

  const nowSeconds = Math.floor(Date.now() / 1000);
  if (typeof payload.exp !== "number" || payload.exp <= nowSeconds) {
    throw new Error("Token expired.");
  }
  if (payload.aud !== projectId) {
    throw new Error("Token audience mismatch.");
  }
  if (payload.iss !== `https://securetoken.google.com/${projectId}`) {
    throw new Error("Token issuer mismatch.");
  }
  if (typeof payload.sub !== "string" || !payload.sub.trim()) {
    throw new Error("Token subject missing.");
  }

  const jwks = await fetchGoogleJwks(fetchImpl);
  const jwk = jwks.find((k) => k.kid === header.kid);
  if (!jwk) {
    throw new Error("Signing key not found.");
  }

  const cryptoKey = await crypto.subtle.importKey(
    "jwk",
    jwk,
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["verify"]
  );

  const signingInput = new TextEncoder().encode(`${parts[0]}.${parts[1]}`);
  const signature = base64UrlToUint8Array(parts[2]);
  const valid = await crypto.subtle.verify(
    "RSASSA-PKCS1-v1_5",
    cryptoKey,
    signature,
    signingInput
  );
  if (!valid) {
    throw new Error("Invalid token signature.");
  }

  return payload;
}

async function getGoogleServiceAccessToken(serviceAccountJson, fetchImpl = fetch) {
  const sa = JSON.parse(serviceAccountJson);
  const now = Math.floor(Date.now() / 1000);
  const header = { alg: "RS256", typ: "JWT" };
  const claim = {
    iss: sa.client_email,
    scope:
      "https://www.googleapis.com/auth/datastore https://www.googleapis.com/auth/firebase.messaging",
    aud: "https://oauth2.googleapis.com/token",
    iat: now,
    exp: now + 3600,
  };

  const enc = new TextEncoder();
  const encodedHeader = uint8ArrayToBase64Url(enc.encode(JSON.stringify(header)));
  const encodedClaim = uint8ArrayToBase64Url(enc.encode(JSON.stringify(claim)));
  const unsigned = `${encodedHeader}.${encodedClaim}`;

  const pemBody = sa.private_key
    .replace(/-----BEGIN PRIVATE KEY-----/g, "")
    .replace(/-----END PRIVATE KEY-----/g, "")
    .replace(/\s+/g, "");
  const keyBytes = Uint8Array.from(atob(pemBody), (c) => c.charCodeAt(0));
  const privateKey = await crypto.subtle.importKey(
    "pkcs8",
    keyBytes.buffer,
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"]
  );
  const signature = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    privateKey,
    enc.encode(unsigned)
  );
  const assertion = `${unsigned}.${uint8ArrayToBase64Url(new Uint8Array(signature))}`;

  const tokenRes = await fetchImpl("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: `grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=${assertion}`,
  });
  if (!tokenRes.ok) {
    throw new Error("Failed to obtain Google service access token.");
  }
  const tokenPayload = await tokenRes.json();
  return tokenPayload.access_token;
}

export async function requestCloudflareTurnCredentials({
  tokenId,
  apiToken,
  ttl,
  fetchImpl = fetch,
}) {
  if (!apiToken) {
    throw new Error("CLOUDFLARE_TURN_API_TOKEN secret is not configured.");
  }
  const res = await fetchImpl(buildTurnCredentialsUrl(tokenId), {
    method: "POST",
    headers: {
      Authorization: `Bearer ${apiToken}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({ ttl: resolveTurnTtl(ttl) }),
  });

  if (!res.ok) {
    throw new Error(`Cloudflare TURN request failed (${res.status}).`);
  }
  const payload = await res.json();
  if (!payload || !Array.isArray(payload.iceServers)) {
    throw new Error("Invalid TURN response payload.");
  }
  return payload;
}

async function handleReportAlert(uid, body, env, fetchImpl = fetch) {
  if (!env.FIREBASE_SERVICE_ACCOUNT_JSON) {
    return jsonResponse(
      { error: "Alerts require FIREBASE_SERVICE_ACCOUNT_JSON secret on Worker." },
      503
    );
  }
  const { deviceId, type, message } = body || {};
  if (typeof deviceId !== "string" || !deviceId.trim()) {
    return jsonResponse({ error: "deviceId is required." }, 400);
  }
  if (!ALLOWED_ALERT_TYPES.has(type)) {
    return jsonResponse({ error: "type must be 'motion' or 'sound'." }, 400);
  }

  const projectId = env.FIREBASE_PROJECT_ID;
  const accessToken = await getGoogleServiceAccessToken(
    env.FIREBASE_SERVICE_ACCOUNT_JSON,
    fetchImpl
  );
  const baseFs = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents`;

  const devRes = await fetchImpl(`${baseFs}/devices/${encodeURIComponent(deviceId.trim())}`, {
    headers: { Authorization: `Bearer ${accessToken}` },
  });
  if (!devRes.ok) {
    return jsonResponse({ error: "Camera device not found." }, 404);
  }
  const devDoc = await devRes.json();
  const ownerUid = devDoc.fields?.ownerUid?.stringValue;
  if (ownerUid !== uid) {
    return jsonResponse({ error: "Permission denied for device." }, 403);
  }

  const deviceName = devDoc.fields?.name?.stringValue || "GuardEye Camera";
  const alertText =
    typeof message === "string" && message.trim()
      ? message.trim().slice(0, 200)
      : `${type === "motion" ? "Motion" : "Sound"} detected on ${deviceName}`;

  const createRes = await fetchImpl(`${baseFs}/alerts`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${accessToken}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      fields: {
        ownerUid: { stringValue: uid },
        deviceId: { stringValue: deviceId.trim() },
        deviceName: { stringValue: deviceName },
        type: { stringValue: type },
        message: { stringValue: alertText },
        timestamp: { timestampValue: new Date().toISOString() },
        acknowledged: { booleanValue: false },
      },
    }),
  });
  if (!createRes.ok) {
    return jsonResponse({ error: "Failed to write alert document." }, 500);
  }
  const createdDoc = await createRes.json();
  const alertId = createdDoc.name.split("/").pop();

  // Query owner's viewer FCM tokens via Firestore structured query
  const queryRes = await fetchImpl(`${baseFs}:runQuery`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${accessToken}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      structuredQuery: {
        from: [{ collectionId: "devices" }],
        where: {
          compositeFilter: {
            op: "AND",
            filters: [
              {
                fieldFilter: {
                  field: { fieldPath: "ownerUid" },
                  op: "EQUAL",
                  value: { stringValue: uid },
                },
              },
              {
                fieldFilter: {
                  field: { fieldPath: "role" },
                  op: "EQUAL",
                  value: { stringValue: "viewer" },
                },
              },
            ],
          },
        },
      },
    }),
  });

  let notifiedDevices = 0;
  if (queryRes.ok) {
    const rows = await queryRes.json();
    const tokens = [
      ...new Set(
        rows
          .map((r) => r.document?.fields?.fcmToken?.stringValue)
          .filter((t) => typeof t === "string" && t.trim().length > 0)
      ),
    ];
    const title = type === "motion" ? "GuardEye: Motion Detected" : "GuardEye: Sound Detected";
    for (const token of tokens) {
      const fcmRes = await fetchImpl(
        `https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`,
        {
          method: "POST",
          headers: {
            Authorization: `Bearer ${accessToken}`,
            "Content-Type": "application/json",
          },
          body: JSON.stringify({
            message: {
              token,
              notification: { title, body: alertText },
              data: { alertId, deviceId: deviceId.trim(), type },
              android: { priority: "HIGH" },
            },
          }),
        }
      );
      if (fcmRes.ok) notifiedDevices++;
    }
  }

  return jsonResponse({ alertId, notifiedDevices });
}

async function handleAcknowledgeAlert(uid, body, env, fetchImpl = fetch) {
  if (!env.FIREBASE_SERVICE_ACCOUNT_JSON) {
    return jsonResponse(
      { error: "Alerts require FIREBASE_SERVICE_ACCOUNT_JSON secret on Worker." },
      503
    );
  }
  const { alertId } = body || {};
  if (typeof alertId !== "string" || !alertId.trim()) {
    return jsonResponse({ error: "alertId is required." }, 400);
  }

  const projectId = env.FIREBASE_PROJECT_ID;
  const accessToken = await getGoogleServiceAccessToken(
    env.FIREBASE_SERVICE_ACCOUNT_JSON,
    fetchImpl
  );
  const docUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/alerts/${encodeURIComponent(
    alertId.trim()
  )}`;

  const existingRes = await fetchImpl(docUrl, {
    headers: { Authorization: `Bearer ${accessToken}` },
  });
  if (!existingRes.ok) {
    return jsonResponse({ error: "Alert not found." }, 404);
  }
  const existingDoc = await existingRes.json();
  if (existingDoc.fields?.ownerUid?.stringValue !== uid) {
    return jsonResponse({ error: "Permission denied for alert." }, 403);
  }

  const patchRes = await fetchImpl(`${docUrl}?updateMask.fieldPaths=acknowledged`, {
    method: "PATCH",
    headers: {
      Authorization: `Bearer ${accessToken}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({
      fields: {
        acknowledged: { booleanValue: true },
      },
    }),
  });
  if (!patchRes.ok) {
    return jsonResponse({ error: "Failed to acknowledge alert." }, 500);
  }
  return jsonResponse({ alertId: alertId.trim(), acknowledged: true });
}

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") {
      return jsonResponse({}, 204);
    }

    const url = new URL(request.url);
    if (request.method === "GET" && url.pathname === "/health") {
      return jsonResponse({ ok: true, projectId: env.FIREBASE_PROJECT_ID });
    }

    if (request.method !== "POST") {
      return jsonResponse({ error: "Method not allowed." }, 405);
    }

    const authHeader = request.headers.get("Authorization") || "";
    const match = authHeader.match(/^Bearer\s+(.+)$/i);
    if (!match) {
      return jsonResponse({ error: "Missing Authorization Bearer token." }, 401);
    }

    let decoded;
    try {
      decoded = await verifyFirebaseIdToken(match[1], env.FIREBASE_PROJECT_ID);
    } catch (err) {
      return jsonResponse({ error: err.message || "Unauthorized." }, 401);
    }

    const body = await request.json().catch(() => ({}));

    if (url.pathname === "/getTurnCredentials") {
      try {
        const result = await requestCloudflareTurnCredentials({
          tokenId: env.CLOUDFLARE_TURN_TOKEN_ID,
          apiToken: env.CLOUDFLARE_TURN_API_TOKEN,
          ttl: body?.ttl,
        });
        return jsonResponse(result);
      } catch (err) {
        return jsonResponse({ error: err.message || "TURN credential error." }, 502);
      }
    }

    if (url.pathname === "/reportAlert") {
      return handleReportAlert(decoded.sub, body, env);
    }

    if (url.pathname === "/acknowledgeAlert") {
      return handleAcknowledgeAlert(decoded.sub, body, env);
    }

    return jsonResponse({ error: "Not found." }, 404);
  },
};
