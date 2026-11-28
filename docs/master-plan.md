# Kira Bot master plan

> **Production-first update (2026-11-28, Opus 5.5 High).** Delivery now follows production releases **R1 Kira Assistant → R2 Home & Reach → R3 Hands → R4 Local & Open** ([ADR-010](decisions/production-phasing.md#adr-010-production-first-releases-replace-p0p4-as-delivery-units), [roadmap](production-plan/phased-roadmap.md)). R1 ships on Android, iOS and macOS. It includes:
>
> - multi-chat with attachments
> - voice messages and live voice in English and Arabic
> - OpenAI, Anthropic, Gemini, OpenRouter and local-server routes
> - automatic provenance-first memory
> - an MCP client
> - **T3 Code read and control**
> - local reminders
> - a GitHub Actions pipeline with ui-test-actions
>
> R1 has no host, no sync and no in-process LLM. Those move to R2 and R4. The table and text below are the original baseline as amended in [ADR-010 to ADR-021 §13](decisions/production-phasing.md#13-amendments-to-adr-001adr-009). Where they conflict, the production plan governs. The P3 read-only T3 paragraph below is superseded by [ADR-017](decisions/production-phasing.md#adr-017-t3-code-is-the-r1-external-agent-integration-read-and-control).

Kira is a personal assistant for Android, iOS and desktop. Users own their projects, choose where eligible work runs, select which records an agent may read, and decide which actions it can take. The first release is planned as a standalone app. An eligible device can run inference with locally available approved model assets. Devices without a supported local engine retain projects, drafts, records, search, and inbox. Optional user-owned hosts, provider accounts, and integrations add capabilities independently. [Vision](product/vision.md) · [Requirements and maturity](product/feature-catalog.md)

## Architecture selected for planning

| Decision | Working baseline | When to take the alternative |
| --- | --- | --- |
| Placement and ownership | One authoritative journal per project on the device or explicitly chosen user host. Show authority, executor and credential holders separately. Planned transfer drains and relinquishes; restored lineages quarantine consequential connections. | Bounded delegated execution after owner/fencing tests. Multi-master offline writes lack a safe resolution for duplicate real-world actions. [Placement](architecture/system.md) |
| Client and agent runtime | Kotlin Multiplatform core, Compose Multiplatform UI, native platform adapters, and `llama.cpp` as the primary local-engine candidate. Kira owns admission, policy, effects, budgets, and workflow state. Direct adapters form the inference baseline. Koog's stable prompt modules can be enabled after conformance checks. | Native UI can replace an affected surface. An engine, adapter, or core change depends on the corresponding device proof. Local operation remains a gate for every alternative. [Koog review](research/koog.md) · [Architecture](architecture/system.md) |
| Persistence and actions | Encrypted SQLite with FULL durability on authoritative writes, versioned records, encrypted blobs, deletion markers, and a notification outbox. Intent, effect, and approval IDs survive restarts. A write without a trustworthy receipt remains uncertain. | Consider a user-host storage or worker alternative when measured throughput or availability demands it. Preserve the same external effect contract. [Data and recovery](architecture/authority-and-data.md) · [Control API](api-specifications/control-plane.md) |
| Trust, providers and memory | Local device identity, least-privilege grants, user-bound approval and a controlled egress path. Resolve account, payer and route at dispatch; scope memory and derived search to authorized projects/records. | Ineligible local or remote operations stay blocked. Distinct optional profiles can be selected after review. ChatGPT plan credentials stay on their originating local installation. [Trust](security/trust-and-permissions.md) · [ADR-006](decisions/provider-and-context.md) |
| Voice and connectors | Foreground, visibly consented media and per-operation connector profiles. Named external processors, budgets and grants; local inbox and eligible device notifications function without push infrastructure. | Direct native speech, an optional user-hosted cascade or text according to measured availability, privacy and cost. Webhooks need an eligible reachable owner; foreground pull remains useful for supported operations. [Voice and connector ADRs](decisions/voice-and-connectors.md) · [Platform tiers](platforms/support-matrix.md) |

## What to build and how to decide

Prove the standalone floor, crash and restore behavior, and authorization boundary before expanding providers or devices. MVP includes versioned agent profiles, text conversations with image, PDF and text attachments, scoped memory, a durable job view, project lifecycle and settings, a bundled local note action and store-compliant reporting on Tier A (Android, iOS, and Apple Silicon macOS). Tier B adds Windows and Linux in P2 after packaging proof. Later increments add foreground voice over brokered WSS, audio attachments, integrations, optional always-on hosts, multi-agent execution, and opt-in discovery. Each OS, processor, region, and connector combination has its own qualification gate. The standalone floor runs independently of external sign-in, publisher relays, and commercial cloud services.

P3 can add an optional read-only connection to a user-run T3 Code environment for coding progress and the inbox. A future launch path requires a verified workspace boundary and same-session replay proof. Direct ACP remains Kira's path for mediated coding permissions. [T3 Code service profile](integrations/service-profiles.md#34-t3-code-coding-work-monitor)

Use the [release plan](roadmap/release-plan.md) to select increments, [traceability matrix](testing/traceability.md) to locate implementing subjects, [test program](testing/strategy.md) for evidence, and [risk register](planning/risks-and-validation.md) for holds and fallbacks. The [planning status](planning-status.md) owns stage acceptance; the [Astra](planning/reviews/astra.md), [Opus](planning/reviews/opus.md) and [Neon](planning/reviews/neon.md) reviews preserve disagreements and design changes, and the [full-plan reconciliation](planning/reviews/full-plan-reconciliation.md) records how the two whole-plan audits were resolved. Distribution, licensing and store obligations are proposed in [ADR-009](decisions/distribution-and-licensing.md); the only publisher endpoint is the consented Play report intake. This document records planning choices. No release tier, provider account, store approval or performance figure has been validated in Kira.
