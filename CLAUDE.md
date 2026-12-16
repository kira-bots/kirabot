# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this repository is

**Kira Bot** is a cross-platform, local-first autonomous personal assistant for Android, iOS, and desktop, built as a Kotlin Multiplatform + Compose Multiplatform + NativeCmpKit Gradle monorepo. Following the Phase 0–4 roadmap (`docs/audit/AUDIT_AND_UPGRADE_PLAN.md`), development covers full post-R1 capabilities: Chat-first navigation with a slide-over drawer, inline Human-in-the-Loop approvals, collapsible reasoning & tool trails, BYOK multi-provider fallback routing, full MCP & direct `t3code` WebSocket/RPC + `/mcp` integration, Dust/Dots-style custom Assistants, Document/PDF RAG Knowledge Spaces, Routines & Handoffs, ambient background execution, and voice/read-aloud. Never mark a task Done without linked evidence, and never call physical-device behavior verified unless it ran on that device.

## Build, test, and Linux-only CI

- JDK 21, Android SDK (compile platform 37) via `ANDROID_HOME` or `local.properties` (gitignored). Always use `./gradlew` (Gradle 9.9.3, checksum-pinned).
- **Linux-only CI (`ubuntu-24.04`):** All GitHub Actions workflows run strictly on `ubuntu-24.04` (enforced by `testing/ci/check_workflows.py`; zero `macos-*` or `windows-*` runners). iOS cross-compilation and simulator runs use `ios-linux/darwinkit` (`x86sim` + `kotlin-linux-apple`), and real-app E2E UI verification across Android, iOS (`ios-backend: x86sim`), and Desktop uses `ui-test-actions/ui-test-actions`.
- `./gradlew build checkAll` builds every target and runs all checks. `checkAll` adds the build-logic unit tests (`:build-logic:convention:test` in the included build).
- One module's JVM tests: `./gradlew :core:net:desktopTest`. One test class: `./gradlew :core:net:desktopTest --tests 'dev.kira.core.net.SsrfGuardTest'`. iOS simulator tests: `./gradlew :core:net:iosSimulatorArm64Test`. Android device tests (emulator running): `./gradlew :core:database:connectedAndroidDeviceTest`.
- Durability kill-loop: `./gradlew :core:database:desktopTest --tests '*DurabilityTest' -Pkira.durability.iterations=1000`.
- AT-ORCH-06 latency gate (Kira's overhead before the provider request, UI token latency): `./gradlew :app:shared:desktopTest -Pkira.latencyGate`. `desktopTest` leaves `OrchestrationOverheadTest` out otherwise; pr.yml runs it as its own step after `build` so no other tests compete for the CPU.
- Workflow policy and secret scan: `python3 testing/ci/check_workflows.py --self-test && python3 testing/ci/check_workflows.py`, `actionlint`, `testing/ci/gitleaks.sh`.
- Full builds are disk-heavy (Kotlin/Native links per module). Free space before long runs, and run them in the background.

## Code structure and enforced rules

- Modules follow `docs/production-plan/phase-1-architecture.md` §2: `core/*`, `domain/*`, `providers/*`, `integrations/*`, `platform/*`, `ui/*`, `app/{shared,android,desktop}`, `testing/*`. Every module applies a convention plugin from `build-logic/` (`kira.kmp.library`, `kira.kmp.compose`, `kira.android.app`, `kira.jvm.app`). All of them apply `kira.quality`. KMP targets: `android`, `iosArm64`, `iosSimulatorArm64`, `jvm("desktop")`.
- `checkModuleRules` (per module, part of `check`) enforces the layer rules in `CONTRIBUTING.md`. `checkEgressChokePoint` fails if `HttpClient(`/`HttpClient {` appears outside `:core:net`, or if any other module depends on a Ktor engine. All network access goes through `EgressBroker` (`core/net`).
- Errors cross module boundaries as `Outcome<T>` with `KiraError` (`core/model`). Test-only modules (`core/testing`, `testing/*`) are allowed only in test configurations. No mocks in release code.
- Workflows pin actions to full commit SHAs, declare `permissions:`, never use `pull_request_target`, and PR workflows use no secrets. The policy script enforces this.

Entry points:
- `docs/production-plan/README.md` is the **production-first plan (2026-11-28)**. It governs delivery: releases R1–R4 replace phases P0–P4, as decided in ADR-010–021 in `docs/decisions/production-phasing.md`. Where the original documents conflict with it, it wins. The original documents carry amendment notes and are otherwise kept as history.
- `docs/README.md` is the index, organized by topic.
- `docs/master-plan.md` gives the selected architecture and release sequence on one page.
- `docs/planning-status.md` holds the stage gates (A–F), conflict dispositions D-01…D-17, and the shared conventions.

## Architecture (big picture)

- **Kira Core** is a single Kotlin Multiplatform library embedded in every client. It contains the domain model, an encrypted SQLite journal per project, policy, the run loop, the effect and egress brokers, the scheduler, and the inference adapters. The UI is Compose Multiplatform, with native escape hatches per surface. `llama.cpp` is the primary local-engine candidate.
- **One authority per project.** Exactly one Core instance owns a project's journal. By default that is the creating device; the user can explicitly move a project to a user-owned host (`kirad`). Authority, executor, and credential holder are separate roles. Restored or cloned lineages quarantine their consequential connections.
- **Kira owns durability.** Kira's journal, not an agent framework, is the system of record for run state, approvals, and effects. Direct inference adapters are the baseline. Koog's stable modules are optional and never appear in durable checkpoints (ADR-001–005 in `docs/decisions/foundations.md`).
- **No publisher infrastructure in the baseline.** There is no Kira account, relay, telemetry, or key escrow. The only publisher endpoint is the consented Play-build report intake (proposed ADR-009). The standalone floor must work offline and without external sign-in.
- **Effects:** every external write goes through the effect broker and then the egress broker, carries intent, effect, and approval IDs that survive restarts, and stays *uncertain* when no trustworthy receipt exists. Never retry a write blindly.
- **Platform tiers:** Tier A is Android, iOS, and Apple Silicon macOS (MVP/P1). Tier B is Windows and Linux (P2). Release phases run from P0 (proof probes) to P4.
- **Production-first amendments (R1).**
  - Each device is its own authority: no `kirad`, sync or push until R2.
  - One SQLCipher store per device with `space_id`, `lineage_id` and `epoch` on rows (ADR-014).
  - No in-process `llama.cpp` until R4. Local models come through OpenAI-compatible servers.
  - T3 Code read and control go through T3's `/mcp` outside-agent API (ADR-017).
  - Voice messages and native speech-to-speech live voice ship in R1 (ADR-016).
  - Automatic provenance-first memory (ADR-015).
  - MCP client via the official Kotlin SDK (ADR-018).
  - NativeCmpKit UI (ADR-020).
  - GitHub Actions with ui-test-actions (ADR-021).
  - The only extra publisher surface is a static domain for association files, the signed catalog and the release manifest.

## Where each kind of content lives

| Kind | Location | Notes |
| --- | --- | --- |
| Requirements `R-*` | `docs/product/feature-catalog.md` | Canonical inventory (45 rows: 30 original plus 15 added 2026-11-28). The release per row is in `production-plan/phased-roadmap.md` §6. |
| Feature specs `F-*` | `features/`, `architecture/`, `security/`, `runtime-agents/`, `providers/`, `integrations/`, `platforms/` | Subject-owned |
| Decisions `ADR-###` | `docs/decisions/` | ADR-001–008 are accepted, several of them amended by ADR-010–021 (see `production-phasing.md` §13). ADR-009 is proposed. ADR-010–021 are accepted for planning. |
| Interface contracts | `docs/api-specifications/control-plane.md` | Includes the contract-constants table (values are proposals) |
| Tasks `T-<phase>-<lane>-<nn>` | `docs/implementation-tasks/{foundation,product,edge}.md` | Foundation lanes: PLAT, RT, DATA, SEC, SCOPE, CORE, EFF, HOST, SYNC, DELIV, MVP. Product uses `PROD`, edge uses `NEON` |
| Task DAG | `docs/implementation-tasks/dependency-graph.md` | Its "Exact hard dependencies" table is the canonical edge list; the pack prerequisite cells are shorthand and must agree with it |
| R1 tasks `T-R1-<LANE>-<nn>` | `docs/production-plan/tasks/{foundation,assistant,integrations-and-release}.md` | Lanes: PLAT, DATA, SEC, CORE, PROV, ORCH, TOOL, MEM, VOICE, T3, MCP, NOTIF, UI, QA, CI, REL. The canonical edges are in `production-plan/phase-1-task-graph.md` §4. Each pack's "Depends on" line must match it exactly. §9 maps the original tasks to R1 or later releases. |
| Acceptance tests `AT-*` | Defined in specs and `docs/testing/strategy.md`. The R1 IDs are in `production-plan/phase-1-product-spec.md` §12. | |
| Requirement → spec → ADR → task → AT | `docs/testing/traceability.md` | One row per catalog requirement in the original table, plus the "R1 production mapping" table covering all 45 |
| Research (evidence only) | `docs/research/` | May be outdated where a spec now decides |
| Reviews and handoffs (historical) | `docs/planning/reviews/`, `docs/planning/handoffs/` | Kept as written. They use retired names and old counts (89/191); do not "fix" them |

## Editing conventions

- **Keep cross-references consistent.** Adding or changing a requirement, task, edge, or acceptance ID usually touches several files: the spec, the task pack, `dependency-graph.md` (task, edge, wave, and phase counts, plus the longest chain), `traceability.md`, and sometimes `planning-status.md` or `master-plan.md`. Current totals:
  - Original graph (history): 101 tasks and 240 hard edges. Packs: 65 foundation, 16 product, 20 edge. Phases: P0 25, P1 36, P2 22, P3 11, P4 7.
  - R1 graph: 71 tasks and 167 hard edges. Packs: 16 foundation, 33 assistant, 22 integrations and release. 14 waves, longest chain 14.
  - 45 requirements.
  - 184 AT IDs: 110 original plus 74 R1.

  Update the stated counts, in `production-plan/README.md`, `phase-1-task-graph.md` §1, `planning-status.md` and here, when they change.
- **Graph invariants:** both DAGs are acyclic. No original task depends on a later-phase task. R1 tasks never depend on `T-P*` tasks; links to the original packs are references, not edges. Conditional edges are listed separately and excluded from the hard-edge count.
- **Links** are relative and may use GitHub heading anchors (e.g. `service-profiles.md#34-t3-code-coding-work-monitor`). Renaming a heading breaks inbound anchors, so grep for them before renaming. Every file must stay reachable from `docs/README.md`.
- **Validation:** the reconciliation report (`docs/planning/reviews/full-plan-reconciliation.md` §5) describes static checks covering link and anchor integrity, DAG parsing and cycle and phase checks, requirement coverage, AT ID presence, and semantic greps for retired terms. The production plan's `cross-review.md` §4 lists the same checks extended to the R1 graph, pack agreement and the R1 traceability. The scripts themselves are not in the repo. Re-run equivalent checks ad hoc (for example a small script over `docs/**/*.md`) after structural edits.
- **Evidence discipline:** keep a documented upstream feature separate from Kira readiness. Date source checks, link primary docs, and keep version, region, plan, and model qualifiers. Numbers are hypotheses with a named proof gate until a measurement sets them (R1: an M0 spike or a T-R1-QA task). Never write anything that implies something was built, measured, or passed.
- **Doc headers:** spec files start with an Owner/Date/Status line. The workstream owners are Opus 5.5 (core, authority, crypto, brokers), Astra (product, providers, profiles, UX), Gemini 4 Neon (connectors, platforms, voice/media, delivery), and Sol 6.2 as lead and coordinator. Preserve other owners' content. Dates use Africa/Cairo.
- **Retired terms** (should not reappear outside reviews and handoffs): `/v1/host/status`, `voice.turn_commit`, `media.generate`, `GET /v1/holder/permits`, `DeviceFingerprint`, "Class B/C" labels, `cost_estimate`, `T-ASTRA-`.
