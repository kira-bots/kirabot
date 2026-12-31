# Kira Bot planning index

Start with the [master plan](master-plan.md) for the selected architecture, product scope, and release sequence. The [planning status](planning-status.md) records the evidence checked, review outcomes, and outstanding decisions or proof gates. All implementation tasks describe future work.

## Production plan (governs delivery from 2026-11-28)

The [production plan](production-plan/README.md) replaces the P0–P4 delivery sequence with production releases R1–R4 ([ADR-010 to ADR-021](decisions/production-phasing.md)). It covers:

- the [assessment of this original plan](production-plan/original-plan-assessment.md)
- the [strategy](production-plan/product-strategy.md) and [roadmap](production-plan/phased-roadmap.md)
- the [R1 product spec](production-plan/phase-1-product-spec.md) and [architecture](production-plan/phase-1-architecture.md)
- [T3 Code integration](production-plan/t3code-integration.md)
- [memory and token efficiency](production-plan/memory-and-token-efficiency.md)
- the [UI/UX plan](production-plan/ui-ux-plan.md) and [CI and testing](production-plan/ci-and-testing.md)
- the [R1 task graph](production-plan/phase-1-task-graph.md) and its packs: [foundation](production-plan/tasks/foundation.md), [assistant](production-plan/tasks/assistant.md), [integrations and release](production-plan/tasks/integrations-and-release.md)
- [missing features and risks](production-plan/missing-features-and-risks.md)
- the [hybrid decision evaluation](production-plan/hybrid-decision-evaluation.md): provider-made decisions on a deterministic baseline
- the [self-review](production-plan/cross-review.md)
- the [R2 preparation plan](production-plan/r2-plan.md) (proposed draft, not started)

## Implementation (R1, started 2026-11-28)

- [Audit & Master Upgrade Plan (Phase 0–4)](audit/AUDIT_AND_UPGRADE_PLAN.md): full codebase audit, `t3code` UI/architecture map, Dust & Dots gap analysis, and Phase 0–4 delivery & Linux CI roadmap.
- [Implementation status](production-plan/implementation-status.md): what exists, with evidence, and deviations from the plan.
- Developer docs: [continuous integration](dev/ci.md), [DATA-01 encrypted store spike](dev/spikes/data-01.md). Build instructions are in the repository [README](../README.md) and [CONTRIBUTING](../CONTRIBUTING.md).
- [Platform floors and app shells](platforms.md): minimum OS versions, build variants and launch evidence (T-R1-PLAT-02).
- [Store schema v1 reference](dev/schema-v1.md): generated from a real store by CI (T-R1-DATA-02).
- [Effects, approvals and the CEO schema](dev/effects.md) (T-R1-SEC-04).
- [Key hierarchy](dev/key-hierarchy.md): R1 keys, platform secret stores and the store-key lifecycle (T-R1-SEC-01).
- Qualification: [R1 final acceptance report](qualification/r1-acceptance-report.md) (2026-12-02 campaign: T1 planner within 600 ms, routing and memory on held-out sets, Android and iOS through the real UI with real OpenAI and Gemini, fixed issues and known gaps), [R1 completion report](qualification/r1-completion-report.md) (2026-12-01 campaign: per-feature matrix, live OpenAI and Gemini, routing and memory evals, fixed issues), [R1 end-to-end qualification report](qualification/r1-e2e-qualification-report.md) (UI-driven evidence per feature and platform), [release qualification report](qualification/r1-report.md), the [live OpenAI qualification report](qualification/r1-openai-qualification.md) (2026-12-05: every listed model and the app's features against the real API before the key expires), the [physical-device matrix](qualification/r1-device-matrix.md), and [what is left and what the owner must provide](qualification/r1-remaining-dependencies.md). [OpenCode feasibility](qualification/opencode-feasibility.md): OpenCode is a coding agent, reached in R1 through T3 Code rather than as a provider.

The documents below remain the specification of record for their subjects, as amended by those ADRs.

## Product and feature specifications

| Topic | Read |
| --- | --- |
| Users, product goals, and release boundaries | [Product vision](product/vision.md), [feature and requirement catalog](product/feature-catalog.md) |
| Configure models, connections, routes, and budgets | [Provider and model registry](providers/registry.md) |
| Create, protect, and delegate with runtime agents | [Agent lifecycle](runtime-agents/agent-lifecycle.md) |
| Conversation, prompts, retained context, and deletion | [Conversations and memory](features/conversations-and-memory.md) |
| Voice, captions, attachments, and media consent | [Voice and media](features/voice-and-media.md) |
| Background jobs, priorities, and delivery | [Tasks and notifications](features/tasks-and-notifications.md) |
| Project lifecycle, settings, model downloads, and diagnostics | [Lifecycle, settings and diagnostics](features/lifecycle-settings-and-diagnostics.md) |
| External services and local automation | [Connector system](integrations/connector-system.md), [service profiles](integrations/service-profiles.md), [device actions and proactivity](features/device-and-proactivity.md) |
| Android, iOS, Windows, macOS, Linux, and headless host | [Support matrix](platforms/support-matrix.md), [native dependencies and notices](platforms/native-dependencies-and-notices.md) |

## Architecture and decisions

| Topic | Read |
| --- | --- |
| Stack, module boundaries, topology, and placement | [System architecture](architecture/system.md) |
| Authoritative state, job transitions, data, exports, and sync | [Authority and data](architecture/authority-and-data.md), [node state and recovery](architecture/node-state-and-recovery.md) |
| Identity, unlock, approvals, credential custody, and audit | [Trust and permissions](security/trust-and-permissions.md), [presence and intent authorization](security/presence-and-intent-authorization.md), [native transport egress](security/native-transport-egress.md) |
| In-process interfaces, user-host API, and connector effects | [Control plane](api-specifications/control-plane.md) |
| Recorded decisions and reversal criteria | [Foundations](decisions/foundations.md), [providers and context](decisions/provider-and-context.md), [voice and connectors](decisions/voice-and-connectors.md), [distribution and licensing (ADR-009, proposed)](decisions/distribution-and-licensing.md), [production phasing (ADR-010–021)](decisions/production-phasing.md) |

## Research and delivery

| Topic | Read |
| --- | --- |
| Upstream evidence and competing options | [Koog](research/koog.md), [agent frameworks](research/agent-frameworks.md), [stack](research/stack.md), [providers](research/providers.md), [product patterns](research/product-ecosystem.md), [connectors](research/connectors.md), [platforms](research/platforms.md), [voice](research/voice.md), [T3 Code reuse](research/t3code-reuse.md) |
| Planning handoffs and adversarial review | [Planning status](planning-status.md), [Opus review](planning/reviews/opus.md), [Astra review](planning/reviews/astra.md), [Neon review](planning/reviews/neon.md); full-plan audits by [Opus](planning/reviews/full-plan-opus.md) and [Neon](planning/reviews/full-plan-neon.md) and their [reconciliation](planning/reviews/full-plan-reconciliation.md); handoffs for [Opus](planning/handoffs/opus.md), [Astra](planning/handoffs/astra.md), [Neon](planning/handoffs/neon.md) and [R1 continuation (2026-12-06)](planning/handoffs/r1-continuation-2026-12-06.md) |
| Release scope, risks, and proof gates | [Release plan](roadmap/release-plan.md), [risks and validation](planning/risks-and-validation.md) |
| Future work and prerequisites | [Foundation tasks](implementation-tasks/foundation.md), [product tasks](implementation-tasks/product.md), [edge tasks](implementation-tasks/edge.md), [task dependency graph](implementation-tasks/dependency-graph.md) |
| Verification and traceability | [Test strategy](testing/strategy.md), [compatibility walkthroughs](testing/compatibility-walkthroughs.md), [requirement-to-acceptance mapping](testing/traceability.md) |

For a scoped implementation pass, start at the matching requirement and task. Follow their links to the authoritative interface, decision, and acceptance scenario before using the relevant research as background. Refresh versioned external claims at the proof gate for the affected release.
