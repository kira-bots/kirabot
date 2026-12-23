import test from "node:test";
import assert from "node:assert/strict";
import {
  clearTokenCachesForTests,
  handleRequest,
  InMemoryRateLimiter,
  sealPushHandle,
  unsealPushHandle,
  type RelayEnv,
} from "../src/index.ts";

function toPem(der: ArrayBuffer, label: string): string {
  const b64 = Buffer.from(der).toString("base64");
  const wrapped = b64.match(/.{1,64}/g)?.join("\n") ?? b64;
  return `-----BEGIN ${label}-----\n${wrapped}\n-----END ${label}-----`;
}

async function makeTestKeys(): Promise<{ apnsPem: string; fcmServiceAccountJson: string; handleKeyB64: string }> {
  const ecPair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const ecPkcs8 = await crypto.subtle.exportKey("pkcs8", ecPair.privateKey);
  const rsaPair = await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"],
  );
  const rsaPkcs8 = await crypto.subtle.exportKey("pkcs8", rsaPair.privateKey);
  const rawHandleKey = crypto.getRandomValues(new Uint8Array(32));
  return {
    apnsPem: toPem(ecPkcs8, "PRIVATE KEY"),
    fcmServiceAccountJson: JSON.stringify({
      project_id: "kira-test-proj",
      client_email: "push@kira-test-proj.iam.gserviceaccount.com",
      private_key: toPem(rsaPkcs8, "PRIVATE KEY"),
    }),
    handleKeyB64: Buffer.from(rawHandleKey).toString("base64"),
  };
}

test("POST /v1/register seals push_handle with AES-256-GCM and rejects tampering", async () => {
  const { handleKeyB64 } = await makeTestKeys();
  const env: RelayEnv = { RELAY_HANDLE_KEY_B64: handleKeyB64 };

  const req = new Request("https://push.kira.test/v1/register", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({
      platform: "apns",
      token: "0123456789abcdef0123456789abcdef",
      sandbox: true,
      app_id: "dev.kira.app.debug",
      ttl_seconds: 3600,
    }),
  });
  const resp = await handleRequest(req, env, { nowSeconds: () => 1_760_000_000 });
  assert.equal(resp.status, 200);
  const body = (await resp.json()) as { push_handle: string; expires_at: number };
  assert.equal(body.expires_at, 1_760_003_600);
  assert.ok(!body.push_handle.includes("0123456789abcdef"));

  const unsealed = await unsealPushHandle(body.push_handle, handleKeyB64);
  assert.deepEqual(unsealed, {
    v: 1,
    platform: "apns",
    token: "0123456789abcdef0123456789abcdef",
    sandbox: true,
    app_id: "dev.kira.app.debug",
    exp: 1_760_003_600,
  });

  // Tampered handle must fail authentication
  const tampered = body.push_handle.slice(0, -2) + (body.push_handle.endsWith("AA") ? "BB" : "AA");
  assert.equal(await unsealPushHandle(tampered, handleKeyB64), null);
});

test("POST /v1/push forwards opaque E2EE envelope to APNs (ES256 + mutable-content) and FCM (RS256 + HIGH data-only)", async () => {
  clearTokenCachesForTests();
  const { apnsPem, fcmServiceAccountJson, handleKeyB64 } = await makeTestKeys();
  const env: RelayEnv = {
    RELAY_HANDLE_KEY_B64: handleKeyB64,
    APNS_KEY_P8: apnsPem,
    APNS_KEY_ID: "KEY1234567",
    APNS_TEAM_ID: "TEAM123456",
    FCM_SERVICE_ACCOUNT_JSON: fcmServiceAccountJson,
    RATE_LIMIT_MAX_PER_MIN: "5",
  };
  const now = 1_760_000_000;
  const apnsHandle = await sealPushHandle(
    { v: 1, platform: "apns", token: "apns_device_token_1234567890", sandbox: true, app_id: "dev.kira.app.debug", exp: now + 3600 },
    handleKeyB64,
  );
  const fcmHandle = await sealPushHandle(
    { v: 1, platform: "fcm", token: "fcm_device_token_1234567890", sandbox: false, app_id: "dev.kira.app", exp: now + 3600 },
    handleKeyB64,
  );

  const outbound: Array<{ url: string; init: RequestInit }> = [];
  const fakeFetch: typeof fetch = async (input, init = {}) => {
    const url = typeof input === "string" ? input : input.toString();
    outbound.push({ url, init });
    if (url === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "oauth-access-token-fixture", expires_in: 3600 }), { status: 200 });
    }
    return new Response(JSON.stringify({ name: "ok" }), { status: 200 });
  };

  const limiter = new InMemoryRateLimiter();
  const apnsPush = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ push_handle: apnsHandle, envelope_b64: "ZW52ZWxvcGUtb3BhcXVl", collapse_id: "c1" }),
    }),
    env,
    { fetchFn: fakeFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(apnsPush.status, 200);
  assert.equal(outbound[0].url, "https://api.sandbox.push.apple.com/3/device/apns_device_token_1234567890");
  const apnsHeaders = outbound[0].init.headers as Record<string, string>;
  assert.ok(apnsHeaders.authorization.startsWith("bearer "));
  assert.equal(apnsHeaders["apns-topic"], "dev.kira.app.debug");
  const apnsPayload = JSON.parse(String(outbound[0].init.body));
  assert.equal(apnsPayload.aps["mutable-content"], 1);
  assert.equal(apnsPayload.aps["content-available"], 1);
  assert.equal(apnsPayload.aps["interruption-level"], "time-sensitive");
  assert.equal(apnsPayload.aps.sound, "kira_chime.caf");
  assert.equal(apnsPayload.aps.alert.title, "Kira");
  assert.equal(apnsPayload.kira_e2ee, "ZW52ZWxvcGUtb3BhcXVl");

  // Unredacted alert preview + custom sound + deep link forward cleanly when supplied by daemon
  const apnsRich = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        push_handle: apnsHandle,
        envelope_b64: "ZW52ZWxvcGUtb3BhcXVl",
        sound: "default",
        alert: { title: "BTC Price", body: "$47,199.80" },
        deep_link: "kira://chat/c1",
        event_id: "daemon:node1:9",
      }),
    }),
    env,
    { fetchFn: fakeFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(apnsRich.status, 200);
  const richPayload = JSON.parse(String(outbound[1].init.body));
  assert.equal(richPayload.aps.sound, "default");
  assert.equal(richPayload.aps.alert.title, "BTC Price");
  assert.equal(richPayload.aps.alert.body, "$47,199.80");
  assert.equal(richPayload.kira_deep_link, "kira://chat/c1");
  assert.equal(richPayload.kira_event_id, "daemon:node1:9");

  const fcmPush = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ push_handle: fcmHandle, envelope_b64: "ZW52ZWxvcGUtZmNt", ttl_seconds: 120 }),
    }),
    env,
    { fetchFn: fakeFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(fcmPush.status, 200);
  assert.equal(outbound[2].url, "https://oauth2.googleapis.com/token");
  assert.equal(outbound[3].url, "https://fcm.googleapis.com/v1/projects/kira-test-proj/messages:send");
  const fcmPayload = JSON.parse(String(outbound[3].init.body));
  assert.equal(fcmPayload.message.android.priority, "HIGH");
  assert.equal(fcmPayload.message.data.kira_e2ee, "ZW52ZWxvcGUtZmNt");
  assert.equal(fcmPayload.message.notification, undefined, "FCM push must be data-only with zero plaintext notification block");
});

test("POST /v1/push rejects expired handles (410), oversized envelopes (413), and enforces rate limits (429)", async () => {
  const { apnsPem, handleKeyB64 } = await makeTestKeys();
  const env: RelayEnv = {
    RELAY_HANDLE_KEY_B64: handleKeyB64,
    APNS_KEY_P8: apnsPem,
    APNS_KEY_ID: "KEY1234567",
    APNS_TEAM_ID: "TEAM123456",
    RATE_LIMIT_MAX_PER_MIN: "2",
  };
  const now = 1_760_000_000;
  const expiredHandle = await sealPushHandle(
    { v: 1, platform: "apns", token: "apns_expired_token_1234567890", sandbox: false, app_id: "dev.kira.app", exp: now - 10 },
    handleKeyB64,
  );
  const validHandle = await sealPushHandle(
    { v: 1, platform: "apns", token: "apns_valid_token_1234567890", sandbox: false, app_id: "dev.kira.app", exp: now + 600 },
    handleKeyB64,
  );
  const okFetch: typeof fetch = async () => new Response("{}", { status: 200 });
  const limiter = new InMemoryRateLimiter();

  const expiredResp = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: expiredHandle, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(expiredResp.status, 410);

  const oversizedResp = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: validHandle, envelope_b64: "A".repeat(5000) }),
    }),
    env,
    { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(oversizedResp.status, 413);

  // Rate limit: 2 allowed, 3rd returns 429
  for (let i = 0; i < 2; i++) {
    const ok = await handleRequest(
      new Request("https://push.kira.test/v1/push", {
        method: "POST",
        body: JSON.stringify({ push_handle: validHandle, envelope_b64: "QUJD" }),
      }),
      env,
      { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
    );
    assert.equal(ok.status, 200);
  }
  const limited = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: validHandle, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(limited.status, 429);
});
