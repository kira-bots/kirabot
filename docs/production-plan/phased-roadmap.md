# Production phased roadmap R1–R4 (deliverable C)

Author: Opus 5.5 (High). Date: 2026-11-28 (Africa/Cairo). Status: accepted planning input. It supersedes the delivery sequencing of the [release plan](../roadmap/release-plan.md) per [ADR-010](../decisions/production-phasing.md#adr-010-production-first-releases-replace-p0p4-as-delivery-units). The original P0–P4 phase labels stay valid as history and as eligibility labels on the original task packs.

**No date is promised.** Each release ships when its gates pass. Every release is a complete, supported product for the platforms it names.

## 1. Mapping from the original phases

| Original | Now | Notes |
| --- | --- | --- |
| P0 proof probes | R1 milestone M0 spikes (only the ones R1 needs). The other probes run in the release that needs them. | Phone `llama.cpp` probes move to R4. Presence and host probes move to R2. |
| P1 MVP | R1 "Kira Assistant", broader than the original P1 | Adds T3 control, voice, automatic memory, MCP and CI/CD. Drops the phone LLM gate. |
| P2 core | R2 "Kira Home & Reach" | Host, sync, push, Tier B release, Google connectors, cascaded voice |
| P3 | R3 "Kira Hands" | Companion, ACP agents, workflows, more connectors, UnifiedPush |
| P4 | R4 "Kira Local & Open" | In-process local models, A2A, discovery, optional relay |

## 2. R1: Kira Assistant

**Objective.** A polished, durable personal assistant on Android, iOS and macOS. It covers multi-chat, voice messages and live voice, automatic memory, the user's providers, an MCP client and T3 Code read and control. It is built, tested and released entirely through GitHub Actions.

**Features.** See the [Phase 1 product spec](phase-1-product-spec.md):

- Chats with spaces, search, archive, attachments and model switching.
- Voice messages and live voice in English and Arabic.
- OpenAI, Anthropic and Gemini by API key. OpenRouter by key or official PKCE. OpenAI-compatible local servers.
- Tiered orchestration.
- Automatic memory with provenance and contradiction handling.
- Native tools: notes, checklists, reminders, date and time, calculator, web search, URL reader, device calendar read.
- An MCP client.
- T3 Code: multiple machines, threads, delta summaries, launch, send, interrupt and monitoring.
- Local notifications and an activity inbox.
- Encrypted backup, diagnostics, app lock, onboarding.
- English and Arabic UI with RTL, and accessibility.

**Exclusions.**

- No sync between devices.
- No host, push, background T3 monitoring on phones, recurrence, Gmail, Google Calendar API or in-process LLM.
- Windows and Linux are CI-built but not distributed.
- No Mac App Store build.
- SIWC ships only if OpenAI approves it.

**Foundations laid for later.**

- `space_id`, `lineage_id` and `epoch` on every authoritative row.
- An append-only event log with sequence numbers.
- A transactional outbox.
- A nullable approval `signature`.
- `InferencePort` with a `LocalEngine` slot.
- An `ExternalAgentAdapter` SPI (T3 is the first).
- A `VoiceTransport` SPI.
- A `NotificationSink` SPI (local first, push later).
- The MCP client usable by future connectors.

**Dependencies.** External ones only:

- Provider accounts for CI live smoke tests.
- An Apple Developer Program membership.
- A Google Play developer account.
- A static domain for App Links and Universal Links plus release metadata.
- The Play report intake (ADR-009).
- A LICENSE for ui-test-actions.
- T3 Code v0.1.13 or later on the user's machines.

**Workstreams.** These are lanes in the [task graph](phase-1-task-graph.md): PLAT, DATA, SEC, CORE, PROV, ORCH, TOOL, MEM, VOICE, T3, MCP, NOTIF, UI, QA, CI, REL.

**Acceptance.** Every R1 acceptance ID in the [product spec §12](phase-1-product-spec.md#12-acceptance-catalog-r1) passes:

- Automated ones in CI.
- Hardware ones on the recorded physical-device matrix.
- Usability ones in a moderated test with at least 5 English and 5 Arabic participants.

**Security.**

- Threat model reviewed (T-R1-SEC-05).
- Injection red-team suite passes.
- Secrets live only in platform keystores.
- Egress is limited to configured destinations.
- The CI secrets policy is enforced (AT-CI-01).

**Gates.**

| Gate | Passes when |
| --- | --- |
| G-M0 | Every spike reports pass, or reports fail with its fallback chosen. |
| G-Beta | Milestones M1–M6 are complete. AT pass rate in CI is at least 95%. No open critical bugs. |
| G-RC | Every acceptance ID passes. The physical-device matrix is recorded. Store compliance is complete. |
| G-Release | Store approvals are in. The user signs off. |

**Improvements over the original P1.**

- Usable daily value.
- A real external-agent integration.
- Voice.
- Memory that is automatic but controllable.
- Measured token efficiency.
- A complete delivery pipeline.

**Risks.** See the [risk register](missing-features-and-risks.md#3-risk-register-phase-1).

## 3. R2: Kira Home & Reach

**Objective.** Continuity and reach. A user-owned always-on host makes phones first-class clients and keeps watching T3, reminders and connectors while phones sleep.

**Features.**

- `kirad` "Kira Home" on macOS, Linux and Windows, plus a container image.
- Pairing (original T-P2-HOST-*).
- Moving a space's authority to Home (original transfer contract, ADR-001).
- Client devices as read or write clients of Home.
- Presence-signed approvals for remote dispatch (original T-P1-SEC-09, T-P2-EFF-06).
- Push through APNs and FCM, routed from the user's Home through the OS vendor push services. This needs a publisher push credential decision (see the decision R2-D1 below).
- Background T3 monitoring with push.
- Recurrence and missed-run policy.
- Google Calendar and Gmail connectors (original T-P2-NEON-05..07).
- Cascaded voice pipeline with local VAD.
- On-device embeddings.
- Windows and Linux distribution.
- Widgets.
- SIWC if not in R1.
- Mac App Store evaluation.

**Exclusions.** No multi-master sync, workflows, companion or local LLM.

**Foundations.**

- The host API (the [control plane](../api-specifications/control-plane.md)).
- A device-to-host replication stream over the R1 event log.
- Presence keys.

**Decision R2-D1.** Push to iOS needs an APNs key bound to Kira's Apple team, so a host cannot push to Kira iOS apps without publisher credentials. Options:

1. A user-run relay that holds a per-user APNs token issued by a minimal publisher push relay. This is the original P4 relay, pulled forward and opt-in.
2. Background `BGAppRefresh` only, with no real push.
3. Notifications delivered through the user's Home to a desktop client only.

This must be decided before R2 planning closes. It is recorded as a review trigger on [ADR-011](../decisions/production-phasing.md#adr-011-r1-topology-standalone-devices-with-direct-t3-connections).

**Dependencies.** R1 shipped. The original P2 host and egress probes. The Google restricted-scope verification path.

**Workstreams.** HOST, SYNC, DELIV, NEON connectors, VOICE.

**Acceptance.** Original AT-PLACE-03/04/07, AT-API-*, AT-SYNC-01, AT-CONNECT-01..04, AT-NOTIFY-*, AT-HOST-01, plus R2-specific ones defined at R2 planning.

**Security.** Host pairing, presence signatures, dispatch permits, restore quarantine (original AT-SEC-14..17).

**Gates.** Original P2 gates, adapted to production releases.

**Improvements.** Removes the biggest R1 limitations: single device, no background, no push.

**Risks.** The APNs custody problem (R2-D1), Google CASA cost, and host support burden.

## 4. R3: Kira Hands

**Objective.** Let Kira act across the user's desktop and services under strict approval.

**Features.**

- Desktop companion (original T-P3-NEON-02/03).
- Direct ACP coding agents beside T3.
- Browser and IDE handoffs.
- Durable multi-step workflows and delegation with budgets (R-AGENT-02).
- Event triggers (R-JOBS-04).
- More connectors (R-CONNECT-02: GitHub, Slack, Notion, Linear and others).
- UnifiedPush.
- Memory exposed as a local MCP server.
- Shared spaces.

**Exclusions.** Local LLM, A2A.

**Dependencies.** R2 host and sync. The original P3 sync and lease tasks.

**Acceptance.** AT-DEVICE-*, AT-DELEGATE-01, AT-JOBS-*, AT-CONNECT-05/06, plus new ones.

**Security.** Companion process boundary, per-workspace grants, connector scopes.

**Gates.** Original P3 gates.

**Risks.** Companion permission UX and the cost of reviewing each connector.

## 5. R4: Kira Local & Open

**Objective.** Full independence from hosted providers where hardware allows, plus opt-in openness.

**Features.**

- An in-process `llama.cpp` engine with model asset management (the original P0 PLAT, RT and SCOPE probes plus P4 HOST-02).
- A2A exchange.
- Template discovery.
- Opt-in proactive briefings.
- An optional publisher relay (original T-P4-NEON-01).
- Postgres on the host if its trigger fires.

**Exclusions.** None committed. Everything is trigger-gated.

**Acceptance.** AT-PLACE-01/02, AT-A2A-01, AT-DISCOVERY-01, AT-PROACT-*.

**Risks.** Model licensing, device thermals, A2A trust.

## 6. Catalog coverage

Every catalog requirement maps to a release. The new rows were added on 2026-11-28 by ADR-010.

| Requirement | Release | Scope in that release |
| --- | --- | --- |
| R-RUNTIME-01 | R1 (partial), R4 (full) | R1: no Kira account. Local OpenAI-compatible servers. Offline browse, search and draft. R4: in-process local engine. |
| R-RUNTIME-02 | R2 | Assign to Kira Home |
| R-IDENTITY-01 | R1 (local), R2 (pairing) | R1: device keys, app lock, recovery by backup. R2: device pairing and revocation. |
| R-DATA-01 | R1 | Encrypted backup and restore, conversation export |
| R-DATA-02 | R2 (client replicas), R3 (shared spaces) | |
| R-PROVIDER-01 | R1 | Multiple accounts, named credentials, constrained fallback with disclosure |
| R-PROVIDER-02 | R1 | Capability catalog, usage and cost |
| R-AGENT-01 | R1 (lite), R3 (full) | R1: per-space instructions and default model. R3: versioned profiles and presets. |
| R-AGENT-02 | R3 | |
| R-AGENT-03 | R4 | |
| R-CHAT-01 | R1 | |
| R-CHAT-02 | R1 | Image, PDF and text attachments. Audio as voice messages. |
| R-MEMORY-01 | R1 | Revised modes: on, paused, incognito per chat, per-space scope |
| R-MEMORY-02 | R1 | |
| R-MEMORY-03 | R1 | New |
| R-MEMORY-04 | R1 | New |
| R-MEMORY-05 | R1 | New |
| R-VOICE-01 | R1 | Live voice moved from P2 to R1 (ADR-016) |
| R-VOICE-02 | Exclusion | Unchanged |
| R-VOICE-03 | R1 | New: voice messages |
| R-TOOLS-01 | R1 | Native tools, MCP tools, T3 effects through the effect broker |
| R-CONNECT-01 | R2 | |
| R-CONNECT-02 | R3 | |
| R-DEVICE-01 | R3 | |
| R-DEVICE-02 | Exclusion | Unchanged |
| R-JOBS-01 | R1 (one-off reminders and inbox), R2 (recurrence) | |
| R-JOBS-02 | R1 | Cancellation and uncertain-effect reconciliation for T3 and MCP effects |
| R-JOBS-03 | Exclusion | Unchanged. Local notifications are display scheduling, not execution. |
| R-JOBS-04 | R3 | |
| R-NOTIFY-01 | R1 (local and inbox), R2 (push), R3 (UnifiedPush) | |
| R-NOTIFY-02 | R1 | |
| R-PLATFORM-01 | R1 (Tier A distributed, Tier B CI-built), R2 (Tier B distributed) | |
| R-AUDIT-01 | R1 | Local activity log, usage receipts, diagnostics |
| R-DISCOVERY-01 | R4 | |
| R-T3-01 | R1 | New |
| R-T3-02 | R1 | New |
| R-T3-03 | R1 | New |
| R-ORCH-01 | R1 | New |
| R-TOKEN-01 | R1 | New |
| R-MCP-01 | R1 | New |
| R-REMIND-01 | R1 | New |
| R-UI-01 | R1 | New |
| R-CI-01 | R1 | New |
| R-REL-01 | R1 | New |
| R-ONBOARD-01 | R1 | New |
