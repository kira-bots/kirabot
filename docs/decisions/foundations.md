# Foundation decisions ADR-001 to ADR-005

Author: Opus 5.5 (High). Date: 2026-11-23. Status of all five: **selected planning baseline after independent review**. Astra and Neon recorded their conditions, and the final reconciliation incorporates them. Each target and operation must qualify through its future proof gate. [Opus review §7](../planning/reviews/opus.md#7-final-targeted-revision-after-neon-and-astra-reviews) · [Planning disposition](../planning-status.md) Each ADR is a reversible planning choice. Its proof gates and fallbacks are in [foundation tasks](../implementation-tasks/foundation.md). Disposition summary: [Opus review §4](../planning/reviews/opus.md#4-proposal-and-disposition-table-for-peer-critique).

ADR-006 (provider routing) belongs to Astra. ADR-007 (voice) and ADR-008 (connectors) belong to Neon. Compatibility constraints for them are listed at the end.

---

## ADR-001: Placement and project authority

**Context.**

- Local standalone use is a requirement. Optional self-hosting must run on user-owned infrastructure, and there is no required central service.
- Jobs, approvals and effects need a single deduplicating ledger (planning status D-01, D-03).
- A backup clone can bypass a local fencing epoch (D-01), and Astra showed that local epochs cannot fence a disconnected old owner.

**Decision.**

1. Each project has **exactly one authority**, the Core instance holding its active `(lineage, epoch)`. By default this is the creating device.
2. Moving a project is an explicit **transfer**: prepare, drain, snapshot, verify, relinquish, activate ([authority and data §5.3](../architecture/authority-and-data.md#53-planned-transfer)).
3. A restore always creates a **new lineage** in `recovery`. Write-capable connections are re-enabled **per connection**, either by a decommission record signed by the old authority or by issuer-side credential rotation ([§8](../architecture/authority-and-data.md#8-backup-export-and-clone-safe-restore)).
4. There is no automatic failover.
5. Offline parallel creation comes from drafts in P1–P2 and from a **delegated run lease** in P3. The lease keeps the single ledger.

**Evidence.**

- SQLite WAL needs all writers on one host ([SQLite WAL](https://www.sqlite.org/wal.html)).
- OS wakes are opportunistic ([Android persistent work](https://developer.android.com/develop/background-work/background-tasks/persistent), [Apple background strategies](https://developer.apple.com/documentation/backgroundtasks/choosing-background-strategies-for-your-app)).
- Keychain availability depends on its class ([AfterFirstUnlock](https://developer.apple.com/documentation/security/ksecattraccessibleafterfirstunlockthisdeviceonly)).
- A2A remote cancellation cannot roll back delivered effects ([A2A lifecycle](https://a2a-protocol.org/latest/topics/life-of-a-task/)).

**Alternatives.**

| Option | Verdict | Reason |
| --- | --- | --- |
| A. One authority per project, with transfer (chosen) | Baseline | One ledger. Simple mental model. Astra scored it 7/8. |
| B. Immutable owner per run (Astra's candidate) | Kept as the P3 **delegated run lease**, which is not a parallel model | Two run owners hitting one external target have no shared dedupe. See the counterexample in [review §3.1](../planning/reviews/opus.md#31-authority-and-runtime). |
| C. Multi-master CRDT across devices | Rejected | Merges data, but cannot merge real-world effects. Revocation offline is undefined. |
| D. Hosted coordinator (Kira-run) | Excluded | Violates the no-central-service requirement |

**Consequences.**

- A phone that is a client of a host project cannot admit work on that project while partitioned. It drafts instead.
- Users choose placement per project.
- Revocation of a remote-authority project is "pending until received". Issuer-side revocation is the immediate remedy.

**Assumptions and falsifiers.**

- *Falsified if* field research shows users routinely need concurrent offline consequential writes in one project.
- *Falsified if* AT-PLACE-07 or AT-CORE-FAULT-02 finds a cut point with two active authorities, or a duplicate send under lease expiry.

**Independent critique.**

- *Astra:* proposed this model as candidate A and requires real fencing before any takeover. This ADR accepts that, and adds per-connection quarantine lifting and a drain rule for pending approvals.
- *Neon (research):* the hosted-service primary is rejected as a required dependency; Neon's self-hosted fallback is adopted as `kirad`. Phone-owned projects get no SLO ([review §6](../planning/reviews/opus.md#6-review-of-neons-phase-ab-findings)).
- *Neon (formal review, [§5](../planning/reviews/neon.md#5-independent-disposition-of-adr-001-through-adr-006)):* **accept with condition.** Conditions and resolution: transfer drain and restore quarantine now cover provider watches, ingress routes and sync cursors ([authority and data §5.3, §8](../architecture/authority-and-data.md#53-planned-transfer)); companion resource grants and the local execution lease are separated from credential custody and authority ([§5.1](../architecture/authority-and-data.md#51-five-separate-mechanisms-that-are-never-merged)). Proof stays live-gated: AT-PLACE-03/07, AT-DATA-08, AT-DEVICE-02.

**Specs and proof.** [System](../architecture/system.md) and [authority and data](../architecture/authority-and-data.md). Proof: T-P0-DATA-02, T-P2-HOST-04, AT-PLACE-03..07.

---

## ADR-002: Client and local-engine split

**Context.**

- Five operating systems must be served.
- The local agent runtime must run inside the phone app, with no companion.
- Native lifecycle, keys, audio and permissions differ by OS.

**Decision.**

1. One **Kotlin Multiplatform Kira Core** holds the domain, journal, policy, runtime, brokers, scheduler and inference port. It runs in-process in the Android, iOS and desktop (JVM) apps. The *same* Core runs headless as `kirad` for the optional host.
2. The UI is **Compose Multiplatform**, with per-surface native escape hatches (SwiftUI or Android views) over the same Core API.
3. Local inference uses **llama.cpp** behind a Kira `LocalEngine` adapter, with LiteRT-LM as the Android secondary ([system §4](../architecture/system.md#4-device-tiers-and-local-inference)).
4. No HTTP server runs on phones.

**Evidence.**

- KMP and Compose MP are stable on Android, iOS and desktop ([kotlinlang supported platforms](https://kotlinlang.org/docs/multiplatform/supported-platforms.html), [stack.md §2](../research/stack.md#2-observed-versions-registry-evidence-2026-11-23)).
- llama.cpp is MIT licensed and covers all targets ([repo](https://github.com/ggml-org/llama.cpp)).
- The LiteRT-LM README marks Kotlin "Stable" and Swift "Early Preview" ([repo](https://github.com/google-ai-edge/LiteRT-LM)).
- Room 3 publishes iOS artifacts, and SQLDelight 2.4.1 has native drivers. Both were checked on Maven on 2026-11-23.

**Alternatives.**

| Option | Verdict | Reason or trigger |
| --- | --- | --- |
| KMP core + Compose MP (chosen) | Baseline | One core and one UI codebase, with escape hatches |
| KMP core + fully native UIs | **Secondary**, adopted per surface | Triggered when a surface fails T-P0-PLAT-04 (screen reader, RTL, IME, audio session) |
| Rust core (UniFFI) + native UIs | **Measured fallback for the core gate only** | Triggered when Kotlin/Native fails T-P0-PLAT-02 (size, memory, interop with SQLCipher or llama.cpp) on iOS. This is the costliest reversal, so it is probed first. |
| Flutter UI | Rejected as the fallback | It loses the shared Kotlin core on the client, or adds an FFI bridge with no gain over native UI |
| React Native / TS core | Rejected | A JS local agent loop is unproven on mobile ([stack.md §9](../research/stack.md#9-candidate-architectures)). RN desktop lags. |
| Thin client + server agent (H2) | Ineligible | Fails standalone, which is pass/fail |

**Consequences.**

- The desktop app is a JVM app. Packaging cost is EXP-S1, owned by Neon.
- iOS needs cinterop bindings for SQLCipher and llama.cpp.
- `kirad` and the desktop app share code.

**Falsifiers.**

- T-P0-PLAT-02 or T-P0-PLAT-04 fails with no per-surface fix.
- Ktor Darwin cannot do client-certificate TLS and no URLSession bridge works (T-P0-SEC-04).

**Independent critique.**

- *Astra:* asked for exactly these escape hatches, with UI failure leading to native UI and runtime failure leading to direct adapters. Accepted.
- *Neon (research):* thin mobile clients are rejected for the baseline (N2). Packaging evidence is adopted (N10).
- *Neon (formal review):* **accept with condition.** Resolution: `BGContinuedProcessingTaskRequest` is limited to finishing a user-initiated foreground run, with no schedule promise ([system §3](../architecture/system.md#3-components-and-module-lifetimes), T-P0-PLAT-03); macOS P1 is Developer ID with notarization, not the App Store sandbox; Windows arm64 is conditional on native JNI proof; desktop packaging and signing are probed by Neon's T-P0-NEON-01 beside T-P0-PLAT-02. Proof stays live-gated: AT-PLAT-02/03.

**Specs and proof.** [System §3–§6](../architecture/system.md#3-components-and-module-lifetimes). Proof: T-P0-PLAT-01..04.

---

## ADR-003: Agent runtime adapters, Koog optional, no fork

**Context.**

- Durable effects and approvals must survive crashes and multi-day waits.
- Koog 1.3.0 checkpoints are node-granular. At the pinned source:
  - version allocation is a non-atomic read-then-write ([Persistence.kt L151–159](https://github.com/JetBrains/koog/blob/1.3.0/agents/agents-features/agents-features-snapshot/src/commonMain/kotlin/ai/koog/agents/snapshot/feature/Persistence.kt#L151-L159));
  - parallel branches throw on checkpoint rollback ([AIAgentSubgraphBuilder.kt L469–473](https://github.com/JetBrains/koog/blob/1.3.0/agents/agents-core/src/commonMain/kotlin/ai/koog/agents/core/dsl/builder/AIAgentSubgraphBuilder.kt#L469-L473));
  - branch restore cannot find its node ([AIAgentGraphStrategy.kt L213](https://github.com/JetBrains/koog/blob/1.3.0/agents/agents-core/src/commonMain/kotlin/ai/koog/agents/core/agent/entity/AIAgentGraphStrategy.kt#L213), [#2051](https://github.com/JetBrains/koog/issues/2051), open).
- MCP, A2A and Google clients are beta ([module-versioning at 1.3.0](https://github.com/JetBrains/koog/blob/1.3.0/docs/docs/module-versioning.md)).
- Framework destinations can bypass a broker, which was Astra's objection O3.

**Decision.**

1. Kira owns the **run loop**: prepare turn, call the inference port, parse proposals, hand them to the effect broker, journal, repeat. The journal is the only resume source.
2. The inference port has three adapter kinds:
   - **local engines**, which are always Kira-owned;
   - **Kira direct adapters** for at least one remote route (OpenAI-compatible) and kept for every provider the product claims;
   - an **optional Koog adapter** using only *stable* Koog prompt-executor clients, constructed with the egress broker's HTTP client.
3. Koog `Persistence`, OpenTelemetry and other exporters, routing and multi-LLM executors, MCP, A2A, `CliAIAgent` and file tools are **not dependencies**.
4. Koog graph strategies may be used only inside a *pure* step, one with read-only tools whose results are journaled. That step is restarted whole after a crash.
5. **No fork.** The [fork assessment](../research/koog.md#51-conditional-fork-assessment-documented-currently-rejected) stays rejected.

**Alternatives.**

| Option | Verdict |
| --- | --- |
| Koog as the full runtime with Koog Persistence | Rejected. The #2051 class of defects, plus the effect boundary inside a re-executable node. |
| Kira loop + direct adapters only | **Secondary, always viable.** Per-provider switch when the Koog adapter fails a gate. |
| Google ADK Kotlin 1.6.0 | Rejected. No iOS artifacts ([framework research](../research/agent-frameworks.md#1-present-status-versions-maintenance-licence)). |
| Python framework on the host (PydanticAI, LangGraph) | Not baseline. It would fork behaviour between the phone and the host, and it fails standalone. |
| Microsoft Agent Framework (.NET or Python) | Not on the client path. Its GitHub repo returned 404 on 2026-11-23, while PyPI 1.26.0 and NuGet 1.28.0 are live ([RISK-F-02](../planning/reviews/opus.md#5-deferred-lower-value-findings-named-risks)). |
| Fork Koog | Rejected. Conditional only on a production-blocking defect in a module we use, with no upstream fix and no workaround. |

**Consequences.**

- Kira writes and tests its own streaming tool-call parser for direct adapters.
- Koog upgrades are an adapter concern only, with contract tests run on each bump.
- EXP-K3 and EXP-K5 become regression probes rather than dependencies.

**Falsifiers for using Koog at all.** Any of these turns the Koog adapter off for the affected providers:

- a Koog client cannot take an injected HTTP client;
- an R8 or iOS release build fails (#1068, #2185);
- binary size grows more than 5 MB over the direct adapter;
- streaming tool-call deltas differ from the fixture (T-P0-RT-01/03).

**Independent critique.**

- *Astra:* recommended a small Kira run/event/effect boundary, Koog as an adapter, and direct adapters as a viable first slice. Accepted in full.
- *Neon (research):* the voice worker treats voice as an I/O adapter into one Kira core, with tools in a sideband (N5).
- *Neon (formal review):* **accept**, including Neon owning the dual MCP `2025-11-25`/`2026-07-28` transport over the egress broker, because kotlin-sdk 0.16.0 stops at `2025-11-25` (resolves RISK-K-03 as a documented limit). Proof: T-P0-RT-01..03, Neon's AT-CONNECT-04.

**Specs and proof.** [Control plane §4, §11](../api-specifications/control-plane.md#4-domain-interface-in-process). Proof: T-P0-RT-01..03.

---

## ADR-004: Data, durable jobs and sync

**Context.**

- Jobs, schedules, approvals and an effect ledger are needed on phones with no server.
- Durable engines (DBOS on Postgres, Temporal) cannot run on phones.
- Sync must not create duplicate effects or resurrect deletions.

**Decision.**

1. A **product-owned journal** on encrypted SQLite (SQLCipher; SQLite3MultipleCiphers as the alternative) runs on every node, including `kirad`. It holds state tables plus an event log in one transaction, step-level durability, the TX1–TX7 boundaries, and a transactional outbox. **Every authoritative journal transaction uses `synchronous=FULL`** behind a per-target device flush gate, and nothing is acknowledged before its commit returns. High-rate UI progress is ephemeral and coalesced, outside the journal ([authority and data §9](../architecture/authority-and-data.md#9-transaction-boundaries-and-crash-recovery)).
2. Deterministic occurrence IDs.
3. Lineage-forking backups.
4. **No multi-master sync.** P3 adds read replicas and delegated run leases.
5. A Postgres journal adapter and a DBOS or Temporal adapter are **secondary host-only options**, switched in on measured triggers ([system §5.1](../architecture/system.md#51-optional-self-host-one-user-run-authoritative-process)). Exactly one backend is active per deployment.

**Evidence.**

- SQLite WAL is ACID under `synchronous=FULL` but NORMAL may roll back recent commits after power loss ([pragma matrix](https://www.sqlite.org/pragma.html#pragma_synchronous)). That would undo an acknowledged grant, revocation, decision, epoch change, admission or dispatch record, so NORMAL is excluded from the authoritative journal (D-07).
- WAL is single-host only ([WAL](https://www.sqlite.org/wal.html)).
- SQLCipher requires the temp store to be in memory ([README](https://github.com/sqlcipher/sqlcipher/blob/master/README.md)).
- License checks (2026-11-23): SQLCipher BSD-style, SQLite3MC MIT, SQLDelight Apache-2.0, DBOS MIT, Temporal MIT, pgvector PostgreSQL License, sqlite-vec MIT or Apache (0.1.9, pre-1.0).

**Alternatives.**

| Option | Verdict |
| --- | --- |
| SQLite product journal everywhere (chosen) | Baseline |
| DBOS on Postgres (the earlier Opus candidate) | Secondary, host-only. Cannot run on a phone. |
| Temporal | Secondary, host-only, for heavy workflows. Highest ops cost. |
| Koog Persistence as the job store | Rejected (ADR-003) |
| CRDT or off-the-shelf sync product | Rejected for authority state. A read-replica product is a P3 evaluation candidate, *not researched*. |

**Consequences.**

- Kira builds and tests leases, timers, the outbox and recurrence itself. This is the largest P1 engineering item.
- Host scale is bounded until the switch triggers fire.

**Falsifiers.**

- AT-DATA-01 shows lost or duplicated dispatch under kill -9, or AT-DATA-07 shows an acknowledged transition lost after a real power cut.
- T-P0-DATA-02 shows SQLite below the host commit-rate gate.
- T-P0-SEC-01 shows plaintext leakage that cannot be fixed by build flags.

**Independent critique.**

- *Astra:* proposed a local transactional journal on the authority and warned against copying live databases. Accepted, with backups through the online backup API only.
- *Neon (research):* the durable watch ledger and at-least-once webhook dedupe map onto journal tables and timers. Polling-first is adopted (N3).
- *Neon (formal review):* **accept with condition.** Resolution: `Watch` and `Sync cursor` entities are in the journal, invalidated on restore and fenced per epoch ([authority and data §2, §8](../architecture/authority-and-data.md#8-backup-export-and-clone-safe-restore)); the host's paired-device pins live in a signed `host.meta` outside the locked project DBs so `locked_after_reboot` is observable without exposing data ([trust §5.2](../security/trust-and-permissions.md#52-key-hierarchy-and-key-classes)). Lead review D-07 adds the FULL-everywhere decision above. Proof stays live-gated: T-P0-DATA-02, AT-DATA-07/08, AT-SEC-14.

**Specs and proof.** [Authority and data](../architecture/authority-and-data.md). Proof: T-P0-DATA-01..04, T-P0-SEC-01, AT-DATA-01..08.

---

## ADR-005: Trust, permissions and policy

**Context.**

- The product needs no accounts, user-held keys, paired devices, and connectors that return untrusted content.
- Approvals must be exact and single-use.
- Every byte of egress must be consented.

**Decision.**

1. Identity is **device keys** (P-256, hardware-backed). There are no accounts.
2. Pairing uses a **QR nonce with a pinned SPKI**, then **mTLS** with pinned device keys. **RFC 9421 request signatures** are the secondary for TLS-terminating proxies.
3. Approvals are a **canonical effect object, digested by RFC 8785 JCS and SHA-256**. Approval is single-use and consumed with `dispatch_started`. It is bound to the lineage, epoch and grant epoch, and signed by a user-presence key for consequential classes.
4. **Grants** are the intersection of profile, user grant, policy, executor and consent. Op-class mode ceilings apply, and **taint escalates to review**.
5. A **single egress broker** checks destinations, resists SSRF and DNS rebinding, and is enforced by dependency exclusion.
6. Content encryption and key custody are separate. Key classes are `strict`, `background` and `host`.

**Alternatives.**

| Option | Verdict |
| --- | --- |
| Accounts with OIDC | Rejected. Violates standalone. |
| Overlay network (WireGuard or Tailscale) as the auth | Complementary for reachability only. Kira still authenticates devices itself. |
| Noise IK channel | Viable secondary if both TLS client certificates (T-P0-SEC-04) *and* RFC 9421 fail |
| Signed display text instead of a canonical object | Rejected. It cannot bind structure, attachments or resolved recipients. |
| Provider-native drafts (create a draft, then send it by ID) | A connector-level optimization that Neon can declare. Does not replace CEO binding. |

**Consequences.**

- Approval UX must render from the CEO.
- Unattended sends need standing approvals with fixed recipients and template digests.
- A lost device cannot be wiped by Kira.

**Falsifiers.**

- A canary escapes in AT-SEC-01.
- Tamper tests in AT-SEC-03 or AT-SEC-04 pass dispatch.
- Taint escalation makes common read-then-draft flows unusable, measured by the study in T-P1-PROD-08 (AT-UX-01).

**Independent critique.**

- *Astra:* binding to account, recipient, content digest, run, expiry and grant epoch is already in her drafts. This ADR adds lineage and epoch, resolved targets, attachment digests and single use. Astra's review of taint UX is requested.
- *Neon (research):* risk classes adopted with a `privileged` op class (N4); Gmail correlation lookup (N7), finalized as proof-gated `heuristic_query`; headless Linux keystore fallback (N10); Telegram for redacted wake hints only (N9).
- *Neon (formal review):* **accept with condition.** Resolution: `auth_prepare` with single-flight refresh runs outside TX5 and outside the pure render step, and TX5 re-checks readiness after it ([control plane §7.2](../api-specifications/control-plane.md#72-dispatch-pipeline-and-io-placement)); canonicalization declares its discovery reads and fails closed; a negative query never yields `rejected` ([§7.3](../api-specifications/control-plane.md#73-outcome-classification-and-reconciliation)); the webhook ingress listener is separate from the control listener ([§5.1](../api-specifications/control-plane.md#51-host-states-and-listeners)); desktop presence is per OS ([trust §5.4](../security/trust-and-permissions.md#54-native-unlock)).
- *Astra (control-plane inspection):* the remote-holder dispatch window is closed by a live, short-lived, single-use permit, and consequential remote-holder dispatch stays disabled until it passes ([§7.4](../api-specifications/control-plane.md#74-remote-holder-dispatch-permit)); taint is sticky across lineage with an explicit declassification boundary ([trust §4.1](../security/trust-and-permissions.md#41-sticky-taint-and-source-lineage)). Proof stays live-gated: AT-SEC-12..14, AT-API-03, AT-API-07..09.

**Specs and proof.** [Trust and permissions](../security/trust-and-permissions.md) and [control plane](../api-specifications/control-plane.md). Proof: T-P0-SEC-01..04, T-P2-EFF-06, AT-SEC-01..14, AT-API-03, AT-API-07..09.

---

## Full-plan reconciliation addenda (2026-11-23)

These addenda come from the [full-plan reconciliation](../planning/reviews/full-plan-reconciliation.md). They narrow the ADRs above without changing the selected standalone, user-owned-host architecture.

| ADR | Addendum | Contract | Proof |
| --- | --- | --- | --- |
| ADR-001 | A returning superseded owner self-quarantines on a presence-signed `lineage.supersede` notice. A local node still cannot fence an isolated former owner; only issuer rotation does. Phone-owned projects are single-device until moved to `kirad`; a phone rendezvous relay is deferred. | [Node state §5–§6](../architecture/node-state-and-recovery.md#5-cross-device-access-to-a-phone-owned-project) | AT-PLACE-05 (a, b), AT-PLACE-08, T-P2-SEC-10 |
| ADR-002 | Native media transports are enabled per target only after enforcement before the first packet is proven. Brokered WebSocket is the baseline remote voice transport. | [Native transport and egress](../security/native-transport-egress.md) | AT-EGRESS-02, T-P0-SEC-05 |
| ADR-004 | Node-scoped records (connections, consents, profiles, device registry, notification rules, connection allocations) live in one encrypted FULL-durability **node journal** per node. No transaction spans two SQLite files. Connection caps use recoverable slices. | [Node state §2–§3](../architecture/node-state-and-recovery.md#2-node-journal) | AT-COST-02, T-P1-DATA-07 |
| ADR-005 | `K_presence` is registered at pairing with proof of possession. Every authority-changing intent follows one role, presence and offline matrix. Signatures use domain-separated JCS inputs. Authority keys are per epoch and certified by relinquish. | [Presence and intent authorization](../security/presence-and-intent-authorization.md) | AT-SEC-15..17, T-P1-SEC-09, T-P2-HOST-02 |

## Compatibility constraints for ADR-006, ADR-007 and ADR-008

| ADR | Must hold for compatibility | Open question |
| --- | --- | --- |
| ADR-006 provider (Astra) | All routes go through the inference port and egress broker. Re-resolve at dispatch. "Verified local" and "attested local" are distinct. Reservations are owned by the project authority. There is no cross-authority global cap. | How the registry evidence expiry maps to `route_changed` tolerance |
| ADR-007 voice (Neon) | Media path separate from control. `voice.user_turn_commit` (and `voice.assistant_turn_commit` with a labelled played estimate) carries `turn_generation` and is journaled before admission ([native transport §3](../security/native-transport-egress.md#3-voice-turn-semantics-replaces-the-earlier-single-commit)). Tools go only through the effect broker. **The standalone profile cannot require an SFU or a hosted voice worker.** A host-side worker and LiveKit are optional. **Added conditions:** (1) S2S sessions carry client-side function tools only; a provider-hosted tool or grounding feature is rejected or treated as a separately consented destination ([trust §8](../security/trust-and-permissions.md#8-egress-ssrf-and-injection)); (2) a failed or resumed voice transport is a new media connection, never a new admission, and events from before the reconnect are stale; (3) voice tokens are per session and discarded on any consent, route or payer change; (4) no automatic vendor switch. | Checked against [ADR-007](voice-and-connectors.md#adr-007-voice-and-media-transport-client-custody-and-optional-sfu) and the [voice and media spec](../features/voice-and-media.md): **accept with conditions** ([Opus review §7.3](../planning/reviews/opus.md#73-independent-critique-of-adr-007-and-adr-008)). Neon checked the published session and hosted-tool controls. Verify enforcement on each chosen endpoint in the future voice sandbox. |
| ADR-008 connectors (Neon) | Implements the [effect SPI](../api-specifications/control-plane.md#7-effect-connector-spi-contract-for-neon), including `sync`, `resolution_reads`, `auth_prepare` and `watch_lifecycle`. **Polling-first; webhooks optional on a separate ingress listener with user-provided ingress.** Read and write scopes split. MCP tool-list digest pinned. OAuth tokens live with the holder node. No Kira-hosted OAuth vault. **Added conditions:** `reconciled_by_query` only on a Kira correlation token in the same account and target set; companion "signed CEO" dispatch uses the §7.4 permit; companion lease is containment, not fencing. | Checked against [ADR-008](voice-and-connectors.md#adr-008-connector-deployment-public-ingress-and-mcpacp-boundaries), the [connector system](../integrations/connector-system.md), [service profiles](../integrations/service-profiles.md) and [device spec](../features/device-and-proactivity.md): **accept with conditions** ([Opus review §7.3](../planning/reviews/opus.md#73-independent-critique-of-adr-007-and-adr-008)). Use Gmail custom-header correlation only after T-P2-NEON-06 validates Sent readback. The published send contract does not guarantee preservation of an RFC 5322 `Message-ID`. Scope and data-flow assessment remain release gates. MCP `2026-07-28` is now a documented kotlin-sdk gap owned by Neon. Remote push stays out of the baseline. |

## Production-phasing amendment (2026-11-28)

Opus 5.5 (High) amended these ADRs as part of the production-first plan. The text above is unchanged as the record of the 2026-11-23 decisions. Read it together with [ADR-010 to ADR-021](production-phasing.md#13-amendments-to-adr-001adr-009):

- **ADR-001:** in R1 the device is the sole authority. Transfer, supersede and dispatch-permit work moves to R2.
- **ADR-002:** in-process `llama.cpp` moves to R4 (ADR-012).
- **ADR-003:** unchanged. R1 has no Koog dependency.
- **ADR-004:** the per-project journal file becomes one store per device with scoped rows (ADR-014). The durability rules are unchanged.
- **ADR-005:** presence signatures move to R2. The CEO, single-use approvals and taint are kept in R1.
