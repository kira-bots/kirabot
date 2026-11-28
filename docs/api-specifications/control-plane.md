# Control plane: domain interface and host API

Owner: Opus 5.5 (High). Date: 2026-11-23. Status: **proposed contract, revised after Neon's and Astra's reviews** ([change log](../planning/reviews/opus.md#7-final-targeted-revision-after-neon-and-astra-reviews)). This is prose and tables only; no code files exist. Semantics come from [authority and data](../architecture/authority-and-data.md), security from [trust and permissions](../security/trust-and-permissions.md), and topology from [system](../architecture/system.md).

Downstream authors use the names in §3 verbatim:

- Astra: run, profile, route and job UX.
- Neon: connectors, media, voice and platform.

## 1. Scope

1. The **in-process domain interface** that UI shells and OS wake hooks call on every device.
2. The **host HTTP and event API** that paired devices use to reach `kirad`.
3. The **effect connector SPI** that every connector implements, whether Neon's or a third party's.

The standalone profile uses only (1). No HTTP server runs on phones.

## 2. Conventions

| Item | Rule |
| --- | --- |
| IDs | `<prefix>_<32 hex>`. The hex is a UUIDv7 ([RFC 9562](https://www.rfc-editor.org/rfc/rfc9562)) unless marked deterministic. Prefixes: `prj`, `lin`, `nod`, `int`, `job`, `run`, `stp`, `att`, `eff`, `apr`, `grt`, `con`, `bud`, `rsv`, `sch`, `occ` (UUIDv8, deterministic), `tmr`, `rec`, `drv`, `evt`, `obx`, `dsp` (dispatch attempt), `per` (permit), `wat` (watch), `les` (companion lease), `slc` (budget slice), `trg` (trigger), `tro` (trigger occurrence, UUIDv8, deterministic), `vss` (voice session), `vtn` (voice turn), `rpt` (content report). Client-generated: `int`; `vss` and `vtn` by the media client; `nod` at pairing. `route_id`, `challenge_id` and `holder_session_id` are opaque 128-bit random tokens, not typed IDs. Everything else is minted by the authority. |
| Time | RFC 3339 UTC with milliseconds (`recorded_at`). Local wall times carry an IANA `tz` and `fold`. |
| Money and units | `{amount: decimal-string, unit: "USD" or "tokens" or "seconds"}`. Never floats. |
| Revisions | Every mutable resource has an integer `rev`. Writes carry `expected_rev`. |
| Digests | `sha256:<64 hex>`. For CEOs, this is the digest of the JCS encoding ([trust spec §6](../security/trust-and-permissions.md#6-canonical-approval-and-toctou)). |
| Encoding | UTF-8 JSON. Lone surrogates are rejected. Requests reject unknown fields in intent bodies. Responses may add fields at any time. |

### 2.1 Contract constants

Each safety-relevant constant is defined **only here**. Other documents link to this table. Values are proposed defaults to be confirmed by the named proof, not measurements.

| Constant | Default | Invariant or rule | Used by |
| --- | --- | --- | --- |
| `max_permit_ttl` | 30 s | `ttl_ms` ≤ this | §7.4 |
| `holder_challenge_wait_max` | 25 s | `wait_ms` ≤ this | §5 holder channel |
| `clock_margin` | 10 s | Added to any cross-node deadline comparison | §7.4, transfer |
| `drain_deadline` | 120 s | ≥ `max_permit_ttl` + `clock_margin`. Relinquish never happens earlier while a permit is outstanding. | [data §5.3](../architecture/authority-and-data.md#53-planned-transfer) |
| `transfer_clock_skew_max` | 5 min | Larger skew refuses transfer | data §5.3 |
| `approval_ttl` | `write` 24 h, `send` 24 h, `delete` 1 h, `privileged` 15 min, `spend` 15 min | An occurrence-bound effect expires at the earlier of this and the occurrence `valid_until`. No approval is created without `expires_at`. | [trust §6](../security/trust-and-permissions.md#6-canonical-approval-and-toctou) |
| `offline_decision_max_age` | 15 min | Age of an offline-signed decision on delivery | [presence §5](../security/presence-and-intent-authorization.md#5-limits-that-remove-ambiguity) |
| `not_sent_attempts_max` | 3 per effect revision | Counts not-sent re-dispatches and provider-key retries together | [data §4.2](../architecture/authority-and-data.md#42-effect-and-approval) |
| `idempotency_key_retention` | 24 h | Stored response for a repeated `Idempotency-Key` | §5 |
| `rfc9421_window` | ±5 min | With a nonce cache | §5 |
| `pairing_nonce_ttl` | 5 min | Single use | [trust §3](../security/trust-and-permissions.md#3-identity-pairing-and-revocation) |
| `companion_lease_ttl`, `companion_kill_grace` | 60 s, 5 s | Kill timer is monotonic | [device §4.2.2](../features/device-and-proactivity.md#422-companionexecutionlease-monotonic-local-execution-lease) |
| `supersede_check_after` | 24 h | Owner-contact gap that triggers the pre-wake check | [node state §6](../architecture/node-state-and-recovery.md#6-superseded-lineage-containment) |
| `supersede_check_wait` | 10 min | Bounded wait for a paired owner device to connect before timers fire | node state §6 |
| `unattended_send_owner_contact_max` | 72 h | Without owner contact, standing-approval sends wait in `waiting(approval)` | node state §6 |
| `webhook_body_max` | 256 KiB | A connector may lower it, never above 1 MiB. Larger bodies get `413` before parsing. | §5.1 |
| `webhook_rate` | 10 req/s per route (burst 50), 50 req/s per listener | Excess gets `429` before signature work | §5.1 |
| `webhook_handshake_window` | 60 s after a watch create or renew | Only window in which a handshake echo is answered | §5.1 |
| `jwks_cache_max` | 24 h | Issuer keys for OIDC-signed pushes are fetched through the egress broker | §5.1 |

A documentation lint checks that each name above has exactly one definition in `docs/` outside reviews and research.

## 3. Canonical names and state owners

Every state below is **owned by the project authority's journal**, except the node-scoped records in [node state §2](../architecture/node-state-and-recovery.md#2-node-journal), which the node journal owns. Clients only render it. Names are final for downstream specs.

| Entity | States (canonical) | Sub-fields | Owner | Notes for other workstreams |
| --- | --- | --- | --- | --- |
| Intent | `received`, `admitted`, `rejected` | `reject_code` | Authority | Astra's "proposed run" is an intent before admission |
| Job | Mirrors its root run | `origin` (`user`, `occurrence`, `delegation`) | Authority | Astra's job projection |
| Run | `admitted`, `running`, `waiting`, `cancelling`, `completed`, `partial`, `failed`, `cancelled` | `wait_reason` ∈ {`approval`, `input`, `credential`, `executor`, `timer`, `budget`, `storage`}. `wait_detail` for `credential`: `holder_offline`, `holder_locked`, `issuer_auth_failed`, `holder_permit_unproven`. For `executor`: `companion_offline`, `companion_locked`, `os_permission_revoked`, `host_locked_after_reboot`, `lease_expired`. `unresolved_effects[]` | Authority | Astra lists "completed, failed, cancelled or partial", which matches. Neon's `blocked(holder_offline)`, `paused_holder_locked` and `cancel_pending_delivery` map to these `wait_detail` values and to a pending `run.cancel` intent; they are not new states. |
| Step | `pending`, `running`, `succeeded`, `failed`, `skipped` | `kind` ∈ {`inference`, `effect`, `delegate`, `wait`, `pure`} | Authority | – |
| Attempt | `started`, `succeeded`, `failed`, `abandoned` | `charge_state` ∈ {`none`, `reserved`, `settled`, `uncertain`} | Authority | Billing uncertainty lives here, not on the effect |
| Effect | `proposed`, `awaiting_approval`, `approved`, `denied`, `expired`, `blocked`, `dispatch_started`, `confirmed`, `rejected`, `outcome_unknown`, `reconciling`, `user_resolved` | `mode` ∈ {`direct`, `review`}. `mode_reason`. `block_reason` (includes `cannot_canonicalize`, `resolution_changed`, `auth_stale`, `holder_permit_unproven`). `expire_reason`. `supersedes`. `confirmation_basis` ∈ {`provider_receipt`, `authoritative_key`, `reconciled_by_query`}. `taint_sources[]`. | Authority | Replaces Astra's "dispatch-started" with `dispatch_started` and "outcome-unknown" with `outcome_unknown` |
| Dispatch attempt | result class `not_sent`, `sent_confirmed`, `sent_rejected`, `sent_unknown` | `not_sent.reason`, `first_byte_at`, `permit_id?` | Authority, from executor reports | Defined in [authority and data §9.1](../architecture/authority-and-data.md#91-dispatch-interval-authority-commit-to-first-byte) |
| Watch | `active`, `teardown_pending`, `torn_down`, `orphaned`, `invalid` | `route_id`, `expires_at` | Authority | Neon's watch ledger |
| Host (`kirad`) | `unlocked`, `locked_after_reboot`, `draining` | `locked_since` | Host `host.meta` | The only state served before unlock |
| Approval | `pending`, `approved`, `denied`, `expired`, `consumed` | `bound_epoch`, `digest` | Authority | A notification is never an approval |
| Grant | `active`, `expired`, `revoked`, `needs_revalidation` | `grant_epoch`, `mode_ceiling` | Authority | Neon's connector manifests declare required grants |
| Connection | `ready`, `needs_credential`, `credential_locked`, `quarantined`, `disabled` | `holder_node_id`, `consent_rev`, `auth_generation` | Node journal of the node holding the project, for metadata. The project journal pins `consent_rev` and its own write quarantine. The holder owns the secret. | Astra's registry "Connection" record |
| Budget slice | `allocated`, `accepted`, `returned`, `partially_held`, `released` | `connection_id`, `period`, `amount` | Node journal, with the acceptance and return in the project journal ([node state §3](../architecture/node-state-and-recovery.md#3-connection-period-caps)) | Connection-period caps |
| Trigger occurrence | `observed`, `baseline`, `admitted`, `skipped`, `expired` | `trigger_id`, `rule_rev`, `provider_item_id`, `item_version` | Authority | Event automations ([data §10.1](../architecture/authority-and-data.md#101-event-triggers-and-trigger-occurrence-identity)) |
| Occurrence | `pending`, `admitted`, `skipped`, `coalesced`, `expired` | `skip_reason` | Authority | – |
| Delivery | `queued`, `sent`, `failed`, `expired` | `channel` | Authority outbox | A delivered notification does not mean it was read |
| Lineage | `active`, `recovery`, `relinquished`, `superseded` | – | Authority, with the device's view | – |
| Link (client-side only) | `connected`, `stale`, `offline` | `as_of` | Device | Never persisted as authority state |

## 4. Domain interface (in-process)

These are the same operations as the HTTP API, invoked directly. Every mutating call is an **intent** carrying a client `intent_id`, so a call repeated after a UI crash is idempotent.

| Operation | Input | Result | Errors (codes from §9) |
| --- | --- | --- | --- |
| `projects.create` | name, `key_class`, policy defaults | Project, with lineage and epoch 1 | `storage_full` |
| `projects.open` / `close` | `project_id` | Session handle | `not_authority`, `credential_locked`, `lineage_superseded` |
| `projects.rename` / `archive` / `unarchive` / `delete` | `project_id`, name or confirmation | Registry row ([node state §4](../architecture/node-state-and-recovery.md#4-project-registry-archive-and-deletion)) | `presence_required` (delete), `project_archived` |
| `intents.submit` | `intent_id`, `kind`, body, `expected_rev?` | `{state, result_ref?, reject_code?}` | `intent_conflict`, `revision_conflict`, `limit_exceeded`, `authority_draining` |
| `events.read` | `project_id`, cursor, limit | Events plus next cursor | `cursor_expired` |
| `snapshot.get` | `project_id`, include set | Snapshot plus `as_of` | – |
| `approvals.get` | `approval_id` | CEO, render model, digest, expiry | `not_found` |
| `approvals.decide` | `approval_id`, digest, decision, presence proof | Decision | `approval_digest_mismatch`, `approval_expired`, `approval_consumed` |
| `effects.reconcile` / `resolve` | `effect_id` / observation | New effect state | `reconcile_unsupported`, `grant_revoked` |
| `transfer.prepare` / `abort` / `status` | target node | Transfer record | `target_incompatible`, `clock_skew` |
| `backup.create` / `restore` | destination / archive plus passphrase | Manifest / new lineage in `recovery` | `backup_corrupt`, `schema_unsupported` |
| `export.create` | selection, encryption | Export file handle | – |
| `assets.import` / `verify` / `list` | file or URL from the catalog | Asset status | `digest_mismatch`, `license_not_accepted` |
| `engine.status` | – | Tier, engine, loaded model, reason if T0 | – |
| `core.tick` | `budget_ms` (from the OS wake) | Work done, next wake hint | – |

Intent kinds, with the body owner in parentheses:

- `turn.submit` (Astra)
- `job.create`
- `schedule.upsert`, `schedule.pause`, `schedule.resume`
- `run.cancel`
- `grant.create`, `grant.revoke`
- `record.upsert`, `record.forget`
- `connection.upsert`, `connection.disable`
- `profile.*` (Astra)
- `trigger.upsert`, `trigger.pause` (event automations)
- `record.share`, `export.create`, `backup.create`, `key_class.change`
- `transfer.prepare`, `devices.revoke`, `devices.rotate_keys`, `pairing.invite`
- `projects.rename`, `projects.archive`, `projects.unarchive`, `projects.delete`
- `lineage.supersede`, `lineage.adopt`
- `report.draft`, `report.send` (Play flavour only, [ADR-009](../decisions/distribution-and-licensing.md))
- `voice.user_turn_commit`, `voice.assistant_turn_commit` (Neon, [native transport §3](../security/native-transport-egress.md#3-voice-turn-semantics-replaces-the-earlier-single-commit))

Role, presence, offline acceptance and durability for every kind are fixed by the [intent authorization matrix](../security/presence-and-intent-authorization.md#4-intent-authorization-matrix). A presence-required kind carries a `K_presence` signature under the `kira-intent-v1` domain. No media-generation intent or `generate` operation class exists; a future ADR must add one before any task may build it.

## 5. Host HTTP API

**Transport and authentication.**

- HTTPS (TLS 1.3) to `kirad`. The client pins the host SPKI.
- **Primary:** mTLS with a device certificate self-signed by `K_dev` and pinned by the host.
- **Alternative,** where a user's reverse proxy terminates TLS: [RFC 9421](https://www.rfc-editor.org/rfc/rfc9421) signatures by `K_dev` over `@method`, `@path`, `@query`, `content-digest`, `kira-api-version` and `created`, with a ±5 min window and a nonce cache.
- There are no bearer tokens and no OAuth. Pairing is the only unauthenticated mutation, and it requires the single-use QR nonce ([trust spec §3](../security/trust-and-permissions.md#3-identity-pairing-and-revocation)).

**Headers.**

| Header | Required on | Meaning |
| --- | --- | --- |
| `Kira-Api-Version: 1.<minor>` | All requests | Negotiated in `GET /v1/host` |
| `Idempotency-Key` | Non-intent POSTs (decisions, uploads) | Duplicate with the same body returns the stored response for 24 h. A different body returns `idempotency_mismatch`. |
| `If-Match: "<rev>"` | PUT and PATCH-style resource updates | Mismatch returns `412 revision_conflict` with the current `rev` |
| `Last-Event-ID` | SSE reconnect | Cursor |

**Response envelope.** `{ "data": …, "meta": { "authority": {node_id, lineage_id, epoch}, "as_of": {lineage_id, seq}, "next_cursor"? } }`. Errors use `application/problem+json` (§9).

| Method and path | Purpose | Idempotency and concurrency |
| --- | --- | --- |
| `GET /v1/host` | Node ID, supported API range, capabilities, held projects and lineages, server time | – |
| `POST /v1/pairing/claim` | Pair a device (TLS without a client certificate, nonce proof). Body and role rules: [presence §1](../security/presence-and-intent-authorization.md#1-key-registration-and-proof-of-possession). | Single-use nonce |
| `GET /v1/devices`, `DELETE /v1/devices/{nod}` | List or revoke devices. Revoking another device needs a presence-signed `devices.revoke`; a device may unpair itself without presence. | Revoke is idempotent |
| `POST /v1/lineage-notices` | Deliver a signed `lineage.supersede` or `lineage.adopt` ([node state §6](../architecture/node-state-and-recovery.md#6-superseded-lineage-containment)). Accepted for any lineage the host holds, in any state, and while draining. | Idempotent by notice digest |
| `GET /v1/projects` | Projects held here | – |
| `GET /v1/projects/{prj}` | Project header: lineage, epoch, policy rev, transfer state | – |
| `GET /v1/projects/{prj}/snapshot?include=jobs,approvals,schedules,records:meta` | Consistent snapshot at `as_of` | – |
| `GET /v1/projects/{prj}/events?after={cursor}&limit=500&wait=25` | Long-poll event page | Cursor semantics in §6 |
| `GET /v1/projects/{prj}/events/stream` | SSE stream, 15 s heartbeats | `Last-Event-ID` |
| `POST /v1/projects/{prj}/intents` | Submit an intent `{intent_id, kind, body, expected_rev?}`. Returns `201` with `admitted` or `rejected`. | Same `intent_id` and body returns the same result (`200`). A different body returns `409 intent_conflict`. |
| `GET /v1/projects/{prj}/jobs[/{job}]`, `/runs/{run}`, `/runs/{run}/steps`, `/effects/{eff}` | Read projections | – |
| `GET /v1/projects/{prj}/approvals?state=pending`, `/approvals/{apr}` | CEO, render model, digest, expiry | – |
| `POST /v1/projects/{prj}/approvals/{apr}/decision` | `{digest, decision, decided_at, presence_method, device_epoch, offline_signed, signature}`, signed under `kira-decision-v1` ([presence §3](../security/presence-and-intent-authorization.md#3-signature-format-and-domains)) | `Idempotency-Key`. One decision per approval. |
| `POST /v1/projects/{prj}/runs/{run}/cancel` | Sugar for the `run.cancel` intent | As for intents |
| `POST /v1/projects/{prj}/effects/{eff}/reconcile`, `/resolve` | Trigger reconcile, or record a user observation | `Idempotency-Key` |
| `PUT /v1/projects/{prj}/blobs/{sha256}`, `GET …/blobs/{sha256}` | Content-addressed upload and download (with `Range`). The server verifies the digest. | PUT is idempotent by digest |
| `POST /v1/projects/{prj}/transfer/prepare`, `/transfer/abort`, `GET …/transfer` | Transfer control ([authority and data §5.3](../architecture/authority-and-data.md#53-planned-transfer)). `prepare` is presence-signed. | One active transfer per project |
| `POST /v1/transfer/receive` | Target side of a transfer (stream) | Resumable by chunk digest |
| `POST /v1/projects/{prj}/backup` | Create an encrypted backup on the host | `Idempotency-Key` |
| `GET /v1/projects/{prj}/audit?after=` | Security-class events | Cursor |
| `POST /v1/projects/{prj}/replica/ack` (P3) | Tombstone acknowledgement `{tombstone_seq}` | Monotonic |

Restore is **local-only** (CLI or desktop UI on the target machine). It is never exposed over HTTP.

**Holder channel (P2, gated by §7.4).** Phones run no HTTP server, so a remote credential holder or companion keeps an outbound session to the host:

| Method and path | Purpose | Rules |
| --- | --- | --- |
| `POST /v1/holder/permit-challenges` | Submit a fresh `{holder_session_id, challenge_id, wait_ms}` on the authenticated holder channel and wait for a permit or a reconciliation query addressed to this device | `wait_ms` ≤ 25,000. A repeated challenge cannot mint a permit or replay an earlier grant. No cache or retry of the challenge request. |
| `POST /v1/holder/permits/{permit_id}/result` | Report an outcome or answer a reconciliation query for the exact dispatch and permit | `Idempotency-Key`. Require a monotonic holder-ledger transition. A replay rejection is a diagnostic rather than a final outcome for the original execution. |

These two paths are the **only** permit transport. There is no permit polling endpoint, and every other document refers to this table and §7.4.

### 5.1 Host states and listeners

**Two listeners, never one.**

| Listener | Binds | Accepts | Never accepts |
| --- | --- | --- | --- |
| **Control listener** | Loopback, LAN or the user's VPN interface by default | mTLS from pinned devices, or RFC 9421 behind the user's TLS-terminating proxy. Every `/v1/*` path above. | Unauthenticated requests other than `pairing/claim` with a live nonce |
| **Webhook ingress listener** (optional, off by default) | A separate port or socket that the user's reverse proxy or tunnel exposes | `POST /webhooks/<connector_id>/<route_id>` only. Rate and size limits (`webhook_rate`, `webhook_body_max`, [§2.1](#21-contract-constants)) apply before any signature work. The provider signature or JWT is verified before the body is parsed. Replay windows and delivery-ID dedupe apply. | Any `/v1/*` path (`404`), any `GET` that returns data, any project content. It returns only a status code, except the bounded handshake echoes below. |

- The ingress listener enqueues a **wake hint** (connector, `route_id`, provider delivery ID, resource reference). The host then performs a normal delta pull through the egress broker. Ingress never serves or writes project data directly, and an unknown or stale `route_id` is answered `404` and wakes nothing (the stale ingress fence in [authority and data §5.3](../architecture/authority-and-data.md#53-planned-transfer)).
- Exposing the control listener publicly is not a supported default. If the user does it through a proxy, only the RFC 9421 path is accepted there.
- **Handshake echoes.** A connector manifest may declare `sync.handshake` ∈ {`none`, `slack_url_verification`, `graph_validation_token`}. The listener then answers exactly one bounded form, only for a known `route_id` and only within `webhook_handshake_window` after that route's watch was created or renewed: Slack `url_verification` after the Slack signature verifies, with a JSON body holding only the received `challenge`; Microsoft Graph `validationToken` as `text/plain`, echoing only a token of at most 1 KiB of printable ASCII. Outside the window, or for any other route, the request gets `404`. No echo carries project data or reaches the wake queue.
- **Secrets for ingress.** Channel tokens and `clientState` values are 256-bit CSPRNG values stored under `K_secret` of the holder and compared in constant time. OIDC issuer keys for signed pushes (Google Pub/Sub) are cached for at most `jwks_cache_max` and refreshed through the egress broker.

**Locked after reboot.** With passphrase custody ([trust §5.2](../security/trust-and-permissions.md#52-key-hierarchy-and-key-classes)) the host starts in `locked_after_reboot`:

- The control listener authenticates devices against `host.meta` and answers only `GET /v1/host` with `{node_id, api_range, host_state, locked_since, server_time}`. It lists no projects.
- Every other path returns `503 host_locked`. Approvals, intents, streams and permits are unavailable.
- The webhook ingress listener does not start, because verifying a signature needs connection secrets that are still sealed. Providers retry or drop deliveries; after unlock, the next delta pull recovers state. Neon's service profiles note which providers disable an endpoint after repeated failures (for example Slack).
- Unlock is local only: `kirad unlock` on a TTY, or `systemd-ask-password`. A TTY in an SSH session that the user opens on that host counts as the local console; no Kira network API accepts the passphrase. After unlock, recovery runs ([authority and data §9](../architecture/authority-and-data.md#9-transaction-boundaries-and-crash-recovery)) before any listener serves project paths. Paired clients tell the user that the host has been locked since a given time and must be unlocked at its console.

## 6. Event stream: cursors, gaps and ordering

**Event envelope.** `{event_id, lineage_id, epoch, seq, type: "effect.state_changed@1", entity: {kind, id, rev}, recorded_at, actor: {kind: node|system|run, id}, data, redaction}`. Content-bearing data, such as message text, is never inline in events. It is referenced by ID and fetched through the projection endpoints, so access can be checked at read time.

**Cursor.** An opaque base64url encoding of `{v:1, lineage_id, seq}`.

**Guarantees.**

1. Total order per project lineage.
2. For any entity, `rev` increases with `seq`.
3. Gapless `seq` above the compaction watermark.

**Client rules.**

- If `seq ≠ last + 1`, refetch with `after=last`.
- On `410 cursor_expired`, fetch a snapshot.
- If `lineage_id` differs from the stored one, stop applying events and show the lineage-conflict UI ([authority and data §8](../architecture/authority-and-data.md#8-backup-export-and-clone-safe-restore)).
- Unknown `type` values are stored and shown generically, and the cursor still advances.

**Cancellation and revocation order.** A `run.cancel` or `grant.revoke` admitted at `seq = s` takes effect for every TX5 that commits after `s`. Those dispatches are refused with `run_cancelled` or `grant_revoked`. For an effect whose TX5 committed before `s`:

- If the executor's broker observes `s` before its first request byte, it aborts with `not_sent(cancelled_presend)`. This is a best-effort narrowing of the window ([authority and data §9.1](../architecture/authority-and-data.md#91-dispatch-interval-authority-commit-to-first-byte)).
- Once the first byte is written, let the call return and record its outcome. The cancel event lists attempts with a durable `first_byte_at` in `already_dispatched[]` and may list `unresolved_effects[]` when a prior dispatch could have sent bytes without recording them. A missing first-byte record cannot justify reporting that the action was stopped.
- A permit already issued to a remote holder is not recalled by message. The holder's own check of the cancellation fence and the permit's short expiry bound it (§7.4).

In-flight **inference** streams *are* aborted on cancel, and their charge becomes `settled` (partial) or `uncertain`.

## 7. Effect connector SPI (contract for Neon)

### 7.1 Manifest fields

Every connector operation ships a manifest entry, and the Core refuses to register an operation with missing fields. Neon's four SPI amendments ([review §2.1](../planning/reviews/neon.md#21-effect-connector-spi-vs-real-oauth-attachment-streaming--watch-lifecycle)) are adopted below as `resolution_reads`, `auth_prepare`, `watch_lifecycle` and the split `reconcile` modes.

| Field | Meaning |
| --- | --- |
| `connector_id`, `version`, `operation`, `op_class` | Identity. `op_class` ∈ {`read`, `write`, `send`, `delete`, `privileged`, `spend`}. Neon's risk classes map onto these ([trust §4](../security/trust-and-permissions.md#4-grants-modes-and-offline-behaviour)). |
| `input_schema` | JSON Schema for the arguments the model may propose |
| `canonicalize` | Rules turning proposed arguments into CEO `targets` and `content`: resolve aliases, normalize addresses, attach blob digests |
| `resolution_reads` | The `read` operations `canonicalize` may call, each needing a read grant. Unavailable resolution fails closed with `cannot_canonicalize` ([trust §6](../security/trust-and-permissions.md#6-canonical-approval-and-toctou)). |
| `auth_prepare` | How the holder obtains a ready credential: `static_key`, `oauth_refresh{rotating: bool}`, or `app_token` (a GitHub App installation token only for a BYO App whose private key the user stores on their own node; Kira holds no app key). §7.2. |
| `watch_lifecycle` | For connectors with push: create, renew-before (≤50% of TTL), teardown operation and which credential it needs, and whether teardown needs the creating OAuth client |
| `recipients_determined_by_service` | Boolean. True forces review-only and forbids standing approval. |
| `idempotency` | `none`, `provider_key{where, window}`, or `natural_key{fields}`. **`provider_key`** is allowed only where the provider documents that a repeated request with the same key is rejected or returns the original result within `window`; it is the only class that permits a retry. **`natural_key`** is a client-chosen identifier (for example a resource UUID) that the provider does not document as duplicate-safe. It is **reconcile-only**: it may help confirm, never proves absence and never authorizes a retry. A client-specified Google Calendar event `id` or `iCalUID` is `natural_key` at most, because Google states that ID collisions may not be detected at creation ([events.insert](https://developers.google.com/workspace/calendar/api/v3/reference/events/insert)). Gmail `messages.send` uses `none`. The published send contract supplies no idempotency key or preservation guarantee for a caller's `Message-ID`. A possible `X-Kira-Effect-Id` correlation in Sent is a `heuristic_query`, gated by an authorized read and proof that the header survives. [Gmail profile](../integrations/service-profiles.md#21-gmail-api) |
| `reconcile` | `none`, or `authoritative_key{read_operation}` (a lookup the provider documents as complete for that key; may confirm or prove absent), or `heuristic_query{read_operation, correlation_field}` (may confirm only on a Kira correlation token; never proves absent). Reconcile must use only `read` grants and must not write. |
| `classify` | Mapping from transport and provider results to `confirmed{external_ref}`, `rejected{reason}` (definitely not applied) or `unknown` |
| `execution` | `external` (default) or `local_effect`. A `local_effect` operation writes only the authority's own journal (for example the bundled project note). Its TX5 commits the record write and `confirmed{provider_receipt=local}` in one FULL transaction, so it can never be `outcome_unknown`. It still needs the approval, grant and taint rules of its `op_class`. |
| `egress` | Destination patterns for the broker allowlist |
| `grants_required` | Separate read and write scopes. A write token is never used for reads where the issuer offers split scopes. |
| `limits` | Payload maximum, rate limits, timeouts |
| `sync` | For read connectors: delta-cursor kind (`historyId`, `syncToken`, `deltaLink`, page token), cursor-expiry handling (`410 GONE` leads to a full resync), an optional `wake_hint` webhook schema, its `handshake` kind (§5.1) and whether the webhook path needs a publisher-held secret (if so, the webhook path is excluded and polling is used). Polling is mandatory. Webhooks are optional ([system §7.1](../architecture/system.md#71-connector-modes-by-placement)). |
| `tool_list_digest` | For MCP-backed operations ([trust spec §8](../security/trust-and-permissions.md#8-egress-ssrf-and-injection)) |

Pure-function requirements:

- `render_request(CEO, prepared_auth) → request` is deterministic and has no I/O.
- `classify(result) → outcome` has no I/O.
- Only the egress broker sends. `canonicalize` reads and `auth_prepare` refreshes also go through it, as separate requests with their own destinations.

### 7.2 Dispatch pipeline and I/O placement

| Stage | When | I/O | Inside a DB transaction? | Failure result |
| --- | --- | --- | --- | --- |
| 1. `canonicalize` + `resolution_reads` | Before the CEO and before any approval card | Declared reads only | No. The result is committed in TX3. | `blocked(cannot_canonicalize{offline, read_grant_missing, credential_locked, ambiguous, not_found})` |
| 2. Approval | User decision (TX4) | – | TX4 | – |
| 3. `auth_prepare` (CredentialInjector) | After approval, before TX5, on the credential holder | Token endpoint only | **No.** Never holds a journal write lock across network I/O. | `waiting(credential{issuer_auth_failed})` or connection `needs_credential` |
| 4. TX5 | After preflight | – | TX5 (FULL): all rechecks, including connection `ready` and current `auth_generation` | `blocked(...)` with a typed reason |
| 5. `render_request` | After TX5 | None (pure) | No | Bug: `not_sent(egress_denied)` |
| 6. Egress broker send | After the pre-send fence check | The effect request | No. `first_byte_at` is journaled after the first write. | Result classes in [authority and data §9.1](../architecture/authority-and-data.md#91-dispatch-interval-authority-commit-to-first-byte) |
| 7. TX6 | On result or timeout | – | TX6 (FULL) | – |

**Single-flight refresh and rotating refresh tokens.**

- At most one refresh runs per `(connection_id, holder_node_id)`. Concurrent dispatches wait for its result.
- For a rotating refresh token (single use, as with Jira Cloud 3LO), the holder writes the **new** refresh token to its secret store with a flush *before* it uses the new access token, and it keeps the previous token until that write is durable. A crash between the issuer's response and that write may lose the only valid refresh token; the connection then becomes `needs_credential`, which is visible and never a silent loop. A refresh is never retried with an already-used refresh token unless the issuer documents a reuse grace period.
- The refreshed access token stays in memory with an `auth_generation`. It is never journaled or transferred.

### 7.3 Outcome classification and reconciliation

- `classify` returns `rejected` only for documented definitely-not-applied responses. Timeouts, resets, `5xx` and unknown responses are `unknown`.
- **A negative query never proves a write failed.** Only `authoritative_key` may move `reconciling → rejected`. A `heuristic_query` with no match returns `outcome_unknown`, whether or not it covered the whole mailbox, channel or index.
- **Correlation evidence.** `reconciled_by_query` requires the exact Kira correlation token bound to the approved effect, the same account, and the same resolved target set. Examples include a validated custom Gmail MIME header and Slack message metadata. Incomplete target evidence or a similar text, timestamp, or subject is only a suggestion for `user_resolved`. `confirmed` records provider acceptance. Recipient delivery and read state are separate.
- Before **any** replay (the provider-key retry or a not-sent re-dispatch), the authority checks the original idempotency proof (`first_byte_at` with the key, or a journaled `not_sent`), the connection scope and account, the dedupe window or approval expiry, and that no cancel or revoke has been admitted ([authority and data §4.2](../architecture/authority-and-data.md#42-effect-and-approval)).

### 7.4 Remote-holder dispatch permit

This answers Astra's control-plane inspection and walkthrough 3. It applies when the credential holder for a consequential effect is a different node from the authority, for example a host project whose Gmail credential stays on the phone, or a companion running a local tool under a CEO.

**Gate.** Until AT-API-08 passes on the declared targets, the authority **does not dispatch consequential effects through a remote holder**. The effect blocks with `holder_permit_unproven` and the job shows `waiting(credential)` naming the holder, with credential handoff or re-authorization on the authority as the user's options. `read` operations, including reconcile reads, may use a live holder session.

**Permit.** After TX5, the authority signs with the current epoch key `K_auth(lineage, epoch)` ([presence §2](../security/presence-and-intent-authorization.md#2-key-set-and-lifecycle)):

`DispatchPermit{permit_id, dispatch_id, effect_id, effect_revision, digest, lineage_id, epoch, holder_node_id, holder_device_epoch, holder_session_id, challenge_id, grant_id, grant_epoch, connection_id, auth_generation_min, cancel_fence_seq, ttl_ms, issued_at, not_after}`

- **Challenge and deadline.** The holder records a fresh challenge on an authenticated live session and starts a suspend-aware monotonic deadline before sending the challenge. The authority issues at most one permit for that session and challenge, after TX5 and a fresh check of pending revocation. The holder’s countdown includes challenge transit and response delay. At the pre-byte handoff, elapsed time from challenge creation must be less than `ttl_ms`, capped at 30 seconds. `issued_at` and `not_after` drive authority-side diagnostics and timeout. Host or holder wall-clock skew cannot extend the holder deadline. If the platform cannot establish freshness, fail closed. Lock, suspend, disconnect, restart, or session replacement invalidates every unanswered challenge and unspent permit on that session. The authority never queues permit delivery to an offline holder.
- **Before the first byte.** Verify the signature against the pinned key for the current epoch (a key for a relinquished epoch is rejected), the holder and device epoch, the exact live session and challenge, lineage and authority epoch, grant, effect digest, credential readiness, and the latest observed cancellation fence. Check freshness again after any local lock, journal flush, or transport preparation that can delay the send. The holder durably consumes `permit_id` before the first request byte. Consumption or challenge replay cannot authorize another send.
- **Reports.** `permit_rejected{expired, replayed, wrong_holder, stale_session, epoch_stale, grant_stale, holder_locked, credential_unavailable, cancelled}` explains why a particular presentation failed. Only an authenticated, durable `not_sent{reason}` for the exact dispatch and permit closes it as definitely not sent. It requires a holder-ledger transition that permanently prevents any later send for that permit and establishes that no bytes left. Other reports are `sent_confirmed{external_ref}`, `sent_rejected{reason}`, and `sent_unknown`. A replay rejection or a response from a different holder cannot settle the original execution.
- **Reconciliation and limits.** No definitive report by the authority deadline yields `outcome_unknown`. On reconnect, a durable no-send report from the bound holder can settle it. A missing record, `consumed_no_result`, or elapsed timer leaves the outcome uncertain. Use a provider-backed reconciliation path when available. Reconnect never creates or retransmits an effect. A revocation the holder has yet to observe can race an already-issued permit within its short deadline. A request whose bytes have left cannot be recalled by the permit protocol.

## 8. Versioning, compatibility and reconnect

- The path carries the **major** version (`/v1`). The `Kira-Api-Version` header carries the **minor** version.
- The host advertises `[min, max]` and serves at least N−1 minor versions. Additive fields and new enum values are minor changes. Clients map unknown enum values to an `unknown` display state and must not act on them. A removal or semantic change requires a new major version.
- An event type carries its own major version (`@1`). The authority may emit both versions during a migration window.
- **Schema and transport skew.** A transfer or replica stream between nodes whose journal schema versions are not mutually readable is refused with `426 upgrade_required`.
- **Reconnect sequence:**
  1. `GET /v1/host`, and compare lineages per project.
  2. Deliver any held `lineage.supersede` or `lineage.adopt` notice for a lineage the host reports (`POST /v1/lineage-notices`) before anything else.
  3. If the lineage is unchanged, resume events from the stored cursor. If it changed, follow the conflict or resync flow.
  4. Re-fetch open approvals before showing any approval control.

## 9. Error model

The format is `application/problem+json` ([RFC 9457](https://www.rfc-editor.org/rfc/rfc9457)) with the fields `type: "urn:kira:problem:<code>"`, `title`, `status`, `code`, `detail` (redacted), `retryable`, `retry_after_ms?`, `current_rev?` and `authority?`.

| Code | HTTP | Retryable | Client action |
| --- | --- | --- | --- |
| `invalid_request`, `schema_unsupported` | 400 | No | Fix the input |
| `unauthenticated`, `device_revoked` | 401 | No | Re-pair |
| `forbidden`, `presence_required`, `offline_not_allowed`, `role_not_permitted` | 403 | No | Show the reason. For presence, ask for the OS prompt and resubmit a new signature. |
| `not_found` | 404 | No | – |
| `not_authority` | 409 | No | Use the `authority` hint and show the move state |
| `authority_draining` | 503 | Yes, after the transfer | Wait, and show "moving" |
| `lineage_superseded` | 409 | No | Conflict UI |
| `intent_conflict`, `idempotency_mismatch` | 409, 422 | No | Bug or tampering. Log it. |
| `revision_conflict` | 412 | After a refetch | Show the diff |
| `approval_digest_mismatch`, `approval_expired`, `approval_consumed` | 409 | No | Refetch the approval |
| `grant_revoked`, `consent_changed`, `route_changed`, `run_cancelled` | 409 | No | Show the reason |
| `budget_exhausted`, `limit_exceeded`, `budget_exceeds_approved` | 409 | No | Show the limit. `budget_exceeds_approved` means a dispatch reservation would exceed the approved `cost_ceiling`; a new approval is needed. |
| `project_archived` | 409 | No | Offer unarchive |
| `rate_limited` | 429 | Yes | Honour `retry_after_ms` |
| `host_locked` | 503 | Yes, after console unlock | Show "Host locked since …" |
| `cannot_canonicalize`, `resolution_changed`, `auth_stale` | 409 | No | Show the reason. A changed resolution needs a new revision. |
| `permit_expired`, `permit_replayed`, `holder_not_ready` | 409 | No | Holder-side rejection. Never retried with the same permit. |
| `cursor_expired` | 410 | No | Fetch a snapshot |
| `upgrade_required` | 426 | No | Update |
| `storage_full` | 507 | Yes, after freeing space | Prompt the user |
| `internal`, `unavailable` | 500, 503 | Yes, with backoff | – |

## 10. Input safety

- **Size limits:** body ≤1 MiB, JSON depth ≤32, string field ≤256 KiB, array ≤10,000 items. Blobs ≤100 MiB by default; Neon's media spec may set per-type limits.
- **Validation.** Strict schema validation on intents. Recipients are normalized (IDNA A-label for domains, lowercased domain part) **before** the CEO is built. User content is never normalized, because changing it would change meaning, and the digest covers the exact bytes.
- **Rate limits.** 50 requests per second per device, and 10 intents per second per project.
- **Model output** is treated like any other untrusted input: it may appear only inside intent bodies of kind `turn.*` that the authority itself produced, never in headers or paths.

## 11. Cross-references for Astra and Neon

| Their concept | Maps to |
| --- | --- |
| Astra **Run** ([lifecycle](../runtime-agents/agent-lifecycle.md)) | Run, Step and Attempt (§3). "Admit run" is `intents.submit(job.create or turn.submit)`. "Request effect" is the Effect lifecycle. "Reconcile / recover" is the authority's recovery on open ([authority and data §9](../architecture/authority-and-data.md#9-transaction-boundaries-and-crash-recovery)). |
| Astra **route and capability** ([registry](../providers/registry.md)) | The inference step's attempt carries `route_id`, `operation`, `reservation_id` and `policy_snapshot`. The route is re-resolved at TX2. A changed destination or payer gives `route_changed`. |
| Astra **job status** ([tasks](../features/tasks-and-notifications.md)) | Job projection = root run state, `wait_reason`, `unresolved_effects[]`, placement (`authority`, `executor`, `credential_holders[]`, `needs_online[]`), `as_of`. |
| Neon **connector manifests** | §7 SPI |
| Neon **voice turn** | `voice.user_turn_commit` and `voice.assistant_turn_commit` ([native transport §3](../security/native-transport-egress.md#3-voice-turn-semantics-replaces-the-earlier-single-commit)). A tool proposal is admitted only after its user turn is committed, from the media client that committed it, in the current `turn_generation`. Older generations get `denied(stale_turn)`. History records the **played estimate**, never a claim that the user heard it. |
| Neon **`blocked_holder_offline` / `waiting_for_companion`**, and the device spec's `blocked(holder_offline)`, `blocked(os_permission_revoked)`, `paused_holder_locked`, `cancel_pending_delivery` | `waiting(credential)` or `waiting(executor)` with the `wait_detail` values in §3, plus `holder_node_id` and `needs_online[]` on the job projection. `cancel_pending_delivery` is a `run.cancel` intent not yet received by the authority. |
| Neon **companion "signed CEO + lease_epoch"** | A §7.4 permit, carried alongside the companion execution lease. The lease bounds local process lifetime; the permit authorizes one effect. |
| Neon **voice session token** | Minted per session after route and consent checks, memory only, discarded on any `consent_rev`, route or payer change ([trust §5.3](../security/trust-and-permissions.md#53-credential-placement-and-handoff)) |
| Neon **MCP `input_required` (MRTR) and ACP `session/request_permission`** | Become a `waiting(input)` or an Effect in `awaiting_approval`. Remote prompts never approve themselves. |

## 12. Acceptance

| ID | Scenario | Pass |
| --- | --- | --- |
| AT-API-01 | Submit the same intent 3 times across a crash. Submit the same `intent_id` with a different body. | One admission. The second case returns `intent_conflict`. |
| AT-API-02 | Drop events, reorder SSE delivery, compact the journal below the client cursor | Gap detected and refetched. `410` leads to a snapshot. The final projection equals the authority's state. |
| AT-API-03 | Cancel concurrently with an approved effect, under three orders: cancel before TX5, cancel between TX5 and the first byte, cancel after the first byte | Before TX5: refused. Between: `not_sent(cancelled_presend)` when the broker observes the cancel first, otherwise sent. After: sent and listed. `already_dispatched[]` lists exactly the attempts with `first_byte_at`. Zero automatic retransmissions. |
| AT-API-04 | Client N−1 minor against a host with a new enum value | Displays `unknown`. Takes no action. Cursor continues. |
| AT-API-05 | Request signed with the RFC 9421 alternative behind a TLS proxy: replay, altered path, skew of 6 min | All rejected |
| AT-API-06 | Voice proposal with a stale `turn_generation` | `denied(stale_turn)`. No approval is created. |
| AT-API-07 | Rotating-refresh-token fixture: 10 concurrent dispatches, crash between the issuer response and the secret-store write, and a revoke plus re-authorization between preflight and TX5 | One refresh at a time. No journal write lock held during refresh. Crash yields `needs_credential`, never a loop. The stale `auth_generation` is refused at TX5. (Pairs with Neon's AT-CONNECT-02.) |
| AT-API-08 | Deliver a 30-second permit after 60 seconds with the holder’s wall clock 120 seconds behind. Repeat across suspend, reconnect, lock, process death before or after consumption, duplicate delivery, wrong session or holder, two permits for one effect revision, and cancellation between issue and send. | Verify the original monotonic deadline at the first-byte boundary. Zero sends from stale, replayed, expired, or unproven sessions. Only an authenticated durable no-send transition settles a never-sent dispatch. Process death, missing reports, and replay of a consumed permit leave the original outcome uncertain unless reconciled. Zero duplicate sends and zero queued or reusable permits. |
| AT-API-09 | Webhook ingress listener receives `/v1/*` paths, a bad signature, a replayed delivery, a delivery to an old `route_id`, a 1 MiB body, a flood above `webhook_rate`, and Slack and Graph handshakes inside and outside `webhook_handshake_window` | `404` for `/v1/*` and old routes, `401` for a bad signature, dedupe for the replay, `413` and `429` before signature work. Handshakes are echoed only inside the window for a known route, with only the challenge bytes. Zero project data in any response. (Pairs with Neon's AT-CONNECT-05 and AT-HOST-01.) |
