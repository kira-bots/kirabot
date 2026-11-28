# Authority, data, durable jobs and sync (F-DATA, F-SYNC)

Owner: Opus 5.5 (High). Date: 2026-11-23. Status: **selected planning baseline after peer review** (change log in [Opus review §7](../planning/reviews/opus.md#7-final-targeted-revision-after-neon-and-astra-reviews)). Documentary contract only; no fault, power-loss or device test has been executed. Decisions: [ADR-001](../decisions/foundations.md#adr-001-placement-and-project-authority) and [ADR-004](../decisions/foundations.md#adr-004-data-durable-jobs-and-sync). Product UX for jobs, memory and notifications is Astra's ([tasks](../features/tasks-and-notifications.md), [memory](../features/conversations-and-memory.md)). This file defines the authoritative semantics those UX drafts consume. Canonical names are fixed in [control plane §3](../api-specifications/control-plane.md#3-canonical-names-and-state-owners).

Requirements covered:

- R-DATA-01 (F-DATA) and R-DATA-02 (F-SYNC).
- The core semantics of R-JOBS-01/02 and R-TOOLS-01.
- The storage side of R-MEMORY-02.

## 1. Principles

1. **One journal per project, one writer.** The project authority's Kira Core is the only process that commits to a project's journal. Every other node submits *intents* and reads *events*.
2. **State tables plus an append-only event log, in the same transaction.** This is not event sourcing. Tables are the source of truth for queries. Events are the ordered change feed for clients, audit and replicas.
3. **Durability at step granularity.** Every network side effect, whether inference or connector, is bracketed by a committed "before" record and a committed "after" record. The framework's checkpoints are never relied on ([ADR-003](../decisions/foundations.md#adr-003-agent-runtime-adapters-koog-optional-no-fork)).
4. **At-most-once dispatch per effect attempt.** Kira never assumes an external system is exactly-once. A resend happens only through a fresh effect with a fresh approval, or through a declared provider idempotency key that was transmitted with the original request.
5. **Clones are new lineages.** A restored or copied database never continues the old identity.

## 2. Data model

```mermaid
erDiagram
  LINEAGE ||--o{ EPOCH : "activates"
  LINEAGE ||--|| PROJECT : "identifies"
  PROJECT ||--o{ EVENT : "journals"
  PROJECT ||--o{ INTENT : "receives"
  PROJECT ||--o{ SCHEDULE : "owns"
  SCHEDULE ||--o{ OCCURRENCE : "materialises"
  OCCURRENCE |o--o| JOB : "admits"
  INTENT |o--o| JOB : "admits"
  JOB ||--o{ RUN : "executes"
  RUN ||--o{ RUN : "delegates (child)"
  RUN ||--o{ STEP : "contains"
  STEP ||--o{ ATTEMPT : "tries"
  STEP |o--o{ EFFECT : "proposes"
  EFFECT ||--o{ APPROVAL : "decided by"
  EFFECT }o--|| CONNECTION : "via"
  EFFECT }o--o| GRANT : "authorised by"
  GRANT }o--|| CONNECTION : "scopes"
  BUDGET ||--o{ RESERVATION : "holds"
  ATTEMPT |o--o| RESERVATION : "charges"
  EFFECT |o--o| RESERVATION : "charges"
  PROJECT ||--o{ RECORD : "stores"
  RECORD ||--o{ DERIVED : "derives"
  RECORD ||--o{ TOMBSTONE : "erased as"
  ATTEMPT ||--o{ RECEIPT : "retrieval receipt"
  PROJECT ||--o{ BLOB : "content-addressed"
  EVENT ||--o{ OUTBOX : "delivers"
  PROJECT ||--o{ TIMER : "arms"
```

| Entity | Key | Essential fields | Mutability |
| --- | --- | --- | --- |
| Lineage | `lineage_id` (UUIDv7) | `parent_lineage_id`, `reason` (`create`, `restore`, `fork`), `root_auth_pubkey` (epoch 1 key), `status` (`active`, `recovery`, `relinquished`, `superseded`) | Status only |
| Epoch | (`lineage_id`, `epoch`) | `holder_node_id`, `auth_pubkey` (`K_auth(lineage, epoch)`, certified by the previous epoch's relinquish record), `activated_at`, `relinquished_at`, `relinquish_sig`, `start_seq` | Append, then set relinquish once |
| Project | `project_id` (UUIDv7, stable across lineages) | `lineage_id`, `current_epoch`, `key_class` (`strict`, `background`), `policy_rev`, `name` | Versioned |
| Event | (`lineage_id`, `seq`) plus `event_id` | `type@ver`, `entity`, `epoch`, `actor`, `recorded_at`, `payload` (≤16 KiB inline, otherwise a blob digest), `redaction_class` | Immutable |
| Intent | `intent_id` (client UUIDv7) | `kind`, `submitted_by`, `body_digest`, `state` (`received`, `admitted`, `rejected`), `result_ref` | Once |
| Job | `job_id` | `origin` (`user`, `occurrence`, `delegation`), `occurrence_id?`, `profile_rev`, `state`, `budget_id`, `placement` | State |
| Run | `run_id` | `job_id`, `parent_run_id?`, `branch_key?`, `state`, `wait_reason?`, `lease_epoch`, `lease_owner`, `lease_expires_at`, `depth` | State, lease |
| Step | `step_id` | `run_id`, `ordinal`, `kind` (`inference`, `effect`, `delegate`, `wait`, `pure`), `state`, `input_ref`, `output_ref` | State |
| Attempt | `attempt_id` | `step_id`, `n`, `started_at`, `sent_at?`, `ended_at`, `outcome`, `charge_state` (`none`, `reserved`, `settled`, `uncertain`), `external_ref` | Once per field |
| Effect | (`effect_id`, `revision`) | `connection_id`, `operation`, `op_class` (`read`, `write`, `send`, `delete`, `privileged`, `spend`), `execution` (`external`, `local_effect`), `canonical_ref`, `digest`, `cost_ceiling`, `mode` (`direct`, `review`), `state`, `idempotency_key?`, `external_ref?`, `reconcile` | State. A new revision gets a new digest. |
| Approval | `approval_id` | `effect_id`, `effect_revision`, `digest`, `decision`, `decided_by_node`, `signature`, `expires_at`, `consumed_at?`, `bound_epoch` | Decide once, consume once |
| Grant | `grant_id` | `connection_id`, `operations`, `resources`, `purpose`, `mode_ceiling`, `expires_at`, `grant_epoch`, `revoked_at?` | Revocation bumps `grant_epoch` |
| Connection reference | `connection_id` | Pinned `consent_rev`, per-project `quarantine`. The connection's metadata (kind, account label, holder, `auth_generation`) lives in the **node journal** ([node state §2](node-state-and-recovery.md#2-node-journal)). | Versioned |
| Budget / Reservation / Slice acceptance | `budget_id` / `reservation_id` / `slice_id` | scope, unit, limit and period / `amount_max`, `actual?`, `state` (`held`, `settled`, `uncertain`, `released`) / accepted amount and return record ([node state §3](node-state-and-recovery.md#3-connection-period-caps)) | State |
| Schedule / Occurrence | `schedule_id` and `rule_rev` / `occurrence_id` (deterministic, [§10](#10-recurrence-timezones-and-occurrence-identity)) | rule, `tz`, `tzdb_version`, `missed_policy` / `logical_local`, `logical_utc`, `fold`, `state`, `valid_until` | Rule versioned. Occurrence state only. |
| Timer | `timer_id` | `due_at_utc`, `kind`, `ref`, `state` | Arm, fire, cancel |
| Record / Derived / Tombstone | `record_id` and `revision` / `derived_id` / `record_id` | collection, provenance, trust, `taint_labels[]` ([trust §4.1](../security/trust-and-permissions.md#41-sticky-taint-and-source-lineage)), classification, `retention_until` / `derived_from[]`, `taint_labels[]`, `valid` / `deleted_at`, `deletion_seq` | Revisions. A tombstone is permanent. Taint labels only grow, except through the declassification act in trust §4.1. |
| Blob | (`project_id`, `sha256`) | size, mime, `dek_wrapped`, retention | Delete only by crypto-shred ([§7](#7-memory-provenance-and-deletion)) |
| Outbox / Delivery | `outbox_id` | `event_seq`, `channel`, `target_node`, `dedupe_key`, `state`, `attempts`, `next_try_at`, `expires_at` | State |
| Dispatch attempt | `dispatch_id` | `effect_id`, `effect_revision`, `n`, `tx5_seq`, `executor_node_id`, `reservation_id?` (≤ the effect's `cost_ceiling`), `permit_id?`, `first_byte_at?`, `result_class` (§9.1), `auth_generation` | Once per field |
| Watch | `watch_id` | `connection_id`, `lineage_id`, `epoch`, `provider_channel_id`, `resource_id`, `route_id` (opaque, per lineage and epoch), `channel_token_hash`, `expires_at`, `renew_at`, `state` (`active`, `teardown_pending`, `torn_down`, `orphaned`, `invalid`) | State. Channel and route IDs are never reused. |
| Sync cursor | (`connection_id`, `resource`) | `kind` (`historyId`, `syncToken`, `deltaLink`, page token), `value`, `fetched_at`, `state` (`valid`, `needs_verify`, `needs_full_resync`) | State |

Content-addressed blob keys are **per project**, so a digest collision across projects reveals nothing. This follows Astra's requirement in the [memory spec](../features/conversations-and-memory.md).

## 3. Event linearization, cursors and limits

- **Total order per project lineage.** SQLite serializes writers, so `seq` is assigned in commit order and is gapless within a lineage. Compaction may later delete low-value events. It records a `compacted_through` watermark, and a cursor below the watermark gets `410 cursor_expired` ([control plane §6](../api-specifications/control-plane.md#6-event-stream-cursors-gaps-and-ordering)).
- **Across epochs** `seq` continues, because a transfer copies the journal. **Across lineages** it does not: a cursor carries `lineage_id`, and a lineage mismatch forces a snapshot resync.
- **No cross-project order** is defined or promised.
- **Limits (proposed policy defaults, enforced at admission):**
  - inline event payload ≤16 KiB;
  - effect canonical payload ≤1 MiB, with attachments as blobs;
  - parallel fan-out ≤8 branches per step;
  - delegation depth ≤3;
  - ≤200 steps per run;
  - ≤1,000 progress events per run (older ones coalesced);
  - ≤64 armed timers per run.
  
  Exceeding a limit returns a typed denial and never truncates silently.

## 4. State machines

Names here are canonical, and downstream specs must use them ([control plane §3](../api-specifications/control-plane.md#3-canonical-names-and-state-owners)).

### 4.1 Run

```mermaid
stateDiagram-v2
  [*] --> admitted
  admitted --> running : lease acquired
  running --> waiting : approval / input / credential / executor / timer / budget / storage
  waiting --> running : condition satisfied (journaled event)
  running --> cancelling : cancel observed by authority
  waiting --> cancelling : cancel observed
  cancelling --> cancelled : no step in flight
  running --> completed
  running --> partial : join rule met with failed optional branch
  running --> failed
  waiting --> failed : wait deadline
  cancelled --> [*]
  completed --> [*]
  partial --> [*]
  failed --> [*]
```

Unresolved effects (`outcome_unknown`) are listed **separately** on a terminal run. They never block the terminal state and are never hidden by it. Astra's `proposed` state belongs to *intent*, before admission.

### 4.2 Effect and approval

```mermaid
stateDiagram-v2
  [*] --> proposed
  proposed --> awaiting_approval : mode=review
  proposed --> approved : mode=direct (grant allows, no taint)
  proposed --> denied : policy denies
  awaiting_approval --> approved : valid decision (digest + signature)
  awaiting_approval --> denied : user denies
  awaiting_approval --> expired : expiry / authority transferred / grant revoked
  approved --> blocked : recheck fails at dispatch (grant, consent, budget, route)
  blocked --> expired
  approved --> dispatch_started : TX5 commits (approval consumed)
  dispatch_started --> approved : not_sent proof (§9.1), approval unexpired
  dispatch_started --> confirmed : receipt
  dispatch_started --> rejected : documented rejection
  dispatch_started --> outcome_unknown : timeout / crash / ambiguous error
  outcome_unknown --> reconciling : connector declares reconcile and read grant valid
  reconciling --> confirmed
  reconciling --> rejected
  reconciling --> outcome_unknown : inconclusive
  outcome_unknown --> dispatch_started : eligible provider-key retry
  outcome_unknown --> user_resolved : user records observation
  confirmed --> [*]
  rejected --> [*]
  denied --> [*]
  expired --> [*]
  user_resolved --> [*]
```

- `rejected` requires documented provider evidence that the action was definitely not applied. A transport status alone is insufficient. Ambiguous results remain `outcome_unknown`.
- **A negative query never proves that a write failed.** `reconciling → rejected` requires an `authoritative_key` lookup that the provider documents as complete for that key (for example a lookup by the client-supplied resource UUID). A `heuristic_query` that finds nothing returns to `outcome_unknown`, whatever the search covered ([control plane §7.3](../api-specifications/control-plane.md#73-outcome-classification-and-reconciliation)).
- `confirmed` carries `confirmation_basis` ∈ {`provider_receipt`, `authoritative_key`, `reconciled_by_query`}. `reconciled_by_query` requires a match on a Kira-generated correlation token in the same account and target set as the CEO. A text or timestamp similarity match is only a *suggestion* shown to the user, who may record `user_resolved`.
- An `outcome_unknown` effect may reconcile automatically. A retry of the same request under its original provider-enforced idempotency key follows the rule below. Any replacement is a **new effect** with a new `effect_id`, fresh approval, and a `supersedes` reference. A heuristic lookup or timer expiry cannot authorize a replacement.
- `dispatch_started → approved` requires durable **not-sent proof** for that attempt (§9.1). A new TX5 can admit another attempt for the same immutable effect under its original, unexpired authorization and configured retry limit. The approval remains consumed for that effect. Recheck permission, revision, recipient, and cancellation before dispatch. Allow at most three attempts per revision.
- A **provider-key retry** requires `idempotency=provider_key`, the original `first_byte_at` record with the key in the rendered request, unchanged request and connection scope, valid authorization, an unexpired provider deduplication window, and a current cancel and revocation check. Enforce the retry limit in a new TX5. When a check fails the effect stays `outcome_unknown`. [Connector SPI](../api-specifications/control-plane.md#7-effect-connector-spi-contract-for-neon)

**The only three ways an effect request can be sent again** (constants in [control plane §2.1](../api-specifications/control-plane.md#21-contract-constants)):

| Case | Required proof | Reservation | Authorization |
| --- | --- | --- | --- |
| **Not-sent re-dispatch** | A durable `not_sent` for the last attempt: journaled by the authority's own broker before any write, or an authenticated holder-ledger `not_sent` for that exact permit ([control plane §7.4](../api-specifications/control-plane.md#74-remote-holder-dispatch-permit)) | New reservation in the new TX5, ≤ `cost_ceiling`, else `budget_exceeds_approved` | The original approval, unexpired; at most `not_sent_attempts_max` attempts |
| **Provider-key retry** | `idempotency=provider_key`, `first_byte_at` with the key, the provider's documented duplicate rejection within its window | New reservation ≤ `cost_ceiling`; the earlier uncertain charge stays held | The original approval, unexpired |
| **Everything else** (`natural_key`, `heuristic_query`, `none`, an expired approval, an admitted cancel or revoke) | – | – | Only a **new effect** with a fresh approval and `supersedes`. A timer, a reconnect or a negative lookup never qualifies. |

A `local_effect` has no re-dispatch case, because its TX5 is also its outcome.

### 4.3 Occurrence and job

`pending → admitted → (job runs)`, or `pending → skipped | coalesced | expired`. A job's state mirrors its root run. A job with `origin=occurrence` has exactly one occurrence, and the occurrence admits at most one job (unique index on `jobs.occurrence_id`).

### 4.4 Inference attempt charges

`reserved` (TX2) → `settled` (usage received) | `uncertain` (request sent, with no usage because of a lost response or crash after `sent_at`). An uncertain charge keeps its reservation held until settlement: a provider usage report, user settlement, or budget-period rollover with an explicit note. This follows Astra's registry rule.

## 5. Leases, fencing and single writer

1. **Process exclusivity.** On open, the Core takes an exclusive OS file lock on `<project>.lock`. It then writes a fresh `authority_session_id` row, conditional on lineage `status=active` and on this node being the epoch holder. Every write transaction checks `session_id` and `epoch` in its `WHERE` clause. This protects against filesystems where advisory locks are unreliable.
2. **Run leases** (inside one authority, for concurrent workers): `UPDATE runs SET lease_owner=?, lease_epoch=lease_epoch+1, lease_expires_at=? WHERE run_id=? AND (lease_expires_at < now OR lease_owner=?)`. Every subsequent write for that run includes `AND lease_epoch = :mine`, so the lease epoch acts as a fencing token. A stale worker's write affects zero rows and the worker aborts.
3. **Leases are not cross-node fences.** Two lineages never share a database, so fencing between nodes comes from lineage, epoch and the relinquish protocol, plus *external* credential rotation for loss cases ([§8](#8-backup-export-and-clone-safe-restore)). Astra's observation that local epochs cannot fence a disconnected old owner is accepted as a design premise.

### 5.1 Five separate mechanisms that are never merged

The edge reviews showed that one "lease" word was covering five different things. Each has its own owner, state and failure meaning, and none implies another.

| Mechanism | Held where | What it proves | What it never proves | State surfaced |
| --- | --- | --- | --- | --- |
| **Journal writer lock** (file lock plus `authority_session` row, §5 item 1) | Authority node | This process is the single writer for the project | Anything about other nodes | `not_authority` |
| **Mirror or replica lock** (local cache concurrency lock on a read replica or projection, §13) | Any client | Local cache consistency | Authority, execution right or freshness. A mirror lock never admits work. | `link_state`, `as_of` |
| **Companion resource grant and OS grant** (workspace root, capability, OS permission such as TCC or a portal) | Companion node ([device spec §4.2](../features/device-and-proactivity.md#42-typed-interfaces-companion-grants-leases--proactive-triggers)); OS owns the OS grant | The user allowed this capability on this node, and the OS currently permits it | That a credential is usable, or that the node is online | `waiting(executor)` with `wait_detail` `companion_offline`, `companion_locked` or `os_permission_revoked` |
| **Local monotonic execution lease** (companion kill timer, renewed by authority heartbeat) | Companion node | Containment: local child processes stop within the lease bound after a partition, lock or revoke | That no local write happened before the kill, or any fencing of external effects | `lease_expired_killed` audit event |
| **Credential-holder readiness** (key class unlocked, credential present, issuer auth fresh) | Credential holder node | The holder can authenticate *now* | Permission to dispatch. Dispatch needs a TX5 and, for a remote holder, a live permit ([control plane §7.4](../api-specifications/control-plane.md#74-remote-holder-dispatch-permit)). | `waiting(credential)` with `wait_detail` `holder_offline`, `holder_locked`, `issuer_auth_failed` |

The run lease (§5 item 2) is a sixth, purely local fencing token inside one authority. A companion lease never grants authority, and a delegated run lease (§13) is the only cross-node execution right, in P3.

### 5.3 Planned transfer

```mermaid
sequenceDiagram
  participant U as User (initiating device)
  participant A as Old authority (epoch E)
  participant B as Target node
  U->>A: transfer.prepare(target B) [user presence]
  A->>B: probe (paired, version, free space, clock skew ≤ transfer_clock_skew_max)
  B-->>A: ok + next_auth_pubkey (K_auth(lineage, E+1), generated on B, never exported)
  A->>A: state=draining: reject new intents/approvals; expire awaiting_approval (authority_transferred)
  A->>A: wait ≤ drain_deadline; close budget slices, preserving source charges and unresolved holds
  A->>A: watches → teardown_pending; best-effort stop at provider; ingress routes for epoch E disabled
  A->>A: snapshot at seq S (online backup API) + blobs manifest
  A->>B: stream snapshot (mTLS), digests
  B->>B: verify digests, open, run integrity_check, replay projection to S
  B-->>A: verified(S, digest)
  A->>A: write relinquish(E, S, B, next_auth_pubkey) signed by K_auth(lineage, E); destroy K_auth(lineage, E); become read-only client
  A->>B: relinquish record
  B->>B: activate epoch E+1 (holder=B, start_seq=S+1, prev=relinquish)
  B-->>U: active; paired devices follow new holder
```

`drain_deadline` and the skew limit are in [control plane §2.1](../api-specifications/control-plane.md#21-contract-constants). The relinquish record certifies the target's epoch key, so holders and paired devices accept permits from epoch E+1 without re-pairing and reject any later signature by the epoch E key ([presence §2](../security/presence-and-intent-authorization.md#2-key-set-and-lifecycle)). No private authority key moves between nodes.

Abort rules:

- Before `relinquish`, either side may abort, and A returns to `active`.
- After `relinquish`, A can never reactivate on its own. Only a later transfer back from B, or a restore (which makes a new lineage), changes this.
- If B crashes after receiving the relinquish record but before activating, it activates on restart from the persisted relinquish record.
- A writes `relinquish` with `synchronous=FULL` and the device flush gate (§9) before sending it. B writes `activate` the same way before acknowledging the user. A power cut can therefore never leave B active while A's relinquish is lost.

**Connector watches and cursors across a transfer (Neon §2.1).**

- During drain, A attempts provider-side teardown (`channels.stop`, `users.stop`, subscription delete) for every `active` watch, using the credential that created it. Teardown is **best effort**: a missing or locked credential marks the watch `orphaned` with its provider `expires_at`, and the move preview lists orphaned watches with their expiry.
- Ingress routes carry an opaque `route_id` bound to `(lineage, epoch, watch_id)`. After relinquish, A drops every delivery, and B accepts only routes it created in epoch E+1. This is the **stale ingress fence**: a delivery to an old route is answered `404` and is never treated as a wake hint.
- Cursors move with the journal as `needs_verify`. B's first pull validates each cursor. A `404` or `410` from the provider, or a changed OAuth client or account, sets `needs_full_resync`. B creates new watches with new channel IDs only after activation and after its own credential is ready.

**Crash consistency (AT-PLACE-07).** At every cut point, at most one node has `holder=self` with `status=active`.

## 6. Budgets and reservations

| Scope | Enforced by | Guarantee |
| --- | --- | --- |
| Run, job, branch | Project authority | Hard cap. Reservations are taken atomically before every priced attempt. Child branches draw from the parent's remaining amount. |
| Schedule per period | Project authority | Hard cap. Occurrences that would exceed it are `skipped(budget)`. |
| Project per period | Project authority | Hard cap |
| Connection per period ("this API key ≤ $X per month") | The **node journal**, with recoverable slice allocations, settled spend, and unresolved liability retained for the period. [Slice accounting](node-state-and-recovery.md#3-connection-period-caps) | Cap eligible admissions to the node's allocation once AT-COST-02 passes. A project can reserve only from a slice it accepted. Across nodes the user assigns separate allowances. Provider-enforced limits govern account-wide spend, and a client abort can limit only what Kira accepts. |

**Rules.**

- Reserve the maximum: input estimate, plus `max_output` × price, plus tool or media maximum.
- Unpriced operations cannot sit under a hard monetary cap. They need an explicit "unpriced allowed" policy and show "no cost guarantee".
- A retry or fallback is a **new reservation** that must fit before it starts, which covers Astra's partial-output fallback case. For an effect, that reservation is created in TX5 on the dispatch-attempt row and must not exceed the approved `cost_ceiling` in the CEO ([trust §6](../security/trust-and-permissions.md#6-canonical-approval-and-toctou)).
- Settle against reported usage. `uncertain` stays held.
- Local inference meters device time and energy, not money.

## 7. Memory provenance and deletion

- **Provenance.** Every record has a `source`: `user_typed`, `imported_file(digest)`, `connector(connection, external_id, fetched_at)` or `model_output(run, attempt)`. It also has a `trust` (`user`, `external_untrusted`, `model`) and a classification. Untrusted provenance taints any run context it enters ([trust spec §8](../security/trust-and-permissions.md#8-egress-ssrf-and-injection)).
- **Scope is structural.** Every retrieval API takes `project_id` and collection IDs, and the SQL always filters on them. No API parameter widens scope. A cross-project share is an explicit `record_share` grant that lists the record revisions. This answers the "reject cross-project retrieval" requirement by construction, and AT-DATA-04 tests it with canaries.
- **Forget (one transaction):**
  1. Set `record.state=tombstoned`.
  2. Append to the tombstone manifest.
  3. Delete FTS and vector rows.
  4. Mark `derived` artifacts `valid=false`, including summaries and turns whose `derived_from` includes the record. The user separately chooses whether to redact those turns.
  5. Destroy the blob's wrapped DEK. This is crypto-shredding: ciphertext in live storage becomes unreadable.
  
  After the transaction, queued jobs re-check at prepare-turn and again at dispatch, and a withdrawn record is excluded with a receipt note.
- **Residual copies that the UI must name:**
  - old backups, which still hold the wrapped DEK;
  - exports;
  - provider-side retention and prompt caches;
  - offline replicas until they acknowledge (P3).
  
  Local inference session and KV files are disabled by policy and covered by the canary scan.
- **Receipts** store record IDs, revisions and destination, never content. After erasure, a receipt shows "erased record".

## 8. Backup, export and clone-safe restore

| Artifact | Contents | Protection | Excludes |
| --- | --- | --- | --- |
| **Backup** (machine restore) | Consistent DB snapshot (SQLite online backup API into an encrypted target), encrypted blobs, manifest (`lineage_id`, `epoch`, `seq`, schema version, tombstone-manifest seq, blob digests, created_at) | Archive AEAD under a random backup key. The key is wrapped by a recovery passphrase through a memory-hard KDF (choice in T-P0-SEC-02), and optionally also by the local keystore. | Model assets, keystore-bound keys, **connection credentials** (default; per-connection opt-in only), local engine caches |
| **Export** (human-portable) | Selected threads, records and attachments as JSON and files, with provenance | Optional passphrase encryption. Plaintext export is warned and audited. | Credentials, approvals, grants, internal journal |

**Restore algorithm.**

1. Verify the archive MAC and the manifest digests.
2. Migrate the schema forward if needed ([§12](#12-schema-migration-and-retention)).
3. Create a **new lineage** L′ with `parent=L`, `reason=restore` and `status=recovery`.
4. Disable all schedules.
5. Void prior approvals and block approved effects with `restore_quarantine`. Preserve `outcome_unknown` for unresolved dispatches, including a restored `dispatch_started` record. The recovery review may reconcile under a current read grant but cannot resume or replay an old dispatch.
6. Mark all grants `needs_revalidation` and all connections `quarantine=write_disabled`. Clear companion grant references ([device spec §4.2.1](../features/device-and-proactivity.md#421-companiongrant-node-bound-resource-grant--d-09)).
6a. Mark every watch `invalid` and every sync cursor `needs_full_resync`. Never reuse a provider channel ID, channel token or ingress `route_id` from the backup. New watches are created only after the connection is promoted. The checklist lists the old watches with their provider expiry, because only the credential that created them can stop them early.
7. Apply the newest tombstone manifest obtainable from any paired node that still trusts L, or from a user-chosen manifest export. Otherwise flag records older than the backup's `created_at` as "deletion state unverified" and exclude them from retrieval until the user reviews or signs the bulk attestation ([node state §7](node-state-and-recovery.md#7-standalone-restore-without-peers)).
8. Show the **promotion checklist**, then activate epoch 1 of L′.

**Promotion checklist**, per connection rather than per project, as in [the review §3.1](../planning/reviews/opus.md#31-authority-and-runtime):

- **(a)** The old authority is reachable. It signs `decommission(L)`, which clears every connection at once. If it is reachable and healthy, Kira suggests transfer instead of restore.
- **(b)** For each consequential connection, the user confirms they rotated or revoked the credential at its issuer, then re-authorizes on L′.
- **(c)** Read-only connections can be re-enabled on a plain confirmation.
- **(d)** Connections with no rotation path stay write-disabled.

**Two lineages for one project.** When a device sees two lineages claiming the same `project_id`, it shows a conflict, follows the one the user picks, and marks the other `superseded`. From then on it refuses that lineage's events and intents, and it carries a presence-signed `lineage.supersede` notice to the old node if they meet ([node state §6](node-state-and-recovery.md#6-superseded-lineage-containment)). The notice contains a returning old node; it never fences one that stays isolated, which only issuer rotation does.

## 9. Transaction boundaries and crash recovery

| TX | Commits atomically | Network call after commit |
| --- | --- | --- |
| TX1 admit | Intent dedupe (unique `intent_id`, same `body_digest` → same result; different digest → `409 intent_conflict`), job, run, budget reservation, events, timers | – |
| TX2 start attempt | Lease check, attempt row, inference reservation, `sent_at` set immediately before the call (separate tiny TX2b) | Inference request |
| TX3 inference result | Output blob ref, settlement, effect rows (`proposed`) with canonical payloads, digests and `cost_ceiling`, mode decision, outbox (approval request). No effect reservation yet. | – |
| TX4 decision | Digest equality, signature verification, decision row | – |
| TX5 begin dispatch | Recheck grant epoch, revocation, expiry, consent revision, route, authority epoch, lease, and budget. Consume approval on first dispatch or check the retry proof for the same authorization. Journal `dispatch_started`, idempotency key, and a reservation ≤ `cost_ceiling` on the dispatch-attempt row. For a `local_effect`, also commit the record write and `confirmed{provider_receipt=local}` in the same transaction. | Connector call (none for `local_effect`) |
| TX6 outcome | `confirmed`, `rejected` or `outcome_unknown`, external ref, settlement, next step, outbox | – |
| TX7 delivery | Delivery attempt status only. Never touches run or effect state. | OS notification or stream push |

**Durability decision (D-07).** The authoritative journal runs **every** transaction with `PRAGMA synchronous=FULL` in WAL mode. In WAL mode NORMAL is consistent but can roll back the most recent commits after a power loss or OS crash ([SQLite synchronous matrix](https://www.sqlite.org/pragma.html#pragma_synchronous)), and that would undo an acknowledged decision. NORMAL is never used on the authoritative journal. The earlier draft limited FULL to TX2b, TX5 and TX6. That was wrong, because these transitions are also acknowledged to a user or another node and must survive power loss:

- intent admission (TX1) and connection or account admission (`connection.upsert`, consent records);
- user decisions (TX4), grant creation, grant revocation, `run.cancel`, device revocation and pairing;
- lineage and epoch changes: transfer prepare, relinquish, activate, restore promotion, `decommission`;
- dispatch and receipt (TX2b, TX5, TX6, and permit issue and result, [control plane §7.4](../api-specifications/control-plane.md#74-remote-holder-dispatch-permit)).

**Acknowledge after durable commit.** No API response, event stream frame, outbox row, permit or connector request is released for a transition until its FULL commit has returned.

**Device flush gate.** FULL is only as durable as the VFS and the device. On Apple platforms `fsync` does not flush the drive cache, so the build sets `PRAGMA fullfsync=ON` and `PRAGMA checkpoint_fullfsync=ON`. On Android and Linux the gate is the filesystem's `fsync`. T-P0-DATA-02 must show, per target, that an acknowledged commit survives a real power cut (not only `kill -9`) before external effects are enabled on that target. If a target fails, consequential effects stay disabled there.

**Reducing the cost.** High-rate, non-authoritative UI events (token streaming, progress ticks, typing indicators) do not go to the journal. They live in an in-memory ring per run and are coalesced into at most one journaled progress event per step or per 5 s. A crash loses only these ephemeral frames, never a decision. The commit rate under FULL is measured in T-P0-DATA-02, and the host switch trigger in [system §5.1](system.md#51-optional-self-host-one-user-run-authoritative-process) uses that FULL rate.

**Fault oracle (AT-DATA-07).** Cut power at random points across 200 cycles per target while a fixture issues admissions, decisions, revocations, transfers and dispatches. After each restart, every transition that the client saw acknowledged is present; no connector request exists without a durable TX5; no effect dispatched after a revocation that was acknowledged before it; and at most one node holds the active epoch.

### 9.1 Dispatch interval: authority commit to first byte

TX5 commits the authority's decision. External I/O starts only later, after the pure render step. The interval between them is where the edge reviews found ambiguity.

| Point | Recorded | Meaning |
| --- | --- | --- |
| `tx5_seq` | TX5 commit (FULL) | Authority decided to dispatch. Approval consumed. |
| `first_byte_at` | Set by the executor's broker **after** the first write of request bytes to the socket returns, then journaled | From here on, the request may have been applied. Nothing can recall it. |

- **Pre-send fence.** Between `tx5_seq` and the first write, the egress broker checks a cancellation fence: the highest admitted `run.cancel`, `grant.revoke`, device-revoke and epoch `seq`. If a cancel or revoke affecting the effect has committed, the broker aborts with `not_sent(cancelled_presend)`. This is a best-effort narrowing of the window, not a guarantee. After `first_byte_at`, Kira never claims to recall or undo the external action.
- **Result classes** recorded in TX6 for every dispatch attempt:
  - `not_sent{reason}`: no request byte left the executor. Reasons: `cancelled_presend`, `egress_denied`, `dns_failed`, `connect_failed`, `tls_failed`, `auth_prepare_failed`, `permit_rejected`.
  - `sent_confirmed{external_ref}`, `sent_rejected{reason}` (definitely not applied, per `classify`) and `sent_unknown`.
- **Retransmission.** Effect requests disable automatic HTTP retries. Exclude Ktor `HttpRequestRetry`, set OkHttp `retryOnConnectionFailure=false`, and verify that reconnect or HTTP/2 `GOAWAY` cannot replay a request. A new TX5 can authorize another attempt under the bounded not-sent or provider-key rules in [§4.2](#42-effect-and-approval).
- A crash between `tx5_seq` and a journaled `first_byte_at` yields `sent_unknown` on recovery, because the first write may have happened. `not_sent` is used only when the broker journaled the abort before any write.

**Recovery on open, in this order:**

1. Acquire the session ([§5](#5-leases-fencing-and-single-writer)).
2. Expire all leases from the previous session.
3. For each attempt with `sent_at` and no `ended_at`, set `charge_state=uncertain`. The step becomes eligible for a new attempt if budget allows.
4. Move each effect in `dispatch_started` to `outcome_unknown` and enqueue reconciliation where declared, unless its latest dispatch attempt journaled `not_sent` (§9.1). For a remote-holder dispatch, first ask the holder for the permit's consumption record ([control plane §7.4](../api-specifications/control-plane.md#74-remote-holder-dispatch-permit)).
5. Fire due timers in `due_at` order.
6. Resume the outbox.
7. Append `authority.resumed`.

Recovery is idempotent: running it twice changes nothing.

## 10. Recurrence, timezones and occurrence identity

- **Rule format.** An RFC 5545 RRULE subset: `FREQ` (DAILY, WEEKLY, MONTHLY, YEARLY), `INTERVAL`, `BYDAY`, `BYMONTHDAY`, `BYHOUR`, `BYMINUTE`, `COUNT` and `UNTIL`. Stored with `DTSTART` as *local wall time*, plus an IANA `tz` and the `tzdb_version` used.
- **Floating schedules** ("9 am wherever I am") record the authority's tz at each materialization.
- **DST policies:**
  - Nonexistent local time (spring gap): `shift_forward` (default, to the first valid instant) or `skip`.
  - Ambiguous local time (fall overlap): `first` (default, fold 0) or `both`.
- **Deterministic occurrence ID:** `occurrence_id` = UUIDv8 built from the first 122 bits of SHA-256 over `"kira-occ" ‖ schedule_id ‖ rule_rev ‖ local_iso ‖ tz ‖ fold`. Re-materializing after a crash yields the same ID, and the unique index prevents double admission.
- **Rule edits.** An edit bumps `rule_rev`. Already-admitted occurrences keep their IDs. Pending future ones are re-materialized under the new revision.
- **Missed runs**, evaluated when the authority wakes:
  - `skip`: each missed occurrence is recorded `skipped`.
  - `coalesce`: one run for the latest missed occurrence; the others are `coalesced` and linked to it.
  - `catch_up(max N, window W)`: run up to N oldest-first within W; the rest are `skipped`.
  
  Each occurrence has `valid_until`, by default the next occurrence's logical time. After that it is `expired`, and an expired send never runs under an old approval, because approvals are bound to the occurrence's effect revision.
- **Clock checks.** The authority clock must be monotonic for timers (scheduling uses the platform monotonic clock plus a wall-clock reconcile on wake). A wall-clock jump of more than 5 min is journaled and triggers a re-materialization.
- **Probe.** kotlinx-datetime tz behaviour on iOS and Android is probed in T-P0-DATA-04.

### 10.1 Event triggers and trigger occurrence identity

Event automations ("when a PR is assigned to me, draft a triage comment") use the same identity discipline as schedules.

- **Trigger.** `trigger_id` (`trg_`), `rule_rev`, `connection_id`, a filter over the connector's read results, `missed_policy`, a per-period budget and a grant reference. Created by `trigger.upsert`.
- **Occurrence identity.** `trigger_occurrence_id` (`tro_`) is a UUIDv8 from the first 122 bits of SHA-256 over `"kira-trg" ‖ trigger_id ‖ rule_rev ‖ connection_id ‖ provider_item_id ‖ item_version`. `item_version` is the provider's version marker (an `updated_at`, ETag or history ID), so a real change can fire again and a replay cannot. A unique index admits each occurrence at most once.
- **Inputs are hints.** A webhook delivery, a delta pull and a full resync all produce candidate items. Duplicate deliveries and a pull of the same item map to the same ID.
- **Baseline on resync.** After a cursor reset (`needs_full_resync` after restore, transfer verification failure or `410`), every item the resync returns is recorded as `baseline` and admits nothing, unless the user asks for a bounded backfill. Only items whose version is newer than the resync start admit.
- **Restore and transfer.** Occurrences travel with the journal. A restored lineage keeps triggers paused until promotion, like schedules.

AT-PROACT-03 tests this ([device and proactivity §10](../features/device-and-proactivity.md#10-acceptance-criteria--tests-at-device--at-proact-)).

## 11. Durable waits and the notification outbox

- **No in-memory suspension across process lifetimes.** A run in `waiting(reason)` has a journaled wait record and a deadline timer. When the condition event commits (approval decided, credential available, executor online, input given, timer fired), the scheduler resumes the run by rebuilding the step input from the journal.
- **OS wakes only call `Core.tick()`.** WorkManager, BGTask, launchd and systemd have no logic of their own.
- **The outbox row is written in the same transaction as its event.** Channels:
  - `inbox`: a projection, immediate.
  - `local_notification`: the device's own OS notification.
  - `stream`: host to paired client.
  - `push`: P4 only.
- **Delivery.** Dedupe key `(event_id, channel, target_node)`. Bounded exponential backoff. Every row has `expires_at`. Delivery failures never re-run work. This implements Astra's rule. Lock-screen payloads are redacted ([trust spec §7](../security/trust-and-permissions.md#7-audit-telemetry-and-notifications)).

## 12. Schema, migration and retention

- `PRAGMA user_version` holds the schema version. Migrations are forward-only and numbered, and each runs in one transaction.
- An encrypted pre-migration snapshot is kept until the next successful open plus 7 days.
- An older app that opens a newer schema refuses writes and offers read-only export.
- Event payloads are versioned `type@N`. Projections use upcasters. Unknown event types are kept and shown generically.
- The host and clients negotiate API versions separately ([control plane §8](../api-specifications/control-plane.md#8-versioning-compatibility-and-reconnect)).

| Data | Default retention | Notes |
| --- | --- | --- |
| Security, approval, effect and grant events | Project lifetime | Required to explain unknown effects. User erasure keeps a minimal tombstone. |
| Run and step state | Project lifetime. Large outputs follow conversation retention. | – |
| Progress and debug events | 30 days, then coalesced | – |
| Delivery attempts | 30 days | – |
| Pre-migration snapshots | Next good open + 7 days | – |
| Tombstone manifest | Project lifetime | IDs and times only |

## 13. Future sync (F-SYNC, P3)

**No multi-master.** Kira offers read replicas and delegated run leases.

- **Read replica.** Snapshot, then event stream from a cursor. Tombstones are applied **before** indexing any later event. A replica may display cached content labelled stale, but it never uses cached records for outgoing disclosure, because only the authority runs agents for its projects. Unpairing purges the replica. The authority tracks deletion acknowledgements per replica. A replica never computes taint or recipient trust from projected metadata; only the authority does (Astra's control-plane inspection).
- **Delegated run lease** (keeps Astra's candidate B value with a single ledger). The authority grants executor X a lease on run R with `lease_epoch`, `expires_at`, an *effect allowance* (operations, maximum count, budget slice) and the grants needed. X journals locally and streams results back.
  - X stops admitting effects at `expires_at`, measured on its monotonic clock. Both nodes are user-owned, so this is crash and partition correctness, not adversarial fencing.
  - The authority issues no second lease for R until X returns it, or until expiry plus a grace period. After that, unreported allowance effects become `outcome_unknown` at the authority.
  - Falsifier: AT-CORE-FAULT-02 shows a duplicate send under lease expiry with clock skew of 5 min or less.
- **Offline revocation limit.** Revoking on a disconnected authority's project is a queued intent. The UI shows "pending until <authority> receives it". The only immediate remedy is revoking at the issuer.

## 14. F-DATA and F-SYNC specification summary

| Item | F-DATA (R-DATA-01) | F-SYNC (R-DATA-02) |
| --- | --- | --- |
| User value | My records are mine: encrypted, exportable, restorable without resurrecting deletions or duplicating sends | I can see and act on a project from another device without merge surprises |
| Stories | Back up my phone project to a file. Restore on a new phone. Export a thread for a colleague. | Read my host project on my laptop offline. Delete a note on the phone and know when the laptop forgot it. |
| Requirements | §7, §8, §12 | §13 |
| Interfaces | `backup.create`, `backup.restore`, `export.create`, restore checklist ([control plane §4](../api-specifications/control-plane.md#4-domain-interface-in-process)) | `events.stream`, `snapshot.get`, `replica.ack_tombstones` |
| Security | Backup key wrapping, plaintext export warning, credentials excluded | Pinned pairing, purge on unpair |
| Cost and performance (hypotheses) | 1 GB project backup ≤ 3 min on T2 phone. Restore ≤ 5 min. | Replica catch-up for 10k events ≤ 10 s on LAN |
| Edge cases | Restore over a newer local copy → refused unless the user picks "replace". Corrupt blob → restore reports and skips it, and the record is marked missing. | Replica far behind the compaction watermark → full snapshot |
| Plan | T-P1-DATA-01..05, T-P1-DATA-07 (node journal), T-P2-DATA-06 (AT-DATA-07 via T-P0-DATA-02 and T-P1-DATA-01; AT-DATA-08 via T-P1-DATA-05 and T-P2-HOST-04). Node-scoped acceptance (AT-COST-02, AT-DATA-09, AT-DATA-10) is in [node state §8](node-state-and-recovery.md#8-acceptance). | T-P3-SYNC-01..03 |

**Acceptance.**

| ID | Scenario | Pass |
| --- | --- | --- |
| AT-DATA-01 | Kill -9 at each TX boundary in §9 (1,000 seeded runs) | Recovery reaches the reference model's state. Zero duplicate `dispatch_started` per effect revision. Zero lost committed events. |
| AT-DATA-02 | Backup, delete record R, restore the backup on a second device with the original reachable | R stays tombstoned (manifest applied). New lineage. Schedules disabled until promotion. |
| AT-DATA-03 | Restore with the original unreachable and a Gmail send connection | The connection stays write-disabled until rotation is confirmed. No send in the fixture. |
| AT-DATA-04 | Canary records in project A. Run agents in project B with every retrieval mode. | Zero A canaries in B prompts, receipts or egress |
| AT-DATA-05 | Migration N→N+1 interrupted by power cut | Either the old or the new schema is intact. The snapshot is usable. Canary scan clean. |
| AT-DATA-06 | DST spring and fall for each policy, plus a tz change | One occurrence per eligible logical time. Deterministic IDs across a crash. Explained skips. |
| AT-DATA-07 | Power cut (real power loss, not `kill -9`) at random points across 200 cycles per target, under the §9 fixture | Every acknowledged transition survives. No connector request without a durable TX5. No dispatch after an acknowledged revoke. At most one active epoch. Target fails closed for effects if the flush gate fails. |
| AT-DATA-08 | Transfer and restore with active watches and cursors; old authority keeps receiving webhook deliveries | Drain attempts teardown and lists orphans with expiry. Old routes answer `404` and wake nothing. Restored lineage has every watch `invalid` and every cursor `needs_full_resync` until promotion. No channel or route ID reused. (Pairs with Neon's AT-CONNECT-05.) |
| AT-SYNC-01 | Replica offline during a delete, then reconnects | Tombstone applied before any display refresh of R. Ack recorded. |
| AT-SYNC-02 | Lease expires while X is partitioned, then X returns late with a result | No second dispatch. The late result is appended as reconciliation evidence. |
