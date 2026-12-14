import test from "node:test";
import assert from "node:assert/strict";
import worker, {
  resolveTurnTtl,
  buildTurnCredentialsUrl,
  requestCloudflareTurnCredentials,
} from "../src/index.js";

test("resolveTurnTtl defaults and clamps bounds", () => {
  assert.equal(resolveTurnTtl(undefined), 3600);
  assert.equal(resolveTurnTtl("bad"), 3600);
  assert.equal(resolveTurnTtl(5), 60);
  assert.equal(resolveTurnTtl(100000), 86400);
  assert.equal(resolveTurnTtl(1500.7), 1500);
});

test("buildTurnCredentialsUrl constructs expected Cloudflare TURN endpoint", () => {
  assert.equal(
    buildTurnCredentialsUrl("bb924cc4c41fca6a000b6a881d2c3e08"),
    "https://rtc.live.cloudflare.com/v1/turn/keys/bb924cc4c41fca6a000b6a881d2c3e08/credentials/generate-ice-servers"
  );
});

test("requestCloudflareTurnCredentials sends bearer token and returns iceServers", async () => {
  let seenUrl = null;
  let seenInit = null;
  const fakeFetch = async (url, init) => {
    seenUrl = url;
    seenInit = init;
    return new Response(
      JSON.stringify({
        iceServers: [{ urls: ["stun:stun.cloudflare.com:3478"] }],
      }),
      { status: 200 }
    );
  };

  const payload = await requestCloudflareTurnCredentials({
    tokenId: "bb924cc4c41fca6a000b6a881d2c3e08",
    apiToken: "cf-secret",
    ttl: 1200,
    fetchImpl: fakeFetch,
  });

  assert.equal(seenInit.method, "POST");
  assert.equal(seenInit.headers.Authorization, "Bearer cf-secret");
  assert.equal(seenInit.body, JSON.stringify({ ttl: 1200 }));
  assert.equal(
    seenUrl,
    "https://rtc.live.cloudflare.com/v1/turn/keys/bb924cc4c41fca6a000b6a881d2c3e08/credentials/generate-ice-servers"
  );
  assert.equal(payload.iceServers.length, 1);
});

test("GET /health returns ok", async () => {
  const res = await worker.fetch(new Request("https://example.workers.dev/health"), {
    FIREBASE_PROJECT_ID: "guardeye-turn",
  });
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.ok, true);
  assert.equal(body.projectId, "guardeye-turn");
});

test("POST /getTurnCredentials rejects missing bearer token", async () => {
  const res = await worker.fetch(
    new Request("https://example.workers.dev/getTurnCredentials", { method: "POST" }),
    { FIREBASE_PROJECT_ID: "guardeye-turn" }
  );
  assert.equal(res.status, 401);
});
