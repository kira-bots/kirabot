import test from "node:test";
import assert from "node:assert/strict";
import {
  bytesToHex,
  DaemonRelayRoom,
  deriveNodeIdFromPubkey,
  hexToBytes,
  SlidingWindowLimiter,
  validateClientEnvelope,
  verifyDaemonRegisterProof,
} from "../src/index.ts";

interface FakeSocketHarness {
  ws: WebSocket;
  sent: string[];
  closed: Array<{ code?: number; reason?: string }>;
  setAttachment(att: unknown): void;
  getAttachment(): unknown;
}

function makeFakeSocket(): FakeSocketHarness {
  const sent: string[] = [];
  const closed: Array<{ code?: number; reason?: string }> = [];
  let attachment: unknown = null;
  const ws = {
    send(msg: string) {
      sent.push(msg);
    },
    close(code?: number, reason?: string) {
      closed.push({ code, reason });
    },
    serializeAttachment(att: unknown) {
      attachment = JSON.parse(JSON.stringify(att));
    },
    deserializeAttachment() {
      return attachment ? JSON.parse(JSON.stringify(attachment)) : null;
    },
  } as unknown as WebSocket;
  return {
    ws,
    sent,
    closed,
    setAttachment(att: unknown) {
      attachment = JSON.parse(JSON.stringify(att));
    },
    getAttachment() {
      return attachment ? JSON.parse(JSON.stringify(attachment)) : null;
    },
  };
}

async function createRegisteredRoom(env: Record<string, string> = {}) {
  const keyPair = await crypto.subtle.generateKey({ name: "Ed25519" }, true, ["sign", "verify"]);
  const rawPub = new Uint8Array(await crypto.subtle.exportKey("raw", keyPair.publicKey));
  const pubHex = bytesToHex(rawPub);
  const nodeId = await deriveNodeIdFromPubkey(pubHex);

  const socket = makeFakeSocket();
  const sockets: WebSocket[] = [socket.ws];
  const state = {
    acceptWebSocket() {},
    getWebSockets() {
      return sockets;
    },
  };
  const room = new DaemonRelayRoom(state, env);
  const nonce = "c".repeat(64);
  const ts = Math.floor(Date.now() / 1000);
  socket.setAttachment({ verified: false, nodeId, nonce, issuedAt: Date.now() });
  const msg = new TextEncoder().encode(`kira-relay-bind-v1\n${nodeId}\n${nonce}\n${ts}`);
  const sig = new Uint8Array(await crypto.subtle.sign("Ed25519", keyPair.privateKey, msg));
  await room.webSocketMessage(
    socket.ws,
    JSON.stringify({
      type: "register",
      nodeId,
      hostPubkeyHex: pubHex,
      nonce,
      timestampSecs: ts,
      signatureHex: bytesToHex(sig),
    }),
  );
  return { keyPair, pubHex, nodeId, socket, sockets, state, room };
}

function makeRelayBody(
  nodeId: string,
  overrides: Record<string, unknown> = {},
): Record<string, unknown> {
  return {
    reqId: "req_default_01",
    nodeId,
    deviceId: "dev_iphone",
    devicePubkeyHex: "1".repeat(64),
    timestampSecs: Math.floor(Date.now() / 1000),
    ephPubHex: "2".repeat(64),
    sealedB64: "AAAA",
    signatureHex: "3".repeat(128),
    ...overrides,
  };
}

test("Ed25519 daemon bind proof accepts valid owner and rejects hijack attempts", async () => {
  const keyPair = await crypto.subtle.generateKey({ name: "Ed25519" }, true, ["sign", "verify"]);
  const rawPub = new Uint8Array(await crypto.subtle.exportKey("raw", keyPair.publicKey));
  const pubHex = bytesToHex(rawPub);
  const nodeId = await deriveNodeIdFromPubkey(pubHex);
  const nonce = "a".repeat(64);
  const ts = Math.floor(Date.now() / 1000);
  const msg = new TextEncoder().encode(`kira-relay-bind-v1\n${nodeId}\n${nonce}\n${ts}`);
  const sig = new Uint8Array(await crypto.subtle.sign("Ed25519", keyPair.privateKey, msg));

  const ok = await verifyDaemonRegisterProof(
    {
      type: "register",
      nodeId,
      hostPubkeyHex: pubHex,
      nonce,
      timestampSecs: ts,
      signatureHex: bytesToHex(sig),
    },
    nodeId,
    nonce,
    ts,
  );
  assert.equal(ok.ok, true);

  // Attacker trying to claim the same nodeId with a different keypair MUST fail.
  const attacker = await crypto.subtle.generateKey({ name: "Ed25519" }, true, ["sign", "verify"]);
  const attackerPubHex = bytesToHex(new Uint8Array(await crypto.subtle.exportKey("raw", attacker.publicKey)));
  const attackerSig = new Uint8Array(await crypto.subtle.sign("Ed25519", attacker.privateKey, msg));
  const hijack = await verifyDaemonRegisterProof(
    {
      type: "register",
      nodeId,
      hostPubkeyHex: attackerPubHex,
      nonce,
      timestampSecs: ts,
      signatureHex: bytesToHex(attackerSig),
    },
    nodeId,
    nonce,
    ts,
  );
  assert.equal(hijack.ok, false);
  assert.equal(hijack.reason, "pubkey_node_id_mismatch");
});

test("validateClientEnvelope validates well-formed opaque E2EE envelopes", () => {
  const nodeId = "node_0123456789abcdef";
  const valid = validateClientEnvelope(
    {
      reqId: "req_123",
      nodeId,
      deviceId: "dev_abc",
      devicePubkeyHex: "1".repeat(64),
      timestampSecs: 1_700_000_000,
      ephPubHex: "2".repeat(64),
      sealedB64: "AAAA",
      signatureHex: "3".repeat(128),
    },
    nodeId,
  );
  assert.ok(valid);
  assert.equal(validateClientEnvelope({ ...valid, nodeId: "node_ffffffffffffffff" }, nodeId), null);
});

test("DaemonRelayRoom preserves verified daemon state across Durable Object hibernation", async () => {
  const keyPair = await crypto.subtle.generateKey({ name: "Ed25519" }, true, ["sign", "verify"]);
  const rawPub = new Uint8Array(await crypto.subtle.exportKey("raw", keyPair.publicKey));
  const pubHex = bytesToHex(rawPub);
  const nodeId = await deriveNodeIdFromPubkey(pubHex);

  const sent: string[] = [];
  let attachment: unknown = null;
  const fakeWs = {
    send(msg: string) {
      sent.push(msg);
    },
    close() {},
    serializeAttachment(att: unknown) {
      attachment = JSON.parse(JSON.stringify(att));
    },
    deserializeAttachment() {
      return attachment ? JSON.parse(JSON.stringify(attachment)) : null;
    },
  } as unknown as WebSocket;

  const sockets = [fakeWs];
  const state = {
    acceptWebSocket() {},
    getWebSockets() {
      return sockets;
    },
  };

  // Pre-hibernation instance authenticates the daemon WebSocket.
  const roomBefore = new DaemonRelayRoom(state, {});
  const nonce = "b".repeat(64);
  const ts = Math.floor(Date.now() / 1000);
  (fakeWs as unknown as { serializeAttachment(a: unknown): void }).serializeAttachment({
    verified: false,
    nodeId,
    nonce,
  });
  const msg = new TextEncoder().encode(`kira-relay-bind-v1\n${nodeId}\n${nonce}\n${ts}`);
  const sig = new Uint8Array(await crypto.subtle.sign("Ed25519", keyPair.privateKey, msg));
  await roomBefore.webSocketMessage(
    fakeWs,
    JSON.stringify({
      type: "register",
      nodeId,
      hostPubkeyHex: pubHex,
      nonce,
      timestampSecs: ts,
      signatureHex: bytesToHex(sig),
    }),
  );
  assert.ok(sent.some((s) => s.includes('"type":"registered"')));

  // Simulate Cloudflare Durable Object hibernation: brand-new DaemonRelayRoom instance with empty RAM maps!
  const roomAfterHibernation = new DaemonRelayRoom(state, {});
  const statusResp = await roomAfterHibernation.fetch(new Request(`https://relay.example/v1/status/${nodeId}`));
  const statusBody = (await statusResp.json()) as { nodeId: string; online: boolean };
  assert.equal(statusBody.online, true, "verified daemon must remain online after DO hibernation");

  // Forward a relayed E2EE envelope after hibernation and verify response resolves cleanly.
  const reqId = "req_hibernation_01";
  const relayPromise = roomAfterHibernation.fetch(
    new Request(`https://relay.example/v1/relay/${nodeId}`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        reqId,
        nodeId,
        deviceId: "dev_iphone",
        devicePubkeyHex: "1".repeat(64),
        timestampSecs: ts,
        ephPubHex: "2".repeat(64),
        sealedB64: "AAAA",
        signatureHex: "3".repeat(128),
      }),
    }),
  );
  await new Promise((r) => setTimeout(r, 10));
  await roomAfterHibernation.webSocketMessage(
    fakeWs,
    JSON.stringify({
      type: "relay_resp",
      reqId,
      nodeId,
      sealedB64: "BBBB",
      signatureHex: "4".repeat(128),
    }),
  );
  const relayResp = await relayPromise;
  assert.equal(relayResp.status, 200);
  const relayBody = (await relayResp.json()) as { sealedB64: string };
  assert.equal(relayBody.sealedB64, "BBBB");
});

test("duplicate reqId returns 409 without overwriting existing pending request", async () => {
  const { nodeId, socket, room } = await createRegisteredRoom({ RELAY_TIMEOUT_MS: "10000" });
  const reqId = "req_dup_01";

  const firstPromise = room.fetch(
    new Request(`https://relay.example/v1/relay/${nodeId}`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify(makeRelayBody(nodeId, { reqId })),
    }),
  );
  await new Promise((r) => setTimeout(r, 10));

  const dupResp = await room.fetch(
    new Request(`https://relay.example/v1/relay/${nodeId}`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify(makeRelayBody(nodeId, { reqId })),
    }),
  );
  assert.equal(dupResp.status, 409);
  const dupJson = (await dupResp.json()) as { error: string };
  assert.equal(dupJson.error, "duplicate_req_id");

  // Extra fields on relay_resp must be stripped and original request must still resolve cleanly.
  await room.webSocketMessage(
    socket.ws,
    JSON.stringify({
      type: "relay_resp",
      reqId,
      nodeId,
      sealedB64: "T0s=",
      signatureHex: "5".repeat(128),
      injectedField: "should_not_appear",
    }),
  );
  const firstResp = await firstPromise;
  assert.equal(firstResp.status, 200);
  const firstJson = (await firstResp.json()) as Record<string, unknown>;
  assert.equal(firstJson.sealedB64, "T0s=");
  assert.equal("injectedField" in firstJson, false);
});

test("replacing an active daemon socket fails in-flight requests immediately with 502 daemon_disconnected", async () => {
  const { keyPair, pubHex, nodeId, socket: oldSocket, sockets, room } = await createRegisteredRoom({
    RELAY_TIMEOUT_MS: "30000",
  });

  const inFlightPromise = room.fetch(
    new Request(`https://relay.example/v1/relay/${nodeId}`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify(makeRelayBody(nodeId, { reqId: "req_inflight_replace" })),
    }),
  );
  await new Promise((r) => setTimeout(r, 10));

  // New socket registers for the same nodeId, replacing oldSocket.
  const newSocket = makeFakeSocket();
  sockets.push(newSocket.ws);
  const nonce2 = "d".repeat(64);
  const ts2 = Math.floor(Date.now() / 1000);
  newSocket.setAttachment({ verified: false, nodeId, nonce: nonce2, issuedAt: Date.now() });
  const msg2 = new TextEncoder().encode(`kira-relay-bind-v1\n${nodeId}\n${nonce2}\n${ts2}`);
  const sig2 = new Uint8Array(await crypto.subtle.sign("Ed25519", keyPair.privateKey, msg2));

  const startMs = Date.now();
  await room.webSocketMessage(
    newSocket.ws,
    JSON.stringify({
      type: "register",
      nodeId,
      hostPubkeyHex: pubHex,
      nonce: nonce2,
      timestampSecs: ts2,
      signatureHex: bytesToHex(sig2),
    }),
  );

  const resp = await inFlightPromise;
  const elapsedMs = Date.now() - startMs;
  assert.equal(resp.status, 502);
  const body = (await resp.json()) as { error: string };
  assert.equal(body.error, "daemon_disconnected");
  assert.ok(elapsedMs < 2000, `expected immediate failure on socket replacement, took ${elapsedMs}ms`);
  assert.ok(oldSocket.closed.some((c) => c.code === 1000));
});

test("malformed register frames return false cleanly without throwing TypeError", async () => {
  const nodeId = "node_0123456789abcdef";
  const nonce = "e".repeat(64);
  const malformedInputs: unknown[] = [
    null,
    {},
    { type: "register", nodeId, hostPubkeyHex: 123, signatureHex: null, nonce, timestampSecs: "bad" },
    { type: "register", nodeId, hostPubkeyHex: "a".repeat(64), signatureHex: "b".repeat(128), nonce, timestampSecs: NaN },
    { type: "register", nodeId, hostPubkeyHex: "a".repeat(64), signatureHex: "b".repeat(128), nonce, timestampSecs: Infinity },
    { type: "register", nodeId, hostPubkeyHex: "a".repeat(64), signatureHex: "b".repeat(128), nonce, timestampSecs: 1.5 },
  ];
  for (const frame of malformedInputs) {
    const res = await verifyDaemonRegisterProof(frame as never, nodeId, nonce);
    assert.equal(res.ok, false);
  }

  // Also ensure DaemonRelayRoom.webSocketMessage handles malformed register & non-object JSON cleanly.
  const socket = makeFakeSocket();
  socket.setAttachment({ verified: false, nodeId, nonce, issuedAt: Date.now() });
  const room = new DaemonRelayRoom({ getWebSockets: () => [socket.ws] }, {});

  await room.webSocketMessage(socket.ws, "null");
  assert.ok(socket.sent.some((m) => m.includes('"code":"invalid_frame"')));

  // Unverified socket ping is ignored (no pong sent).
  const sentBeforePing = socket.sent.length;
  await room.webSocketMessage(socket.ws, JSON.stringify({ type: "ping" }));
  assert.equal(socket.sent.length, sentBeforePing);

  await room.webSocketMessage(
    socket.ws,
    JSON.stringify({ type: "register", nodeId, hostPubkeyHex: 42, signatureHex: undefined, nonce, timestampSecs: NaN }),
  );
  assert.ok(socket.closed.some((c) => c.code === 1008));
});

test("expired challenge older than 15s is rejected on register", async () => {
  const { keyPair, pubHex, nodeId, room } = await createRegisteredRoom();
  const staleSocket = makeFakeSocket();
  const nonce = "f".repeat(64);
  const ts = Math.floor(Date.now() / 1000);
  staleSocket.setAttachment({ verified: false, nodeId, nonce, issuedAt: Date.now() - 20_000 });
  const msg = new TextEncoder().encode(`kira-relay-bind-v1\n${nodeId}\n${nonce}\n${ts}`);
  const sig = new Uint8Array(await crypto.subtle.sign("Ed25519", keyPair.privateKey, msg));

  await room.webSocketMessage(
    staleSocket.ws,
    JSON.stringify({
      type: "register",
      nodeId,
      hostPubkeyHex: pubHex,
      nonce,
      timestampSecs: ts,
      signatureHex: bytesToHex(sig),
    }),
  );
  assert.ok(staleSocket.sent.some((m) => m.includes('"code":"challenge_expired"')));
  assert.ok(staleSocket.closed.some((c) => c.code === 1008));
});

test("stale client envelope timestampSecs is rejected with 400 timestamp_skew", async () => {
  const { nodeId, room } = await createRegisteredRoom();
  const nowSec = Math.floor(Date.now() / 1000);

  for (const staleTs of [nowSec - 300, nowSec + 300]) {
    const resp = await room.fetch(
      new Request(`https://relay.example/v1/relay/${nodeId}`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify(makeRelayBody(nodeId, { reqId: `req_stale_${staleTs}`, timestampSecs: staleTs })),
      }),
    );
    assert.equal(resp.status, 400);
    const body = (await resp.json()) as { error: string };
    assert.equal(body.error, "timestamp_skew");
  }
});

test("rotating deviceId cannot bypass per-node aggregate rate limit", async () => {
  const { nodeId, socket, room } = await createRegisteredRoom({
    RATE_LIMIT_MAX_PER_MIN: "2",
    RELAY_TIMEOUT_MS: "5000",
  });

  // Aggregate node limit is 2 * RATE_LIMIT_MAX_PER_MIN = 4; rotating unique deviceIds must still hit 429 on 5th.
  for (let i = 0; i < 4; i++) {
    const reqId = `req_rot_${i}`;
    const p = room.fetch(
      new Request(`https://relay.example/v1/relay/${nodeId}`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify(makeRelayBody(nodeId, { reqId, deviceId: `rotating_dev_${i}` })),
      }),
    );
    await new Promise((r) => setTimeout(r, 5));
    await room.webSocketMessage(
      socket.ws,
      JSON.stringify({ type: "relay_resp", reqId, nodeId, sealedB64: "T0s=", signatureHex: "4".repeat(128) }),
    );
    const resp = await p;
    assert.equal(resp.status, 200);
  }

  const limited = await room.fetch(
    new Request(`https://relay.example/v1/relay/${nodeId}`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify(makeRelayBody(nodeId, { reqId: "req_rot_4", deviceId: "rotating_dev_4" })),
    }),
  );
  assert.equal(limited.status, 429);
});

test("concurrent pending requests beyond 64 return 503", async () => {
  const { nodeId, socket, room } = await createRegisteredRoom({
    RATE_LIMIT_MAX_PER_MIN: "500",
    RELAY_TIMEOUT_MS: "30000",
  });

  const inFlight: Array<Promise<Response>> = [];
  for (let i = 0; i < 64; i++) {
    inFlight.push(
      room.fetch(
        new Request(`https://relay.example/v1/relay/${nodeId}`, {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify(makeRelayBody(nodeId, { reqId: `req_cap_${i}`, deviceId: `dev_${i}` })),
        }),
      ),
    );
  }
  await new Promise((r) => setTimeout(r, 20));

  const overflow = await room.fetch(
    new Request(`https://relay.example/v1/relay/${nodeId}`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify(makeRelayBody(nodeId, { reqId: "req_cap_64", deviceId: "dev_64" })),
    }),
  );
  assert.equal(overflow.status, 503);
  const overflowJson = (await overflow.json()) as { error: string };
  assert.equal(overflowJson.error, "too_many_pending_requests");

  // Clean up all 64 pending timers immediately by closing the daemon socket.
  room.webSocketClose(socket.ws);
  const settled = await Promise.all(inFlight);
  assert.equal(settled.length, 64);
  for (const r of settled) {
    assert.equal(r.status, 502);
  }
});

test("UTF-8 multi-byte payload exceeding 4 MiB bytes is rejected with 413 even when UTF-16 length is smaller", async () => {
  const { nodeId, room } = await createRegisteredRoom();
  // 1,500,000 euro signs = 1.5M UTF-16 code units (< 4 MiB) but 4,500,000 UTF-8 bytes (> 4 MiB).
  const multiBytePayload = JSON.stringify({ pad: "€".repeat(1_500_000) });
  assert.ok(multiBytePayload.length < 4 * 1024 * 1024);

  const resp = await room.fetch(
    new Request(`https://relay.example/v1/relay/${nodeId}`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: multiBytePayload,
    }),
  );
  assert.equal(resp.status, 413);
  const body = (await resp.json()) as { error: string };
  assert.equal(body.error, "payload_too_large");

  // Oversized Content-Length header is also rejected before reading body.
  const clResp = await room.fetch(
    new Request(`https://relay.example/v1/relay/${nodeId}`, {
      method: "POST",
      headers: { "content-type": "application/json", "content-length": String(5 * 1024 * 1024) },
      body: "{}",
    }),
  );
  assert.equal(clResp.status, 413);
});

test("Origin header on /v1/node/:nodeId is rejected with 403", async () => {
  const { nodeId, room } = await createRegisteredRoom();
  const resp = await room.fetch(
    new Request(`https://relay.example/v1/node/${nodeId}`, {
      method: "GET",
      headers: {
        upgrade: "websocket",
        origin: "https://evil.example",
      },
    }),
  );
  assert.equal(resp.status, 403);
  const body = (await resp.json()) as { error: string };
  assert.equal(body.error, "origin_not_allowed");
});

test("hexToBytes rejects non-hex characters and odd lengths", () => {
  assert.deepEqual(hexToBytes("0aFF"), new Uint8Array([0x0a, 0xff]));
  assert.throws(() => hexToBytes("zzzz"), /invalid hex/);
  assert.throws(() => hexToBytes("01gg"), /invalid hex/);
  assert.throws(() => hexToBytes("abc"), /odd hex/);
});

test("register consumes challenge before await and ignores socket closed mid-verify without evicting active daemon", async () => {
  const { keyPair, pubHex, nodeId, socket: activeSocket, sockets, room } = await createRegisteredRoom();

  const racingSocket = makeFakeSocket();
  sockets.push(racingSocket.ws);
  const nonce = "9".repeat(64);
  const ts = Math.floor(Date.now() / 1000);
  racingSocket.setAttachment({ verified: false, nodeId, nonce, issuedAt: Date.now() });
  const msg = new TextEncoder().encode(`kira-relay-bind-v1\n${nodeId}\n${nonce}\n${ts}`);
  const sig = new Uint8Array(await crypto.subtle.sign("Ed25519", keyPair.privateKey, msg));
  const registerFrame = JSON.stringify({
    type: "register",
    nodeId,
    hostPubkeyHex: pubHex,
    nonce,
    timestampSecs: ts,
    signatureHex: bytesToHex(sig),
  });

  // Fire two concurrent register frames on the same socket AND close it before async verify finishes.
  const firstReg = room.webSocketMessage(racingSocket.ws, registerFrame);
  // Challenge was already deleted synchronously before awaiting crypto, so a concurrent replay closes with unexpected_register.
  const replayReg = room.webSocketMessage(racingSocket.ws, registerFrame);
  room.webSocketClose(racingSocket.ws);
  await Promise.all([firstReg, replayReg]);

  assert.ok(
    racingSocket.closed.some((c) => c.reason === "unexpected_register"),
    "concurrent register replay must be rejected because challenge is consumed before await",
  );
  assert.equal(activeSocket.closed.length, 0, "socket closed during verify must NOT evict the live daemon socket");

  const statusResp = await room.fetch(new Request(`https://relay.example/v1/status/${nodeId}`));
  const statusJson = (await statusResp.json()) as { online: boolean };
  assert.equal(statusJson.online, true);
});

test("activeDaemonSocket returns offline when state.getWebSockets is empty and ws.send failure cleans up socket", async () => {
  const { nodeId, socket, sockets, room } = await createRegisteredRoom();

  // If Durable Object state reports no live WebSockets, activeDaemonSocket must NOT fall through to verifiedSockets.
  sockets.length = 0;
  const offlineResp = await room.fetch(new Request(`https://relay.example/v1/status/${nodeId}`));
  const offlineJson = (await offlineResp.json()) as { online: boolean };
  assert.equal(offlineJson.online, false);

  // Restore socket and simulate ws.send throwing on pong: safeSend must catch and close/clean up the socket.
  sockets.push(socket.ws);
  (socket.ws as unknown as { send: (msg: string) => void }).send = () => {
    throw new Error("broken pipe");
  };
  await room.webSocketMessage(socket.ws, JSON.stringify({ type: "ping" }));
  const afterErrorStatus = await room.fetch(new Request(`https://relay.example/v1/status/${nodeId}`));
  const afterErrorJson = (await afterErrorStatus.json()) as { online: boolean };
  assert.equal(afterErrorJson.online, false);
});

test("streaming request body exceeding 4 MiB without Content-Length returns 413 and cancels stream", async () => {
  const { nodeId, room } = await createRegisteredRoom();
  let cancelled = false;
  let chunksPulled = 0;
  const chunk = new Uint8Array(1024 * 1024); // 1 MiB
  const stream = new ReadableStream<Uint8Array>({
    pull(controller) {
      chunksPulled++;
      if (chunksPulled <= 10) {
        controller.enqueue(chunk);
      } else {
        controller.close();
      }
    },
    cancel() {
      cancelled = true;
    },
  });

  const resp = await room.fetch(
    new Request(`https://relay.example/v1/relay/${nodeId}`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: stream,
      duplex: "half",
    } as RequestInit),
  );
  assert.equal(resp.status, 413);
  assert.equal(cancelled, true, "oversized stream must be cancelled instead of buffered in full");
  assert.ok(chunksPulled <= 6, `expected early abort around 5 MiB, pulled ${chunksPulled} chunks`);
});

test("SlidingWindowLimiter refreshes LRU order and prunes expired buckets before evicting active keys", () => {
  const limiter = new SlidingWindowLimiter(2);
  // Seed expired key k_old at t=100, active key k_hot at t=150.
  assert.equal(limiter.allow("k_old", 100, 1), true);
  assert.equal(limiter.allow("k_hot", 150, 1), true);
  // Touch k_hot again at t=155 (rate limited) -> refreshes its LRU position.
  assert.equal(limiter.allow("k_hot", 155, 1), false);
  // Insert k_new at t=170 (k_old at t=100 is now expired since cutoff=110).
  // Pruning removes k_old so k_hot stays tracked and remains rate-limited!
  assert.equal(limiter.allow("k_new", 170, 1), true);
  assert.equal(limiter.allow("k_hot", 170, 1), false, "active rate-limited key must not be evicted when expired keys exist");
});
