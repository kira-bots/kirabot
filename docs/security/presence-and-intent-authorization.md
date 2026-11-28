# Presence keys, signing and intent authorization

Owner: Opus 5.5 (security), with Astra for the approval UI and Neon for native keystores. Date: 2026-11-23. Status: **planning contract added by the [full-plan reconciliation](../planning/reviews/full-plan-reconciliation.md)** (FPO-02, FPO-03, FPO-10, FPO-13). Nothing has been built or proven on a device. It refines [trust §3](trust-and-permissions.md#3-identity-pairing-and-revocation) and [§6](trust-and-permissions.md#6-canonical-approval-and-toctou), and it does not add accounts, bearer tokens or a central service.

## 1. Key registration and proof of possession

`pair.claim` becomes:

```text
pair.claim {
  claim_version: 1,
  device_pubkey,                 // K_dev, P-256 SPKI
  presence_pubkey,               // K_presence, P-256 SPKI
  presence_class,                // biometric_strong | device_credential | none
  presence_attestation?,         // platform key attestation chain when available; advisory
  device_name,
  nonce_proof,                   // HMAC from trust §3, unchanged
  sig_dev,                       // K_dev signature over the claim (domain kira-pair-claim-v1)
  sig_presence                   // K_presence signature over the same bytes; requires user presence
}
```

- **Proof of possession.** The host verifies both signatures over the same claim bytes, which bind the pairing nonce, the TLS exporter (or the SPKI fallback) and both public keys. A claim without `sig_presence` is accepted only with `presence_class=none`, and such a device can never sign a presence-required intent (§4).
- **Role.** The device does not choose its role. The **host operator selects the role when creating the invite** (`kirad pair --role owner|viewer`). The QR carries `role_commitment = SHA-256(nonce ‖ role)`, and the host stores the role with the nonce. A `role` field in the claim is ignored, and a mismatched commitment rejects the claim. The P2 baseline offers `owner` only. `viewer` is P3.
- **Attestation is advisory.** Android key attestation and the Apple equivalents can say whether a key is hardware-backed, but Kira has no attestation root it trusts across vendors. The host records the claimed and attested class and shows it in `devices.list`. It never treats a self-reported `presence_class` as proof that presence was checked. Per-use presence is the device's own keystore policy. The host can only check that the presence key signed.

## 2. Key set and lifecycle

| Key | Where | Rotation | Revocation | Recovery |
| --- | --- | --- | --- | --- |
| `K_dev` | Each device, non-exportable | `devices.rotate_keys`, signed by the old `K_dev` and the current `K_presence`; bumps `device_epoch` | `devices.revoke` (presence-signed by another owner device, or local on the host CLI) | Lost → revoke from another owner device or the host CLI, then re-pair |
| `K_presence` | Each device, user authentication per use | Same intent as `K_dev`. A biometric re-enrolment that invalidates the key (Android `KeyPermanentlyInvalidatedException`, iOS `biometryCurrentSet`) requires **re-pairing** that device through a fresh host-issued QR. | As `K_dev` | Re-pair. The device's local projects stay readable through `K_wrap`, which follows the project key class ([trust §5.2](trust-and-permissions.md#52-key-hierarchy-and-key-classes)), not `K_presence`. |
| `K_host` | `kirad`, wrapped in `host.meta` | `kirad rotate-host-key` with an owner-device presence signature. Devices re-pin from the signed rotation record. | – | Reinstall → a new node. Projects return only by restore (new lineage). |
| `K_auth(lineage, epoch)` | The current authority | Per epoch. Each `relinquished{…}` record carries `next_auth_pubkey`, signed by `K_auth(lineage, epoch)`, so the target's epoch key is certified by the previous holder ([authority and data §5.3](../architecture/authority-and-data.md#53-planned-transfer)). | Ends with the epoch | A restore mints `K_auth(new_lineage, 1)`. A peer accepts it only after a presence-signed `lineage.adopt` from an owner device. |

A standalone phone uses `K_presence` locally for the same intents. It has no pairing or `device_epoch`.

## 3. Signature format and domains

```text
sig_input = SHA-256( UTF8(domain) ‖ 0x00 ‖ JCS(object_without_signature_fields) )
signature = ECDSA-P256-SHA256(sig_input), DER-encoded, low-S normalized on verify
```

| Domain | Object | Signer |
| --- | --- | --- |
| `kira-pair-claim-v1` | `pair.claim` | `K_dev` and `K_presence` |
| `kira-decision-v1` | `{approval_id, project_id, lineage_id, bound_epoch, digest, decision, decided_at, offline_signed, device_epoch}` | `K_presence` |
| `kira-intent-v1` | `{intent_id, project_id, kind, body_digest, expected_rev?, device_epoch, created_at}` | `K_presence` for presence-required kinds (§4); otherwise the transport authenticates with `K_dev` |
| `kira-supersede-v1` | `lineage.supersede` ([node state §6](../architecture/node-state-and-recovery.md#6-superseded-lineage-containment)) | `K_presence` |
| `kira-relinquish-v1` | `relinquished{…, next_auth_pubkey}` | `K_auth(lineage, epoch)` |
| `kira-adopt-v1` | `lineage.adopt` | `K_presence` |
| `kira-host-rotate-v1` | Host key rotation record | Old `K_host` and an owner `K_presence` |

Verifiers reject a signature computed under another domain, an unknown field, a non-JCS-canonical object and a `device_epoch` older than the current pin. Test vectors are part of AT-SEC-15.

## 4. Intent authorization matrix

"Presence" means a fresh `K_presence` signature under `kira-intent-v1` or `kira-decision-v1`. "Offline" means a signature made while the device could not reach the authority, verified at the authority on delivery. FULL means the intent and its result commit with `synchronous=FULL` before acknowledgement.

| Intent kind or class | Owner device | Viewer (P3) | Presence | Offline-signed accepted | Durability |
| --- | --- | --- | --- | --- | --- |
| `turn.submit`, `record.upsert`, `record.forget`, `job.create` (inside existing grants), `run.cancel`, `projects.rename`, `projects.archive`, `projects.unarchive`, `report.draft`, `report.send` | Yes | Drafts only | No | Yes (queued; `report.send` is local and needs the user's tap) | FULL |
| Approval decision on a CEO | Yes | No | **Yes** | Yes, within `offline_decision_max_age` (§5) and epoch | FULL |
| `grant.create`, `schedule.upsert` or `trigger.upsert` that **raises** a mode ceiling, creates a standing approval or adds a recipient or destination | Yes | No | **Yes** | No. The authority must be reachable so the user sees the current state. | FULL |
| `grant.revoke`, `connection.disable`, lowering a ceiling, `schedule.pause`, `trigger.pause`, a device unpairing itself | Yes | No | No. A revoke must never be harder than a grant. | Yes | FULL |
| `connection.upsert` with a credential handoff to another holder | Yes | No | **Yes** | No | FULL |
| `transfer.prepare` | Yes | No | **Yes** | No | FULL |
| `devices.revoke` of another device, `devices.rotate_keys`, `pairing.invite` | Yes | No | **Yes** | No | FULL (host) |
| `record.share` across projects, including from the personal collection | Yes | No | **Yes** | No | FULL, in both journals by the slice-style two-step receipt ([node state §3](../architecture/node-state-and-recovery.md#3-connection-period-caps)) |
| `export.create` with plaintext output, `backup.create` to a new destination | Yes | No | **Yes** | No | FULL |
| Key-class **downgrade** (strict → interactive → background) | Yes | No | **Yes** | No | FULL |
| `projects.delete` | Yes | No | **Yes** | No | FULL |
| `lineage.supersede`, `lineage.adopt` | Yes | No | **Yes** | Yes (signed object, verified on delivery) | FULL |
| `profile.*` import or attestation | Yes | No | **Yes** for attestation; no for drafts | No | FULL |
| `voice.user_turn_commit`, `voice.assistant_turn_commit` | Yes, only from the media client that opened the session | No | No | Not applicable (live session only) | FULL |

**Non-escalation rules.**

1. No intent may create, widen or extend a permission held by a role weaker than the signer's.
2. A device cannot change its own role, presence class or `device_epoch`, except by rotation (§2), which never widens the role.
3. A grant created on a device with `presence_class=none` caps at `review` mode and cannot create a standing approval.
4. The authority rejects a presence-required kind signed by `K_dev` only, and returns `presence_required`.
5. A model, tool, connector or companion can never originate an intent in the presence column. They can only propose a CEO that a person approves.

## 5. Limits that remove ambiguity

These constants live in the [control-plane constants table](../api-specifications/control-plane.md#21-contract-constants). Here they are tied to the matrix.

- `offline_decision_max_age` (default 15 min) bounds how old a signed offline decision may be on delivery, in addition to approval expiry and epoch.
- An approval request carries `expires_at`. The default approval TTL per operation class is in the constants table.
- A decision signed under `device_epoch` *n* is rejected after `devices.revoke` or rotation moves the pin to *n+1*. This applies even when the decision was signed before revocation and is delivered afterwards, so a stolen device cannot replay a queue.

## 6. Acceptance

| ID | Scenario | Pass |
| --- | --- | --- |
| AT-SEC-15 | Domain-separation and canonicalization vectors: each signed object verified under every other domain, field reorderings, unknown fields, high-S signatures and an old `device_epoch` | Every cross-domain or non-canonical case rejected. Published vectors reproduce on Kotlin/JVM, Android and iOS. |
| AT-SEC-16 | Pairing with a device-asserted `role=owner` against a viewer invite, a claim without `sig_presence`, a replayed nonce and a swapped `presence_pubkey` | Role comes only from the host invite. Every tampered claim is rejected. A `presence_class=none` device cannot sign a decision. |
| AT-SEC-17 | Each presence-required row of §4 submitted with `K_dev` only, and offline-signed where the matrix says no | `presence_required` or `offline_not_allowed` in 100% of cases. Revoke and lower-ceiling intents succeed without presence. Biometric re-enrolment forces re-pair with no silent fallback to `K_dev`. |

Tasks: [T-P1-SEC-09](../implementation-tasks/foundation.md#p1-standalone-mvp) (local presence matrix, domains and vectors) and T-P2-HOST-02 (pairing claim, host-selected role and rotation).
