# Kira production plan

Author: Opus 5.5 (High), the sole owner of this planning pass. Date: 2026-11-28 (Africa/Cairo). Status: **planning complete. The user authorized R1 implementation on 2026-11-28**; progress is in [implementation-status.md](implementation-status.md). R1 is not production-ready.

## Source directive

The user's directive "Kira Bot: production-first phased delivery and Phase 1 master plan" (2026-11-28) asked for four things:

1. A complete review of the 53-document original plan.
2. A production-first phased roadmap in which every phase is a complete, production-quality product with no mocks or shortcuts.
3. An implementation-ready Phase 1 covering:
   - multi-chat
   - voice messages and live voice in Arabic and English
   - legitimately supported providers
   - Kira as an orchestrator
   - T3 Code machine and agent control
   - automatic personal memory with contradiction handling
   - reminders
   - low token use with benchmarks
   - MCP management
   - a NativeCmpKit UI
   - GitHub Actions with ui-test-actions
4. Deliverables A–L.

A follow-up instruction made Opus 5.5 (High) the sole owner. All research, planning and review in this folder was done without delegating to other planners.

## Reading order and deliverables

| Deliverable | Document |
| --- | --- |
| A. Original plan assessment | [original-plan-assessment.md](original-plan-assessment.md) |
| B. Product strategy | [product-strategy.md](product-strategy.md) |
| C. Phased roadmap R1–R4 | [phased-roadmap.md](phased-roadmap.md) |
| D. Phase 1 product specification and acceptance catalog | [phase-1-product-spec.md](phase-1-product-spec.md) |
| E. Phase 1 technical architecture (all 26 areas) | [phase-1-architecture.md](phase-1-architecture.md) |
| F. T3 Code feasibility and design | [t3code-integration.md](t3code-integration.md) |
| G. Memory, retrieval and token efficiency | [memory-and-token-efficiency.md](memory-and-token-efficiency.md) |
| H. UI/UX and NativeCmpKit plan | [ui-ux-plan.md](ui-ux-plan.md) |
| I. GitHub Actions and testing | [ci-and-testing.md](ci-and-testing.md) |
| J. Task graph and task packs | [phase-1-task-graph.md](phase-1-task-graph.md): [foundation](tasks/foundation.md), [assistant](tasks/assistant.md), [integrations and release](tasks/integrations-and-release.md) |
| K. Missing features and risk register | [missing-features-and-risks.md](missing-features-and-risks.md) |
| L. Final critical self-review | [cross-review.md](cross-review.md) |
| Implementation progress (after authorization) | [implementation-status.md](implementation-status.md) |
| R2 preparation plan (proposed draft, not started) | [r2-plan.md](r2-plan.md) |
| Decisions | [ADR-010 to ADR-021](../decisions/production-phasing.md) |

## Numbers at a glance

| Item | Count |
| --- | --- |
| Catalog requirements | 45 (30 original plus 15 new) |
| Acceptance IDs | 184 (110 original plus 74 new R1 IDs) |
| R1 tasks and hard edges | 71 tasks, 167 hard edges, 14 waves, longest chain 14 |
| Original tasks and edges (kept as history) | 101 tasks, 240 hard edges |
| New ADRs | 12 (ADR-010 to ADR-021) |

## What the user must decide or provide before or during implementation

1. **Authorize implementation.** Done on 2026-11-28, for R1 only.
2. Accept or revise **ADR-009**, which the Play AI-content report intake needs.
3. Provide accounts: an Apple Developer Program membership, a Google Play Console account, and budget-capped provider test keys for CI.
4. Choose the **static domain** for App Links, Universal Links, the catalog and the release manifest.
5. Add a **LICENSE to ui-test-actions** (owner action).
6. Optionally apply for **Sign in with ChatGPT** registration.
7. Confirm the bundle and application identifiers and the minimum OS floors (proposed: Android 10, iOS 17, macOS 14).
