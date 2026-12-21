import test from "node:test";
import assert from "node:assert/strict";
import {
  bytesToHex,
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
