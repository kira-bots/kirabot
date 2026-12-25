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
  const apnsToken = "0123456789abcdef".repeat(4);

  const req = new Request("https://push.kira.test/v1/register", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({
      platform: "apns",
      token: apnsToken,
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
    token: apnsToken,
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
  clearTokenCachesForTests();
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

test("same device token registered twice shares a single rate-limit bucket", async () => {
  clearTokenCachesForTests();
  const { apnsPem, handleKeyB64 } = await makeTestKeys();
  const env: RelayEnv = {
    RELAY_HANDLE_KEY_B64: handleKeyB64,
    APNS_KEY_P8: apnsPem,
    APNS_KEY_ID: "KEY1234567",
    APNS_TEAM_ID: "TEAM123456",
    RATE_LIMIT_MAX_PER_MIN: "2",
  };
  const now = 1_760_000_000;
  const apnsToken = "a".repeat(64);
  const limiter = new InMemoryRateLimiter();
  const okFetch: typeof fetch = async () => new Response("{}", { status: 200 });

  const reg1 = await handleRequest(
    new Request("https://push.kira.test/v1/register", {
      method: "POST",
      body: JSON.stringify({ platform: "apns", token: apnsToken, sandbox: false, app_id: "dev.kira.app" }),
    }),
    env,
    { nowSeconds: () => now, rateLimiter: limiter },
  );
  const reg2 = await handleRequest(
    new Request("https://push.kira.test/v1/register", {
      method: "POST",
      body: JSON.stringify({ platform: "apns", token: apnsToken, sandbox: false, app_id: "dev.kira.app" }),
    }),
    env,
    { nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(reg1.status, 200);
  assert.equal(reg2.status, 200);
  const h1 = ((await reg1.json()) as { push_handle: string }).push_handle;
  const h2 = ((await reg2.json()) as { push_handle: string }).push_handle;
  assert.notEqual(h1, h2, "AES-GCM random IV must produce distinct handles");

  const p1 = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: h1, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  const p2 = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: h2, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  const p3 = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: h2, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(p1.status, 200);
  assert.equal(p2.status, 200);
  assert.equal(p3.status, 429);
});

test("ALLOWED_APNS_TOPICS is enforced on both /v1/register and /v1/push post-unseal", async () => {
  clearTokenCachesForTests();
  const { apnsPem, handleKeyB64 } = await makeTestKeys();
  const env: RelayEnv = {
    RELAY_HANDLE_KEY_B64: handleKeyB64,
    APNS_KEY_P8: apnsPem,
    APNS_KEY_ID: "KEY1234567",
    APNS_TEAM_ID: "TEAM123456",
    ALLOWED_APNS_TOPICS: "dev.kira.app, dev.kira.app.debug",
  };
  const now = 1_760_000_000;
  const apnsToken = "b".repeat(64);
  let fetchCalled = false;
  const spyFetch: typeof fetch = async () => {
    fetchCalled = true;
    return new Response("{}", { status: 200 });
  };

  // Disallowed topic on /v1/register -> 403
  const regDenied = await handleRequest(
    new Request("https://push.kira.test/v1/register", {
      method: "POST",
      body: JSON.stringify({ platform: "apns", token: apnsToken, sandbox: false, app_id: "com.evil.other" }),
    }),
    env,
    { nowSeconds: () => now },
  );
  assert.equal(regDenied.status, 403);

  // Allowed topic on /v1/register -> 200
  const regAllowed = await handleRequest(
    new Request("https://push.kira.test/v1/register", {
      method: "POST",
      body: JSON.stringify({ platform: "apns", token: apnsToken, sandbox: false, app_id: "dev.kira.app.debug" }),
    }),
    env,
    { nowSeconds: () => now },
  );
  assert.equal(regAllowed.status, 200);

  // Pre-existing sealed handle with disallowed topic on /v1/push -> 403 without calling upstream
  const forbiddenHandle = await sealPushHandle(
    { v: 1, platform: "apns", token: apnsToken, sandbox: false, app_id: "com.evil.other", exp: now + 3600 },
    handleKeyB64,
  );
  const pushDenied = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: forbiddenHandle, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: spyFetch, nowSeconds: () => now, rateLimiter: new InMemoryRateLimiter() },
  );
  assert.equal(pushDenied.status, 403);
  assert.equal(fetchCalled, false);
});

test("invalid handle flood does not evict valid handle buckets and per-IP throttling applies when CF-Connecting-IP is present", async () => {
  clearTokenCachesForTests();
  const { apnsPem, handleKeyB64 } = await makeTestKeys();
  const env: RelayEnv = {
    RELAY_HANDLE_KEY_B64: handleKeyB64,
    APNS_KEY_P8: apnsPem,
    APNS_KEY_ID: "KEY1234567",
    APNS_TEAM_ID: "TEAM123456",
    RATE_LIMIT_MAX_PER_MIN: "2",
  };
  const now = 1_760_000_000;
  const limiter = new InMemoryRateLimiter();
  const okFetch: typeof fetch = async () => new Response("{}", { status: 200 });
  const validHandle = await sealPushHandle(
    { v: 1, platform: "apns", token: "c".repeat(64), sandbox: false, app_id: "dev.kira.app", exp: now + 3600 },
    handleKeyB64,
  );

  // Consume 1 of 2 quota for valid handle
  const first = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: validHandle, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(first.status, 200);

  // Flood invalid handles from many different IPs (and without IPs); must never evict primary bucket!
  for (let i = 0; i < 10; i++) {
    const bad = await handleRequest(
      new Request("https://push.kira.test/v1/push", {
        method: "POST",
        headers: { "cf-connecting-ip": `198.51.100.${i}` },
        body: JSON.stringify({ push_handle: `invalid_handle_${i}`, envelope_b64: "QUJD" }),
      }),
      env,
      { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
    );
    assert.equal(bad.status, 401);
  }

  // Valid handle should still have exactly 1 slot left (2nd succeeds, 3rd returns 429).
  const second = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: validHandle, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(second.status, 200);

  const third = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: validHandle, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(third.status, 429);

  // Repeated invalid handles from the SAME IP hit 429 after maxPerMin.
  for (let i = 0; i < 2; i++) {
    const bad = await handleRequest(
      new Request("https://push.kira.test/v1/push", {
        method: "POST",
        headers: { "cf-connecting-ip": "203.0.113.55" },
        body: JSON.stringify({ push_handle: "tampered_invalid", envelope_b64: "QUJD" }),
      }),
      env,
      { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
    );
    assert.equal(bad.status, 401);
  }
  const ipThrottled = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      headers: { "cf-connecting-ip": "203.0.113.55" },
      body: JSON.stringify({ push_handle: "tampered_invalid", envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(ipThrottled.status, 429);
});

test("non-numeric RATE_LIMIT_MAX_PER_MIN safely falls back to default 60/min instead of NaN bypass", async () => {
  clearTokenCachesForTests();
  const { apnsPem, handleKeyB64 } = await makeTestKeys();
  const env: RelayEnv = {
    RELAY_HANDLE_KEY_B64: handleKeyB64,
    APNS_KEY_P8: apnsPem,
    APNS_KEY_ID: "KEY1234567",
    APNS_TEAM_ID: "TEAM123456",
    RATE_LIMIT_MAX_PER_MIN: "not-a-number",
  };
  const now = 1_760_000_000;
  const limiter = new InMemoryRateLimiter();
  const okFetch: typeof fetch = async () => new Response("{}", { status: 200 });
  const handle = await sealPushHandle(
    { v: 1, platform: "apns", token: "d".repeat(64), sandbox: false, app_id: "dev.kira.app", exp: now + 3600 },
    handleKeyB64,
  );

  for (let i = 0; i < 60; i++) {
    const resp = await handleRequest(
      new Request("https://push.kira.test/v1/push", {
        method: "POST",
        body: JSON.stringify({ push_handle: handle, envelope_b64: "QUJD" }),
      }),
      env,
      { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
    );
    assert.equal(resp.status, 200);
  }
  const sixtyFirst = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: handle, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(sixtyFirst.status, 429);
});

test("APNs 4096-byte UTF-8 payload overflow returns 413 before calling APNs", async () => {
  clearTokenCachesForTests();
  const { apnsPem, handleKeyB64 } = await makeTestKeys();
  const env: RelayEnv = {
    RELAY_HANDLE_KEY_B64: handleKeyB64,
    APNS_KEY_P8: apnsPem,
    APNS_KEY_ID: "KEY1234567",
    APNS_TEAM_ID: "TEAM123456",
  };
  const now = 1_760_000_000;
  const handle = await sealPushHandle(
    { v: 1, platform: "apns", token: "e".repeat(64), sandbox: false, app_id: "dev.kira.app", exp: now + 3600 },
    handleKeyB64,
  );
  let called = false;
  const spyFetch: typeof fetch = async () => {
    called = true;
    return new Response("{}", { status: 200 });
  };

  // envelope_b64 is 3900 chars (< 4096), plus multi-byte UTF-8 alert body pushes full APNs JSON > 4096 UTF-8 bytes.
  const resp = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({
        push_handle: handle,
        envelope_b64: "A".repeat(3900),
        alert: { title: "Alert", body: "€".repeat(120) },
      }),
    }),
    env,
    { fetchFn: spyFetch, nowSeconds: () => now, rateLimiter: new InMemoryRateLimiter() },
  );
  assert.equal(resp.status, 413);
  const body = (await resp.json()) as { error: string };
  assert.equal(body.error, "apns_payload_too_large");
  assert.equal(called, false);
});

test("invalid collapse_id, app_id, and malformed APNs token return 400", async () => {
  const { handleKeyB64 } = await makeTestKeys();
  const env: RelayEnv = { RELAY_HANDLE_KEY_B64: handleKeyB64 };
  const now = 1_760_000_000;
  const handle = await sealPushHandle(
    { v: 1, platform: "apns", token: "f".repeat(64), sandbox: false, app_id: "dev.kira.app", exp: now + 3600 },
    handleKeyB64,
  );

  const badCollapseCrlf = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: handle, envelope_b64: "QUJD", collapse_id: "id\r\nx-injected: 1" }),
    }),
    env,
    { nowSeconds: () => now, rateLimiter: new InMemoryRateLimiter() },
  );
  assert.equal(badCollapseCrlf.status, 400);

  const badCollapseLong = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: handle, envelope_b64: "QUJD", collapse_id: "a".repeat(65) }),
    }),
    env,
    { nowSeconds: () => now, rateLimiter: new InMemoryRateLimiter() },
  );
  assert.equal(badCollapseLong.status, 400);

  const badAppId = await handleRequest(
    new Request("https://push.kira.test/v1/register", {
      method: "POST",
      body: JSON.stringify({ platform: "apns", token: "f".repeat(64), sandbox: false, app_id: "bad app\r\nid" }),
    }),
    env,
    { nowSeconds: () => now },
  );
  assert.equal(badAppId.status, 400);

  const shortApnsToken = await handleRequest(
    new Request("https://push.kira.test/v1/register", {
      method: "POST",
      body: JSON.stringify({ platform: "apns", token: "0123456789abcdef0123456789abcdef", sandbox: false, app_id: "dev.kira.app" }),
    }),
    env,
    { nowSeconds: () => now },
  );
  assert.equal(shortApnsToken.status, 400);
});

test("ttl_seconds: 0 sends apns-expiration header as '0'", async () => {
  clearTokenCachesForTests();
  const { apnsPem, handleKeyB64 } = await makeTestKeys();
  const env: RelayEnv = {
    RELAY_HANDLE_KEY_B64: handleKeyB64,
    APNS_KEY_P8: apnsPem,
    APNS_KEY_ID: "KEY1234567",
    APNS_TEAM_ID: "TEAM123456",
  };
  const now = 1_760_000_000;
  const handle = await sealPushHandle(
    { v: 1, platform: "apns", token: "1".repeat(64), sandbox: false, app_id: "dev.kira.app", exp: now + 3600 },
    handleKeyB64,
  );
  let capturedHeaders: Record<string, string> = {};
  const fakeFetch: typeof fetch = async (_input, init = {}) => {
    capturedHeaders = (init.headers ?? {}) as Record<string, string>;
    return new Response("{}", { status: 200 });
  };

  const resp = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: handle, envelope_b64: "QUJD", ttl_seconds: 0 }),
    }),
    env,
    { fetchFn: fakeFetch, nowSeconds: () => now, rateLimiter: new InMemoryRateLimiter() },
  );
  assert.equal(resp.status, 200);
  assert.equal(capturedHeaders["apns-expiration"], "0");
});

test("APNs 403 ExpiredProviderToken evicts cached JWT and retries once (and 410 propagates unregistered: true)", async () => {
  clearTokenCachesForTests();
  const { apnsPem, handleKeyB64 } = await makeTestKeys();
  const env: RelayEnv = {
    RELAY_HANDLE_KEY_B64: handleKeyB64,
    APNS_KEY_P8: apnsPem,
    APNS_KEY_ID: "KEY1234567",
    APNS_TEAM_ID: "TEAM123456",
  };
  const now = 1_760_000_000;
  const handle = await sealPushHandle(
    { v: 1, platform: "apns", token: "2".repeat(64), sandbox: false, app_id: "dev.kira.app", exp: now + 3600 },
    handleKeyB64,
  );

  const authHeaders: string[] = [];
  const retryFetch: typeof fetch = async (_input, init = {}) => {
    const h = (init.headers ?? {}) as Record<string, string>;
    authHeaders.push(h.authorization);
    if (authHeaders.length === 1) {
      return new Response(JSON.stringify({ reason: "ExpiredProviderToken" }), { status: 403 });
    }
    return new Response("{}", { status: 200, headers: { "apns-id": "retry-ok-123" } });
  };

  const resp = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: handle, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: retryFetch, nowSeconds: () => now, rateLimiter: new InMemoryRateLimiter() },
  );
  assert.equal(resp.status, 200);
  const body = (await resp.json()) as { ok: boolean; apns_id?: string };
  assert.equal(body.apns_id, "retry-ok-123");
  assert.equal(authHeaders.length, 2);
  assert.notEqual(authHeaders[0], authHeaders[1], "retry must use a freshly minted ES256 JWT");

  // APNs 410 Unregistered propagates unregistered: true
  const goneResp = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: handle, envelope_b64: "QUJD" }),
    }),
    env,
    {
      fetchFn: async () => new Response(JSON.stringify({ reason: "Unregistered" }), { status: 410 }),
      nowSeconds: () => now,
      rateLimiter: new InMemoryRateLimiter(),
    },
  );
  assert.equal(goneResp.status, 502);
  const goneJson = (await goneResp.json()) as { unregistered?: boolean; upstream_status?: number };
  assert.equal(goneJson.unregistered, true);
  assert.equal(goneJson.upstream_status, 410);
});

test("FCM 401 evicts cached OAuth2 token and retries once (plus UNREGISTERED and malformed service account JSON)", async () => {
  clearTokenCachesForTests();
  const { fcmServiceAccountJson, handleKeyB64 } = await makeTestKeys();
  const env: RelayEnv = {
    RELAY_HANDLE_KEY_B64: handleKeyB64,
    FCM_SERVICE_ACCOUNT_JSON: fcmServiceAccountJson,
  };
  const now = 1_760_000_000;
  const fcmHandle = await sealPushHandle(
    { v: 1, platform: "fcm", token: "fcm_token_retry_1234567890", sandbox: false, app_id: "dev.kira.app", exp: now + 3600 },
    handleKeyB64,
  );

  let oauthCalls = 0;
  const fcmAuths: string[] = [];
  const fcmRetryFetch: typeof fetch = async (input, init = {}) => {
    const url = typeof input === "string" ? input : input.toString();
    if (url === "https://oauth2.googleapis.com/token") {
      oauthCalls += 1;
      return new Response(
        JSON.stringify({ access_token: oauthCalls === 1 ? "stale-access-token" : "fresh-access-token", expires_in: 3600 }),
        { status: 200 },
      );
    }
    const h = (init.headers ?? {}) as Record<string, string>;
    fcmAuths.push(h.authorization);
    if (fcmAuths.length === 1) {
      return new Response(JSON.stringify({ error: { code: 401, status: "UNAUTHENTICATED" } }), { status: 401 });
    }
    return new Response(JSON.stringify({ name: "projects/kira-test-proj/messages/1" }), { status: 200 });
  };

  const resp = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: fcmHandle, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: fcmRetryFetch, nowSeconds: () => now, rateLimiter: new InMemoryRateLimiter() },
  );
  assert.equal(resp.status, 200);
  assert.equal(oauthCalls, 2);
  assert.deepEqual(fcmAuths, ["Bearer stale-access-token", "Bearer fresh-access-token"]);

  // FCM UNREGISTERED propagates unregistered: true
  const unregResp = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: fcmHandle, envelope_b64: "QUJD" }),
    }),
    env,
    {
      fetchFn: async (input) => {
        const url = typeof input === "string" ? input : input.toString();
        if (url === "https://oauth2.googleapis.com/token") {
          return new Response(JSON.stringify({ access_token: "fresh-access-token", expires_in: 3600 }), { status: 200 });
        }
        return new Response(
          JSON.stringify({
            error: {
              code: 404,
              status: "NOT_FOUND",
              details: [{ errorCode: "UNREGISTERED" }],
            },
          }),
          { status: 404 },
        );
      },
      nowSeconds: () => now,
      rateLimiter: new InMemoryRateLimiter(),
    },
  );
  assert.equal(unregResp.status, 502);
  const unregJson = (await unregResp.json()) as { unregistered?: boolean; fcm_error_code?: string };
  assert.equal(unregJson.unregistered, true);
  assert.equal(unregJson.fcm_error_code, "UNREGISTERED");

  // Malformed FCM_SERVICE_ACCOUNT_JSON returns structured 500 instead of uncaught throw
  const badSaResp = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: fcmHandle, envelope_b64: "QUJD" }),
    }),
    { RELAY_HANDLE_KEY_B64: handleKeyB64, FCM_SERVICE_ACCOUNT_JSON: "{not-valid-json" },
    { nowSeconds: () => now, rateLimiter: new InMemoryRateLimiter() },
  );
  assert.equal(badSaResp.status, 500);
  const badSaJson = (await badSaResp.json()) as { error: string };
  assert.equal(badSaJson.error, "fcm_misconfigured");
});

test("invalid_ip cooldown and aggregate IP limit reject with 429 before unsealPushHandle, and expired handles count against rate limit", async () => {
  clearTokenCachesForTests();
  const { apnsPem, handleKeyB64 } = await makeTestKeys();
  const env: RelayEnv = {
    RELAY_HANDLE_KEY_B64: handleKeyB64,
    APNS_KEY_P8: apnsPem,
    APNS_KEY_ID: "KEY1234567",
    APNS_TEAM_ID: "TEAM123456",
    RATE_LIMIT_MAX_PER_MIN: "2",
  };
  const now = 1_760_000_000;
  const limiter = new InMemoryRateLimiter();
  let fetchCount = 0;
  const okFetch: typeof fetch = async () => {
    fetchCount++;
    return new Response("{}", { status: 200 });
  };

  const validHandle = await sealPushHandle(
    { v: 1, platform: "apns", token: "fake-device-tok-valid-0001", sandbox: false, app_id: "dev.kira.app", exp: now + 3600 },
    handleKeyB64,
  );
  const expiredHandle = await sealPushHandle(
    { v: 1, platform: "apns", token: "fake-device-tok-expired-01", sandbox: false, app_id: "dev.kira.app", exp: now - 5 },
    handleKeyB64,
  );

  // 1. Trigger invalid_ip cooldown on 203.0.113.77 with 2 invalid handles.
  for (let i = 0; i < 2; i++) {
    const r = await handleRequest(
      new Request("https://push.kira.test/v1/push", {
        method: "POST",
        headers: { "cf-connecting-ip": "203.0.113.77" },
        body: JSON.stringify({ push_handle: "tampered_bad", envelope_b64: "QUJD" }),
      }),
      env,
      { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
    );
    assert.equal(r.status, 401);
  }
  // 3rd request from cooled-down IP is rejected with 429 BEFORE unsealing even a valid handle!
  const cooledDown = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      headers: { "cf-connecting-ip": "203.0.113.77" },
      body: JSON.stringify({ push_handle: validHandle, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(cooledDown.status, 429);
  assert.equal(fetchCount, 0);

  // 2. Expired handles must count against per-token rate limit (2 x 410, 3rd -> 429).
  for (let i = 0; i < 2; i++) {
    const r = await handleRequest(
      new Request("https://push.kira.test/v1/push", {
        method: "POST",
        body: JSON.stringify({ push_handle: expiredHandle, envelope_b64: "QUJD" }),
      }),
      env,
      { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
    );
    assert.equal(r.status, 410);
  }
  const expiredLimited = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: expiredHandle, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: okFetch, nowSeconds: () => now, rateLimiter: limiter },
  );
  assert.equal(expiredLimited.status, 429);
});

test("streaming body > 16 KiB returns 413 early, upstream bodies are cancelled, and InMemoryRateLimiter prunes expired keys first", async () => {
  clearTokenCachesForTests();
  const { apnsPem, handleKeyB64 } = await makeTestKeys();
  const env: RelayEnv = {
    RELAY_HANDLE_KEY_B64: handleKeyB64,
    APNS_KEY_P8: apnsPem,
    APNS_KEY_ID: "KEY1234567",
    APNS_TEAM_ID: "TEAM123456",
  };
  const now = 1_760_000_000;

  // 1. Streaming body > 16 KiB without Content-Length returns 413 and cancels stream.
  let reqCancelled = false;
  let pulled = 0;
  const oversizedStream = new ReadableStream<Uint8Array>({
    pull(controller) {
      pulled++;
      if (pulled <= 10) {
        controller.enqueue(new Uint8Array(8 * 1024));
      } else {
        controller.close();
      }
    },
    cancel() {
      reqCancelled = true;
    },
  });
  const resp413 = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: oversizedStream,
      duplex: "half",
    } as RequestInit),
    env,
    { nowSeconds: () => now, rateLimiter: new InMemoryRateLimiter() },
  );
  assert.equal(resp413.status, 413);
  assert.equal(reqCancelled, true);
  assert.ok(pulled <= 4);

  // 2. Unconsumed 200 OK APNs response body is cancelled cleanly.
  const handle = await sealPushHandle(
    { v: 1, platform: "apns", token: "fake-device-tok-cancel-01", sandbox: false, app_id: "dev.kira.app", exp: now + 3600 },
    handleKeyB64,
  );
  let upstreamBodyCancelled = false;
  const cancelTrackingFetch: typeof fetch = async () => {
    const body = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new TextEncoder().encode("{}"));
      },
      cancel() {
        upstreamBodyCancelled = true;
      },
    });
    return new Response(body, { status: 200, headers: { "apns-id": "test-apns-id-1" } });
  };
  const okResp = await handleRequest(
    new Request("https://push.kira.test/v1/push", {
      method: "POST",
      body: JSON.stringify({ push_handle: handle, envelope_b64: "QUJD" }),
    }),
    env,
    { fetchFn: cancelTrackingFetch, nowSeconds: () => now, rateLimiter: new InMemoryRateLimiter() },
  );
  assert.equal(okResp.status, 200);
  assert.equal(upstreamBodyCancelled, true, "unconsumed APNs 200 response body must be cancelled");

  // 3. InMemoryRateLimiter refreshes LRU order and prunes expired buckets before evicting active keys.
  const smallLimiter = new InMemoryRateLimiter(2);
  assert.equal(smallLimiter.allow("tok_expired", 100, 1), true);
  assert.equal(smallLimiter.allow("tok_active", 150, 1), true);
  assert.equal(smallLimiter.allow("tok_active", 155, 1), false);
  assert.equal(smallLimiter.allow("tok_new", 170, 1), true);
  assert.equal(smallLimiter.allow("tok_active", 170, 1), false);
});
