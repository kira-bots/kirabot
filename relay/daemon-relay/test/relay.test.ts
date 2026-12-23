import test from "node:test";
import assert from "node:assert/strict";
import {
  bytesToHex,
  DaemonRelayRoom,
  deriveNodeIdFromPubkey,
  validateClientEnvelope,
  verifyDaemonRegisterProof,
} from "../src/index.ts";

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
