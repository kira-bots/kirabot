# Kira Bot planning status

Planning date 2026-11-23 (Africa/Cairo). Lead Sol 6.2. **Planning complete and ready for review.** The selected architecture, specifications, and future tasks were reviewed on paper. Runtime and release qualification remain future work.

Kira Bot is a cross-platform personal assistant platform for Android, iOS and desktop. The planning scope includes configurable agents, providers and models, conversations and live voice, integrations, permissioned device actions, delegated jobs, approvals, automation, notifications, and memory. Local execution, user-owned infrastructure, user-controlled keys, and data custody are architecture requirements. An optional service can add capabilities under user control. This workspace is for planning Markdown. Implementation, infrastructure changes, dependency installation, forks, and publication require a later authorization.

## Workstreams

| Owner | Independent scope | Phase A/B files |
| --- | --- | --- |
| Opus 5.5, High | Koog, competing agent frameworks, reuse, stack, architecture alternatives | [Koog](research/koog.md), [frameworks](research/agent-frameworks.md), [stack](research/stack.md), [handoff](planning/handoffs/opus.md) |
| Gemini 4 Neon, High | Connectors, mobile and desktop constraints, multimodal and live voice | [Connectors](research/connectors.md), [platforms](research/platforms.md), [voice](research/voice.md), [handoff](planning/handoffs/neon.md) |
| Astra 6.2 | Provider registry, runtime agents, product scope and workflow alternatives | [Provider discovery](research/providers.md), [product discovery](research/product-ecosystem.md), [handoff](planning/handoffs/astra.md) |
| Sol 6.2 | Ownership, stage gates, interface reconciliation, acceptance and handoffs | `planning-status.md` |

Paths in this table are relative to `docs/`. Each research owner maintains a Markdown checkpoint in `planning/handoffs/` with known facts, source links, unverified claims, candidate choices, dependencies, and next actions. Drafts and field notes belong there until they have a clear reader and disposition. Owners must preserve other workstreams' files.

## Stage gates

| Gate | Evidence to accept | State |
| --- | --- | --- |
| A. Discovery | Product inventory and evidence spanning frameworks, providers, integrations, voice and operating systems | Complete. All three researched distinct domains and recorded handoffs. |
| B. Feasibility | Dated primary sources and explicit compatibility, lifecycle, pricing, and license limits | Complete for documented feasibility. Device timing, account access, quota/region, distribution, and release proofs remain future gates. |
| C. Adversarial review | Each available model inspects another workstream. Findings identify conflicting assumptions, evidence quality and decision impact | Complete. [Astra](planning/reviews/astra.md), [Opus](planning/reviews/opus.md), and [Neon](planning/reviews/neon.md) reviewed each other's decisions and recorded counterexamples, replies, and revisions. |
| D. Compatibility | Reconciled identity, execution, permissions, jobs, voice, memory, connectors, notifications, and platform boundaries | Complete on paper. Six [walkthroughs](testing/compatibility-walkthroughs.md) and the dispositions below cover the accepted contracts and runtime proof obligations. |
| E. Specifications and tasks | Subject-owned feature specs, ADRs, interface contracts, dependency graph, phases and acceptance criteria | Complete. The [master plan](master-plan.md), eight accepted ADRs plus proposed [ADR-009](decisions/distribution-and-licensing.md), three task packs, full [dependency graph](implementation-tasks/dependency-graph.md), and [traceability matrix](testing/traceability.md) are integrated. The [full-plan reconciliation](planning/reviews/full-plan-reconciliation.md) added six specifications (node state, presence, native transport, native dependencies, ADR-009, lifecycle). |
| F. Final audit | Independent checks for coverage, link and ID integrity, source quality, consistency, and implementation readiness | Complete for planning after the independent whole-plan reviews and lead check on 2026-11-23. All 53 Markdown files are reachable. The 101-task graph has 240 hard dependencies and 30 requirement mappings reference 110 acceptance IDs assigned to tasks. Links resolve. The graph is acyclic and phase-consistent. [Reconciliation and remaining proof gates](planning/reviews/full-plan-reconciliation.md) |

## Shared planning conventions

- Product requirement IDs use `R-*`, feature specifications `F-*`, architectural decisions `ADR-###`, implementation tasks `T-*`, and acceptance tests `AT-*`. Publish final mappings in one traceability table.
- Distinguish a documented upstream feature from Kira integration readiness. Date source checks, link official documentation or repository artifacts, and preserve version, region, plan or model qualifiers. Record unverified or contradictory evidence and the experiment or review that will resolve it.
- Use a local device, a provider, a hosted service, and a companion as separate trust and failure boundaries in candidate diagrams. Evaluate provider credentials, user grants, durable task ownership, tool effects/outcomes, memory scope, and notifications across each boundary.
- Treat deployment strategy, UI framework, runtime SDK, background worker stack, live voice providers, and data stores as decisions to compare. Provide an independently scored second choice, a disconfirming result, and a reversal or fallback path.
- Keep detailed research separate from decisions. A proposed baseline must distinguish documented feasibility from pre-implementation proof gates or later external approvals.

## Peer review protocol

For every major decision, pair an author with at least one independent critical reviewer. All available planners review execution placement, framework and client stack, trust boundaries, persistence, and job ownership. A review records the proposal, evidence, concrete failure case, stronger alternative or constraint, and the resulting decision or validation gate. Each author records how the criticism changes their proposal. The lead reconciles remaining conflicts and verifies that the final decisions propagate to contracts, acceptance criteria, and release gates. The team resolves choices within the planning scope.

### Integration scenarios for all reviewers

| Case | Boundary to validate |
| --- | --- |
| Local setup in airplane mode | Identity, key custody, first use, data storage, network destinations, and the feature floor in each platform and topology |
| Phone closes during an authorized task | Authority selection, an eligible execution host, credential residence, recoverable progress, wake or reconnect, and explicit blocked states |
| Approved write times out at its provider | Canonical approval binding, policy and revocation checks at dispatch, reconciliation, retry eligibility, cancellation, and truthful notification |
| Live voice invokes a delegated job | Fast media path, transcript and consent lineage, tool/approval boundary, barge-in, attachment policy, and job survival after the voice session ends |
| Two devices and an optional user node reconnect | Authority fence, stale approvals and drafts, sync conflict policy, deletion propagation, and duplicate-prevention properties |

### Decision review coverage

| Decisions | Author | Independent review and outcome |
| --- | --- | --- |
| [ADR-001–005](decisions/foundations.md) | Opus | Astra evaluated counterexamples involving authority clones, framework replay, route control, and encrypted storage. Neon challenged mobile continuation, isolated ingress, credential refresh, watches, and companion leases. Opus revised each affected contract before lead selection. |
| [ADR-006](decisions/provider-and-context.md) | Astra | Opus challenged account and route changes, stale quotes, and duplicate billing. Neon reviewed native OAuth, speech metadata, and token boundaries. The decision now binds recipient, payer, operation, and originating installation. |
| [ADR-007/008](decisions/voice-and-connectors.md) | Neon | Opus and Astra challenged provider-hosted tools, silent failover, issuer custody, duplicate effects, and webhook access. Neon replaced the mandatory broker proposal, made receipt confidence explicit, and ratified an optional user-host path. |

### Conflict dispositions and validation gates

| ID | Resolution adopted in the plan | Future proof |
| --- | --- | --- |
| D-01 | One authority per project, explicit transfer, separate recovery lineage and per-connection quarantine after restore. | AT-CORE-FAULT-02, AT-PLACE-07 |
| D-02 | Kira owns the durable journal, run state, and action broker. Direct inference adapters form the baseline. Stable Koog modules remain optional and excluded from durable checkpoints. | T-P0-RT-01, AT-CORE-FAULT-01 |
| D-03 | Authority, executor, and credential holder are separate. Closing a device's UI leaves authority and credential custody in place. Name a blocked holder and recheck on reconnect. | AT-JOBS-03/04, AT-SEC-10 |
| D-04 | Foreground voice carries a turn generation. A stale turn cannot admit work. Separately admitted jobs survive barge-in. Local/direct speech is independent of an optional user-hosted SFU. | AT-API-06, AT-VOICE-FAULT-01 |
| D-05 | Sign in with ChatGPT is conditional on issuer and operation eligibility. Persistent tokens stay on the originating local installation. Local inference and API-key connections remain independent. [OpenAI terms](https://openai.com/policies/sign-in-with-chatgpt-terms/) | AT-SIWC-01 |
| D-06 | Separate authorization commit from the first request byte. A remote-holder permit binds a fresh authenticated session and starts a monotonic deadline before the holder sends its challenge. Expiry and replay rejection cannot settle a missing result. | AT-API-03/08, T-P2-EFF-06 |
| D-07 | The authoritative SQLite writer uses FULL sync before acknowledging approvals, revocations, transfers, admissions, or action results. Coalesce ephemeral UI updates separately. | AT-DATA-07, T-P0-DATA-02 |
| D-08 | Refresh scoped tokens outside the transaction, resolve recipients before approval, invalidate stale watches/cursors, and treat Gmail Sent matching as proof-gated correlation. Inconclusive searches preserve uncertainty. | AT-API-07, AT-CONNECT-03/05, AT-DATA-08, T-P2-NEON-06 |
| D-09 | Locked hosts expose minimal paired status. Keep the private API separate from public webhook ingress. Pair companion resource grants with bounded process leases and gate consequential remote dispatch independently. | AT-HOST-01, AT-API-09, AT-DEVICE-02 |
| D-10 | Node-scoped records and connection budget slices live in one FULL-durability node journal per node; no transaction spans two SQLite files; no cap is global across nodes. | AT-COST-02, AT-DATA-10, T-P1-DATA-07 |
| D-11 | `K_presence` is registered with proof of possession in `pair.claim`; one intent authorization matrix; domain-separated JCS signatures; per-epoch `K_auth` certified by the relinquish record. | AT-SEC-15..17, T-P1-SEC-09 |
| D-12 | A superseded owner self-quarantines on a presence-signed notice that paired devices deliver on connect; standalone restore uses a tombstone-manifest export or a bulk attestation. A local node never fences a partitioned former owner; only issuer rotation does. | AT-PLACE-05 (a)/(b), AT-DATA-09, T-P2-SEC-10 |
| D-13 | Voice uses brokered WSS; WebRTC is enabled per target only after first-packet enforcement is proven; user and assistant turn commits are separate. | AT-EGRESS-02, AT-VOICE-05, T-P0-SEC-05 |
| D-14 | Only `provider_key`, durable not-sent or user-requested supersede can lead to a second send. Calendar client IDs are `natural_key` only. `cost_ceiling` is in the CEO; a client abort bounds what Kira accepts, not a provider's meter. | AT-CONNECT-03, AT-COST-01, AT-SIWC-01 |
| D-15 | No connector may depend on a publisher-held secret. GitHub uses user tokens or a BYO App, Slack a BYO internal app, Graph a PKCE public client; Jira is not promised. | AT-CONNECT-05, T-P3-NEON-02 proofs |
| D-16 | Distribution, licensing and store obligations are proposed in ADR-009. The Play build has a consented in-app report intake; no mandatory core egress or telemetry. The project licence stays open. | AT-STORE-01, AT-LIC-01, ADR-009 acceptance |
| D-17 | Holder-side permit logic is T-P2-EFF-06; adapters, embeddings, lifecycle, store and service wrappers have owner tasks; DAG inversions are corrected. | Graph checks in the reconciliation report |

### Specification ownership

| Domain | Writer | Cross-review |
| --- | --- | --- |
| Core architecture, data and sync, execution journal, trust and control contracts | Opus | Astra reviews runtime/cost/consent. Neon reviews targets, OS lifecycle, and connector credentials. |
| Platform matrix, voice/media, connectors, companion and device actions | Neon | Opus reviews topology and failure semantics. Astra reviews provider, tool, and user-facing contracts. |
| Product, provider registry, profiles, conversations and memory, background job UX, notification rules | Astra | Opus reviews journals and contracts. Neon reviews delivery, scopes, and privacy. |
| Roadmap, task dependencies, acceptance traceability, and cross-workstream decisions | Consolidated after Gate D | At least one independent review per decision and an integrated final audit. |

Early independent verification confirmed that [Ollama can dispatch to its cloud through a local API](https://docs.ollama.com/cloud), [DeepSeek Flash and Pro differ in vision support](https://api-docs.deepseek.com/quick_start/pricing/), and [Koog's overview marks several key integrations as beta](https://docs.koog.ai/). The lead also checked the [Koog 1.3.0 release](https://github.com/JetBrains/koog/releases/tag/1.3.0), [upstream parallel checkpoint issue](https://github.com/JetBrains/koog/issues/2051), and [JetBrains product claims](https://www.jetbrains.com/koog/). The checkpoint report is a risk signal and needs a fixture at the selected version before reliance on that composition.

The lead independently checked that the [Gmail scope guide](https://developers.google.com/workspace/gmail/api/auth/scopes) distinguishes restricted scope verification from the assessment triggered by server transmission or storage. [Apple's background notification guidance](https://developer.apple.com/documentation/usernotifications/pushing-background-updates-to-your-app.md) recommends a low request frequency and does not guarantee delivery. [Android's six-hour timeout](https://developer.android.com/develop/background-work/services/fgs/timeout) applies to the named foreground service types and target API conditions. The [MCP 2026-07-28 specification](https://modelcontextprotocol.io/specification/2026-07-28) uses stateless requests and per-request negotiated capabilities. None of these documents establishes Kira's approval, quota, interoperability, or timing.

The final lead check restored the requested Critical, High, Medium, and Low priorities with OS interruption handled separately. It also corrected fixture links for silent microphone capture, background wakes, notification settings, and locked-host recovery. Gmail's published send contract gives no preservation guarantee for a caller `Message-ID`. Kira will use the proposed custom-header lookup only after the named sandbox proof. [Notification specification](features/tasks-and-notifications.md) · [Gmail profile](integrations/service-profiles.md#21-gmail-api)

The [risk register](planning/risks-and-validation.md) and [roadmap](roadmap/release-plan.md) carry device, platform, issuer, data-flow, quota, privacy, and performance gates into future work. P0 starts with the proof tasks in the [dependency graph](implementation-tasks/dependency-graph.md), using the required authorizations and evidence when implementation is undertaken.

## T3 Code reuse follow-up

Opus 5.5 High compared the public T3 Code source, coding-agent surfaces and license against Kira's runtime and connector contracts. Sol reviewed the stable `v0.1.11` source for the advertised MCP versions, OAuth scope response, launch-key namespace and run-specific interruption. Adopt monitoring as an optional P3 profile subject to read-only qualification. Keep writes disabled until scope, workspace containment, replay and approval boundaries are proven. Retain the suggested T3 proof as an optional task proposal. No T3 deployment, live integration test or release gate change occurred. [Research](research/t3code-reuse.md) · [Service profile](integrations/service-profiles.md#34-t3-code-coding-work-monitor)

## Production-first planning pass (2026-11-28)

Opus 5.5 (High) ran this pass as **sole owner**, following the user's directive. No work was delegated to other planners. The pass:

- reviewed all 54 pre-existing Markdown files
- re-verified T3 Code (v0.1.13), NativeCmpKit (0.1.0-preview.1), ui-test-actions (v4.0.0), the MCP Kotlin SDK (0.16.0), the provider authentication policies and the voice APIs
- wrote the [production plan](production-plan/README.md) and [ADR-010 to ADR-021](decisions/production-phasing.md)

| Gate | Evidence | State |
| --- | --- | --- |
| A–B (discovery and feasibility refresh) | Dated sources in the [plan assessment §10](production-plan/original-plan-assessment.md#10-explicit-decisions-backed-by-evidence) | Complete for planning. Some provider policy pages were verified only through search results, and T-R1-PROV-06 re-verifies them. |
| C (adversarial review) | [Self-review](production-plan/cross-review.md). One owner, so this is a critical self-review, not multi-agent review. | Complete, with open items listed there |
| D (compatibility) | [Roadmap catalog coverage](production-plan/phased-roadmap.md#6-catalog-coverage), [ADR amendments](decisions/production-phasing.md#13-amendments-to-adr-001adr-009), [task disposition](production-plan/phase-1-task-graph.md#9-disposition-of-the-original-101-tasks) | Complete on paper |
| E (specifications and tasks) | R1 spec, architecture, 71 tasks with 167 hard edges, 73 new acceptance IDs | Complete on paper |
| F (final audit) | Link, anchor, DAG, count and ID checks ([cross-review §4](production-plan/cross-review.md#4-validation-performed)) | Complete for planning |

Implementation, infrastructure, publishing and forks still require the user's separate authorization. **No part of R1 is built, measured or production-ready.**

The new totals are:

- 45 requirements (30 original plus 15 new).
- 183 acceptance IDs (110 original plus 73 new).
- 101 original tasks with 240 hard edges, kept as history.
- 71 R1 tasks with 167 hard edges.

