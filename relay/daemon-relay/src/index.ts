/**
 * Kira Bot — Zero-Knowledge Rendezvous Relay ("Kira Link", protocol `kira-link-v1`).
 *
 * Runs as a Cloudflare Worker + Hibernatable Durable Object (`DaemonRelayRoom`) with one room per `node_id`.
 * Security guarantees:
 * - Zero plaintext visibility: only forwards opaque E2EE X25519 + XChaCha20-Poly1305 envelopes.
 * - Anti-hijack node binding: daemon must sign a fresh 32-byte challenge with its Ed25519 key whose
 *   SHA-256 prefix matches `node_<16 hex>` before its WebSocket is accepted as the active node tunnel.
 * - Bounded RAM & rate limiting: rejects oversized frames (>4 MiB UTF-8) and caps per-device, per-node,
 *   per-IP request rates, pending unverified sockets, and concurrent in-flight requests.
 */

export interface DaemonRelayEnv {
  DAEMON_RELAY_ROOM: DurableObjectNamespaceLike;
  RATE_LIMIT_MAX_PER_MIN?: string;
  RELAY_TIMEOUT_MS?: string;
}

export interface DurableObjectNamespaceLike {
  idFromName(name: string): unknown;
  get(id: unknown): { fetch(request: Request): Promise<Response> };
}

export interface DurableObjectStateLike {
  acceptWebSocket?(ws: WebSocket, tags?: string[]): void;
  getWebSockets?(tag?: string): WebSocket[];
  setWebSocketAutoResponse?(pair: unknown): void;
}

interface DaemonSocketAttachment {
  verified: boolean;
  nodeId: string;
  nonce?: string;
  issuedAt?: number;
}

type HibernatableWebSocket = WebSocket & {
  serializeAttachment?(attachment: unknown): void;
  deserializeAttachment?(): unknown;
};

export interface RelayRegisterFrame {
  type: "register";
  nodeId: string;
  hostPubkeyHex: string;
  nonce: string;
  timestampSecs: number;
  signatureHex: string;
}

export interface RelayClientEnvelope {
  reqId: string;
  nodeId: string;
  deviceId: string;
  devicePubkeyHex: string;
  timestampSecs: number;
  ephPubHex: string;
  sealedB64: string;
  signatureHex: string;
}

export interface RelayDaemonResponseFrame {
  type: "relay_resp";
  reqId: string;
  nodeId: string;
  sealedB64: string;
  signatureHex: string;
  error?: string;
}

const NODE_ID_RE = /^node_[0-9a-f]{16}$/;
const HEX_64_RE = /^[0-9a-f]{64}$/;
const HEX_128_RE = /^[0-9a-f]{128}$/;
const HEX_RE = /^[0-9a-f]*$/i;
const MAX_ENVELOPE_BYTES = 4 * 1024 * 1024;
const MAX_CLOCK_SKEW_SECS = 120;
const CHALLENGE_TTL_MS = 15_000;
const MAX_PENDING_SOCKETS = 4;
const MAX_PENDING_REQUESTS = 64;
const DEFAULT_RATE_LIMIT_PER_MIN = 120;
const DEFAULT_RELAY_TIMEOUT_MS = 35_000;

const UTF8_ENCODER = new TextEncoder();

function logEvent(
  level: "warn" | "error",
  event: string,
  details: Record<string, string | number | boolean>,
): void {
  const entry = JSON.stringify({
    ts: new Date().toISOString(),
    component: "daemon-relay",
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
  const n = Number(raw);
  if (!Number.isFinite(n) || n <= 0) return fallback;
  const floored = Math.floor(n);
  return floored > 0 ? floored : fallback;
}

function utf8ByteLength(text: string): number {
  return UTF8_ENCODER.encode(text).byteLength;
}

function getClientIp(request: Request): string | null {
  const ip = request.headers.get("cf-connecting-ip")?.trim();
  return ip ? ip : null;
}

export function hexToBytes(hex: string): Uint8Array {
  if (typeof hex !== "string") throw new Error("invalid hex input");
  const clean = hex.trim().toLowerCase();
  if (clean.length % 2 !== 0) throw new Error("odd hex length");
  if (!HEX_RE.test(clean)) throw new Error("invalid hex characters");
  const out = new Uint8Array(clean.length / 2);
  for (let i = 0; i < out.length; i++) {
    out[i] = parseInt(clean.slice(i * 2, i * 2 + 2), 16);
  }
  return out;
}

export function bytesToHex(bytes: Uint8Array): string {
  let out = "";
  for (let i = 0; i < bytes.length; i++) {
    out += bytes[i].toString(16).padStart(2, "0");
  }
  return out;
}

export function randomHex(byteLen: number): string {
  const buf = new Uint8Array(byteLen);
  crypto.getRandomValues(buf);
  return bytesToHex(buf);
}

/** Computes canonical `node_<16 hex>` from 32-byte Ed25519 host public key. */
export async function deriveNodeIdFromPubkey(hostPubkeyHex: string): Promise<string> {
  const pkBytes = hexToBytes(hostPubkeyHex);
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", pkBytes));
  return `node_${bytesToHex(digest).slice(0, 16)}`;
}

/** Verifies Ed25519 daemon bind challenge signature using WebCrypto (supported in Cloudflare Workers & Node 20+). */
export async function verifyDaemonRegisterProof(
  frame: RelayRegisterFrame,
  expectedNodeId: string,
  expectedNonce: string,
  nowSecs: number = Math.floor(Date.now() / 1000),
): Promise<{ ok: boolean; reason?: string }> {
  if (!frame || typeof frame !== "object") {
    return { ok: false, reason: "invalid_frame" };
  }
  if (
    typeof expectedNodeId !== "string" ||
    !NODE_ID_RE.test(expectedNodeId) ||
    typeof frame.nodeId !== "string" ||
    frame.nodeId !== expectedNodeId
  ) {
    return { ok: false, reason: "node_id_mismatch" };
  }
  if (typeof frame.hostPubkeyHex !== "string" || !HEX_64_RE.test(frame.hostPubkeyHex.toLowerCase())) {
    return { ok: false, reason: "invalid_pubkey" };
  }
  if (typeof frame.signatureHex !== "string" || !HEX_128_RE.test(frame.signatureHex.toLowerCase())) {
    return { ok: false, reason: "invalid_signature_format" };
  }
  if (typeof frame.nonce !== "string" || frame.nonce !== expectedNonce) {
    return { ok: false, reason: "nonce_mismatch" };
  }
  if (
    typeof frame.timestampSecs !== "number" ||
    !Number.isSafeInteger(frame.timestampSecs) ||
    !Number.isFinite(nowSecs) ||
    Math.abs(nowSecs - frame.timestampSecs) > MAX_CLOCK_SKEW_SECS
  ) {
    return { ok: false, reason: "timestamp_skew" };
  }
  const derived = await deriveNodeIdFromPubkey(frame.hostPubkeyHex);
  if (derived !== expectedNodeId) {
    return { ok: false, reason: "pubkey_node_id_mismatch" };
  }
  const canonical = UTF8_ENCODER.encode(
    `kira-relay-bind-v1\n${frame.nodeId}\n${frame.nonce}\n${frame.timestampSecs}`,
  );
  try {
    const key = await crypto.subtle.importKey(
      "raw",
      hexToBytes(frame.hostPubkeyHex),
      { name: "Ed25519" },
      false,
      ["verify"],
    );
    const valid = await crypto.subtle.verify(
      "Ed25519",
      key,
      hexToBytes(frame.signatureHex),
      canonical,
    );
    return valid ? { ok: true } : { ok: false, reason: "invalid_signature" };
  } catch {
    return { ok: false, reason: "verify_error" };
  }
}

export class SlidingWindowLimiter {
  private readonly buckets = new Map<string, number[]>();
  private readonly maxBuckets: number;

  constructor(maxBuckets: number = 4096) {
    this.maxBuckets = Number.isFinite(maxBuckets) && maxBuckets > 0 ? Math.floor(maxBuckets) : 4096;
  }

  allow(key: string, nowSec: number, limitPerMin: number): boolean {
    const effectiveLimit = Number.isFinite(limitPerMin) && limitPerMin > 0 ? Math.floor(limitPerMin) : 1;
    const cutoff = nowSec - 60;
    const existing = this.buckets.get(key);
    const recent = existing ? existing.filter((t) => t > cutoff) : [];
    if (recent.length >= effectiveLimit) {
      this.buckets.delete(key);
      this.buckets.set(key, recent);
      return false;
    }
    recent.push(nowSec);
    this.buckets.delete(key);
    this.buckets.set(key, recent);
    if (this.buckets.size > this.maxBuckets) {
      for (const [k, timestamps] of this.buckets) {
        const active = timestamps.filter((t) => t > cutoff);
        if (active.length === 0) {
          this.buckets.delete(k);
        } else if (active.length !== timestamps.length) {
          this.buckets.set(k, active);
        }
      }
      while (this.buckets.size > this.maxBuckets) {
        const oldest = this.buckets.keys().next().value;
        if (oldest === undefined) break;
        this.buckets.delete(oldest);
      }
    }
    return true;
  }
}

async function readBoundedText(
  request: Request,
  maxBytes: number,
): Promise<{ ok: true; text: string } | { ok: false; status: 413 }> {
  const contentLengthHeader = request.headers.get("content-length");
  if (contentLengthHeader !== null) {
    const declaredBytes = Number(contentLengthHeader);
    if (Number.isFinite(declaredBytes) && declaredBytes > maxBytes) {
      return { ok: false, status: 413 };
    }
  }
  const body = request.body;
  if (!body) {
    return { ok: true, text: "" };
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
      if (totalBytes > maxBytes) {
        try {
          await reader.cancel();
        } catch {}
        return { ok: false, status: 413 };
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
  return { ok: true, text: new TextDecoder().decode(combined) };
}

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
    },
  });
}

export function validateClientEnvelope(raw: unknown, expectedNodeId: string): RelayClientEnvelope | null {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
  const obj = raw as Record<string, unknown>;
  const reqId = typeof obj.reqId === "string" ? obj.reqId.trim() : "";
  const nodeId = typeof obj.nodeId === "string" ? obj.nodeId.trim() : "";
  const deviceId = typeof obj.deviceId === "string" ? obj.deviceId.trim() : "";
  const devicePubkeyHex = typeof obj.devicePubkeyHex === "string" ? obj.devicePubkeyHex.trim().toLowerCase() : "";
  const timestampSecs = typeof obj.timestampSecs === "number" ? obj.timestampSecs : NaN;
  const ephPubHex = typeof obj.ephPubHex === "string" ? obj.ephPubHex.trim().toLowerCase() : "";
  const sealedB64 = typeof obj.sealedB64 === "string" ? obj.sealedB64.trim() : "";
  const signatureHex = typeof obj.signatureHex === "string" ? obj.signatureHex.trim().toLowerCase() : "";
  if (
    !reqId ||
    reqId.length > 96 ||
    nodeId !== expectedNodeId ||
    !deviceId ||
    deviceId.length > 96 ||
    !HEX_64_RE.test(devicePubkeyHex) ||
    !Number.isSafeInteger(timestampSecs) ||
    !HEX_64_RE.test(ephPubHex) ||
    !sealedB64 ||
    !HEX_128_RE.test(signatureHex)
  ) {
    return null;
  }
  return {
    reqId,
    nodeId,
    deviceId,
    devicePubkeyHex,
    timestampSecs,
    ephPubHex,
    sealedB64,
    signatureHex,
  };
}

interface PendingRelayRequest {
  daemonWs: WebSocket;
  resolve: (resp: RelayDaemonResponseFrame) => void;
  reject: (err: Error) => void;
  timer: ReturnType<typeof setTimeout>;
}

/**
 * Per-`node_id` Hibernatable Durable Object room binding a verified `kira-daemon` outbound WebSocket
 * and forwarding opaque E2EE client envelopes with zero plaintext access.
 */
export class DaemonRelayRoom {
  private readonly pendingChallenges = new Map<WebSocket, { nodeId: string; nonce: string; issuedAt: number }>();
  private readonly verifiedSockets = new Set<WebSocket>();
  private readonly verifiedNodeIds = new Map<WebSocket, string>();
  private readonly closedSockets = new WeakSet<WebSocket>();
  private readonly pendingRequests = new Map<string, PendingRelayRequest>();
  private readonly limiter = new SlidingWindowLimiter();
  private readonly state: DurableObjectStateLike;
  private readonly env: Partial<DaemonRelayEnv>;

  constructor(state: DurableObjectStateLike, env: Partial<DaemonRelayEnv>) {
    this.state = state;
    this.env = env;

    if (typeof this.state.setWebSocketAutoResponse === "function") {
      const PairCtor = (
        globalThis as unknown as {
          WebSocketRequestResponsePair?: new (req: string, resp: string) => unknown;
        }
      ).WebSocketRequestResponsePair;
      if (typeof PairCtor === "function") {
        try {
          this.state.setWebSocketAutoResponse(
            new PairCtor(JSON.stringify({ type: "ping" }), JSON.stringify({ type: "pong" })),
          );
        } catch {
          // Graceful fallback for mock states or non-Cloudflare runtimes.
        }
      }
    }
  }

  private readAttachment(ws: WebSocket): DaemonSocketAttachment | null {
    try {
      const raw = (ws as HibernatableWebSocket).deserializeAttachment?.();
      if (!raw || typeof raw !== "object") return null;
      const att = raw as Partial<DaemonSocketAttachment>;
      if (typeof att.nodeId !== "string") return null;
      return {
        verified: Boolean(att.verified),
        nodeId: att.nodeId,
        nonce: typeof att.nonce === "string" ? att.nonce : undefined,
        issuedAt: typeof att.issuedAt === "number" && Number.isFinite(att.issuedAt) ? att.issuedAt : undefined,
      };
    } catch {
      return null;
    }
  }

  private writeAttachment(ws: WebSocket, att: DaemonSocketAttachment): void {
    try {
      (ws as HibernatableWebSocket).serializeAttachment?.(att);
    } catch {}
  }

  private safeSend(ws: WebSocket, payload: string): boolean {
    try {
      ws.send(payload);
      return true;
    } catch {
      this.webSocketClose(ws);
      return false;
    }
  }

  private isVerifiedSocket(ws: WebSocket): boolean {
    if (this.closedSockets.has(ws)) return false;
    return this.verifiedSockets.has(ws) || this.readAttachment(ws)?.verified === true;
  }

  private activeDaemonSocket(): WebSocket | null {
    if (this.state.getWebSockets) {
      const all = this.state.getWebSockets();
      for (let i = all.length - 1; i >= 0; i--) {
        if (this.isVerifiedSocket(all[i])) return all[i];
      }
      return null;
    }
    let last: WebSocket | null = null;
    for (const ws of this.verifiedSockets) {
      if (!this.closedSockets.has(ws)) last = ws;
    }
    return last;
  }

  private rejectPendingForSocket(ws: WebSocket, reason = "daemon_disconnected"): void {
    for (const [reqId, pending] of this.pendingRequests) {
      if (pending.daemonWs === ws) {
        clearTimeout(pending.timer);
        this.pendingRequests.delete(reqId);
        pending.reject(new Error(reason));
      }
    }
  }

  private evictExcessPendingSockets(nodeId: string): void {
    const pendingList: WebSocket[] = [];
    const seen = new Set<WebSocket>();
    for (const ws of this.pendingChallenges.keys()) {
      pendingList.push(ws);
      seen.add(ws);
    }
    for (const ws of this.state.getWebSockets?.() ?? []) {
      if (!seen.has(ws) && !this.isVerifiedSocket(ws)) {
        pendingList.push(ws);
        seen.add(ws);
      }
    }
    while (pendingList.length >= MAX_PENDING_SOCKETS) {
      const oldest = pendingList.shift();
      if (!oldest) break;
      this.closedSockets.add(oldest);
      this.pendingChallenges.delete(oldest);
      this.writeAttachment(oldest, { verified: false, nodeId });
      try {
        oldest.close(1008, "too_many_pending_connections");
      } catch {}
      logEvent("warn", "evicted_pending_socket", { nodeId });
    }
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const parts = url.pathname.split("/").filter(Boolean);
    if (parts.length < 3 || parts[0] !== "v1") {
      return jsonResponse({ error: "not_found" }, 404);
    }
    const kind = parts[1];
    const nodeId = parts[2];
    if (!NODE_ID_RE.test(nodeId)) {
      return jsonResponse({ error: "invalid_node_id" }, 400);
    }

    if (kind === "status" && request.method === "GET") {
      return jsonResponse({ nodeId, online: this.activeDaemonSocket() !== null });
    }

    if (kind === "node") {
      if (request.headers.has("origin")) {
        logEvent("warn", "origin_rejected", { nodeId });
        return jsonResponse({ error: "origin_not_allowed" }, 403);
      }
      if (request.headers.get("upgrade")?.toLowerCase() !== "websocket") {
        return jsonResponse({ error: "method_not_allowed" }, 405);
      }
      const clientIp = getClientIp(request);
      if (clientIp) {
        const nowSec = Math.floor(Date.now() / 1000);
        const limit = parsePositiveIntEnv(this.env.RATE_LIMIT_MAX_PER_MIN, DEFAULT_RATE_LIMIT_PER_MIN);
        if (!this.limiter.allow(`ws_ip:${clientIp}`, nowSec, limit)) {
          return jsonResponse({ error: "rate_limited" }, 429);
        }
      }
      this.evictExcessPendingSockets(nodeId);
      const pair = new (globalThis as unknown as { WebSocketPair: new () => { 0: WebSocket; 1: WebSocket } }).WebSocketPair();
      const clientWs = pair[0];
      const serverWs = pair[1];
      if (this.state.acceptWebSocket) {
        this.state.acceptWebSocket(serverWs, ["pending", nodeId]);
      } else {
        (serverWs as unknown as { accept?: () => void }).accept?.();
      }
      const nonce = randomHex(32);
      const issuedAt = Date.now();
      this.pendingChallenges.set(serverWs, { nodeId, nonce, issuedAt });
      this.writeAttachment(serverWs, { verified: false, nodeId, nonce, issuedAt });
      this.safeSend(serverWs, JSON.stringify({ type: "challenge", nodeId, nonce }));
      return new Response(null, { status: 101, webSocket: clientWs } as ResponseInit & { webSocket: WebSocket });
    }

    if (kind === "relay" && request.method === "POST") {
      const nowSec = Math.floor(Date.now() / 1000);
      const limit = parsePositiveIntEnv(this.env.RATE_LIMIT_MAX_PER_MIN, DEFAULT_RATE_LIMIT_PER_MIN);
      const aggregateLimit = limit * 2;
      const clientIp = getClientIp(request);
      if (clientIp && !this.limiter.allow(`ip:${clientIp}`, nowSec, aggregateLimit)) {
        return jsonResponse({ error: "rate_limited" }, 429);
      }

      const daemonWs = this.activeDaemonSocket();
      if (!daemonWs) {
        return jsonResponse({ error: "daemon_offline", nodeId }, 503);
      }

      const bodyResult = await readBoundedText(request, MAX_ENVELOPE_BYTES);
      if (!bodyResult.ok) {
        return jsonResponse({ error: "payload_too_large" }, 413);
      }
      const rawText = bodyResult.text;
      let parsed: unknown;
      try {
        parsed = JSON.parse(rawText);
      } catch {
        return jsonResponse({ error: "invalid_json" }, 400);
      }
      const envPayload = validateClientEnvelope(parsed, nodeId);
      if (!envPayload) {
        return jsonResponse({ error: "invalid_envelope" }, 400);
      }
      if (Math.abs(nowSec - envPayload.timestampSecs) > MAX_CLOCK_SKEW_SECS) {
        return jsonResponse({ error: "timestamp_skew" }, 400);
      }

      if (!this.limiter.allow(`node:${nodeId}`, nowSec, aggregateLimit)) {
        return jsonResponse({ error: "rate_limited" }, 429);
      }
      if (!this.limiter.allow(`dev:${nodeId}:${envPayload.deviceId}`, nowSec, limit)) {
        return jsonResponse({ error: "rate_limited" }, 429);
      }

      if (this.pendingRequests.has(envPayload.reqId)) {
        logEvent("warn", "duplicate_req_id", { nodeId });
        return jsonResponse({ error: "duplicate_req_id", nodeId }, 409);
      }
      if (this.pendingRequests.size >= MAX_PENDING_REQUESTS) {
        logEvent("warn", "pending_limit_exceeded", { nodeId, pendingCount: this.pendingRequests.size });
        return jsonResponse({ error: "too_many_pending_requests", nodeId }, 503);
      }

      const timeoutMs = parsePositiveIntEnv(this.env.RELAY_TIMEOUT_MS, DEFAULT_RELAY_TIMEOUT_MS);
      try {
        const resp = await this.forwardToDaemon(daemonWs, envPayload, timeoutMs);
        return jsonResponse(resp, 200);
      } catch (err) {
        const msg = err instanceof Error ? err.message : "relay_error";
        const status =
          msg === "duplicate_req_id"
            ? 409
            : msg === "too_many_pending_requests"
              ? 503
              : msg === "relay_timeout"
                ? 504
                : 502;
        logEvent("warn", "relay_forward_failed", { nodeId, reason: msg, status });
        return jsonResponse({ error: msg, nodeId }, status);
      }
    }

    return jsonResponse({ error: "method_not_allowed" }, 405);
  }

  private forwardToDaemon(
    daemonWs: WebSocket,
    envelope: RelayClientEnvelope,
    timeoutMs: number,
  ): Promise<RelayDaemonResponseFrame> {
    if (this.pendingRequests.has(envelope.reqId)) {
      return Promise.reject(new Error("duplicate_req_id"));
    }
    if (this.pendingRequests.size >= MAX_PENDING_REQUESTS) {
      return Promise.reject(new Error("too_many_pending_requests"));
    }
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingRequests.delete(envelope.reqId);
        reject(new Error("relay_timeout"));
      }, timeoutMs);
      this.pendingRequests.set(envelope.reqId, { daemonWs, resolve, reject, timer });
      try {
        daemonWs.send(JSON.stringify({ type: "relay_req", ...envelope }));
      } catch {
        clearTimeout(timer);
        this.pendingRequests.delete(envelope.reqId);
        this.webSocketClose(daemonWs);
        reject(new Error("daemon_send_failed"));
      }
    });
  }

  async webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
    if (typeof message !== "string") {
      if (message.byteLength > MAX_ENVELOPE_BYTES) {
        ws.close(1009, "frame too large");
        return;
      }
    }
    const text = typeof message === "string" ? message : new TextDecoder().decode(message);
    if (typeof message === "string" && utf8ByteLength(text) > MAX_ENVELOPE_BYTES) {
      ws.close(1009, "frame too large");
      return;
    }
    let parsed: unknown;
    try {
      parsed = JSON.parse(text);
    } catch {
      this.safeSend(ws, JSON.stringify({ type: "error", code: "invalid_json" }));
      return;
    }
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      this.safeSend(ws, JSON.stringify({ type: "error", code: "invalid_frame" }));
      return;
    }
    const msg = parsed as Record<string, unknown>;
    const kind = msg.type;
    if (kind === "ping") {
      if (!this.isVerifiedSocket(ws)) {
        return;
      }
      this.safeSend(ws, JSON.stringify({ type: "pong", ts: Date.now() }));
      return;
    }
    if (kind === "register") {
      const att = this.readAttachment(ws);
      const challenge =
        this.pendingChallenges.get(ws) ??
        (att && !att.verified && att.nonce
          ? { nodeId: att.nodeId, nonce: att.nonce, issuedAt: att.issuedAt }
          : undefined);
      if (!challenge) {
        try {
          ws.close(1008, "unexpected_register");
        } catch {}
        return;
      }
      // Consume single-use challenge before awaiting async signature verification so concurrent
      // or replayed register frames on the same socket are rejected immediately.
      this.pendingChallenges.delete(ws);
      this.writeAttachment(ws, { verified: false, nodeId: challenge.nodeId });

      if (challenge.issuedAt !== undefined && Math.abs(Date.now() - challenge.issuedAt) > CHALLENGE_TTL_MS) {
        logEvent("warn", "challenge_expired", { nodeId: challenge.nodeId });
        this.safeSend(ws, JSON.stringify({ type: "error", code: "challenge_expired" }));
        try {
          ws.close(1008, "challenge_expired");
        } catch {}
        return;
      }
      const check = await verifyDaemonRegisterProof(
        msg as unknown as RelayRegisterFrame,
        challenge.nodeId,
        challenge.nonce,
      );
      if (!check.ok) {
        const reason = check.reason ?? "auth_failed";
        logEvent("warn", "register_rejected", { nodeId: challenge.nodeId, reason });
        this.safeSend(ws, JSON.stringify({ type: "error", code: reason }));
        try {
          ws.close(1008, reason);
        } catch {}
        return;
      }
      // Verify socket remained open while awaiting Ed25519 verification before replacing active daemon.
      const stillLive =
        !this.closedSockets.has(ws) &&
        (!this.state.getWebSockets || this.state.getWebSockets().includes(ws));
      if (!stillLive) {
        logEvent("warn", "register_socket_closed_during_verify", { nodeId: challenge.nodeId });
        return;
      }
      // Replace any stale daemon socket on this node_id cleanly (including sockets surviving hibernation).
      const existing = new Set<WebSocket>(this.verifiedSockets);
      for (const s of this.state.getWebSockets?.() ?? []) {
        if (this.isVerifiedSocket(s)) existing.add(s);
      }
      for (const old of existing) {
        if (old !== ws) {
          this.closedSockets.add(old);
          this.rejectPendingForSocket(old, "daemon_disconnected");
          this.verifiedNodeIds.delete(old);
          this.writeAttachment(old, { verified: false, nodeId: challenge.nodeId });
          try {
            old.close(1000, "replaced_by_new_connection");
          } catch {}
        }
      }
      this.verifiedSockets.clear();
      this.verifiedSockets.add(ws);
      this.verifiedNodeIds.set(ws, challenge.nodeId);
      this.writeAttachment(ws, { verified: true, nodeId: challenge.nodeId });
      this.safeSend(ws, JSON.stringify({ type: "registered", nodeId: challenge.nodeId, protocol: "kira-link-v1" }));
      return;
    }

    if (kind === "relay_resp" && this.isVerifiedSocket(ws)) {
      const att = this.readAttachment(ws);
      const expectedNodeId = att?.nodeId ?? this.verifiedNodeIds.get(ws);
      if (!expectedNodeId) {
        return;
      }
      const reqId = typeof msg.reqId === "string" ? msg.reqId : "";
      const respNodeId = typeof msg.nodeId === "string" ? msg.nodeId : "";
      const hasSealed = typeof msg.sealedB64 === "string" && msg.sealedB64.length > 0;
      const hasError = typeof msg.error === "string" && msg.error.length > 0;
      if (!reqId || reqId.length > 96 || respNodeId !== expectedNodeId || (!hasSealed && !hasError)) {
        logEvent("warn", "invalid_relay_resp", { nodeId: expectedNodeId });
        return;
      }
      const pending = this.pendingRequests.get(reqId);
      if (pending && pending.daemonWs === ws) {
        clearTimeout(pending.timer);
        this.pendingRequests.delete(reqId);
        const sanitized: RelayDaemonResponseFrame = {
          type: "relay_resp",
          reqId,
          nodeId: expectedNodeId,
          sealedB64: typeof msg.sealedB64 === "string" ? msg.sealedB64 : "",
          signatureHex: typeof msg.signatureHex === "string" ? msg.signatureHex : "",
          ...(hasError ? { error: (msg.error as string).slice(0, 256) } : {}),
        };
        pending.resolve(sanitized);
      }
    }
  }

  webSocketClose(ws: WebSocket): void {
    this.closedSockets.add(ws);
    this.pendingChallenges.delete(ws);
    this.verifiedSockets.delete(ws);
    this.verifiedNodeIds.delete(ws);
    const att = this.readAttachment(ws);
    if (att) {
      this.writeAttachment(ws, { verified: false, nodeId: att.nodeId });
    }
    this.rejectPendingForSocket(ws, "daemon_disconnected");
    if (this.activeDaemonSocket() === null) {
      for (const [reqId, p] of this.pendingRequests) {
        clearTimeout(p.timer);
        p.reject(new Error("daemon_disconnected"));
        this.pendingRequests.delete(reqId);
      }
    }
  }

  webSocketError(ws: WebSocket): void {
    this.webSocketClose(ws);
  }
}

export default {
  async fetch(request: Request, env: DaemonRelayEnv): Promise<Response> {
    const url = new URL(request.url);
    if (url.pathname === "/health" && request.method === "GET") {
      return jsonResponse({ status: "ok", protocol: "kira-link-v1" });
    }
    const parts = url.pathname.split("/").filter(Boolean);
    if (parts.length === 3 && parts[0] === "v1" && ["node", "relay", "status"].includes(parts[1])) {
      const nodeId = parts[2];
      if (!NODE_ID_RE.test(nodeId)) {
        return jsonResponse({ error: "invalid_node_id" }, 400);
      }
      if (parts[1] === "node" && request.headers.has("origin")) {
        return jsonResponse({ error: "origin_not_allowed" }, 403);
      }
      const roomId = env.DAEMON_RELAY_ROOM.idFromName(nodeId);
      return env.DAEMON_RELAY_ROOM.get(roomId).fetch(request);
    }
    return jsonResponse({ error: "not_found" }, 404);
  },
};
