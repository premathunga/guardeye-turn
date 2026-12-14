const test = require("node:test");
const assert = require("node:assert/strict");
const { _internal } = require("../index");

test("resolveTurnTtl defaults and clamps bounds", () => {
  assert.equal(_internal.resolveTurnTtl(undefined), 3600);
  assert.equal(_internal.resolveTurnTtl("bad"), 3600);
  assert.equal(_internal.resolveTurnTtl(10), 60);
  assert.equal(_internal.resolveTurnTtl(999999), 86400);
  assert.equal(_internal.resolveTurnTtl(1800.9), 1800);
});

test("buildTurnCredentialsUrl targets configured TURN token ID", () => {
  assert.equal(
    _internal.buildTurnCredentialsUrl(),
    "https://rtc.live.cloudflare.com/v1/turn/keys/bb924cc4c41fca6a000b6a881d2c3e08/credentials/generate-ice-servers"
  );
});

test("requestCloudflareTurnCredentials sends bearer token and returns iceServers", async () => {
  let capturedUrl = null;
  let capturedInit = null;

  const fakeFetch = async (url, init) => {
    capturedUrl = url;
    capturedInit = init;
    return {
      ok: true,
      async json() {
        return {
          iceServers: [
            {
              urls: ["stun:stun.cloudflare.com:3478"],
              username: "u",
              credential: "c",
            },
          ],
        };
      },
    };
  };

  const result = await _internal.requestCloudflareTurnCredentials({
    apiToken: "test-token",
    ttl: 1200,
    fetchImpl: fakeFetch,
  });

  assert.equal(
    capturedUrl,
    "https://rtc.live.cloudflare.com/v1/turn/keys/bb924cc4c41fca6a000b6a881d2c3e08/credentials/generate-ice-servers"
  );
  assert.equal(capturedInit.method, "POST");
  assert.equal(capturedInit.headers.Authorization, "Bearer test-token");
  assert.equal(capturedInit.body, JSON.stringify({ ttl: 1200 }));
  assert.equal(result.iceServers.length, 1);
});

test("requestCloudflareTurnCredentials throws on non-ok HTTP status", async () => {
  const failingFetch = async () => ({ ok: false, status: 500 });
  await assert.rejects(
    () =>
      _internal.requestCloudflareTurnCredentials({
        apiToken: "test-token",
        fetchImpl: failingFetch,
      }),
    /Failed to retrieve TURN credentials/
  );
});
