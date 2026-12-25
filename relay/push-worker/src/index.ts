/**
 * Kira Bot — Stateless Zero-Knowledge Push Relay (Cloudflare Worker).
 *
 * Security invariants:
 * - Holds ZERO database (no KV, D1, R2, Durable Objects) and ZERO user plaintext in storage.
 * - POST /v1/register validates token & app_id (plus optional ALLOWED_APNS_TOPICS allowlist),
 *   seals `{ platform, token, sandbox, app_id, exp }` with RELAY_HANDLE_KEY (AES-256-GCM),
 *   and returns an opaque `push_handle`.
 * - POST /v1/push unseals `push_handle` in RAM, enforces ALLOWED_APNS_TOPICS post-unseal,
 *   rate-limits by SHA-256("${platform}:${token}"), forwards the opaque `envelope_b64` to
 *   APNs HTTP/2 (`mutable-content: 1`, ES256 JWT) or FCM HTTP v1 (data-only `HIGH` priority,
 *   RS256 OAuth2), and discards the unsealed token immediately.
 */

export interface RelayEnv {
  RELAY_HANDLE_KEY_B64: string;
  APNS_KEY_P8?: string;
  APNS_KEY_ID?: string;
  APNS_TEAM_ID?: string;
  ALLOWED_APNS_TOPICS?: string;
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

const UTF8_ENCODER = new TextEncoder();
const HANDLE_AAD = UTF8_ENCODER.encode("kira-push-handle-v1");
const MAX_REQUEST_BODY_BYTES = 16 * 1024;
const MAX_ENVELOPE_B64_CHARS = 4096;
const MAX_APNS_PAYLOAD_BYTES = 4096;
const MAX_HANDLE_TTL_SECONDS = 180 * 24 * 60 * 60; // 180 days
const DEFAULT_HANDLE_TTL_SECONDS = 90 * 24 * 60 * 60; // 90 days
const DEFAULT_RATE_LIMIT_PER_MIN = 60;
const UPSTREAM_TIMEOUT_MS = 10_000;

const APP_ID_RE = /^[A-Za-z0-9._-]{1,200}$/;
const APNS_TOKEN_RE = /^[0-9a-fA-F]{64,200}$/;
const FCM_TOKEN_RE = /^[A-Za-z0-9:_-]{16,512}$/;
const COLLAPSE_ID_RE = /^[A-Za-z0-9._-]{1,64}$/;

interface CachedToken {
  value: string;
  expiresAtSec: number;
}

const apnsJwtCache = new Map<string, CachedToken>();
const fcmAccessTokenCache = new Map<string, CachedToken>();
const fcmTokenRefreshInFlight = new Map<string, Promise<string>>();

function logEvent(
  level: "warn" | "error",
  event: string,
  details: Record<string, string | number | boolean>,
): void {
  const entry = JSON.stringify({
    ts: new Date().toISOString(),
    component: "push-worker",
    level,
    event,
    ...details,
  });
  if (level === "error") {
    console.error(entry);
  } else {
    console.warn(entry);
  }
}

function parsePositiveIntEnv(raw: string | undefined, fallback: number): number {
  if (raw === undefined || raw === "") return fallback;
  const v = Number(raw);
  if (!Number.isFinite(v) || v <= 0) return fallback;
  const floored = Math.floor(v);
  return floored > 0 ? floored : fallback;
}

function parseAllowedTopics(raw: string | undefined): Set<string> | null {
  if (!raw) return null;
  const items = raw
    .split(",")
    .map((s) => s.trim())
    .filter((s) => s.length > 0);
  return items.length > 0 ? new Set(items) : null;
}

function getClientIp(request: Request): string | null {
  const ip = request.headers.get("cf-connecting-ip")?.trim();
  return ip ? ip : null;
}

function utf8ByteLength(text: string): number {
  return UTF8_ENCODER.encode(text).byteLength;
}

function fetchWithTimeout(fetchFn: typeof fetch, input: string, init: RequestInit): Promise<Response> {
  if (!init.signal && typeof AbortSignal !== "undefined") {
    const abortSignalCtor = AbortSignal as typeof AbortSignal & {
      timeout?: (ms: number) => AbortSignal;
    };
    if (typeof abortSignalCtor.timeout === "function") {
      return fetchFn(input, { ...init, signal: abortSignalCtor.timeout(UPSTREAM_TIMEOUT_MS) });
    }
  }
  return fetchFn(input, init);
}

function isTimeoutError(err: unknown): boolean {
  return err instanceof Error && (err.name === "TimeoutError" || err.name === "AbortError");
}

function allowInMap(
  buckets: Map<string, number[]>,
  key: string,
  nowSec: number,
  limitPerMinute: number,
  maxBuckets: number = 10_000,
): boolean {
  const effectiveLimit = Number.isFinite(limitPerMinute) && limitPerMinute > 0 ? Math.floor(limitPerMinute) : 1;
  const cutoff = nowSec - 60;
  const existing = buckets.get(key);
  const recent = existing ? existing.filter((ts) => ts > cutoff) : [];
  if (recent.length >= effectiveLimit) {
    buckets.delete(key);
    buckets.set(key, recent);
    return false;
  }
  recent.push(nowSec);
  buckets.delete(key);
  buckets.set(key, recent);
  // Keep RAM bounded on long-lived worker isolates: prune expired entries first, then evict LRU.
  if (buckets.size > maxBuckets) {
    for (const [k, timestamps] of buckets) {
      const active = timestamps.filter((ts) => ts > cutoff);
      if (active.length === 0) {
        buckets.delete(k);
      } else if (active.length !== timestamps.length) {
        buckets.set(k, active);
      }
    }
    while (buckets.size > maxBuckets) {
      const oldestKey = buckets.keys().next().value;
      if (oldestKey === undefined) break;
      buckets.delete(oldestKey);
    }
  }
  return true;
}

function isLimitedInMap(
  buckets: Map<string, number[]>,
  key: string,
  nowSec: number,
  limitPerMinute: number,
): boolean {
  const effectiveLimit = Number.isFinite(limitPerMinute) && limitPerMinute > 0 ? Math.floor(limitPerMinute) : 1;
  const cutoff = nowSec - 60;
  const existing = buckets.get(key);
  if (!existing) return false;
  const recent = existing.filter((ts) => ts > cutoff);
  if (recent.length === 0) {
    buckets.delete(key);
    return false;
  }
  if (recent.length >= effectiveLimit) {
    buckets.delete(key);
    buckets.set(key, recent);
    return true;
  }
  if (recent.length !== existing.length) {
    buckets.set(key, recent);
  }
  return false;
}

export class InMemoryRateLimiter {
  private readonly buckets = new Map<string, number[]>();
  private readonly secondaryBuckets = new Map<string, number[]>();
  private readonly maxBuckets: number;

  constructor(maxBuckets: number = 10_000) {
    this.maxBuckets = Number.isFinite(maxBuckets) && maxBuckets > 0 ? Math.floor(maxBuckets) : 10_000;
  }

  allow(key: string, nowSec: number, limitPerMinute: number): boolean {
    return allowInMap(this.buckets, key, nowSec, limitPerMinute, this.maxBuckets);
  }

  allowSecondary(key: string, nowSec: number, limitPerMinute: number): boolean {
    return allowInMap(this.secondaryBuckets, key, nowSec, limitPerMinute, this.maxBuckets);
  }

  isLimitedSecondary(key: string, nowSec: number, limitPerMinute: number): boolean {
    return isLimitedInMap(this.secondaryBuckets, key, nowSec, limitPerMinute);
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
  const plain = UTF8_ENCODER.encode(JSON.stringify(payload));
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
      parsed.token.length > 512 ||
      /[\s/\\]/.test(parsed.token) ||
      typeof parsed.app_id !== "string" ||
      !APP_ID_RE.test(parsed.app_id) ||
      typeof parsed.exp !== "number" ||
      !Number.isFinite(parsed.exp)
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
  const header = toBase64Url(UTF8_ENCODER.encode(JSON.stringify({ alg: "ES256", kid: keyId })));
  const claims = toBase64Url(UTF8_ENCODER.encode(JSON.stringify({ iss: teamId, iat: nowSec })));
  const signingInput = `${header}.${claims}`;
  const sigBuf = await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" },
    key,
    UTF8_ENCODER.encode(signingInput),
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
  const header = toBase64Url(UTF8_ENCODER.encode(JSON.stringify({ alg: "RS256", typ: "JWT" })));
  const claims = toBase64Url(
    UTF8_ENCODER.encode(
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
    UTF8_ENCODER.encode(signingInput),
  );
  return `${signingInput}.${toBase64Url(new Uint8Array(sigBuf))}`;
}

async function getFcmAccessToken(
  serviceAccount: { client_email: string; private_key: string; project_id: string },
  nowSec: number,
  fetchFn: typeof fetch,
): Promise<string> {
  const cacheKey = serviceAccount.client_email;
  const cached = fcmAccessTokenCache.get(cacheKey);
  if (cached && cached.expiresAtSec > nowSec + 60) {
    return cached.value;
  }
  const inFlight = fcmTokenRefreshInFlight.get(cacheKey);
  if (inFlight) {
    return inFlight;
  }
  const refreshPromise = (async () => {
    const assertion = await signFcmJwt(serviceAccount, nowSec);
    const resp = await fetchWithTimeout(fetchFn, "https://oauth2.googleapis.com/token", {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({
        grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
        assertion,
      }).toString(),
    });
    if (!resp.ok) {
      await cancelBody(resp);
      throw new Error(`FCM OAuth2 token exchange failed: HTTP ${resp.status}`);
    }
    const data = (await resp.json()) as { access_token?: string; expires_in?: number };
    if (!data.access_token) {
      throw new Error("FCM OAuth2 token response missing access_token");
    }
    const rawExpires = Number(data.expires_in ?? 3000);
    const ttl = Number.isFinite(rawExpires) ? Math.min(Math.max(rawExpires, 60), 3500) : 3000;
    fcmAccessTokenCache.set(cacheKey, {
      value: data.access_token,
      expiresAtSec: nowSec + ttl,
    });
    return data.access_token;
  })();
  fcmTokenRefreshInFlight.set(cacheKey, refreshPromise);
  try {
    return await refreshPromise;
  } finally {
    if (fcmTokenRefreshInFlight.get(cacheKey) === refreshPromise) {
      fcmTokenRefreshInFlight.delete(cacheKey);
    }
  }
}

async function sha256Hex(input: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", UTF8_ENCODER.encode(input));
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

async function cancelBody(resp: Response): Promise<void> {
  try {
    await resp.body?.cancel();
  } catch {
    // ignore stream cancellation errors on already-consumed or synthetic responses
  }
}

async function readBoundedJsonObject(
  request: Request,
): Promise<{ ok: true; body: Record<string, unknown> } | { ok: false; response: Response }> {
  const contentLengthHeader = request.headers.get("content-length");
  if (contentLengthHeader !== null) {
    const declaredBytes = Number(contentLengthHeader);
    if (Number.isFinite(declaredBytes) && declaredBytes > MAX_REQUEST_BODY_BYTES) {
      return { ok: false, response: jsonResponse({ error: "payload_too_large" }, 413) };
    }
  }
  const body = request.body;
  if (!body) {
    return { ok: false, response: jsonResponse({ error: "invalid_json" }, 400) };
  }
  const reader = body.getReader();
  const chunks: Uint8Array[] = [];
  let totalBytes = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value || value.byteLength === 0) continue;
      totalBytes += value.byteLength;
      if (totalBytes > MAX_REQUEST_BODY_BYTES) {
        try {
          await reader.cancel();
        } catch {}
        return { ok: false, response: jsonResponse({ error: "payload_too_large" }, 413) };
      }
      chunks.push(value);
    }
  } finally {
    try {
      reader.releaseLock();
    } catch {}
  }
  const combined = new Uint8Array(totalBytes);
  let offset = 0;
  for (const chunk of chunks) {
    combined.set(chunk, offset);
    offset += chunk.byteLength;
  }
  const rawText = new TextDecoder().decode(combined);
  let parsed: unknown;
  try {
    parsed = JSON.parse(rawText);
  } catch {
    return { ok: false, response: jsonResponse({ error: "invalid_json" }, 400) };
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    return { ok: false, response: jsonResponse({ error: "invalid_json" }, 400) };
  }
  return { ok: true, body: parsed as Record<string, unknown> };
}

async function parseApnsErrorReason(resp: Response): Promise<string | undefined> {
  try {
    const errJson = (await resp.json()) as { reason?: unknown };
    if (typeof errJson.reason === "string") return errJson.reason;
  } catch {
    // ignore non-JSON upstream error body
  }
  return undefined;
}

export function clearTokenCachesForTests(): void {
  apnsJwtCache.clear();
  fcmAccessTokenCache.clear();
  fcmTokenRefreshInFlight.clear();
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

  const maxPerMin = parsePositiveIntEnv(env.RATE_LIMIT_MAX_PER_MIN, DEFAULT_RATE_LIMIT_PER_MIN);
  const allowedTopics = parseAllowedTopics(env.ALLOWED_APNS_TOPICS);
  const clientIp = getClientIp(request);

  if (url.pathname === "/v1/register") {
    if (clientIp && !rateLimiter.allowSecondary(`reg_ip:${clientIp}`, nowSec, maxPerMin)) {
      return jsonResponse({ error: "rate_limited" }, 429, { "retry-after": "60" });
    }
    const parsedBody = await readBoundedJsonObject(request);
    if (!parsedBody.ok) {
      return parsedBody.response;
    }
    const body = parsedBody.body;
    const platform = body.platform;
    const token = typeof body.token === "string" ? body.token.trim() : "";
    const appId = typeof body.app_id === "string" ? body.app_id.trim() : "";
    const sandbox = Boolean(body.sandbox);
    if (platform !== "apns" && platform !== "fcm") {
      return jsonResponse({ error: "invalid_registration_params" }, 400);
    }
    if (!APP_ID_RE.test(appId)) {
      return jsonResponse({ error: "invalid_app_id" }, 400);
    }
    const tokenValid = platform === "apns" ? APNS_TOKEN_RE.test(token) : FCM_TOKEN_RE.test(token);
    if (!tokenValid) {
      return jsonResponse({ error: "invalid_registration_params" }, 400);
    }
    if (platform === "apns" && allowedTopics && !allowedTopics.has(appId)) {
      logEvent("warn", "register_topic_denied", { platform });
      return jsonResponse({ error: "app_id_not_allowed" }, 403);
    }
    const configuredDefault = parsePositiveIntEnv(env.DEFAULT_HANDLE_TTL_SECONDS, DEFAULT_HANDLE_TTL_SECONDS);
    const requestedTtl =
      typeof body.ttl_seconds === "number" && Number.isFinite(body.ttl_seconds)
        ? body.ttl_seconds
        : configuredDefault;
    const ttlSec = Math.min(Math.max(Math.floor(requestedTtl), 60), MAX_HANDLE_TTL_SECONDS);
    const exp = nowSec + ttlSec;

    try {
      const pushHandle = await sealPushHandle(
        { v: 1, platform, token, sandbox, app_id: appId, exp },
        env.RELAY_HANDLE_KEY_B64,
      );
      return jsonResponse({ push_handle: pushHandle, expires_at: exp }, 200);
    } catch {
      logEvent("error", "seal_handle_failed", {});
      return jsonResponse({ error: "relay_misconfigured" }, 500);
    }
  }

  if (url.pathname === "/v1/push") {
    if (clientIp) {
      const ipAggregateLimit = maxPerMin * 4;
      if (
        rateLimiter.isLimitedSecondary(`invalid_ip:${clientIp}`, nowSec, maxPerMin) ||
        !rateLimiter.allowSecondary(`push_ip:${clientIp}`, nowSec, ipAggregateLimit)
      ) {
        return jsonResponse({ error: "rate_limited" }, 429, { "retry-after": "60" });
      }
    }
    const parsedBody = await readBoundedJsonObject(request);
    if (!parsedBody.ok) {
      return parsedBody.response;
    }
    const body = parsedBody.body;
    const pushHandle = typeof body.push_handle === "string" ? body.push_handle.trim() : "";
    const envelopeB64 = typeof body.envelope_b64 === "string" ? body.envelope_b64.trim() : "";
    const ttlSeconds =
      typeof body.ttl_seconds === "number" && Number.isFinite(body.ttl_seconds)
        ? Math.min(Math.max(Math.floor(body.ttl_seconds), 0), 86_400)
        : 3600;

    let collapseId: string | undefined;
    if (body.collapse_id !== undefined && body.collapse_id !== null) {
      if (typeof body.collapse_id !== "string") {
        return jsonResponse({ error: "invalid_collapse_id" }, 400);
      }
      if (body.collapse_id.length > 0) {
        if (!COLLAPSE_ID_RE.test(body.collapse_id) || utf8ByteLength(body.collapse_id) > 64) {
          return jsonResponse({ error: "invalid_collapse_id" }, 400);
        }
        collapseId = body.collapse_id;
      }
    }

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

    const unsealed = await unsealPushHandle(pushHandle, env.RELAY_HANDLE_KEY_B64);
    if (!unsealed) {
      if (clientIp && !rateLimiter.allowSecondary(`invalid_ip:${clientIp}`, nowSec, maxPerMin)) {
        return jsonResponse({ error: "rate_limited" }, 429, { "retry-after": "60" });
      }
      return jsonResponse({ error: "invalid_push_handle" }, 401);
    }
    const tokenBucketKey = await sha256Hex(`${unsealed.platform}:${unsealed.token}`);
    if (!rateLimiter.allow(tokenBucketKey, nowSec, maxPerMin)) {
      return jsonResponse({ error: "rate_limited" }, 429, { "retry-after": "60" });
    }
    if (unsealed.exp <= nowSec) {
      return jsonResponse({ error: "expired_push_handle" }, 410);
    }
    if (!APP_ID_RE.test(unsealed.app_id)) {
      return jsonResponse({ error: "invalid_app_id" }, 400);
    }
    if (unsealed.platform === "apns" && allowedTopics && !allowedTopics.has(unsealed.app_id)) {
      logEvent("warn", "push_topic_denied", { platform: unsealed.platform });
      return jsonResponse({ error: "app_id_not_allowed" }, 403);
    }

    if (unsealed.platform === "apns") {
      const { APNS_KEY_P8: apnsKeyP8, APNS_KEY_ID: apnsKeyId, APNS_TEAM_ID: apnsTeamId } = env;
      if (!apnsKeyP8 || !apnsKeyId || !apnsTeamId) {
        return jsonResponse({ error: "apns_not_configured" }, 503);
      }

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

      const apnsBodyJson = JSON.stringify(apnsBody);
      if (utf8ByteLength(apnsBodyJson) > MAX_APNS_PAYLOAD_BYTES) {
        return jsonResponse({ error: "apns_payload_too_large" }, 413);
      }

      const apnsHost = unsealed.sandbox ? "https://api.sandbox.push.apple.com" : "https://api.push.apple.com";
      const apnsUrl = `${apnsHost}/3/device/${encodeURIComponent(unsealed.token)}`;
      const sendApns = async (): Promise<Response> => {
        const jwt = await signApnsJwt(apnsKeyP8, apnsKeyId, apnsTeamId, nowSec);
        const headers: Record<string, string> = {
          authorization: `bearer ${jwt}`,
          "apns-topic": unsealed.app_id,
          "apns-push-type": "alert",
          "apns-priority": "10",
          "apns-expiration": ttlSeconds === 0 ? "0" : String(nowSec + ttlSeconds),
          "content-type": "application/json",
        };
        if (collapseId) headers["apns-collapse-id"] = collapseId;
        return fetchWithTimeout(fetchFn, apnsUrl, {
          method: "POST",
          headers,
          body: apnsBodyJson,
        });
      };

      let apnsResp: Response;
      try {
        apnsResp = await sendApns();
      } catch (err) {
        const timeout = isTimeoutError(err);
        logEvent("error", "apns_request_failed", { timeout });
        return jsonResponse({ error: timeout ? "apns_timeout" : "apns_request_failed" }, timeout ? 504 : 502);
      }

      let apnsReason: string | undefined;
      if (!apnsResp.ok) {
        apnsReason = await parseApnsErrorReason(apnsResp);
        if (
          apnsResp.status === 403 &&
          (apnsReason === "ExpiredProviderToken" || apnsReason === "InvalidProviderToken")
        ) {
          apnsJwtCache.delete(`${apnsTeamId}:${apnsKeyId}`);
          logEvent("warn", "apns_jwt_evicted_retrying", { reason: apnsReason });
          try {
            apnsResp = await sendApns();
          } catch (err) {
            const timeout = isTimeoutError(err);
            logEvent("error", "apns_retry_failed", { timeout });
            return jsonResponse({ error: timeout ? "apns_timeout" : "apns_request_failed" }, timeout ? 504 : 502);
          }
          apnsReason = apnsResp.ok ? undefined : await parseApnsErrorReason(apnsResp);
        }
      }

      if (!apnsResp.ok) {
        const unregistered = apnsResp.status === 410 || apnsReason === "Unregistered";
        logEvent("warn", "apns_rejected", {
          upstream_status: apnsResp.status,
          ...(apnsReason ? { apns_reason: apnsReason } : {}),
          unregistered,
        });
        return jsonResponse(
          {
            error: "apns_rejected",
            upstream_status: apnsResp.status,
            ...(apnsReason ? { apns_reason: apnsReason } : {}),
            ...(unregistered ? { unregistered: true } : {}),
          },
          502,
        );
      }
      const apnsId = apnsResp.headers.get("apns-id") ?? undefined;
      await cancelBody(apnsResp);
      return jsonResponse({ ok: true, platform: "apns", ...(apnsId ? { apns_id: apnsId } : {}) }, 200);
    }

    if (!env.FCM_SERVICE_ACCOUNT_JSON) {
      return jsonResponse({ error: "fcm_not_configured" }, 503);
    }
    let sa: { client_email: string; private_key: string; project_id: string };
    try {
      const parsedSa = JSON.parse(env.FCM_SERVICE_ACCOUNT_JSON) as Partial<{
        client_email: unknown;
        private_key: unknown;
        project_id: unknown;
      }>;
      if (
        !parsedSa ||
        typeof parsedSa !== "object" ||
        typeof parsedSa.client_email !== "string" ||
        !parsedSa.client_email ||
        typeof parsedSa.private_key !== "string" ||
        !parsedSa.private_key ||
        typeof parsedSa.project_id !== "string" ||
        !parsedSa.project_id
      ) {
        logEvent("error", "fcm_misconfigured", { reason: "missing_service_account_fields" });
        return jsonResponse({ error: "fcm_misconfigured" }, 500);
      }
      sa = {
        client_email: parsedSa.client_email,
        private_key: parsedSa.private_key,
        project_id: parsedSa.project_id,
      };
    } catch {
      logEvent("error", "fcm_misconfigured", { reason: "invalid_service_account_json" });
      return jsonResponse({ error: "fcm_misconfigured" }, 500);
    }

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
    const fcmUrl = `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(sa.project_id)}/messages:send`;
    const fcmBodyJson = JSON.stringify({ message: fcmMessage });

    const sendFcm = async (): Promise<Response> => {
      const accessToken = await getFcmAccessToken(sa, nowSec, fetchFn);
      return fetchWithTimeout(fetchFn, fcmUrl, {
        method: "POST",
        headers: {
          authorization: `Bearer ${accessToken}`,
          "content-type": "application/json",
        },
        body: fcmBodyJson,
      });
    };

    let fcmResp: Response;
    try {
      fcmResp = await sendFcm();
    } catch (err) {
      const timeout = isTimeoutError(err);
      logEvent("error", "fcm_request_failed", { timeout });
      return jsonResponse({ error: timeout ? "fcm_timeout" : "fcm_request_failed" }, timeout ? 504 : 502);
    }

    if (fcmResp.status === 401) {
      await cancelBody(fcmResp);
      fcmAccessTokenCache.delete(sa.client_email);
      logEvent("warn", "fcm_token_evicted_retrying", {});
      try {
        fcmResp = await sendFcm();
      } catch (err) {
        const timeout = isTimeoutError(err);
        logEvent("error", "fcm_retry_failed", { timeout });
        return jsonResponse({ error: timeout ? "fcm_timeout" : "fcm_request_failed" }, timeout ? 504 : 502);
      }
    }

    if (!fcmResp.ok) {
      let fcmErrorCode: string | undefined;
      let fcmStatus: string | undefined;
      try {
        const errJson = (await fcmResp.json()) as {
          error?: {
            status?: unknown;
            details?: Array<{ errorCode?: unknown }>;
          };
        };
        if (typeof errJson.error?.status === "string") {
          fcmStatus = errJson.error.status;
        }
        if (Array.isArray(errJson.error?.details)) {
          for (const detail of errJson.error.details) {
            if (detail && typeof detail.errorCode === "string") {
              fcmErrorCode = detail.errorCode;
              break;
            }
          }
        }
      } catch {
        // ignore non-JSON upstream error body
      }
      const unregistered = fcmErrorCode === "UNREGISTERED" || (fcmResp.status === 404 && fcmStatus === "NOT_FOUND");
      logEvent("warn", "fcm_rejected", {
        upstream_status: fcmResp.status,
        ...(fcmErrorCode ? { fcm_error_code: fcmErrorCode } : {}),
        unregistered,
      });
      return jsonResponse(
        {
          error: "fcm_rejected",
          upstream_status: fcmResp.status,
          ...(fcmErrorCode ? { fcm_error_code: fcmErrorCode } : {}),
          ...(unregistered ? { unregistered: true } : {}),
        },
        502,
      );
    }
    await cancelBody(fcmResp);
    return jsonResponse({ ok: true, platform: "fcm" }, 200);
  }

  return jsonResponse({ error: "not_found" }, 404);
}

export default {
  async fetch(request: Request, env: RelayEnv): Promise<Response> {
    return handleRequest(request, env);
  },
};
