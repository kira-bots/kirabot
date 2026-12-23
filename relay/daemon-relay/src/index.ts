/**
 * Kira Bot — Zero-Knowledge Rendezvous Relay ("Kira Link", protocol `kira-link-v1`).
 *
 * Runs as a Cloudflare Worker + Hibernatable Durable Object (`DaemonRelayRoom`) with one room per `node_id`.
 * Security guarantees:
 * - Zero plaintext visibility: only forwards opaque E2EE X25519 + XChaCha20-Poly1305 envelopes.
 * - Anti-hijack node binding: daemon must sign a fresh 32-byte challenge with its Ed25519 key whose
 *   SHA-256 prefix matches `node_<16 hex>` before its WebSocket is accepted as the active node tunnel.
 * - Bounded RAM & rate limiting: rejects oversized frames (>4 MiB) and caps per-(node, device) request rate.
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
}

interface DaemonSocketAttachment {
  verified: boolean;
  nodeId: string;
  nonce?: string;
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
const MAX_ENVELOPE_BYTES = 4 * 1024 * 1024;
const MAX_CLOCK_SKEW_SECS = 120;
const DEFAULT_RATE_LIMIT_PER_MIN = 120;
const DEFAULT_RELAY_TIMEOUT_MS = 35_000;

export function hexToBytes(hex: string): Uint8Array {
  const clean = hex.trim().toLowerCase();
  if (clean.length % 2 !== 0) throw new Error("odd hex length");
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
  if (!NODE_ID_RE.test(expectedNodeId) || frame.nodeId !== expectedNodeId) {
    return { ok: false, reason: "node_id_mismatch" };
  }
  if (!HEX_64_RE.test(frame.hostPubkeyHex.toLowerCase())) {
    return { ok: false, reason: "invalid_pubkey" };
  }
  if (!HEX_128_RE.test(frame.signatureHex.toLowerCase())) {
    return { ok: false, reason: "invalid_signature_format" };
  }
  if (frame.nonce !== expectedNonce) {
    return { ok: false, reason: "nonce_mismatch" };
  }
  if (Math.abs(nowSecs - frame.timestampSecs) > MAX_CLOCK_SKEW_SECS) {
    return { ok: false, reason: "timestamp_skew" };
  }
  const derived = await deriveNodeIdFromPubkey(frame.hostPubkeyHex);
  if (derived !== expectedNodeId) {
    return { ok: false, reason: "pubkey_node_id_mismatch" };
  }
  const canonical = new TextEncoder().encode(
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
  } catch (err) {
    return { ok: false, reason: `verify_error:${String(err)}` };
  }
}

export class SlidingWindowLimiter {
  private readonly buckets = new Map<string, number[]>();

  allow(key: string, nowSec: number, limitPerMin: number): boolean {
    const cutoff = nowSec - 60;
    const recent = (this.buckets.get(key) ?? []).filter((t) => t > cutoff);
    if (recent.length >= limitPerMin) {
      this.buckets.set(key, recent);
      return false;
    }
    recent.push(nowSec);
    this.buckets.set(key, recent);
    if (this.buckets.size > 4096) {
      const oldest = this.buckets.keys().next().value;
      if (oldest !== undefined) this.buckets.delete(oldest);
    }
    return true;
  }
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
  if (!raw || typeof raw !== "object") return null;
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
    !Number.isFinite(timestampSecs) ||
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
  resolve: (resp: RelayDaemonResponseFrame) => void;
  reject: (err: Error) => void;
  timer: ReturnType<typeof setTimeout>;
}

/**
 * Per-`node_id` Hibernatable Durable Object room binding a verified `kira-daemon` outbound WebSocket
 * and forwarding opaque E2EE client envelopes with zero plaintext access.
 */
export class DaemonRelayRoom {
  private readonly pendingChallenges = new Map<WebSocket, { nodeId: string; nonce: string }>();
  private readonly verifiedSockets = new Set<WebSocket>();
  private readonly pendingRequests = new Map<string, PendingRelayRequest>();
  private readonly limiter = new SlidingWindowLimiter();
  private readonly state: DurableObjectStateLike;
  private readonly env: Partial<DaemonRelayEnv>;

  constructor(state: DurableObjectStateLike, env: Partial<DaemonRelayEnv>) {
    this.state = state;
    this.env = env;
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

  private isVerifiedSocket(ws: WebSocket): boolean {
    return this.verifiedSockets.has(ws) || this.readAttachment(ws)?.verified === true;
  }

  private activeDaemonSocket(): WebSocket | null {
    if (this.state.getWebSockets) {
      const all = this.state.getWebSockets();
      for (let i = all.length - 1; i >= 0; i--) {
        if (this.isVerifiedSocket(all[i])) return all[i];
      }
    }
    let last: WebSocket | null = null;
    for (const ws of this.verifiedSockets) {
      last = ws;
    }
    return last;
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

    if (kind === "node" && request.headers.get("upgrade")?.toLowerCase() === "websocket") {
      const pair = new (globalThis as unknown as { WebSocketPair: new () => { 0: WebSocket; 1: WebSocket } }).WebSocketPair();
      const clientWs = pair[0];
      const serverWs = pair[1];
      if (this.state.acceptWebSocket) {
        this.state.acceptWebSocket(serverWs, ["pending", nodeId]);
      } else {
        (serverWs as unknown as { accept?: () => void }).accept?.();
      }
      const nonce = randomHex(32);
      this.pendingChallenges.set(serverWs, { nodeId, nonce });
      this.writeAttachment(serverWs, { verified: false, nodeId, nonce });
      serverWs.send(JSON.stringify({ type: "challenge", nodeId, nonce }));
      return new Response(null, { status: 101, webSocket: clientWs } as ResponseInit & { webSocket: WebSocket });
    }

    if (kind === "relay" && request.method === "POST") {
      const daemonWs = this.activeDaemonSocket();
      if (!daemonWs) {
        return jsonResponse({ error: "daemon_offline", nodeId }, 503);
      }
      const rawText = await request.text();
      if (rawText.length > MAX_ENVELOPE_BYTES) {
        return jsonResponse({ error: "payload_too_large" }, 413);
      }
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
      const nowSec = Math.floor(Date.now() / 1000);
      const limit = Number(this.env.RATE_LIMIT_MAX_PER_MIN ?? DEFAULT_RATE_LIMIT_PER_MIN);
      if (!this.limiter.allow(`${nodeId}:${envPayload.deviceId}`, nowSec, limit)) {
        return jsonResponse({ error: "rate_limited" }, 429);
      }
      const timeoutMs = Number(this.env.RELAY_TIMEOUT_MS ?? DEFAULT_RELAY_TIMEOUT_MS);
      try {
        const resp = await this.forwardToDaemon(daemonWs, envPayload, timeoutMs);
        return jsonResponse(resp, 200);
      } catch (err) {
        const msg = err instanceof Error ? err.message : String(err);
        const status = msg === "relay_timeout" ? 504 : 502;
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
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pendingRequests.delete(envelope.reqId);
        reject(new Error("relay_timeout"));
      }, timeoutMs);
      this.pendingRequests.set(envelope.reqId, { resolve, reject, timer });
      try {
        daemonWs.send(JSON.stringify({ type: "relay_req", ...envelope }));
      } catch (err) {
        clearTimeout(timer);
        this.pendingRequests.delete(envelope.reqId);
        reject(new Error(`daemon_send_failed:${String(err)}`));
      }
    });
  }

  async webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
    const text = typeof message === "string" ? message : new TextDecoder().decode(message);
    if (text.length > MAX_ENVELOPE_BYTES) {
      ws.close(1009, "frame too large");
      return;
    }
    let msg: Record<string, unknown>;
    try {
      msg = JSON.parse(text) as Record<string, unknown>;
    } catch {
      ws.send(JSON.stringify({ type: "error", code: "invalid_json" }));
      return;
    }
    const kind = msg.type;
    if (kind === "ping") {
      ws.send(JSON.stringify({ type: "pong", ts: Date.now() }));
      return;
    }
    if (kind === "register") {
      const att = this.readAttachment(ws);
      const challenge =
        this.pendingChallenges.get(ws) ??
        (att && !att.verified && att.nonce ? { nodeId: att.nodeId, nonce: att.nonce } : undefined);
      if (!challenge) {
        ws.close(1008, "unexpected_register");
        return;
      }
      const check = await verifyDaemonRegisterProof(
        msg as unknown as RelayRegisterFrame,
        challenge.nodeId,
        challenge.nonce,
      );
      if (!check.ok) {
        ws.send(JSON.stringify({ type: "error", code: check.reason ?? "auth_failed" }));
        ws.close(1008, check.reason ?? "auth_failed");
        this.pendingChallenges.delete(ws);
        return;
      }
      this.pendingChallenges.delete(ws);
      // Replace any stale daemon socket on this node_id cleanly (including sockets surviving hibernation).
      const existing = new Set<WebSocket>(this.verifiedSockets);
      for (const s of this.state.getWebSockets?.() ?? []) {
        if (this.isVerifiedSocket(s)) existing.add(s);
      }
      for (const old of existing) {
        if (old !== ws) {
          this.writeAttachment(old, { verified: false, nodeId: challenge.nodeId });
          try {
            old.close(1000, "replaced_by_new_connection");
          } catch {}
        }
      }
      this.verifiedSockets.clear();
      this.verifiedSockets.add(ws);
      this.writeAttachment(ws, { verified: true, nodeId: challenge.nodeId });
      ws.send(JSON.stringify({ type: "registered", nodeId: challenge.nodeId, protocol: "kira-link-v1" }));
      return;
    }

    if (kind === "relay_resp" && this.isVerifiedSocket(ws)) {
      const reqId = typeof msg.reqId === "string" ? msg.reqId : "";
      const pending = this.pendingRequests.get(reqId);
      if (pending) {
        clearTimeout(pending.timer);
        this.pendingRequests.delete(reqId);
        pending.resolve(msg as unknown as RelayDaemonResponseFrame);
      }
    }
  }

  webSocketClose(ws: WebSocket): void {
    this.pendingChallenges.delete(ws);
    this.verifiedSockets.delete(ws);
    const att = this.readAttachment(ws);
    if (att) {
      this.writeAttachment(ws, { verified: false, nodeId: att.nodeId });
    }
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
      const roomId = env.DAEMON_RELAY_ROOM.idFromName(nodeId);
      return env.DAEMON_RELAY_ROOM.get(roomId).fetch(request);
    }
    return jsonResponse({ error: "not_found" }, 404);
  },
};
