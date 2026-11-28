# Production-phasing decisions ADR-010 to ADR-021

Author: Opus 5.5 (High), the sole owner of the 2026-11-28 production-planning mission. Date: 2026-11-28 (Africa/Cairo). Status: **accepted for planning**. These decisions govern the [production plan](../production-plan/README.md). They amend ADR-001 to ADR-009 only where [§13](#13-amendments-to-adr-001adr-009) says so. Nothing they describe has been built.

Each ADR lists its evidence and its review triggers. The full evidence table is in the [plan assessment §10](../production-plan/original-plan-assessment.md#10-explicit-decisions-backed-by-evidence).

## ADR-010: Production-first releases replace P0–P4 as delivery units

**Context.** The user directive of 2026-11-28 requires every phase to be a complete production product. In the original sequencing, P0 was proof probes and P1 a narrow MVP gated on phone-local inference.

**Decision.**

- Deliver four production releases:
  - R1 Kira Assistant
  - R2 Kira Home & Reach
  - R3 Kira Hands
  - R4 Kira Local & Open
- Each release has gates. Internal milestones M0–M8 order the R1 work. They are not public releases.
- Original P0 probes become R1 M0 spikes where R1 needs them. The other probes move to the release that needs them.
- New tasks use `T-R1-<LANE>-<nn>`. The original task IDs, packs and graph remain unchanged history.

**Evidence.** The [plan assessment §3](../production-plan/original-plan-assessment.md#3-strengths-and-weaknesses) and the user directive.

**Alternatives.**

- Keep P0–P4 and add features to P1. Rejected: the P0 gate on the phone LLM blocks every user-visible release.
- Rename the phases only. Rejected: it does not fix the gating.

**Consequences.**

- The original roadmap is re-mapped ([roadmap §1](../production-plan/phased-roadmap.md#1-mapping-from-the-original-phases)).
- 15 new catalog requirements and 73 new acceptance IDs are added.
- The dispositions of the original tasks are recorded in [task graph §9](../production-plan/phase-1-task-graph.md#9-disposition-of-the-original-101-tasks).

**Review triggers.** A release slips more than 50% past its estimate, or a gate becomes unachievable.

## ADR-011: R1 topology: standalone devices with direct T3 connections

**Context.** R1 must work without a Kira backend, and it needs T3 control plus background awareness. Phones cannot run persistent monitors.

**Decision.**

- In R1 each device runs a full Kira Core and is the authority for its own data.
- Devices connect directly to providers, MCP servers and T3 machines.
- The desktop app is the always-on monitor while it runs.
- Phones refresh opportunistically.
- R1 has no host, no push and no sync. Moving data between devices uses encrypted backup and restore.
- `kirad` "Kira Home" arrives in R2 as another composition of the same Core.
- The single-owner model is kept. The user owns all data, and no shared multi-user spaces exist before R3.

**Evidence.**

- iOS `BGAppRefreshTask` and Android WorkManager give no timing guarantee (original [support matrix](../platforms/support-matrix.md)).
- T3's outside-agent API is reachable directly over `https` ([T3 report §5](../production-plan/t3code-integration.md#5-authentication-and-pairing)).

**Alternatives.**

- Require Kira Home in R1. Rejected: it makes setup heavy for the first release, though it is the right R2 step.
- A publisher relay for push. Rejected: it conflicts with the no-backend principle. It is the R2 decision R2-D1.

**Consequences.**

- An explicit limitations list ([product spec §13](../production-plan/phase-1-product-spec.md#13-explicit-r1-limitations-shown-in-app)).
- The schema keeps `lineage_id`, `epoch` and the event log, so R2 can add authority moves without rewrites.

**Review triggers.** Beta users report missed T3 alerts as their top issue. That pulls Kira Home forward.

## ADR-012: In-process local inference moves to R4

**Context.** ADR-002 named in-process `llama.cpp` as the primary local engine. P0 gated the whole product on an offline phone answer.

**Decision.**

- R1 offers local models only through user-run OpenAI-compatible servers (Ollama, LM Studio, `llama.cpp` server, vLLM).
- `InferencePort` keeps a `LocalEngine` slot for R4.
- The offline floor is browse, search and draft.

**Evidence.**

- The cost and risk of the P0 PLAT, RT and SCOPE probes ([assessment §2](../production-plan/original-plan-assessment.md#2-existing-architecture-evaluation)).
- The user's priority on provider quality and T3.

**Alternatives.** Ship a small on-device model in R1. Rejected: it brings asset-licensing, size and thermal work without matching user value in R1.

**Consequences.**

- AT-PLACE-01/02 move to R4.
- The R-RUNTIME-01 split is recorded in the [roadmap catalog coverage](../production-plan/phased-roadmap.md#6-catalog-coverage).

**Review triggers.** Users need private offline inference on phones, or an on-device model API becomes a stable platform service (for example OS-provided models).

## ADR-013: Kira orchestrator with tiered routing

**Context.** The directive requires Kira to decide between answering, using local tools and delegating, with low token use.

**Decision.**

- A Kira-owned run loop, with no Koog dependency in R1 (consistent with ADR-003).
- Four tiers:
  - T0: deterministic.
  - T1: a Fast-model context planner.
  - T2: the Main model with a subset of tools.
  - T3: delegation as approved effects.
- A native tool registry with effect classes.
- The canonical effect object, single-use approvals and taint escalation, all kept from ADR-005.
- Voice never approves.

**Evidence.**

- Koog 1.3.0 is unchanged on the checkpoint and MCP maturity issues ADR-003 identified.
- Token goals ([memory plan §6](../production-plan/memory-and-token-efficiency.md#6-context-assembly-and-token-budget)).

**Alternatives.**

- Let the Main model decide everything through tools. This is kept as an option (T1 off) and compared in evals.
- Use an agent framework. Rejected for R1 durability reasons (ADR-003).

**Consequences.** The routing and tool evals become release gates (AT-ORCH-01/02).

**Review triggers.** The evals show T1-off is equal or better on quality and cost. If so, make it the default.

## ADR-014: One encrypted store per device with scoped rows

**Context.** The original design used one encrypted journal file per project plus a node journal. R1 needs cross-space search, personal memory, one migration path and simple backup.

**Decision.**

- One SQLCipher-encrypted SQLite store per device:
  - Android: `sqlcipher-android` 4.20.0.
  - iOS: SQLCipher 4.20.0 linked for SQLiter.
  - Desktop JVM: SQLite3MultipleCiphers 2.7.1 in SQLCipher mode.
- SQLDelight 2.4.1 for access.
- Every authoritative row carries `space_id`, `lineage_id` and `epoch`.
- An append-only `event_log` written in the same transaction as each write. An outbox.
- `synchronous=FULL` for acknowledged transitions.
- Credentials live in platform keystores, never in the store.
- FTS5 with Kotlin-side Arabic normalization.

**Evidence.**

- Library releases checked on 2026-11-28.
- The original durability reasoning (ADR-004).
- The spike T-R1-DATA-01 is required before schema work.

**Alternatives.**

- A file per space. Rejected: cross-space retrieval and transactions become harder.
- Realm or ObjectBox. Rejected: weaker SQL and FTS, and different encryption custody.

**Consequences.**

- The per-project file isolation of ADR-004 is replaced by row scoping in R1.
- R2 authority moves operate per space over the event log, not per file.
- Per-space export is a logical export.

**Review triggers.** A space must move authority in R2 and row-level moves prove unsafe. Per-space files can be reintroduced behind the same repository interfaces.

## ADR-015: Automatic, provenance-first personal memory with hybrid retrieval

**Context.** The original memory was explicit-only. The directive asks for automatic memory with contradiction handling and no invention.

**Decision.**

- Post-turn background extraction by the Fast route.
- Quote-verified against user messages.
- Ops: ADD, UPDATE, SUPERSEDE, CONFIRM, ASK and NOOP.
- Bitemporal validity, history and sources.
- Sensitive categories require confirmation.
- Hybrid FTS5 and vector retrieval with RRF and a relevance threshold.
- A pinned profile block.
- Native typed tools only, with no raw SQL. An MCP facade is an R3 option.
- Provider embeddings in R1, with FTS-only fallback. On-device embeddings arrive in R2.

**Evidence.**

- The design references are the Mem0-style op decisions and Zep/Graphiti-style temporal validity, used as patterns, not dependencies.
- The scale analysis is in the [memory plan §2](../production-plan/memory-and-token-efficiency.md#2-design-choices-and-alternatives).

**Alternatives.**

- Explicit-only memory. Rejected because the directive asks for automatic memory.
- Self-editing memory through main-model tools. Rejected as the primary path, because it is harder to evaluate. It is kept for "remember this".
- A graph database. Rejected: unnecessary infrastructure.

**Consequences.**

- AT-AMEM-01..06 become gates.
- The original modes are revised to on, paused, incognito and per-space scope.

**Review triggers.**

- Precision below 0.90 in beta.
- User complaints about creepiness.

Either moves the default to "ask before saving".

## ADR-016: R1 voice: voice messages and live native speech-to-speech

**Context.** Voice was originally in P2. The directive requires voice messages and live voice in R1.

**Decision.**

- **Voice messages:** record locally, then transcribe on-device or through a provider (OpenAI transcribe models or Gemini audio), then a normal turn.
- **Read-aloud:** uses OS TTS. Kira takes no dependency on `tts-1`, `tts-1-hd` or `gpt-4o-mini-tts`, which shut down on 2027-01-06.
- **Live voice routes:** native speech-to-speech over WebSocket. The default is OpenAI Realtime `gpt-realtime-2.1-mini`, with `gpt-realtime-2.1` optional. Gemini Live is a second route, and GPT-Live is a candidate route.
- **Audio path:** platform voice processing (VPIO, `VOICE_COMMUNICATION`), server VAD, and an immediate local stop plus truncate on barge-in.
- **Credentials:** ephemeral OpenAI client secrets.
- **Tools:** a voice tool subset, with `ask_kira` for deep reasoning on the Main route.
- **Approvals:** never by voice. ADR-007 semantics are kept.
- **Transport:** WebRTC is added only if spike T-R1-VOICE-01 fails the latency target.
- **Language claims:** Arabic is claimed per route only after its eval passes.
- **Deferred to R2:** cascaded voice.

**Evidence.**

- OpenAI Realtime and voice docs fetched on 2026-11-28 (models, prices, WebSocket and WebRTC, VAD, truncate, 60-minute cap, client secrets, TTS deprecation).
- The Gemini Live capabilities guide (15-minute audio sessions, resumption, compression, language list).
- Arabic support for Realtime is not documented.

**Alternatives.**

- Cascaded voice only. Rejected: higher latency and weaker turn-taking.
- WebRTC first. Rejected for R1: WebSocket is simpler across KMP targets and is measured first.
- A self-hosted SFU (ADR-007 option). That stays in R3.

**Consequences.**

- AT-LIVE-*, AT-VMSG-* and the HW matrix rows are required.
- Live-voice cost becomes a visible, capped meter.

**Review triggers.**

- The latency target is missed.
- A provider deprecates a route.
- GPT-Live qualification succeeds. It could then become the default for "agentic voice".

## ADR-017: T3 Code is the R1 external-agent integration (read and control)

**Context.** The directive makes T3 control the main R1 integration. The 2026-11-23 research planned read-only access in P3.

**Decision.**

- **Interface:** T3's documented outside-agent MCP API (`/mcp`, protocol `2025-06-18` through the Kotlin MCP SDK).
- **Pairing:** OAuth with dynamic client registration, PKCE and pairing-code approval.
  - Desktop uses a loopback redirect.
  - Phones use an `https` App Link or Universal Link on a Kira static domain, with in-app loopback tested as an alternative.
- **Access:** the default grant is Supervised, with `T3-Mode-Limit` narrowing. Full access requires an extra confirm.
- **Identity:** one session per machine, identified by `environmentId`.
- **Reads and updates:** delta reads by position, `events/poll` with a cursor and truncation resync, and a bounded local cache with summary checkpoints.
- **Writes:** launch, send and interrupt are approved effects with `clientRequestId = kira:<effect>:<rev>`. Interrupt targets a run ID.
- **T3 approvals:** never answered from Kira. Kira deep-links to T3.
- **Version:** minimum T3 v0.1.13.

**Evidence.** T3 v0.1.13 source and docs (commit `bc0f04da`), detailed in [T3 report §1–2](../production-plan/t3code-integration.md#1-evidence-base).

**Alternatives.**

- The T3 WebSocket RPC (internal), the host CLI over SSH (bypasses auth) and UI automation. All rejected ([T3 report §3](../production-plan/t3code-integration.md#3-options-evaluated)).

**Consequences.**

- One small static domain (no user data) is needed for App Links and Universal Links.
- Users need an `https` route to their machine (Tailscale HTTPS, T3 Connect, or their own proxy).

**Review triggers.**

- T3 changes its outside-agent API or auth.
- T3 adds an approval-response scope for outside agents.
- Linked environments become stable.

## ADR-018: MCP client in R1: official Kotlin SDK, Kira-owned OAuth and policy

**Context.** ADR-008 planned a dual-version remote MCP adapter in P2 and `stdio` only in a P3 companion. R1 needs MCP management, and T3 is MCP-based.

**Decision.**

- Use `io.modelcontextprotocol:kotlin-sdk-client` 0.16.0 (negotiates `2025-11-25`, `2025-06-18`, `2025-03-26` and `2024-11-05`) with Streamable HTTP over the egress broker.
- Kira implements MCP authorization itself: RFC 9728, RFC 8414, RFC 7591 and PKCE. The SDK has no client OAuth.
- Raw JSON-RPC handles extension methods.
- Per-tool allow, ask or deny, digest pinning, tainted and size-capped results.
- `stdio` on desktop only, with a scrubbed environment.
- Single SDK negotiation replaces the "dual-version adapter" design. Kira adopts `2026-07-28` when the SDK supports it.

**Evidence.**

- MCP Kotlin SDK 0.16.0 (2026-10-27) source: protocol version constants and transports, with no OAuth client.
- T3's protocol offers.

**Alternatives.**

- A hand-written MCP client. Rejected: duplicated effort.
- Wait for SDK OAuth. Rejected: it would block R1.

**Consequences.** ADR-008's MCP boundary rules (untrusted results, no ambient credentials) are kept and enforced in R1.

**Review triggers.** The SDK adds OAuth or the `2026-07-28` protocol. In that case, migrate behind the same interface.

## ADR-019: R1 provider set and authentication methods

**Context.** The directive asks for API keys plus legitimately supported subscription sign-in.

**Decision.**

- **R1 routes:**
  - OpenAI (API key; Responses)
  - Anthropic (API key; Messages)
  - Gemini (API key)
  - OpenRouter (API key, or the official PKCE flow that issues a user-controlled key)
  - OpenAI-compatible endpoints, including local servers
- **Sign in with ChatGPT:** designed and flagged off. It ships only after OpenAI approves Kira's registration, under its terms (local user-controlled token storage).
- **Claude and Gemini consumer subscriptions are not offered**, because their issuers prohibit or do not provide third-party use. Subscription-based coding agents are reached through T3, which runs the official CLIs under their own terms.
- Kira-owned Ktor adapters in `commonMain` for 4 dialects, since the official SDKs are JVM-only.
- A signed static catalog (keeps ADR-006), with user-defined fallback and disclosure.

**Evidence.**

- Anthropic legal and compliance page.
- OpenRouter OAuth PKCE docs.
- Sign in with ChatGPT terms.
- Secondary reports on Google consumer OAuth ending for third parties (to be re-verified at T-R1-PROV-06).
- Some primary pages were verified only through search results on 2026-11-28. T-R1-PROV-06 re-verifies them.

**Alternatives.**

- Reuse CLI credentials (Claude Code, Gemini CLI) inside Kira. Rejected: prohibited, and brittle.
- A Kira proxy holding keys. Rejected: it requires a publisher backend.

**Consequences.**

- The limitations page explains why each subscription is or is not supported.
- AT-PROV-04 enforces that no unsupported sign-in appears.

**Review triggers.**

- Any issuer publishes a sanctioned third-party subscription flow.
- OpenAI approves or denies SIWC.

## ADR-020: UI: NativeCmpKit-first with a Kira design system

**Context.** The directive mandates NativeCmpKit with Compose Multiplatform. NativeCmpKit is at `0.1.0-preview.1` and is maintained by the user.

**Decision.**

- CMP 1.12.x.
- NativeCmpKit modules for adaptive controls, pickers, share, permissions and webview.
- `ui/designsystem` wraps every NativeCmpKit API, so feature code never imports it directly.
- Desktop uses Material 3 with the Kira tokens.
- JetBrains `navigation-compose` instead of the experimental `kira-navigation`.
- Kira-local audio and notification modules (NativeCmpKit's are absent), as candidates for upstream contribution.
- `multiplatform-markdown-renderer`, Coil 3, Koin and Kermit.

**Evidence.** The NativeCmpKit feature matrix at commit `6fac2815`.

**Alternatives.**

- Pure Material 3. Rejected: it contradicts the directive and loses native feel.
- SwiftUI and Jetpack Compose per platform. Rejected: duplicated UI.

**Consequences.**

- The UI-01 spike gates the design system.
- NativeCmpKit gaps are tracked upstream.

**Review triggers.** A breaking NativeCmpKit release, or `kira-navigation` becoming stable.

## ADR-021: GitHub Actions-only build, qualification and release

**Context.** The directive requires a GitHub-hosted pipeline with ui-test-actions, and no dependency on the user's computer.

**Decision.**

- **Workflows:** `pr`, `integration`, `ui`, `nightly-live`, `release` and `catalog`, all on hosted runners (`ubuntu-24.04`, `macos-15`/`macos-26`, `windows-2025`).
- **UI tests:** ui-test-actions pinned to commit `1c0d90de` (v4.0.0) with `transport: local` and YAML replay by a same-runner observer.
- **Real local services:** T3 with a fake ACP agent, a `llama.cpp` server, MCP fixtures, and a recorded-fixture server for hosted providers.
- **Live providers:** nightly only, through protected environments.
- **Release:** build once, qualify, then sign. SBOM and attestations. Notarized DMG with a signed manifest.
- **Hardware evidence:** recorded separately and never labeled verified without a dated row.

**Evidence.** The ui-test-actions v4.0.0 docs (transports, record and replay, capabilities, limits).

**Alternatives.**

- Self-hosted runners. Rejected: they depend on the user's machine.
- Firebase Test Lab or a device farm. These remain a possible R2 addition for physical devices, at a cost.

**Consequences.**

- One owner action: add a LICENSE to ui-test-actions.
- The Apple and Google developer accounts are external dependencies.

**Review triggers.**

- ui-test-actions changes its major version.
- Hosted runner images drop needed tooling.

## 13. Amendments to ADR-001–ADR-009

| ADR | Status after 2026-11-28 | Amendment |
| --- | --- | --- |
| ADR-001 Placement and project authority | Accepted, amended | One authority per scope is kept. In R1 the device is the sole authority for all spaces. Transfer, supersede and quarantine machinery moves to R2. Restore quarantine is kept for T3 and MCP sessions (ADR-011, ADR-014). |
| ADR-002 Client and local-engine split | Accepted, amended | KMP core and Compose MP are kept. The in-process `llama.cpp` primary engine moves to R4 (ADR-012). |
| ADR-003 Agent runtime adapters, Koog optional | Accepted, unchanged | R1 uses no Koog (ADR-013) |
| ADR-004 Data, durable jobs and sync | Accepted, amended | Durability rules are kept. The per-project journal file becomes one store with scoped rows (ADR-014). Sync stays deferred (R2 client replicas, R3 shared spaces). |
| ADR-005 Trust, permissions and policy | Accepted, amended | CEO, single use and taint are kept. Presence signatures are deferred to R2, with a nullable field in R1. |
| ADR-006 Credential custody, routes and disclosure | Accepted, amended | Kept. R1 routes and auth methods are fixed by ADR-019. SIWC stays conditional. |
| ADR-007 Voice and media transport | Accepted, amended | Semantics kept (WSS baseline, client custody, no voice approval, no silent vendor switch). Timing moves from P2 to R1 (ADR-016). |
| ADR-008 Connector deployment and MCP/ACP boundaries | Accepted, amended | Boundaries kept. MCP client moves to R1 (ADR-018). Desktop `stdio` moves to R1. Gmail, Calendar and read-only Binance connectors (R-CONNECT-01) go to R2. |
| ADR-009 Distribution and licensing | Still **proposed** | R1 adds a static link and catalog domain (no user data) beside the Play report intake. Acceptance is needed before the Play listing (K-R07). |
