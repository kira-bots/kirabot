# Phase 1 (R1) task graph (deliverable J)

Author: Opus 5.5 (High). Date: 2026-11-28 (Africa/Cairo). Status: planned. **No task has been executed.** Implementation starts only after the user authorizes it separately.

## 1. Summary

R1 is **71 tasks** with **167 hard prerequisite edges**, split across three packs:

- [foundation](tasks/foundation.md): 16 tasks
- [assistant](tasks/assistant.md): 33 tasks
- [integrations and release](tasks/integrations-and-release.md): 22 tasks

The graph is acyclic and has **14 precedence waves**. The longest chain has **14 tasks** (§6). Every task belongs to release R1. The table in §4 is the canonical edge list, and each pack's "Depends on" line must match it.

Task IDs use `T-R1-<LANE>-<nn>`, so they never collide with the original `T-P<phase>-*` IDs. The original 101-task graph in [`implementation-tasks/`](../implementation-tasks/dependency-graph.md) is unchanged history. §9 records how each original task is absorbed into R1 or deferred.

Lanes:

| Lane | Area |
| --- | --- |
| PLAT | Repository and shells |
| DATA | Store |
| SEC | Security |
| CORE | Conversations |
| PROV | Providers |
| ORCH | Orchestrator |
| TOOL | Native tools |
| MEM | Memory |
| VOICE | Voice |
| T3 | T3 Code |
| MCP | MCP |
| NOTIF | Notifications and reminders |
| UI | User interface |
| QA | Evaluation and qualification |
| CI | Pipelines |
| REL | Release |

## 2. Standard Definition of Done

A task is done only when **all** of the following hold, in addition to its task-specific DoD:

1. Code is merged to `main` through the merge queue, with every required check green (`pr.yml`, `integration.yml`, and the `ui.yml` subset).
2. Unit and integration tests cover the stated acceptance IDs. Each test is annotated `@Acceptance("AT-…")` so the acceptance map can be generated.
3. No new lint or detekt violations. The dependency rules hold. No `HttpClient(` outside `core/net`.
4. No secrets, personal data or message content are written to logs. The redaction tests pass.
5. Strings are externalized in English and Arabic (Arabic may start as a pseudo-translation until T-R1-UI-12). Accessibility semantics and `testTag`s are present for new UI.
6. Migrations, if any, are added with `verifyMigrations` and a test from the previous schema.
7. User-facing behavior is documented in `docs/` (user docs or limitations). Any deviation from these plans is recorded as a decision note.
8. Hardware-dependent claims are **not** marked verified until a device-matrix row exists (T-R1-REL-02).
9. Production quality: no mock backend reachable from release builds, no placeholder UI for absent features, and an error state for every failure path.

## 3. Milestones (internal, not public releases)

| Milestone | Theme | Exit criteria | Tasks (primary) |
| --- | --- | --- | --- |
| M0 | Foundations and risk spikes | Repository builds on all targets. CI is green. The DATA-01, VOICE-01, T3-01 and UI-01 spike reports record their decisions (gate G-M0). | PLAT-01, PLAT-02, CI-01, DATA-01, SEC-01, UI-01, VOICE-01, T3-01 |
| M1 | Core platform | Encrypted store v1. Effect broker. Egress broker. Design system. Shell. UI pipeline smoke on 5 targets. | DATA-02, DATA-03, SEC-02, SEC-03, SEC-04, CORE-01, CORE-02, UI-02, UI-03, CI-02 |
| M2 | Conversations and providers | Daily-usable text chat with 4 dialects, attachments, usage. The signing pipeline uploads internal builds. | PROV-01..07, CORE-03, CORE-04, CORE-05, UI-04, UI-05, CI-03, CI-04 |
| M3 | Orchestrator, tools and memory | Automatic memory and retrieval meet the eval baselines. The approval sheet works. | ORCH-01, ORCH-02, TOOL-01..03, MEM-01..04, UI-06, QA-01 |
| M4 | T3 Code | Pair, read, summarize, launch, send, interrupt and monitor against real T3 in CI | MCP-01, T3-02..06, UI-07, QA-02 |
| M5 | Voice | Voice messages and live voice on Tier A, with HW rows for the reference devices | VOICE-02..04, UI-08, QA-03 |
| M6 | MCP, reminders and inbox | MCP management. Local reminders. Inbox and Today card. | MCP-02, UI-09, NOTIF-01..03, UI-10 |
| M7 | Hardening | Onboarding, backup, diagnostics, red-team, localization and accessibility, performance (gate G-Beta at entry) | UI-11, DATA-04, CORE-06, SEC-05, UI-12, QA-04 |
| M8 | Release qualification | Store compliance, beta and device matrix, acceptance report (gates G-RC and G-Release) | REL-01, REL-02, REL-03 |

Milestones are scheduling intent only. A task may start as soon as its hard prerequisites are done, whatever its milestone label: MCP-01 and NOTIF-01, for example, can start in M1 or M2. The waves in §5 show the earliest start.

## 4. Exact hard dependencies (canonical)

| Task | Title | Milestone | Required tasks |
| --- | --- | --- | --- |
| T-R1-PLAT-01 | Repository, build logic and module skeleton | M0 | None within this graph |
| T-R1-PLAT-02 | Application shells and platform floors | M0 | T-R1-PLAT-01 |
| T-R1-CI-01 | PR and integration CI skeleton | M0 | T-R1-PLAT-01 |
| T-R1-DATA-01 | Encrypted store spike on Android, iOS and JVM | M0 | T-R1-PLAT-01 |
| T-R1-SEC-01 | Platform secret storage and store-key wrapping | M0 | T-R1-PLAT-01 |
| T-R1-UI-01 | NativeCmpKit integration spike | M0 | T-R1-PLAT-02 |
| T-R1-VOICE-01 | Live voice latency and echo-cancellation spike | M0 | T-R1-PLAT-02 |
| T-R1-T3-01 | T3 pairing and protocol spike | M0 | T-R1-PLAT-02 |
| T-R1-DATA-02 | Store schema v1, migrations, event log and outbox | M1 | T-R1-DATA-01, T-R1-SEC-01 |
| T-R1-DATA-03 | Search indexing with Arabic normalization | M1 | T-R1-DATA-02 |
| T-R1-SEC-02 | App lock and redacted logging | M1 | T-R1-SEC-01, T-R1-UI-03 |
| T-R1-SEC-03 | Egress broker | M1 | T-R1-PLAT-01 |
| T-R1-SEC-04 | Effect broker and approvals | M1 | T-R1-DATA-02 |
| T-R1-CORE-01 | Domain model and composition root | M1 | T-R1-DATA-02 |
| T-R1-CORE-02 | Encrypted attachment store | M1 | T-R1-CORE-01 |
| T-R1-UI-02 | Kira design system | M1 | T-R1-UI-01 |
| T-R1-UI-03 | App shell, navigation and adaptive layout | M1 | T-R1-UI-02, T-R1-CORE-01 |
| T-R1-CI-02 | UI qualification pipeline with ui-test-actions | M1 | T-R1-CI-01, T-R1-PLAT-02, T-R1-UI-03 |
| T-R1-PROV-01 | Provider core, signed catalog and credentials | M2 | T-R1-CORE-01, T-R1-SEC-01, T-R1-SEC-03 |
| T-R1-PROV-02 | OpenAI Responses adapter | M2 | T-R1-PROV-01 |
| T-R1-PROV-03 | Anthropic Messages adapter | M2 | T-R1-PROV-01 |
| T-R1-PROV-04 | Gemini adapter | M2 | T-R1-PROV-01 |
| T-R1-PROV-05 | OpenAI-compatible and OpenRouter adapter | M2 | T-R1-PROV-01 |
| T-R1-PROV-06 | Account setup, validation and auth policy | M2 | T-R1-PROV-02, T-R1-PROV-03, T-R1-PROV-04, T-R1-PROV-05 |
| T-R1-PROV-07 | Usage, cost and budgets | M2 | T-R1-PROV-01 |
| T-R1-CORE-03 | Conversation engine: send, stream, cancel, recover | M2 | T-R1-CORE-01, T-R1-PROV-01 |
| T-R1-CORE-04 | Conversation management and export | M2 | T-R1-CORE-03, T-R1-DATA-03 |
| T-R1-CORE-05 | Attachments to providers | M2 | T-R1-CORE-02, T-R1-CORE-03, T-R1-PROV-02, T-R1-PROV-03, T-R1-PROV-04, T-R1-PROV-05 |
| T-R1-UI-04 | Chat screen and composer | M2 | T-R1-UI-03, T-R1-CORE-03, T-R1-CORE-02 |
| T-R1-UI-05 | Chat list and search UI | M2 | T-R1-UI-03, T-R1-CORE-04 |
| T-R1-CI-03 | Provider fixtures and nightly live smoke | M2 | T-R1-CI-01, T-R1-PROV-02, T-R1-PROV-03, T-R1-PROV-04, T-R1-PROV-05 |
| T-R1-CI-04 | Signing and release pipeline | M2 | T-R1-CI-01, T-R1-PLAT-02 |
| T-R1-ORCH-01 | Run loop and tool calling | M3 | T-R1-CORE-03, T-R1-SEC-04 |
| T-R1-ORCH-02 | Router, planner and model roles | M3 | T-R1-ORCH-01, T-R1-PROV-07 |
| T-R1-TOOL-01 | Native local tools | M3 | T-R1-ORCH-01, T-R1-DATA-03 |
| T-R1-TOOL-02 | Web search and URL reader | M3 | T-R1-ORCH-01, T-R1-SEC-03 |
| T-R1-TOOL-03 | Device calendar read | M3 | T-R1-ORCH-01, T-R1-PLAT-02 |
| T-R1-MEM-01 | Memory store and deletion semantics | M3 | T-R1-DATA-03 |
| T-R1-MEM-02 | Automatic extraction and contradiction handling | M3 | T-R1-MEM-01, T-R1-ORCH-02 |
| T-R1-MEM-03 | Retrieval and context assembly | M3 | T-R1-MEM-01, T-R1-MEM-04, T-R1-ORCH-02 |
| T-R1-MEM-04 | Embeddings and vector search | M3 | T-R1-MEM-01, T-R1-PROV-02, T-R1-PROV-04, T-R1-PROV-05 |
| T-R1-UI-06 | Memory screen, activity trail and approval sheet | M3 | T-R1-UI-04, T-R1-MEM-02, T-R1-SEC-04 |
| T-R1-QA-01 | Evaluation and token benchmark harness | M3 | T-R1-MEM-02, T-R1-MEM-03, T-R1-ORCH-02 |
| T-R1-MCP-01 | MCP client core and OAuth | M4 | T-R1-SEC-01, T-R1-SEC-03 |
| T-R1-T3-02 | T3 machine connection manager | M4 | T-R1-T3-01, T-R1-MCP-01 |
| T-R1-T3-03 | T3 read model, cache and event cursor | M4 | T-R1-T3-02, T-R1-DATA-02 |
| T-R1-T3-04 | T3 delta summaries | M4 | T-R1-T3-03, T-R1-ORCH-02 |
| T-R1-T3-05 | T3 control effects | M4 | T-R1-T3-03, T-R1-ORCH-01 |
| T-R1-T3-06 | T3 monitoring and notifications | M4 | T-R1-T3-03, T-R1-NOTIF-01, T-R1-NOTIF-03 |
| T-R1-UI-07 | Machines and threads UI | M4 | T-R1-UI-04, T-R1-T3-04, T-R1-T3-05 |
| T-R1-QA-02 | T3 contract harness and compatibility job | M4 | T-R1-CI-01, T-R1-T3-01 |
| T-R1-VOICE-02 | Platform audio layer | M5 | T-R1-VOICE-01 |
| T-R1-VOICE-03 | Voice messages | M5 | T-R1-VOICE-02, T-R1-CORE-03, T-R1-PROV-02, T-R1-PROV-04 |
| T-R1-VOICE-04 | Live voice session | M5 | T-R1-VOICE-02, T-R1-ORCH-01, T-R1-PROV-07 |
| T-R1-UI-08 | Voice UI | M5 | T-R1-UI-04, T-R1-VOICE-03, T-R1-VOICE-04 |
| T-R1-QA-03 | Arabic and English voice evaluation | M5 | T-R1-VOICE-03, T-R1-VOICE-04 |
| T-R1-MCP-02 | MCP server management and tool policy | M6 | T-R1-MCP-01, T-R1-ORCH-01 |
| T-R1-UI-09 | MCP and integrations settings UI | M6 | T-R1-UI-03, T-R1-MCP-02 |
| T-R1-NOTIF-01 | Local notification platform | M6 | T-R1-PLAT-02, T-R1-CORE-01 |
| T-R1-NOTIF-02 | Reminders, nudges and activity inbox | M6 | T-R1-NOTIF-01, T-R1-TOOL-01, T-R1-MEM-02 |
| T-R1-NOTIF-03 | Background refresh and desktop resident monitor | M6 | T-R1-NOTIF-01 |
| T-R1-UI-10 | Inbox and reminders UI | M6 | T-R1-UI-03, T-R1-NOTIF-02 |
| T-R1-UI-11 | Onboarding | M7 | T-R1-UI-03, T-R1-PROV-06 |
| T-R1-DATA-04 | Encrypted backup and restore | M7 | T-R1-DATA-02, T-R1-MEM-01, T-R1-CORE-02, T-R1-SEC-01 |
| T-R1-CORE-06 | Diagnostics, privacy view and settings | M7 | T-R1-CORE-01, T-R1-SEC-02, T-R1-SEC-03 |
| T-R1-SEC-05 | Security hardening and injection red-team | M7 | T-R1-SEC-04, T-R1-ORCH-01, T-R1-MCP-02, T-R1-T3-05, T-R1-TOOL-02 |
| T-R1-UI-12 | Localization and accessibility completion | M7 | T-R1-UI-04, T-R1-UI-05, T-R1-UI-06, T-R1-UI-07, T-R1-UI-08, T-R1-UI-09, T-R1-UI-10, T-R1-UI-11 |
| T-R1-QA-04 | Performance and reliability qualification | M7 | T-R1-CORE-03, T-R1-VOICE-04, T-R1-T3-06, T-R1-DATA-04 |
| T-R1-REL-01 | Store compliance and limitations | M8 | T-R1-CI-04, T-R1-CORE-06, T-R1-UI-11 |
| T-R1-REL-02 | Beta program and physical-device matrix | M8 | T-R1-CI-02, T-R1-CI-04, T-R1-QA-04, T-R1-UI-12 |
| T-R1-REL-03 | R1 release qualification | M8 | T-R1-CI-03, T-R1-CORE-05, T-R1-QA-01, T-R1-QA-02, T-R1-QA-03, T-R1-REL-01, T-R1-REL-02, T-R1-SEC-05, T-R1-TOOL-03 |

## 5. Earliest precedence waves

These waves assume unlimited capacity. A task in wave *n* has all its prerequisites in waves below *n*.

| Wave | Tasks | Count |
| --- | --- | --- |
| 0 | T-R1-PLAT-01 | 1 |
| 1 | T-R1-CI-01, T-R1-DATA-01, T-R1-PLAT-02, T-R1-SEC-01, T-R1-SEC-03 | 5 |
| 2 | T-R1-CI-04, T-R1-DATA-02, T-R1-MCP-01, T-R1-T3-01, T-R1-UI-01, T-R1-VOICE-01 | 6 |
| 3 | T-R1-CORE-01, T-R1-DATA-03, T-R1-QA-02, T-R1-SEC-04, T-R1-T3-02, T-R1-UI-02, T-R1-VOICE-02 | 7 |
| 4 | T-R1-CORE-02, T-R1-MEM-01, T-R1-NOTIF-01, T-R1-PROV-01, T-R1-T3-03, T-R1-UI-03 | 6 |
| 5 | T-R1-CI-02, T-R1-CORE-03, T-R1-DATA-04, T-R1-NOTIF-03, T-R1-PROV-02, T-R1-PROV-03, T-R1-PROV-04, T-R1-PROV-05, T-R1-PROV-07, T-R1-SEC-02 | 10 |
| 6 | T-R1-CI-03, T-R1-CORE-04, T-R1-CORE-05, T-R1-CORE-06, T-R1-MEM-04, T-R1-ORCH-01, T-R1-PROV-06, T-R1-T3-06, T-R1-UI-04, T-R1-VOICE-03 | 10 |
| 7 | T-R1-MCP-02, T-R1-ORCH-02, T-R1-T3-05, T-R1-TOOL-01, T-R1-TOOL-02, T-R1-TOOL-03, T-R1-UI-05, T-R1-UI-11, T-R1-VOICE-04 | 9 |
| 8 | T-R1-MEM-02, T-R1-MEM-03, T-R1-QA-03, T-R1-QA-04, T-R1-REL-01, T-R1-SEC-05, T-R1-T3-04, T-R1-UI-08, T-R1-UI-09 | 9 |
| 9 | T-R1-NOTIF-02, T-R1-QA-01, T-R1-UI-06, T-R1-UI-07 | 4 |
| 10 | T-R1-UI-10 | 1 |
| 11 | T-R1-UI-12 | 1 |
| 12 | T-R1-REL-02 | 1 |
| 13 | T-R1-REL-03 | 1 |

## 6. Longest chain and critical path

One longest chain has **14 tasks**:

T-R1-PLAT-01 → T-R1-DATA-01 → T-R1-DATA-02 → T-R1-CORE-01 → T-R1-PROV-01 → T-R1-CORE-03 → T-R1-ORCH-01 → T-R1-ORCH-02 → T-R1-MEM-02 → T-R1-NOTIF-02 → T-R1-UI-10 → T-R1-UI-12 → T-R1-REL-02 → T-R1-REL-03.

Other chains of equal or near length run through:

- the voice lane (VOICE-01 → VOICE-02 → VOICE-04 → UI-08 → UI-12)
- the T3 lane (T3-01 → T3-02 → T3-03 → T3-04 → UI-07 → UI-12)

The **effective critical path** is the store → conversation engine → orchestrator spine. Schedule it first, and keep the store schema (DATA-02) and the effect broker (SEC-04) stable, because 30+ tasks depend on them directly or indirectly.

## 7. Safe parallelism

These lanes can proceed concurrently once their entry task is done, because they touch separate modules:

| After | Parallel lanes (separate modules, no shared files) |
| --- | --- |
| PLAT-01 | CI-01 · DATA-01 · SEC-01 · SEC-03 · PLAT-02 |
| PLAT-02 | UI-01 → UI-02 · VOICE-01 → VOICE-02 · T3-01 · CI-04 |
| SEC-01 + SEC-03 | MCP-01 (independent of the store) |
| DATA-02 | SEC-04 · CORE-01 · DATA-03 · T3-03 (after T3-02) |
| PROV-01 | PROV-02 · PROV-03 · PROV-04 · PROV-05 · PROV-07 (one adapter module each) |
| ORCH-01 | TOOL-01 · TOOL-02 · TOOL-03 · MCP-02 · T3-05 · VOICE-04 |
| ORCH-02 | MEM-02 · MEM-03 (after MEM-04) · T3-04 |
| UI-04 | UI-06 · UI-07 · UI-08 (each a separate feature module) |

Serialize changes to these shared contracts. Use one owner and announce changes in the decision log:

- the DATA-02 schema (later migrations)
- the SEC-04 CEO schema
- the PROV-01 `InferenceRequest` and `InferenceEvent` model
- the ORCH-01 `KiraTool` interface
- the UI-02 token set

## 8. Conditional edges (not counted)

| Edge | Applies when |
| --- | --- |
| T-R1-VOICE-01 → WebRTC `VoiceTransport` (new task, created only if needed) | The spike shows WebSocket p95 above 1.2 s on a Tier A platform |
| T-R1-T3-01 → desktop-only T3 fallback (scope change) | Mobile OAuth fails on both redirect methods (K-R02) |
| T-R1-PROV-06 → SIWC enablement | OpenAI approves Kira's registration. Otherwise the slot stays disabled (R1.x or R2). |
| T-R1-REL-01 → Play production listing | ADR-009 is accepted and the intake is live (K-R07) |
| T-R1-MEM-04 → `sqlite-vec` adoption | More than 200k vectors, or a scan above 100 ms at p95 |
| T-R1-DATA-01 → SQLite3MultipleCiphers on iOS | SQLCipher linkage fails the spike |

## 9. Disposition of the original 101 tasks

The original packs remain the specification of record for their content, and the R1 tasks link to them. "Absorbed" means the R1 task delivers the R1-relevant scope of the original. The rest of that original task stays with its release.

| Original tasks | Disposition |
| --- | --- |
| T-P0-DATA-01, T-P0-DATA-02, T-P0-DATA-03 | Absorbed by T-R1-DATA-01 (driver, durability, FTS availability) |
| T-P0-DATA-04 | Timezone part absorbed by T-R1-NOTIF-02. Recurrence goes to R2. |
| T-P0-PLAT-01, T-P0-PLAT-02, T-P0-SCOPE-03 | R4 (in-process local engine, device tiers, asset catalog). The KMP core budget is partly covered by T-R1-DATA-01 and T-R1-QA-04. |
| T-P0-PLAT-03 | Absorbed by T-R1-NOTIF-03 (wake reality per OS, for R1 needs) |
| T-P0-PLAT-04 | Absorbed by T-R1-UI-01 and T-R1-UI-12 |
| T-P0-PROD-01 | Absorbed by T-R1-PROV-01 (catalog evidence schema) |
| T-P0-PROD-02 | Superseded: R1 has no strict local profile with a fake engine. Its egress intent is absorbed by T-R1-SEC-03. |
| T-P0-RT-01, T-P0-RT-02 | Decided by ADR-013: no Koog in R1. Re-evaluated in R3 for multi-agent work. |
| T-P0-RT-03 | Absorbed by T-R1-PLAT-02 (Android hardening and version alignment) |
| T-P0-SCOPE-01 | Absorbed by T-R1-SEC-03 and T-R1-SEC-05 (egress harness) |
| T-P0-SCOPE-02 | Absorbed by T-R1-NOTIF-01 and T-R1-NOTIF-03 (delivery scope: local only in R1) |
| T-P0-SCOPE-04 | R2 (polling-first connectors) |
| T-P0-SCOPE-05 | Absorbed by T-R1-SEC-05 and T-R1-REL-01 (license inventory, SBOM) |
| T-P0-SEC-01, T-P0-SEC-02, T-P0-SEC-03 | Absorbed by T-R1-DATA-01, T-R1-DATA-04 and T-R1-SEC-01 |
| T-P0-SEC-04 | R2 (host pairing transport) |
| T-P0-SEC-05 | Conditional on WebRTC (§8). Otherwise R2. |
| T-P0-NEON-01 | Absorbed by T-R1-PLAT-02 and T-R1-CI-04 (desktop packaging and notarization, without `llama.cpp` JNI) |
| T-P0-NEON-02 | Keystore part absorbed by T-R1-SEC-01. `K_presence` goes to R2. |
| T-P1-CORE-01, T-P1-CORE-02 | Absorbed by T-R1-CORE-01 and T-R1-PROV-01 |
| T-P1-DATA-01, T-P1-DATA-02 | Absorbed by T-R1-DATA-02 |
| T-P1-DATA-03 | Durable waits are absorbed by T-R1-DATA-02 (outbox) and T-R1-NOTIF-02 (timers) |
| T-P1-DATA-04 | Absorbed by T-R1-MEM-01 |
| T-P1-DATA-05 | Absorbed by T-R1-DATA-04 |
| T-P1-DATA-07 | R2 (node journal and budget slices) |
| T-P1-EFF-01, T-P1-EFF-02, T-P1-EFF-05 | Absorbed by T-R1-SEC-04 and T-R1-ORCH-01 |
| T-P1-EFF-03 | Absorbed by T-R1-PROV-07 |
| T-P1-EFF-04 | Effect SPI absorbed by T-R1-SEC-04, with T3 and MCP as the R1 adapters. The connector SPI goes to R2. |
| T-P1-MVP-01 | Superseded by T-R1-REL-03 |
| T-P1-PROD-01 | Absorbed by T-R1-PROV-01, T-R1-PROV-06 and T-R1-PROV-07 |
| T-P1-PROD-02 | Absorbed by T-R1-PROV-06 (the SIWC slot, conditional) |
| T-P1-PROD-03 | Lite form (per-space instructions) in T-R1-CORE-04. Versioned profiles go to R3. |
| T-P1-PROD-04 | Absorbed by T-R1-CORE-03, T-R1-CORE-04, T-R1-UI-04 and T-R1-UI-05 |
| T-P1-PROD-05 | Absorbed by T-R1-MEM-01..03 and T-R1-TOOL-01 |
| T-P1-PROD-06 | Absorbed by T-R1-NOTIF-02 (inbox) and T-R1-UI-06 (activity trail) |
| T-P1-PROD-07 | Absorbed by T-R1-CORE-04 and T-R1-DATA-04. Model download UI goes to R4. |
| T-P1-PROD-08 | Absorbed by T-R1-UI-11 usability and the T-R1-SEC-05 approval-flow study |
| T-P1-RT-01 | Absorbed by T-R1-PROV-01 and T-R1-ORCH-01 |
| T-P1-RT-02 | R4 (asset catalog and import) |
| T-P1-RT-04 | Absorbed by T-R1-PROV-03 and T-R1-PROV-04 |
| T-P1-SEC-01 | Absorbed by T-R1-SEC-01 |
| T-P1-SEC-02 | Absorbed by T-R1-SEC-03 |
| T-P1-SEC-03 | App lock in T-R1-SEC-02. Presence signing goes to R2. |
| T-P1-SEC-04 | Absorbed by T-R1-CI-01 and T-R1-SEC-05 (canary and egress CI) |
| T-P1-SEC-05 | Absorbed by T-R1-CORE-06 |
| T-P1-SEC-06 | Absorbed by T-R1-CI-01, T-R1-CI-04 and T-R1-SEC-05 (supply chain) |
| T-P1-SEC-09 | R2 (presence matrix) |
| T-P1-NEON-01 | Absorbed by T-R1-PLAT-02 and T-R1-UI-01 |
| T-P1-NEON-02 | Absorbed by T-R1-PROV-06 and T-R1-MCP-01 (native OAuth PKCE) |
| T-P1-NEON-03 | Absorbed by T-R1-CORE-02 |
| T-P1-NEON-04 | Absorbed by T-R1-REL-01 |
| T-P2-NEON-01 | Built and tested in R1 (T-R1-PLAT-02, T-R1-CI-02). Distribution goes to R2. |
| T-P2-NEON-02, T-P2-NEON-03, T-P2-PROD-03 | Native speech-to-speech and platform audio pulled into R1 (T-R1-VOICE-02, T-R1-VOICE-04). Cascaded voice and local VAD stay in R2. |
| T-P2-NEON-04 | Voice messages in T-R1-VOICE-03. Audio attachments go to R2. |
| T-P2-NEON-07 | Pulled into R1 as T-R1-MCP-01. Single-version SDK negotiation replaces dual-version (ADR-018). |
| T-P2-DATA-08, T-P2-PROD-01 | Pulled into R1 as T-R1-MEM-04 and T-R1-MEM-03 (provider embeddings) |
| T-P2-DATA-06, T-P2-PROD-02 | R2 (recurrence and standing approvals beyond R1's per-thread rules) |
| T-P2-NEON-05, T-P2-NEON-06, T-P2-NEON-08, T-P2-NEON-09, T-P2-HOST-01..05, T-P2-SEC-07, T-P2-SEC-10, T-P2-EFF-06 | R2 (Kira Home, connectors, webhooks) |
| T-P3-* (DELIV-01, PROD-01, RT-03, SEC-08, SYNC-01..03, NEON-01..04) | R3, except T-P3-NEON-02's local `stdio` MCP, which is pulled into R1 on desktop (T-R1-MCP-01) |
| T-P4-* (A2A-01, DELIV-02, HOST-01, HOST-02, PROD-01, PROD-02, NEON-01) | R4 |

## 10. Graph integrity rules

- The graph must stay acyclic. A new edge requires updating §4, the pack's "Depends on" line, the waves (§5), the chain (§6) and the counts in §1.
- R1 tasks never depend on original `T-P*` tasks. Links to original packs are specification references, not edges.
- The validation script in the [cross-review](cross-review.md#4-validation-performed) checks the graph: parse, cycle check, pack agreement and count agreement.
