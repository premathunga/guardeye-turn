# GuardEye

Remote camera, two-way talk, location tracking, and motion/sound alerts for Android built with **Firebase Spark (\$0 Free)** (Auth, Firestore signaling, FCM), **Cloudflare Realtime TURN**, and a **Cloudflare Worker (\$0 Free)** credential/alert broker.

## Project Structure

- `firebase.json`, `firestore.rules`, `firestore.indexes.json` — Firebase configuration and owner-scoped Firestore rules for project `guardeye-turn`.
- `worker/` — Cloudflare Worker (`guardeye-turn-broker`) replacing paid Blaze Cloud Functions:
  - `POST /getTurnCredentials` — verifies Firebase Auth ID token and fetches short-lived Cloudflare TURN ICE servers.
  - `POST /reportAlert` & `POST /acknowledgeAlert` — writes Firestore alerts and dispatches FCM HTTP v1 push notifications (requires `FIREBASE_SERVICE_ACCOUNT_JSON` secret).
- `functions/` — Optional Firebase Cloud Functions v2 equivalent if upgrading to Blaze later.
- `app/src/main/java/com/guardeye/app/` — Kotlin + Jetpack Compose Android client (`auth`, `pairing`, `signaling`, `webrtc`, `camera`, `viewer`, `alerts`, `recording`).

## Setup & Deployment (\$0 Free Tier)

### 1. Cloudflare Worker Broker
```bash
cd worker
npm install
npm test
npx wrangler login
npx wrangler deploy
npx wrangler secret put CLOUDFLARE_TURN_API_TOKEN
```
Optional (for push alerts via `/reportAlert` & `/acknowledgeAlert`):
1. Download a Firebase Service Account JSON from Project Settings → Service Accounts (`guardeye-turn`).
2. Upload it as a Worker secret:
   ```bash
   npx wrangler secret put FIREBASE_SERVICE_ACCOUNT_JSON < path/to/service-account.json
   ```

### 2. Android App
1. Set your deployed Worker URL in `gradle.properties`:
   ```properties
   guardeye.brokerUrl=https://guardeye-turn-broker.<your-subdomain>.workers.dev
   ```
2. Build and run unit tests:
   ```bash
   ./gradlew testDebugUnitTest assembleDebug --no-daemon
   ```
