# Full-plan reconciliation

- **Reconciler:** Claude Opus 5.5 (High), in a separate run. This run continued an earlier same-model run that stopped after drafting six specs. Those drafts were reviewed and corrected here, not trusted as written.
- **Date:** 2026-11-23.
- **Inputs, both read in full:**
  - [Opus full-plan audit](full-plan-opus.md), FPO-01..22.
  - [Neon full-plan audit](full-plan-neon.md), NEON-AUD-01..14.
- **Method:** static Markdown checks only. Public primary documents were consulted only where a contested claim needed it. No code, install, account or licensing action was taken.
- **Status:** **paper reconciliation complete.** This is planning readiness. It does not authorize P0, implementation or any release. Both original audit reports are unchanged.

## 1. Outcome

All 36 findings have a recorded status:

| Status | Count | Meaning |
| --- | --- | --- |
| Fixed | 26 | Resolved in a canonical document. |
| Merged | 5 | Two audits raised the same issue. These rows form three pairs: FPO-04 with NEON-AUD-02, FPO-14 with NEON-AUD-04, and FPO-16 with NEON-AUD-13. |
| Narrowed | 3 | Part of the claim was adopted and the rest was rejected or deferred, with the evidence stated. |
| Decided | 2 | A design choice was recorded. |
| Rejected in full | 0 | None. |

Some fixes still depend on a **future proof**. Each one is named in §4 and is never presented as passed.

The selected architecture is unchanged. It stays standalone, with an optional user-owned `kirad` host. It adds no Kira-operated service, except the Play report intake that Google Play requires (ADR-009). That intake is consented, sends a report only when the user taps send, and is never needed for core use.

Two claims are deliberately not made:

- **No local fence for a partitioned former owner.** A local node cannot fence a former owner that is cut off. Only rotating the issuer's credentials does. The supersede notice and the wait before waking only shorten the exposure window (ADR-001 addendum, AT-PLACE-05 (b)).
- **No enforcement of a provider's cap by an abort.** A client abort bounds only what Kira accepts. It does not bound what a provider or plan meters (ADR-006, D-14).

## 2. Per-finding disposition

The tasks and acceptance tests named below are exact IDs from the [task packs](../../implementation-tasks/dependency-graph.md) and the [traceability matrix](../../testing/traceability.md).

### FPO-01 to FPO-22

| Finding | Status | Canonical home | Tasks | Acceptance |
| --- | --- | --- | --- | --- |
| FPO-01 node state and caps | Fixed | [Node state §2–3](../../architecture/node-state-and-recovery.md#2-node-journal): `node.db` under `K_nodedb` at FULL durability. Budget slices (`slc_`) make a per-connection cap atomic, because WAL ATTACH is not atomic across files. A cap is never global across nodes. | T-P1-DATA-07, T-P1-EFF-03 | AT-COST-02, AT-DATA-10 |
| FPO-02 presence key registration | Fixed | [Presence §1, §3](../../security/presence-and-intent-authorization.md#1-key-registration-and-proof-of-possession): proof-of-possession in `pair.claim`; domain-separated JCS signatures (`kira-decision-v1` and the rest) | T-P1-SEC-09, T-P2-HOST-02 | AT-SEC-15, AT-SEC-16 |
| FPO-03 intent presence and roles | Fixed | [Presence §4](../../security/presence-and-intent-authorization.md#4-intent-authorization-matrix) matrix. The draft's duplicate `schedule.pause` row and voice row were corrected; self-unpair needs no presence. | T-P1-SEC-09 | AT-SEC-17 |
| FPO-04 media bypasses egress | Merged with NEON-AUD-02 | [Native transport §2](../../security/native-transport-egress.md#2-rule) and [trust §8](../../security/trust-and-permissions.md#8-egress-ssrf-and-injection): brokered WSS is the baseline. WebRTC is enabled per target only after enforcement is proven before the first packet. No check after connect counts, including on the iOS HTTP stack. | T-P0-SEC-05, T-P1-SEC-02, T-P2-NEON-03 | AT-EGRESS-02, AT-SEC-06 |
| FPO-05 store and privacy duties | Fixed | [ADR-009](../../decisions/distribution-and-licensing.md): an in-app, consented report intake in the Play build only (Play answer 13985936), plus Apple privacy manifest, Data safety and export notes. The "share sheet only" option is **rejected**, because Play requires reporting without leaving the app. | T-P1-NEON-04, T-P0-SCOPE-05 | AT-STORE-01 |
| FPO-06 licence and distribution | Narrowed | ADR-009 is **proposed**, not accepted. The project licence remains open (an Apache-2.0 working assumption). Self-built push uses the builder's own credentials ([system §7.2](../../architecture/system.md#72-push)). | T-P1-NEON-04 | AT-LIC-01 |
| FPO-07 superseded lineage | Fixed | [Node state §6](../../architecture/node-state-and-recovery.md#6-superseded-lineage-containment): a presence-signed `lineage.supersede` notice that devices deliver on connect (phones run no server). The node also waits `supersede_check_wait` before it wakes. There are two AT-PLACE-05 cases: (a) rotation, (b) notice. | T-P2-SEC-10, T-P2-HOST-03 | AT-PLACE-05 |
| FPO-08 standalone restore tombstones | Fixed | [Node state §7](../../architecture/node-state-and-recovery.md#7-standalone-restore-without-peers): tombstone-manifest export, or a bulk attestation with a disclosed resurrection window | T-P1-DATA-05 | AT-DATA-09 |
| FPO-09 event trigger dedupe | Fixed | [Authority and data §10.1](../../architecture/authority-and-data.md#101-event-triggers-and-trigger-occurrence-identity): `trigger_occurrence_id` (`tro_`, UUIDv8), with a new baseline on resync. Adds R-JOBS-04 (P3). | T-P2-NEON-08, T-P3-NEON-02, T-P3-NEON-04 | AT-PROACT-03 |
| FPO-10 `natural_key` semantics | Fixed | [Control plane §7.1](../../api-specifications/control-plane.md#71-manifest-fields), [authority and data §4.2](../../architecture/authority-and-data.md#42-effect-and-approval) ("three ways an effect can be sent again"), [service profiles](../../integrations/service-profiles.md). Calendar client IDs are not idempotency keys: `natural_key` plus a `heuristic_query` on `kira_effect_id`, with zero automatic resend. | T-P1-EFF-05, T-P2-NEON-06 | AT-CONNECT-03 |
| FPO-11 CEO cost fields | Fixed | [Trust §6](../../security/trust-and-permissions.md#6-canonical-approval-and-toctou): `cost_ceiling` lives in the CEO and the reservation is made at TX5. An overrun gives `budget_exceeds_approved`. | T-P1-EFF-03 | AT-COST-01 |
| FPO-12 constants | Fixed | [Control plane §2.1](../../api-specifications/control-plane.md#21-contract-constants) table and coupling lint. The values are proposals. | T-P1-CORE-02 | AT-API-09 |
| FPO-13 `K_auth` across transfer | Fixed | Per-epoch `K_auth(lineage, epoch)`, certified by the relinquish record's `next_auth_pubkey` ([authority and data §5.3](../../architecture/authority-and-data.md#53-planned-transfer)) | T-P2-HOST-04 | AT-PLACE-07 |
| FPO-14 edge vs canonical | Merged with NEON-AUD-04 | Canonical names apply across all docs: `GET /v1/host`, watch enum, `voice.*_turn_commit`, `nod_` holder plus SPKI pin. An SSH TTY counts as a console. | T-P2-NEON-08, T-P2-NEON-09 | AT-CONNECT-05, AT-HOST-01 |
| FPO-15 companion containment | Fixed | [Device §4.2](../../features/device-and-proactivity.md#4-architecture-data-contracts--interfaces) invariants 5–7: process-tree containment, authenticated IPC and egress disclosure. A co-located app and `kirad` are separate nodes. | T-P3-NEON-03 | AT-DEVICE-05 |
| FPO-16 iOS natives | Fixed | [Native dependencies §2, §4](../../platforms/native-dependencies-and-notices.md#4-ios-memory-and-co-residency) | T-P0-PLAT-01, T-P0-SCOPE-05 | AT-LIC-01 |
| FPO-17 phone-owned cross-device | Decided, option (a) | A phone-owned project stays single-device until it is moved ([node state §5](../../architecture/node-state-and-recovery.md#5-cross-device-access-to-a-phone-owned-project)) | T-P1-DATA-07 | AT-PLACE-08 |
| FPO-18 SLO owner | Fixed | SLO measurement moves from HOST-03 to a new task | T-P2-HOST-05 | AT-PERF-HOST-01 |
| FPO-19 local effects | Fixed | `execution=local_effect`. AT-LOCAL-NOTE-01 adds kill -9 at TX5 ([conversations](../../features/conversations-and-memory.md)). | T-P1-PROD-05 | AT-LOCAL-NOTE-01 |
| FPO-20 audit oracle | Fixed | [Lifecycle §5–6](../../features/lifecycle-settings-and-diagnostics.md#6-acceptance) | T-P1-SEC-05 | AT-AUDIT-01, AT-DIAG-01 |
| FPO-21 drift | Fixed | The P1 exit adds AT-LOCAL-NOTE-01 and moves AT-API-06 to P2. AT-SEC-10 stays in P1 (timers come from T-P1-DATA-03). Stale owner and status lines were removed. | T-P1-MVP-01 | P1 exit list |
| FPO-22 dictation trust | Decided | Reviewed PTT text is `trust=user`. Unreviewed speech stays tainted. A usability study tests the effect on taint escalation. | T-P1-PROD-08 | AT-UX-01 |

### NEON-AUD-01 to NEON-AUD-14

| Finding | Status | Canonical home | Tasks | Acceptance |
| --- | --- | --- | --- | --- |
| NEON-AUD-01 permit contradiction | Fixed | Connector §3 item 4 now points only at [control plane §7.4](../../api-specifications/control-plane.md#74-remote-holder-dispatch-permit). Holder logic is in T-P2-EFF-06 (Core). AT-API-08 was removed from T-P2-NEON-05. New edges: T-P2-EFF-06→T-P3-NEON-03 and T-P1-NEON-01→T-P2-EFF-06. | T-P2-EFF-06, T-P3-NEON-03 | AT-API-08 |
| NEON-AUD-02 WebRTC bypass | Merged into FPO-04 | See FPO-04 | T-P0-SEC-05 | AT-EGRESS-02 |
| NEON-AUD-03 unowned capabilities | Fixed | New owners: Anthropic and Gemini adapters (T-P1-RT-04) and the embedding store (T-P2-DATA-08). The `media.generate` intent is **withdrawn**, not built. | T-P1-RT-04, T-P2-DATA-08, T-P2-PROD-01 | AT-ROUTE-01, AT-MEMORY-01 |
| NEON-AUD-04 endpoint/enum/ID | Merged into FPO-14 | Fixed: `/v1/host/status`; `quarantined` watch → `invalid` / `teardown_pending` / `torn_down` / `orphaned`; `holder_node_id` is now `nod_` plus `holder_spki_pin`. | T-P2-NEON-05, T-P2-NEON-08 | AT-CONNECT-05 |
| NEON-AUD-05 webhook/connector contracts | Narrowed | See the connector rows below the table. | T-P2-NEON-06, T-P2-NEON-08, T-P3-NEON-02 | AT-CONNECT-03, AT-CONNECT-05 |
| NEON-AUD-06 SIWC, Gemini, R-PROVIDER-02 | Narrowed | See the provider rows below the table. | T-P1-PROD-02, T-P2-NEON-03 | AT-SIWC-01, AT-VOICE-02 |
| NEON-AUD-07 voice turns, codecs, Arabic | Fixed | [Native transport §3–4](../../security/native-transport-egress.md#3-voice-turn-semantics-replaces-the-earlier-single-commit): user and assistant commits, a labelled played estimate, `dedupe_key`, and a new generation on reconnect. Arabic: [native dependencies §3](../../platforms/native-dependencies-and-notices.md#3-arabic-and-english-voice-routes) uses an OS-attested route or text, because strict-local TTS is English-only. | T-P2-NEON-02, T-P2-NEON-03 | AT-VOICE-05, AT-API-06 |
| NEON-AUD-08 DAG coupling, media phase | Fixed (one part narrowed) | See the edge-pack rows below the table. | T-P1-NEON-03, T-P2-NEON-01, T-P2-NEON-09 | Graph checks in §5 |
| NEON-AUD-09 traceability | Fixed | All 7 omitted ATs are in the [matrix](../../testing/traceability.md). AT-SEC-08 is assigned to T-P1-PROD-06, T-P2-PROD-02 and T-P2-NEON-01. AT-NOTIFY-FAULT-01 is assigned to T-P2-PROD-02 and T-P3-DELIV-01. | – | Set check in §5 |
| NEON-AUD-10 IPC, ingress, co-location | Fixed | Device §4.2 invariants 5–7; [control plane §5.1](../../api-specifications/control-plane.md#51-host-states-and-listeners) body, rate and handshake limits; system §5 topology note | T-P3-NEON-03, T-P2-NEON-08 | AT-DEVICE-05, AT-API-09 |
| NEON-AUD-11 lifecycle, settings, RTL, GPU | Fixed | [Lifecycle](../../features/lifecycle-settings-and-diagnostics.md); bidi isolation in AT-PLAT-04; background GPU caveat in the support matrix and T-P0-PLAT-03 | T-P1-PROD-07, T-P1-DATA-07, T-P0-PLAT-03 | AT-LIFE-01..03, AT-PLAT-04 |
| NEON-AUD-12 observability | Fixed | Local redacted log, correlation tuple and a bundle the user starts. OTLP is **deferred** (system §6, trust §7). | T-P1-SEC-05 | AT-DIAG-01, AT-AUDIT-01 |
| NEON-AUD-13 software inventory | Merged with FPO-16 | [Native dependencies](../../platforms/native-dependencies-and-notices.md), SBOM and licence gate | T-P0-SCOPE-05, T-P1-SEC-06 | AT-LIC-01 |
| NEON-AUD-14 residual notes, handoffs | Fixed | Removed: "under review", "tracked for Opus", "catalog lists Sol" and Class A/B/C. Two research sections carry a "superseded" banner. Handoffs are indexed in the [README](../../README.md). | – | Semantic greps in §5 |

**NEON-AUD-05 connector rows:**

- **Adopted:** bounded handshake echoes for Slack and Graph, and per-route body and rate limits.
- **Gmail quota:** this part is **rejected with evidence**, because [service profiles §2.1](../../integrations/service-profiles.md#21-gmail-api) already listed it. Pacing at ≤ 50% of the per-user quota is added.
- **GitHub (narrowed):** ETag polling by default. Options are a webhook on a user-created repository with a Kira-generated secret, a device-flow token or PAT, or a BYO App. Installation tokens are excluded unless the App is BYO.
- **Slack:** a BYO internal app with `metadata.message:read` and `include_all_metadata`.
- **Graph:** a PKCE public client with `clientState`. Reconciling `sendMail` through `x-kira-effect-id` depends on a proof.
- **Jira:** polling only and **not promised**.
- **New rule:** a [publisher-secret check](../../integrations/service-profiles.md#5-publisher-secret-check).

**NEON-AUD-06 provider rows:**

- **SIWC request dialect:** a future proof in T-P1-PROD-02. An abort bounds only what Kira accepts ([ADR-006](../../decisions/provider-and-context.md#promotion-gates)).
- **Gemini:** a field mask that keeps session resumption writable, otherwise a fresh token on each reconnect (ADR-007).
- **R-PROVIDER-02:** **relabelled** "feasible but unbuilt", backed by a signed static catalog with a staleness policy ([registry](../../providers/registry.md)).

**NEON-AUD-08 edge-pack rows:**

- **T-P2-NEON-01 split:** the `kirad` service wrappers are now T-P2-NEON-09, and the host edge was dropped.
- **Media handles reversed:** the edge now runs T-P1-NEON-03 → T-P1-PROD-04.
- **Media phase:** F-MEDIA is P1 for image, PDF and text, and P2 for audio (catalog, release plan, master plan).
- **Edges added:** T-P0-RT-03→T-P1-RT-01 and →T-P1-NEON-01; T-P0-NEON-02→T-P1-SEC-01 and →T-P2-HOST-01; T-P1-EFF-01→T-P1-PROD-05.
- **Edge removed:** T-P2-DATA-06→T-P2-NEON-06.
- **Narrowed:** T-P1-NEON-02 stays outside the MVP, because it serves only conditional SIWC.

## 3. Decisions recorded

New dispositions D-10..D-17 are in [planning status](../../planning-status.md#conflict-dispositions-and-validation-gates). Addenda for ADR-001, 002, 004 and 005 are in [foundations](../../decisions/foundations.md). ADR-009 is proposed.

| Decision | Choice |
| --- | --- |
| Node journal | One per node, holding recoverable slices. No transaction spans two SQLite files (D-10). |
| Presence and authority keys | A registered `K_presence`, one intent matrix, and a `K_auth` per epoch (D-11). |
| Old-owner containment | A notice plus a wait before wake, with rotation as the only fence. Restore uses a manifest or an attestation (D-12). |
| Media | Brokered WSS. WebRTC is enabled per target only after the first-packet proof. Turn commits are split (D-13). |
| Retry | Three lawful paths only (provider key, durable not-sent, user-requested supersede). `natural_key` is used only to reconcile. `cost_ceiling` is in the CEO (D-14). |
| Connectors | No publisher-held secret. Jira is not promised (D-15). |
| Distribution | ADR-009 proposed. In-app reporting in the Play build. No mandatory core egress or telemetry (D-16). |
| Owners and graph | Every capability has an owner task. Inversions are corrected (D-17). |
| Phone-owned projects | Single-device until moved (FPO-17 option a). |
| Reviewed dictation | `trust=user`, with a usability falsifier (FPO-22). |

## 4. Remaining future proofs

None of these has been run. Each one keeps its feature disabled or narrowed until it passes.

| Proof | Owner task | Until it passes |
| --- | --- | --- |
| Egress enforced before the first packet, per target and library build (ICE/STUN/TURN, DNS rebinding, iOS `URLSession`) | T-P0-SEC-05 | WSS only; WebRTC off on that target |
| SIWC request dialect, and abort plus `uncertain` usage | T-P1-PROD-02 | SIWC profile withheld |
| Gemini Live field mask with resumption | T-P2-NEON-03 | Fresh token on each reconnect |
| Gmail `X-Kira-Effect-Id` preservation and readback | T-P2-NEON-06 | Gmail send stays `outcome_unknown` on timeout |
| Graph `x-kira-effect-id` header, Linear duplicate-ID rejection, Notion webhook secret, Jira personal-credential eligibility | T-P3-NEON-02 | Graph reconcile off; Linear stays `natural_key`; Notion polls; Jira not offered |
| Holder permit under delay, skew, suspend and receipt loss | T-P2-EFF-06 | Remote-holder consequential dispatch blocked |
| Node-journal crash and power-cut harness for slices | T-P1-DATA-07 | Connection caps stay per project |
| Supersede notice delivery and pre-wake wait | T-P2-SEC-10 | AT-PLACE-05 relies on credential rotation |
| Native licence inventory, PDFium on API 31–34, iOS memory co-residency, background GPU | T-P0-SCOPE-05, T-P0-PLAT-01, T-P0-PLAT-03 | Component dropped or CPU fallback |
| Play report policy and Apple privacy manifest re-read at submission | T-P1-NEON-04 | No store listing |
| Taint usability (proposed ≥ 8 of 10) | T-P1-PROD-08 | ADR-005 falsifier review |
| Host SLO hypotheses | T-P2-HOST-05 | Estimates only, no promise |
| All earlier P0 device, crash, crypto and packaging proofs | P0 tasks in the [graph](../../implementation-tasks/dependency-graph.md) | P0 exit not met |

## 5. Validation run

All checks are static scripts over `docs/**/*.md`, run after the final edits.

| Check | Result |
| --- | --- |
| Relative links and GitHub heading anchors | 53 files, **0** broken links or anchors |
| DAG parse vs computed graph | Final lead check: **101 tasks**, **240 hard edges**. Packs: foundation 65, product 16, edge 20. Phases: P0 25, P1 36, P2 22, P3 11, P4 7. |
| Edge accounting | 89 → 101 tasks (+12). 191 → 240 hard edges: +52 added, −3 removed. Store qualification is a conditional edge. |
| Cycles and phase order | Acyclic. No task depends on a later-phase task. |
| Longest chain | 18 tasks (T-P0-SEC-03 → … → T-P4-NEON-01), with ties |
| Release leaves | 18 leaves, each mapped to a release gate or conditional consumer in the DAG. |
| Conditional edges | 7 documented entries, excluded from the hard-edge count. |
| Pack prerequisites vs DAG | All 101 rows exist. The DAG lists known conditional cases, including store qualification, host recurrence, and cross-node workflows. P0 rows point to the graph for their hard prerequisites. |
| Requirement coverage | 30 catalog rows = 30 traceability rows (adds R-JOBS-04) |
| Acceptance IDs | 110 distinct referenced IDs including `AT-A2A-01`. Each is present in a canonical specification, the traceability matrix, and a task pack. Task rows now spell out the IDs that previously appeared only in abbreviated ranges. |
| Semantic greps outside reviews and handoffs | 0 hits each for: `/v1/host/status`, `voice.turn_commit`, `media.generate`, `GET /v1/holder/permits`, `DeviceFingerprint`, Class B/C, `cost_estimate`, "under review", "tracked for Opus", "catalog lists Sol", `T-ASTRA-`. Remaining hits are intentional: the Connection state `quarantined` (canonical); the "Class A/B/C labels are retired" note; the research heading kept for its anchor, under a superseded banner. |
| Original audits | `full-plan-opus.md` and `full-plan-neon.md` were last modified before this run began. They are unchanged. |

## 6. What changed

| Area | Files |
| --- | --- |
| New specs (drafts reviewed and corrected) | [Node state](../../architecture/node-state-and-recovery.md), [presence](../../security/presence-and-intent-authorization.md), [native transport](../../security/native-transport-egress.md), [native dependencies](../../platforms/native-dependencies-and-notices.md), [ADR-009](../../decisions/distribution-and-licensing.md), [lifecycle](../../features/lifecycle-settings-and-diagnostics.md) |
| Contracts and ADRs | Control plane (constants, IDs, intents, endpoints, errors, SPI); authority and data; trust; foundations addenda; ADR-006; ADR-007/008 |
| Edge specs | Connector system, service profiles (§5 publisher-secret check), device and proactivity, support matrix, voice and media |
| Tasks and graph | Foundation (+8 tasks), product (+2), edge (+2, one split), and a dependency graph regenerated from one script |
| Cross-cutting | Catalog, traceability, strategy (AT-UX-01), walkthroughs, risks (+4), release plan, master plan, README, planning status (Gates E/F, D-10..D-17), registry, agent lifecycle, tasks and notifications, two research banners |

## 7. Open documentary gaps

- **Project licence.** It is undecided in ADR-009. Accepting ADR-009 is a later owner decision and is outside this paper pass.
- **Proposed numbers.** Every value in the constants table, every staleness limit and every usability threshold is a proposal until a P0 or P1 measurement sets it.
- **Historical documents.** Earlier reviews (`astra.md`, `opus.md`, `neon.md`) and the handoffs are left as written. They still use retired names and the 89/191 counts.
- **Research documents.** They are evidence only. Only two sections carry a "superseded" banner; the others may be outdated where a spec now decides.
- **AT definition check.** The check is pattern-based. A new prose definition style would need the script extended.

## 8. Lead verification corrections

- **Budget closure.** Closing a slice releases only its verified unused amount. Settled spend and unresolved liability stay charged to the origin period. AT-COST-02 exercises closure, duplicate receipts, late charge evidence, power loss, and transfer. [Node journal](../../architecture/node-state-and-recovery.md#3-connection-period-caps)
- **Channel qualification.** P1 standalone delivery and Tier B packaging remain independent of the Play intake. Store declarations gate the applicable artifact. AT-STORE-01 covers explicit reporting, a verified pre-send failure, and a lost receipt after possible upload. [Dependency graph](../../implementation-tasks/dependency-graph.md) · [ADR-009](../../decisions/distribution-and-licensing.md)
- **Optional media hosting.** A client of a user-hosted SFU still must pass its native first-packet egress proof. [Native egress policy](../../security/native-transport-egress.md#2-rule)
