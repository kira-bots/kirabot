/**
 * Kira Bot — Stateless Zero-Knowledge Push Relay (Cloudflare Worker).
 *
 * Security invariants:
 * - Holds ZERO database (no KV, D1, R2, Durable Objects) and ZERO user plaintext.
 * - POST /v1/register seals `{ platform, token, sandbox, app_id, exp }` with RELAY_HANDLE_KEY (AES-256-GCM)
 *   and returns an opaque `push_handle`.
 * - POST /v1/push unseals `push_handle` in RAM, rate-limits by SHA-256(push_handle), forwards ONLY the
 *   opaque `envelope_b64` to APNs HTTP/2 (`mutable-content: 1`, ES256 JWT) or FCM HTTP v1 (data-only
 *   `HIGH` priority, RS256 OAuth2), and discards the unsealed token immediately.
 */

export interface RelayEnv {
  RELAY_HANDLE_KEY_B64: string;
  APNS_KEY_P8?: string;
  APNS_KEY_ID?: string;
  APNS_TEAM_ID?: string;
  FCM_SERVICE_ACCOUNT_JSON?: string;
  RATE_LIMIT_MAX_PER_MIN?: string;
  DEFAULT_HANDLE_TTL_SECONDS?: string;
}

export interface SealedHandlePayload {
  v: 1;
  platform: "apns" | "fcm";
  token: string;
  sandbox: boolean;
  app_id: string;
  exp: number;
}

export interface RelayDependencies {
  fetchFn?: typeof fetch;
  nowSeconds?: () => number;
  rateLimiter?: InMemoryRateLimiter;
}

const HANDLE_AAD = new TextEncoder().encode("kira-push-handle-v1");
const MAX_ENVELOPE_B64_CHARS = 4096;
const MAX_HANDLE_TTL_SECONDS = 180 * 24 * 60 * 60; // 180 days
const DEFAULT_HANDLE_TTL_SECONDS = 90 * 24 * 60 * 60; // 90 days
const DEFAULT_RATE_LIMIT_PER_MIN = 60;

interface CachedToken {
  value: string;
  expiresAtSec: number;
}

const apnsJwtCache = new Map<string, CachedToken>();
const fcmAccessTokenCache = new Map<string, CachedToken>();

export class InMemoryRateLimiter {
  private readonly buckets = new Map<string, number[]>();

  allow(key: string, nowSec: number, limitPerMinute: number): boolean {
    const cutoff = nowSec - 60;
    const recent = (this.buckets.get(key) ?? []).filter((ts) => ts > cutoff);
    if (recent.length >= limitPerMinute) {
      this.buckets.set(key, recent);
      return false;
    }
    recent.push(nowSec);
    this.buckets.set(key, recent);
    // Keep RAM bounded on long-lived worker isolates.
    if (this.buckets.size > 10_000) {
      const oldestKey = this.buckets.keys().next().value;
      if (oldestKey !== undefined) this.buckets.delete(oldestKey);
    }
    return true;
  }
}

const globalRateLimiter = new InMemoryRateLimiter();

function toBase64Url(bytes: Uint8Array): string {
  let binary = "";
  for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function fromBase64Url(input: string): Uint8Array {
  const padded = input.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (input.length % 4)) % 4);
  const binary = atob(padded);
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i);
  return out;
}

function fromBase64(input: string): Uint8Array {
  const clean = input.replace(/\s+/g, "");
  const binary = atob(clean);
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i);
  return out;
}

function pemToDer(pem: string): Uint8Array {
  const body = pem
    .replace(/-----BEGIN [^-]+-----/g, "")
    .replace(/-----END [^-]+-----/g, "")
    .replace(/\s+/g, "");
  return fromBase64(body);
}

async function importHandleKey(keyB64: string): Promise<CryptoKey> {
  const raw = fromBase64(keyB64);
  if (raw.byteLength !== 32) {
    throw new Error("RELAY_HANDLE_KEY_B64 must decode to exactly 32 bytes");
  }
  return crypto.subtle.importKey("raw", raw, { name: "AES-GCM" }, false, ["encrypt", "decrypt"]);
}

export async function sealPushHandle(payload: SealedHandlePayload, keyB64: string): Promise<string> {
  const key = await importHandleKey(keyB64);
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const plain = new TextEncoder().encode(JSON.stringify(payload));
  const ctBuf = await crypto.subtle.encrypt(
    { name: "AES-GCM", iv, additionalData: HANDLE_AAD, tagLength: 128 },
    key,
    plain,
  );
  const ct = new Uint8Array(ctBuf);
  const combined = new Uint8Array(iv.length + ct.length);
  combined.set(iv, 0);
  combined.set(ct, iv.length);
  return toBase64Url(combined);
}

export async function unsealPushHandle(handle: string, keyB64: string): Promise<SealedHandlePayload | null> {
  try {
    const key = await importHandleKey(keyB64);
    const combined = fromBase64Url(handle);
    if (combined.byteLength < 12 + 16) return null;
    const iv = combined.subarray(0, 12);
    const ct = combined.subarray(12);
    const plainBuf = await crypto.subtle.decrypt(
      { name: "AES-GCM", iv, additionalData: HANDLE_AAD, tagLength: 128 },
      key,
      ct,
    );
    const parsed = JSON.parse(new TextDecoder().decode(plainBuf)) as Partial<SealedHandlePayload>;
    if (
      parsed.v !== 1 ||
      (parsed.platform !== "apns" && parsed.platform !== "fcm") ||
      typeof parsed.token !== "string" ||
      parsed.token.length < 16 ||
      typeof parsed.app_id !== "string" ||
      parsed.app_id.length === 0 ||
      typeof parsed.exp !== "number"
    ) {
      return null;
    }
    return {
      v: 1,
      platform: parsed.platform,
      token: parsed.token,
      sandbox: Boolean(parsed.sandbox),
      app_id: parsed.app_id,
      exp: parsed.exp,
    };
  } catch {
    return null;
  }
}

export async function signApnsJwt(
  p8Pem: string,
  keyId: string,
  teamId: string,
  nowSec: number,
): Promise<string> {
  const cacheKey = `${teamId}:${keyId}`;
  const cached = apnsJwtCache.get(cacheKey);
  if (cached && cached.expiresAtSec > nowSec + 60) {
    return cached.value;
  }
  const key = await crypto.subtle.importKey(
    "pkcs8",
    pemToDer(p8Pem),
    { name: "ECDSA", namedCurve: "P-256" },
    false,
    ["sign"],
  );
  const header = toBase64Url(new TextEncoder().encode(JSON.stringify({ alg: "ES256", kid: keyId })));
  const claims = toBase64Url(new TextEncoder().encode(JSON.stringify({ iss: teamId, iat: nowSec })));
  const signingInput = `${header}.${claims}`;
  const sigBuf = await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" },
    key,
    new TextEncoder().encode(signingInput),
  );
  const jwt = `${signingInput}.${toBase64Url(new Uint8Array(sigBuf))}`;
  // APNs tokens remain valid up to 60 minutes; rotate at 50 minutes.
  apnsJwtCache.set(cacheKey, { value: jwt, expiresAtSec: nowSec + 3000 });
  return jwt;
}

export async function signFcmJwt(
  serviceAccount: { client_email: string; private_key: string },
  nowSec: number,
): Promise<string> {
  const key = await crypto.subtle.importKey(
    "pkcs8",
    pemToDer(serviceAccount.private_key),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const header = toBase64Url(new TextEncoder().encode(JSON.stringify({ alg: "RS256", typ: "JWT" })));
  const claims = toBase64Url(
    new TextEncoder().encode(
      JSON.stringify({
        iss: serviceAccount.client_email,
        scope: "https://www.googleapis.com/auth/firebase.messaging",
        aud: "https://oauth2.googleapis.com/token",
        iat: nowSec,
        exp: nowSec + 3600,
      }),
    ),
  );
  const signingInput = `${header}.${claims}`;
  const sigBuf = await crypto.subtle.sign(
    { name: "RSASSA-PKCS1-v1_5" },
    key,
    new TextEncoder().encode(signingInput),
  );
  return `${signingInput}.${toBase64Url(new Uint8Array(sigBuf))}`;
}

async function getFcmAccessToken(
  serviceAccount: { client_email: string; private_key: string; project_id: string },
  nowSec: number,
  fetchFn: typeof fetch,
): Promise<string> {
  const cached = fcmAccessTokenCache.get(serviceAccount.client_email);
  if (cached && cached.expiresAtSec > nowSec + 60) {
    return cached.value;
  }
  const assertion = await signFcmJwt(serviceAccount, nowSec);
  const resp = await fetchFn("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion,
    }).toString(),
  });
  if (!resp.ok) {
    throw new Error(`FCM OAuth2 token exchange failed: HTTP ${resp.status}`);
  }
  const data = (await resp.json()) as { access_token?: string; expires_in?: number };
  if (!data.access_token) {
    throw new Error("FCM OAuth2 token response missing access_token");
  }
  const ttl = Math.min(Math.max(Number(data.expires_in ?? 3000), 60), 3500);
  fcmAccessTokenCache.set(serviceAccount.client_email, {
    value: data.access_token,
    expiresAtSec: nowSec + ttl,
  });
  return data.access_token;
}

async function sha256Hex(input: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(input));
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

function jsonResponse(body: unknown, status = 200, extraHeaders: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
      ...extraHeaders,
    },
  });
}

export function clearTokenCachesForTests(): void {
  apnsJwtCache.clear();
  fcmAccessTokenCache.clear();
}

export async function handleRequest(
  request: Request,
  env: RelayEnv,
  deps: RelayDependencies = {},
): Promise<Response> {
  const fetchFn = deps.fetchFn ?? fetch;
  const nowSec = (deps.nowSeconds ?? (() => Math.floor(Date.now() / 1000)))();
  const rateLimiter = deps.rateLimiter ?? globalRateLimiter;
  const url = new URL(request.url);

  if (request.method === "GET" && url.pathname === "/health") {
    return jsonResponse({ ok: true, stateless: true });
  }

  if (request.method !== "POST") {
    return jsonResponse({ error: "method_not_allowed" }, 405);
  }

  if (!env.RELAY_HANDLE_KEY_B64) {
    return jsonResponse({ error: "relay_misconfigured" }, 500);
  }

  if (url.pathname === "/v1/register") {
    let body: Record<string, unknown>;
    try {
      body = (await request.json()) as Record<string, unknown>;
    } catch {
      return jsonResponse({ error: "invalid_json" }, 400);
    }
    const platform = body.platform;
    const token = typeof body.token === "string" ? body.token.trim() : "";
    const appId = typeof body.app_id === "string" ? body.app_id.trim() : "";
    const sandbox = Boolean(body.sandbox);
    if ((platform !== "apns" && platform !== "fcm") || token.length < 16 || token.length > 512 || !appId || appId.length > 200) {
      return jsonResponse({ error: "invalid_registration_params" }, 400);
    }
    const configuredDefault = Number(env.DEFAULT_HANDLE_TTL_SECONDS ?? DEFAULT_HANDLE_TTL_SECONDS);
    const requestedTtl = typeof body.ttl_seconds === "number" ? body.ttl_seconds : configuredDefault;
    const ttlSec = Math.min(Math.max(Math.floor(requestedTtl), 60), MAX_HANDLE_TTL_SECONDS);
    const exp = nowSec + ttlSec;

    const pushHandle = await sealPushHandle(
      { v: 1, platform, token, sandbox, app_id: appId, exp },
      env.RELAY_HANDLE_KEY_B64,
    );
    return jsonResponse({ push_handle: pushHandle, expires_at: exp }, 200);
  }

  if (url.pathname === "/v1/push") {
    let body: Record<string, unknown>;
    try {
      body = (await request.json()) as Record<string, unknown>;
    } catch {
      return jsonResponse({ error: "invalid_json" }, 400);
    }
    const pushHandle = typeof body.push_handle === "string" ? body.push_handle.trim() : "";
    const envelopeB64 = typeof body.envelope_b64 === "string" ? body.envelope_b64.trim() : "";
    const ttlSeconds = typeof body.ttl_seconds === "number" ? Math.min(Math.max(Math.floor(body.ttl_seconds), 0), 86_400) : 3600;
    const collapseId = typeof body.collapse_id === "string" ? body.collapse_id.trim().slice(0, 64) : undefined;
    const rawSound = typeof body.sound === "string" ? body.sound.trim() : "";
    const sound = /^[A-Za-z0-9._-]{1,64}$/.test(rawSound) ? rawSound : "kira_chime.caf";
    const rawLevel = typeof body.interruption_level === "string" ? body.interruption_level.trim() : "";
    const interruptionLevel =
      rawLevel === "passive" || rawLevel === "active" || rawLevel === "time-sensitive" ? rawLevel : "time-sensitive";
    const rawCategory = typeof body.category === "string" ? body.category.trim() : "";
    const category = /^[A-Za-z0-9_.-]{1,64}$/.test(rawCategory) ? rawCategory : undefined;
    const threadId = typeof body.thread_id === "string" ? body.thread_id.trim().slice(0, 128) || undefined : undefined;
    const deepLink =
      typeof body.deep_link === "string" && body.deep_link.trim().startsWith("kira://")
        ? body.deep_link.trim().slice(0, 256)
        : undefined;
    const eventId = typeof body.event_id === "string" ? body.event_id.trim().slice(0, 128) || undefined : undefined;
    const rawAlert = body.alert && typeof body.alert === "object" ? (body.alert as Record<string, unknown>) : null;
    const alertTitle =
      rawAlert && typeof rawAlert.title === "string" && rawAlert.title.trim()
        ? rawAlert.title.trim().slice(0, 120)
        : "Kira";
    const alertBody =
      rawAlert && typeof rawAlert.body === "string" && rawAlert.body.trim()
        ? rawAlert.body.trim().slice(0, 320)
        : "New encrypted update";

    if (!pushHandle || !envelopeB64) {
      return jsonResponse({ error: "missing_push_handle_or_envelope" }, 400);
    }
    if (envelopeB64.length > MAX_ENVELOPE_B64_CHARS) {
      return jsonResponse({ error: "envelope_too_large" }, 413);
    }
    if (!/^[A-Za-z0-9+/=_-]+$/.test(envelopeB64)) {
      return jsonResponse({ error: "invalid_envelope_encoding" }, 400);
    }

    const handleHash = await sha256Hex(pushHandle);
    const maxPerMin = Math.max(1, Number(env.RATE_LIMIT_MAX_PER_MIN ?? DEFAULT_RATE_LIMIT_PER_MIN));
    if (!rateLimiter.allow(handleHash, nowSec, maxPerMin)) {
      return jsonResponse({ error: "rate_limited" }, 429, { "retry-after": "60" });
    }

    const unsealed = await unsealPushHandle(pushHandle, env.RELAY_HANDLE_KEY_B64);
    if (!unsealed) {
      return jsonResponse({ error: "invalid_push_handle" }, 401);
    }
    if (unsealed.exp <= nowSec) {
      return jsonResponse({ error: "expired_push_handle" }, 410);
    }

    if (unsealed.platform === "apns") {
      if (!env.APNS_KEY_P8 || !env.APNS_KEY_ID || !env.APNS_TEAM_ID) {
        return jsonResponse({ error: "apns_not_configured" }, 503);
      }
      const jwt = await signApnsJwt(env.APNS_KEY_P8, env.APNS_KEY_ID, env.APNS_TEAM_ID, nowSec);
      const apnsHost = unsealed.sandbox ? "https://api.sandbox.push.apple.com" : "https://api.push.apple.com";
      const headers: Record<string, string> = {
        authorization: `bearer ${jwt}`,
        "apns-topic": unsealed.app_id,
        "apns-push-type": "alert",
        "apns-priority": "10",
        "apns-expiration": String(nowSec + ttlSeconds),
        "content-type": "application/json",
      };
      if (collapseId) headers["apns-collapse-id"] = collapseId;

      const apsPayload: Record<string, unknown> = {
        "mutable-content": 1,
        "content-available": 1,
        "interruption-level": interruptionLevel,
        sound,
        alert: { title: alertTitle, body: alertBody },
      };
      if (category) apsPayload.category = category;
      if (threadId) apsPayload["thread-id"] = threadId;

      const apnsBody: Record<string, unknown> = {
        aps: apsPayload,
        kira_e2ee: envelopeB64,
      };
      if (deepLink) apnsBody.kira_deep_link = deepLink;
      if (eventId) apnsBody.kira_event_id = eventId;

      const apnsResp = await fetchFn(`${apnsHost}/3/device/${encodeURIComponent(unsealed.token)}`, {
        method: "POST",
        headers,
        body: JSON.stringify(apnsBody),
      });
      if (!apnsResp.ok) {
        let apnsReason: string | undefined;
        try {
          const errJson = (await apnsResp.json()) as { reason?: unknown };
          if (typeof errJson.reason === "string") apnsReason = errJson.reason;
        } catch {
          // ignore non-JSON upstream error body
        }
        return jsonResponse(
          { error: "apns_rejected", upstream_status: apnsResp.status, ...(apnsReason ? { apns_reason: apnsReason } : {}) },
          502,
        );
      }
      const apnsId = apnsResp.headers.get("apns-id") ?? undefined;
      return jsonResponse({ ok: true, platform: "apns", ...(apnsId ? { apns_id: apnsId } : {}) }, 200);
    }

    if (!env.FCM_SERVICE_ACCOUNT_JSON) {
      return jsonResponse({ error: "fcm_not_configured" }, 503);
    }
    const sa = JSON.parse(env.FCM_SERVICE_ACCOUNT_JSON) as {
      client_email: string;
      private_key: string;
      project_id: string;
    };
    const accessToken = await getFcmAccessToken(sa, nowSec, fetchFn);
    const fcmMessage: Record<string, unknown> = {
      token: unsealed.token,
      android: {
        priority: "HIGH",
        ttl: `${ttlSeconds}s`,
        ...(collapseId ? { collapse_key: collapseId } : {}),
      },
      data: {
        kira_e2ee: envelopeB64,
      },
    };
    const fcmResp = await fetchFn(
      `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(sa.project_id)}/messages:send`,
      {
        method: "POST",
        headers: {
          authorization: `Bearer ${accessToken}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({ message: fcmMessage }),
      },
    );
    if (!fcmResp.ok) {
      return jsonResponse({ error: "fcm_rejected", upstream_status: fcmResp.status }, 502);
    }
    return jsonResponse({ ok: true, platform: "fcm" }, 200);
  }

  return jsonResponse({ error: "not_found" }, 404);
}

export default {
  async fetch(request: Request, env: RelayEnv): Promise<Response> {
    return handleRequest(request, env);
  },
};
