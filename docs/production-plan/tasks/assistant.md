# R1 assistant task pack

Author: Opus 5.5 (High). Date: 2026-11-28 (Africa/Cairo). Status: planned. **No task has started.**

This pack holds 33 tasks in the PROV, ORCH, TOOL, MEM, VOICE, UI and CORE-05 lanes. Dependencies must match the [canonical table](../phase-1-task-graph.md#4-exact-hard-dependencies-canonical). The [standard Definition of Done](../phase-1-task-graph.md#2-standard-definition-of-done) applies to every task.

---

## Providers

### T-R1-PROV-01 Provider core, signed catalog and credentials

- **Objective.** Define `InferencePort`, the provider-neutral request and event model, accounts and routes, and the signed model catalog ([architecture §7](../phase-1-architecture.md#7-providers-authentication-configuration-and-capability-routing)).
- **Specs and ADRs.** ADR-019; original [ADR-006](../../decisions/provider-and-context.md).
- **Depends on.** T-R1-CORE-01, T-R1-SEC-01, T-R1-SEC-03.
- **Components.** `InferencePort`, `InferenceRequest`, `InferenceEvent`, `AccountRepository` (with `secret_ref`), `RouteRepository`, `CatalogService` (bundled plus fetched, with Ed25519 verification), `CapabilitySet`.
- **Approach.** Dialect adapters plug in through Koin. Catalog updates come from the static domain through the egress broker. The pinned public key is a build constant.
- **Libraries.** Ktor, kotlinx.serialization, an Ed25519 implementation (KMP crypto library chosen in DATA-04, shared).
- **Data and contracts.** The `provider_account` and `route` tables. `catalog.json` schema v1, which includes evidence dates.
- **Security.** Keys are read from `SecretStore` per request. A catalog with an invalid signature is rejected.
- **Errors and recovery.** If the catalog fetch fails, the bundled copy is used. A stale catalog shows a price warning.
- **Performance.** Account and route lookup takes ≤ 1 ms (cached).
- **Tests.** Catalog signature tests and tamper rejection. Capability filters.
- **Acceptance.** AT-ROUTE-01 (core).
- **DoD.** The catalog authoring guide lives in `docs/catalog.md`.
- **Deliverables.** `domain/providers` core.
- **Risks.** Catalog freshness requires a maintenance routine (the `catalog.yml` workflow).

### T-R1-PROV-02 OpenAI Responses adapter

- **Objective.** Streaming, tools, files, the web search tool, usage including cached tokens, embeddings (`dimensions`), transcription, and Realtime client-secret minting helpers.
- **Specs and ADRs.** ADR-019, ADR-016.
- **Depends on.** T-R1-PROV-01.
- **Components.** `OpenAiResponsesAdapter`, `OpenAiEmbeddings`, `OpenAiTranscription`, `OpenAiRealtimeSecrets`.
- **Approach.**
  - SSE parsing of the Responses event types.
  - `store: false`.
  - `prompt_cache_key` = chat ID.
  - `input_file` for PDFs.
  - Function tools with a strict schema.
  - Error mapping: 401, 429 (`insufficient_quota` vs `rate_limit`), 5xx.
- **Libraries.** Ktor.
- **Data and contracts.** Fixture recordings in `testing/fixtures/openai/`.
- **Security.** The key is sent in a header only. Fixtures are sanitized.
- **Errors and recovery.** Retry only idempotent reads (model list). Streams are never retried automatically.
- **Performance.** Parser overhead ≤ 1 ms per event.
- **Tests.** Contract replay tests, cancellation closes the connection, usage parsing.
- **Acceptance.** AT-PROV-01, AT-PROV-05 (OpenAI), AT-CHAT-07.
- **DoD.** Fixtures are refreshed by CI-03.
- **Deliverables.** `providers/openai`.
- **Risks.** API evolution. Fixtures are re-recorded monthly.

### T-R1-PROV-03 Anthropic Messages adapter

- **Objective.** Streaming, tools, PDF documents, the web search tool, `cache_control` breakpoints and usage with cache reads and writes.
- **Specs and ADRs.** ADR-019.
- **Depends on.** T-R1-PROV-01.
- **Components.** `AnthropicMessagesAdapter`.
- **Approach.**
  - Map `CacheBreakpoint` markers to `cache_control`, up to 4 ([memory plan §6](../memory-and-token-efficiency.md#6-context-assembly-and-token-budget)).
  - Extended thinking is a route option, with summaries shown.
  - Handle `overloaded_error` with the user's fallback policy.
- **Libraries.** Ktor.
- **Data and contracts.** Fixtures.
- **Security.** Header key. API keys only: no consumer OAuth, per Anthropic's terms.
- **Errors and recovery.** Typed errors, including 529 overloaded.
- **Performance.** Same as PROV-02.
- **Tests.** Contract replay. Cache-usage accounting.
- **Acceptance.** AT-PROV-01, AT-PROV-05, AT-TOK-02 (Anthropic).
- **DoD.** As standard.
- **Deliverables.** `providers/anthropic`.
- **Risks.** None beyond API evolution.

### T-R1-PROV-04 Gemini adapter

- **Objective.** `streamGenerateContent` (SSE), tools, inline PDF and audio, Google Search grounding, embeddings with output dimensionality, and usage including cached content.
- **Specs and ADRs.** ADR-019, ADR-016.
- **Depends on.** T-R1-PROV-01.
- **Components.** `GeminiAdapter`, `GeminiEmbeddings`, `GeminiAudioTranscription`.
- **Approach.** Explicit `cachedContents` only for stable prefixes over 32k tokens. Map safety blocks to a user-visible "blocked by provider" part.
- **Libraries.** Ktor.
- **Data and contracts.** Fixtures.
- **Security.** The key goes in the `x-goog-api-key` header, never in the URL query.
- **Errors and recovery.** Typed errors, and a distinct state for safety blocks.
- **Performance.** As standard.
- **Tests.** Contract replay.
- **Acceptance.** AT-PROV-01, AT-PROV-05.
- **DoD.** As standard.
- **Deliverables.** `providers/gemini`.
- **Risks.** Model ID churn. The catalog handles it.

### T-R1-PROV-05 OpenAI-compatible and OpenRouter adapter

- **Objective.** Chat Completions SSE for OpenRouter, Ollama, LM Studio, the `llama.cpp` server, vLLM and custom endpoints, including embeddings.
- **Specs and ADRs.** ADR-019, ADR-012.
- **Depends on.** T-R1-PROV-01.
- **Components.** `OpenAiCompatAdapter`, `CompatCapabilityProbe` (`/v1/models` plus user declaration plus catalog), OpenRouter headers.
- **Approach.** Tolerant SSE parsing (server variations). Tool-call support is detected or declared. `http` LAN endpoints are allowed only for local servers the user declared, with a warning.
- **Libraries.** Ktor.
- **Data and contracts.** Fixtures, plus the CI `llama.cpp` server.
- **Security.** Local server traffic is still allowlisted by the egress broker.
- **Errors and recovery.** If tool calls are not supported, the orchestrator runs in no-tools mode with a notice.
- **Performance.** As standard.
- **Tests.** Real `llama.cpp` server in CI. OpenRouter fixtures.
- **Acceptance.** AT-PROV-03, AT-PROV-01.
- **DoD.** A compatibility notes table.
- **Deliverables.** `providers/openai-compatible`.
- **Risks.** Server quirks. Mitigated by declared capability overrides.

### T-R1-PROV-06 Account setup, validation and auth policy

- **Objective.** Add, validate, rename and remove accounts. OpenRouter PKCE sign-in. The SIWC slot behind a disabled flag. An explicit unsupported-subscriptions notice. Re-verification of provider auth policies before RC.
- **Specs and ADRs.** ADR-019; product spec P-01..P-03.
- **Depends on.** T-R1-PROV-02, T-R1-PROV-03, T-R1-PROV-04, T-R1-PROV-05.
- **Components.** `AccountSetupService`, `OAuthPkceClient` (shared with MCP; system auth session or browser plus loopback or app link), `OpenRouterAuth`, `SiwcAuth` (flagged, empty unless approved), `PolicyNotes`.
- **Approach.**
  - Validate keys with the model list.
  - OpenRouter: PKCE S256 with callback `https://links.<domain>/openrouter/callback` (mobile) or a loopback (desktop), then exchange the code for a key.
  - Re-verify the Anthropic, Google and OpenAI policies against their primary pages and record the dated result in `docs/provider-policy.md`.
- **Libraries.** Ktor, platform auth sessions.
- **Data and contracts.** Account records.
- **Security.** PKCE verifier kept in memory only. `state` check. Keys stored in `SecretStore`.
- **Errors and recovery.** Clear errors per failure class. An abandoned OAuth flow leaves no half-account.
- **Performance.** Validation ≤ 3 s typical.
- **Tests.** Fixture validation per error class. A desktop PKCE flow against a local mock authorization server. Mobile HW.
- **Acceptance.** AT-PROV-01, AT-PROV-02, AT-PROV-04.
- **DoD.** Policy record dated within 30 days of RC.
- **Deliverables.** Account setup.
- **Risks.** SIWC approval timing (K-R12).

### T-R1-PROV-07 Usage, cost and budgets

- **Objective.** Usage records per call, cost computation, budgets with warn and block thresholds, and aggregates for the UI.
- **Specs and ADRs.** ADR-019; product spec P-06; original AT-COST-01/02.
- **Depends on.** T-R1-PROV-01.
- **Components.** `UsageRecorder`, `CostCalculator` (micro-dollars, price version), `BudgetGuard` (pre-call estimate), `UsageAggregates`.
- **Approach.** Record from `Usage` events. Audio is counted in seconds and tokens. The estimate is the maximum tokens times the price.
- **Libraries.** n/a.
- **Data and contracts.** The `usage_record` and `budget` tables.
- **Security.** n/a.
- **Errors and recovery.** If usage is missing, the record is an estimate and flagged.
- **Performance.** Recording is async through the outbox.
- **Tests.** Calculator tests. Budget guard. Reconciliation against provider-reported usage in fixtures.
- **Acceptance.** AT-PROV-05, AT-COST-01, AT-COST-02, AT-LIVE-05 (meter core).
- **DoD.** As standard.
- **Deliverables.** `domain/usage`.
- **Risks.** Price changes. The catalog handles them.

## Conversation attachments

### T-R1-CORE-05 Attachments to providers

- **Objective.** Map stored attachments to each route's native input, or fall back to extracted text. Show a recipient preview.
- **Specs and ADRs.** Product spec §3; original R-CHAT-02.
- **Depends on.** T-R1-CORE-02, T-R1-CORE-03, T-R1-PROV-02, T-R1-PROV-03, T-R1-PROV-04, T-R1-PROV-05.
- **Components.** `AttachmentMapper` per dialect, `AttachmentPolicy`.
- **Approach.** Use the capability matrix: image, PDF, text. Resize images per route limits. Large PDFs either go natively or are chunked as text with page refs.
- **Libraries.** n/a.
- **Data and contracts.** The attachment manifest in `InferenceRequest`.
- **Security.** The preview states the destination.
- **Errors and recovery.** Unsupported type leads to conversion or refusal with a reason.
- **Performance.** Base64 encoding is streamed where the API allows.
- **Tests.** Per-dialect fixtures.
- **Acceptance.** AT-CHAT-08, AT-CHAT-02.
- **DoD.** As standard.
- **Deliverables.** The mapping layer.
- **Risks.** Provider limit changes. The catalog carries them.

## Orchestration and tools

### T-R1-ORCH-01 Run loop and tool calling

- **Objective.** The bounded multi-step tool loop with the tool registry, effect broker integration, cancellation, taint and the activity trail ([architecture §6](../phase-1-architecture.md#6-orchestrator-and-routing)).
- **Specs and ADRs.** ADR-013; original ADR-003 (Kira-owned loop, no Koog checkpoints).
- **Depends on.** T-R1-CORE-03, T-R1-SEC-04.
- **Components.** `Orchestrator`, `ToolRegistry`, `KiraTool`, `RunRecorder` (run and tool_call rows), `ActivityTrail`.
- **Approach.**
  - The step loop collects tool calls and runs `PURE`, `READ` and `LOCAL_WRITE` tools in parallel where they are independent.
  - `EXTERNAL_WRITE` tools produce effects that wait for approval. The run continues with "awaiting approval" or ends, depending on the tool.
  - Caps apply: steps, tokens and wall-clock.
- **Libraries.** Coroutines.
- **Data and contracts.** The `run` and `tool_call` tables.
- **Security.** Taint propagation. Tool results are wrapped as data, not instructions.
- **Errors and recovery.** A tool error is returned to the model as a structured error, at most 2 retries per tool per run. Cancel propagates to tools.
- **Performance.** Local tool overhead ≤ 50 ms at p95.
- **Tests.** Loop caps, parallel tools, cancel mid-tool, a taint scenario.
- **Acceptance.** AT-ORCH-03, AT-ORCH-04, AT-ORCH-05, AT-ORCH-06 (tool part).
- **DoD.** As standard.
- **Deliverables.** `domain/orchestrator`.
- **Risks.** None.

### T-R1-ORCH-02 Router, planner and model roles

- **Objective.** The T0 deterministic router, the T1 planner, role defaults, capability and cost routing, user-defined fallback with disclosure, and tool subsetting.
- **Specs and ADRs.** ADR-013, ADR-019; [memory plan §5–6](../memory-and-token-efficiency.md#5-retrieval).
- **Depends on.** T-R1-ORCH-01, T-R1-PROV-07.
- **Components.** `DeterministicRouter`, `ContextPlanner` (Fast route, JSON schema), `RoutePolicy`, `ToolSubsetter`, `TopicHashCache`.
- **Approach.** The planner prompt is short and cached. The planner is skipped by heuristics. Economy mode is opt-in.
- **Libraries.** n/a.
- **Data and contracts.** Planner output schema.
- **Security.** The planner cannot call tools. It only plans.
- **Errors and recovery.** If the planner fails, use heuristic retrieval.
- **Performance.** Planner p50 ≤ 450 ms on Fast routes (hypothesis), so its added latency stays within the ≤ 600 ms budget.
- **Tests.** The routing eval set (fixtures). Fallback disclosure.
- **Acceptance.** AT-ORCH-01, AT-ORCH-02, AT-ORCH-06, AT-ROUTE-01.
- **DoD.** Eval baseline recorded.
- **Deliverables.** Router.
- **Risks.** Planner quality on Arabic. Bilingual eval items cover it.

### T-R1-TOOL-01 Native local tools

- **Objective.** Memory tools, `history_search`, notes and checklists, reminders, datetime, date math and calculator ([product spec §6](../phase-1-product-spec.md#6-orchestration-and-tools-r-orch-01-r-tools-01)).
- **Specs and ADRs.** ADR-013, ADR-015.
- **Depends on.** T-R1-ORCH-01, T-R1-DATA-03.
- **Components.** Tool implementations, `NotesService`, a `ReminderService` facade (scheduling lands with NOTIF-02).
- **Approach.**
  - Strict schemas.
  - Results are structured with display text.
  - Local writes are undoable for 10 s.
  - The calculator uses an exact decimal parser, never `eval`.
- **Libraries.** A big-decimal library (KMP-compatible, chosen in the task).
- **Data and contracts.** The `note` and `checklist` tables. These are added to the schema by migration v2 or included in v1 if the tool task starts before RC1 of the schema.
- **Security.** Space scoping. No SQL.
- **Errors and recovery.** Validation errors are returned to the model.
- **Performance.** ≤ 50 ms at p95.
- **Tests.** Unit tests per tool, scope isolation.
- **Acceptance.** AT-AMEM-06 (tool part), AT-ORCH-06.
- **DoD.** Tool docs generated from schemas.
- **Deliverables.** `domain/tools` native set.
- **Risks.** None.

### T-R1-TOOL-02 Web search and URL reader

- **Objective.** Provider-native web search per route, and `url_read` with SSRF protection, readability extraction and taint.
- **Specs and ADRs.** ADR-013; [architecture §13](../phase-1-architecture.md#13-security-privacy-and-credential-management-area-21).
- **Depends on.** T-R1-ORCH-01, T-R1-SEC-03.
- **Components.** `WebSearchTool` (maps to the provider tool), `UrlReadTool`, `Readability` (a Kotlin port or a minimal extractor).
- **Approach.** Web is off by default per space. Citations are rendered. The fetch is capped at 2 MB raw and 200 KB extracted.
- **Libraries.** Ksoup (KMP HTML parser, MIT) or similar, license-checked.
- **Data and contracts.** Citation parts.
- **Security.** Taint on. SSRF guard. Only `http` and `https`. No cookies.
- **Errors and recovery.** Timeouts of 15 s, then a typed error.
- **Performance.** Extraction ≤ 200 ms for a 1 MB page.
- **Tests.** SSRF suite, extraction fixtures, injection documents.
- **Acceptance.** AT-SEC-19, AT-SEC-20 (web part).
- **DoD.** As standard.
- **Deliverables.** Web tools.
- **Risks.** Provider search availability varies by route. The catalog flags it.

### T-R1-TOOL-03 Device calendar read

- **Objective.** A read-only `calendar_read` over the user's chosen device calendars.
- **Specs and ADRs.** Product spec N-07.
- **Depends on.** T-R1-ORCH-01, T-R1-PLAT-02.
- **Components.** `CalendarPort` with EventKit (iOS and macOS) and CalendarContract (Android). The Windows and Linux CI builds return "unavailable".
- **Approach.** The permission prompt appears in context. A calendar selection setting. Query by range.
- **Libraries.** Platform APIs.
- **Data and contracts.** The event DTO (title, time, location, calendar).
- **Security.** Read only. Results are not saved to memory automatically.
- **Errors and recovery.** Permission denied leads to an explanatory tool result.
- **Performance.** ≤ 100 ms for a one-week range.
- **Tests.** Platform tests with seeded calendars (simulator and emulator).
- **Acceptance.** Supports N-07 (covered by AT-REMIND-04's Today card fixture).
- **DoD.** As standard.
- **Deliverables.** `platform/calendar`.
- **Risks.** None.

## Memory

### T-R1-MEM-01 Memory store and deletion semantics

- **Objective.** The memory tables, the history log, FTS integration, scopes, and transactional forget with a deletion log ([memory plan §3, §10](../memory-and-token-efficiency.md#3-data-model)).
- **Specs and ADRs.** ADR-015; original R-MEMORY-01/02.
- **Depends on.** T-R1-DATA-03.
- **Components.** `MemoryRepository`, `MemoryHistory`, `ForgetService`.
- **Approach.** Bitemporal fields. Supersede chains. Forget removes the item, its FTS row and its embedding rows in one transaction.
- **Libraries.** SQLDelight.
- **Data and contracts.** Memory plan §3 tables.
- **Security.** Scope enforcement. Sensitive flag.
- **Errors and recovery.** n/a.
- **Performance.** Insert with indexing ≤ 10 ms.
- **Tests.** Deletion completeness, scope isolation, history integrity.
- **Acceptance.** AT-AMEM-05, AT-AMEM-06, AT-MEMORY-02, AT-MEMORY-03.
- **DoD.** As standard.
- **Deliverables.** `domain/memory` store.
- **Risks.** None.

### T-R1-MEM-02 Automatic extraction and contradiction handling

- **Objective.** The post-turn extraction pipeline with verification, decisions, confirmation cards and policies ([memory plan §4](../memory-and-token-efficiency.md#4-extraction-pipeline)).
- **Specs and ADRs.** ADR-015.
- **Depends on.** T-R1-MEM-01, T-R1-ORCH-02.
- **Components.** `ExtractionJob` (outbox), `CandidateGate`, `Extractor` (Fast route), `QuoteVerifier`, `MemoryDecider`, `ConfirmationCards`.
- **Approach.** Debounce for 20 s. Quote verification against user messages. Sensitive items are confirmed. Dedupe.
- **Libraries.** n/a.
- **Data and contracts.** Extractor output schema.
- **Security.** Never extract from assistant text or tainted tool output. Credentials pattern-blocked.
- **Errors and recovery.** If the extractor fails, retry once later and then skip. Memory is never blocked on it.
- **Performance.** ≤ 1 Fast call per debounce window.
- **Tests.** The extraction eval, the contradiction eval, an anti-invention adversarial set.
- **Acceptance.** AT-AMEM-01, AT-AMEM-02, AT-AMEM-03.
- **DoD.** Eval thresholds met on fixtures.
- **Deliverables.** The extraction pipeline.
- **Risks.** K-R06.

### T-R1-MEM-03 Retrieval and context assembly

- **Objective.** Hybrid retrieval, the profile block, the context assembler with cache-friendly layout, compaction, tool-result filtering and the grounding post-check ([memory plan §5–6](../memory-and-token-efficiency.md#5-retrieval)).
- **Specs and ADRs.** ADR-015, ADR-013.
- **Depends on.** T-R1-MEM-01, T-R1-MEM-04, T-R1-ORCH-02.
- **Components.** `HybridRetriever` (RRF), `ProfileBlockBuilder`, `ContextAssembler`, `Compactor`, `ToolResultFilter`, `GroundingChecker`.
- **Approach.** Layers 1–7 with breakpoints. Block compaction. Retrieved context goes last.
- **Libraries.** n/a.
- **Data and contracts.** The assembled-context debug view (debug builds).
- **Security.** Scope and incognito filters applied before ranking.
- **Errors and recovery.** If embeddings are unavailable, use FTS only plus query expansion.
- **Performance.** Retrieval ≤ 80 ms at p95 for 50k items on the reference phone.
- **Tests.** Retrieval eval, token bench, compaction retention.
- **Acceptance.** AT-AMEM-04, AT-TOK-01, AT-TOK-03, AT-TOK-04.
- **DoD.** Benchmark results recorded against the naive baseline.
- **Deliverables.** The retrieval and context module.
- **Risks.** Cache behavior differs per provider. Measured nightly (AT-TOK-02).

### T-R1-MEM-04 Embeddings and vector search

- **Objective.** The embedding job, int8 quantization, the brute-force cosine scan, and model-change re-embedding.
- **Specs and ADRs.** ADR-015.
- **Depends on.** T-R1-MEM-01, T-R1-PROV-02, T-R1-PROV-04, T-R1-PROV-05.
- **Components.** `EmbeddingJob`, `VectorIndex` (in-memory int8 matrix, lazy load), `ReembedMigration`.
- **Approach.** 512 dimensions where the route supports it. Per-vector scale. Batched requests. A content-hash cache.
- **Libraries.** n/a (Kotlin SIMD-free loops; measured).
- **Data and contracts.** The `embedding` table.
- **Security.** Embeddings are sent only to the user's chosen embedding route (disclosed).
- **Errors and recovery.** Failures are retried with backoff, and the item stays FTS-searchable.
- **Performance.** Scanning 50k vectors ≤ 40 ms (hypothesis, measured).
- **Tests.** Quantization recall versus float, scan benchmark.
- **Acceptance.** AT-AMEM-04 (vector part).
- **DoD.** A `sqlite-vec` switch criterion is recorded with the measurements.
- **Deliverables.** The vector module.
- **Risks.** Low-end phone memory. Mitigated by lazy loading and type filters.

## Voice

### T-R1-VOICE-01 Live voice latency and echo-cancellation spike

- **Objective.** Measure WebSocket live voice on Tier A devices: OpenAI Realtime 2.1-mini and Gemini Live, with platform voice processing. Decide whether WebRTC is needed.
- **Specs and ADRs.** ADR-016; original ADR-007 (WSS baseline).
- **Depends on.** T-R1-PLAT-02.
- **Components.** A spike app screen, minimal `AudioIO` prototypes, a transport prototype.
- **Approach.** Measure end-of-speech to first audio, barge-in stop time, AEC self-interruption, and Arabic and English recognition samples, across the HW matrix.
- **Libraries.** Ktor WebSockets, platform audio.
- **Data and contracts.** Measurement protocol.
- **Security.** Ephemeral OpenAI client secrets only. Spike keys come from a local developer config that is never committed.
- **Errors and recovery.** n/a.
- **Performance.** The spike exists to measure performance.
- **Tests.** Manual HW protocol, with recorded results.
- **Acceptance.** A report with a decision (WS kept, or WebRTC added for a platform) and evidence.
- **DoD.** The report is in `docs/spikes/voice-01.md`.
- **Deliverables.** The report and prototypes.
- **Risks.** K-R04.

### T-R1-VOICE-02 Platform audio layer

- **Objective.** Production `AudioIO`, the recorder, route and interruption handling, and microphone permission flows ([architecture §9.1](../phase-1-architecture.md#91-platform-audio-layer-platformaudio)).
- **Specs and ADRs.** ADR-016.
- **Depends on.** T-R1-VOICE-01.
- **Components.**
  - `AudioIO`, `Recorder`, `AudioRouteMonitor`, `Resampler`.
  - A uiTest-flavor `FileAudioSource` that feeds WAV fixtures.
- **Approach.**
  - iOS: VPIO.
  - Android: `VOICE_COMMUNICATION` with AEC, NS and a foreground service of type `microphone`.
  - macOS: VPIO via a Swift bridge.
- **Libraries.** Platform APIs. JNA for the macOS bridge.
- **Data and contracts.** PCM frame format.
- **Security.** Microphone only while recording or in a session. A visible indicator.
- **Errors and recovery.** Interruptions (calls) pause the session. A route change resets the pipeline without dropping the session.
- **Performance.** Capture-to-socket latency ≤ 40 ms. `stopPlaybackNow` ≤ 50 ms.
- **Tests.** Unit tests (resampler), uiTest flows with the file source, HW AEC checks.
- **Acceptance.** AT-LIVE-02 (local part), AT-VMSG-02 (recorder).
- **DoD.** HW matrix rows recorded.
- **Deliverables.** `platform/audio`.
- **Risks.** Android AEC variance.

### T-R1-VOICE-03 Voice messages

- **Objective.** Record, persist, transcribe (on-device or provider), review, send, and read aloud with OS TTS ([architecture §9.2](../phase-1-architecture.md#92-voice-messages-pipeline)).
- **Specs and ADRs.** ADR-016; product spec V-01..V-06.
- **Depends on.** T-R1-VOICE-02, T-R1-CORE-03, T-R1-PROV-02, T-R1-PROV-04.
- **Components.** `VoiceMessageService`, `TranscriptionPort` implementations (on-device, OpenAI, Gemini), `SpeechPort` (OS TTS).
- **Approach.** The audio file is created first. Language auto-detection or pin. Vocabulary hints. Retention policy.
- **Libraries.** Apple Speech, Android SpeechRecognizer, AVSpeechSynthesizer, Android TextToSpeech.
- **Data and contracts.** Audio part metadata.
- **Security.** Audio stays local unless sent to the transcription route. Retention is enforced by GC.
- **Errors and recovery.** Transcription failure keeps the audio, with retry or another route.
- **Performance.** Transcribing 60 s of audio ≤ 5 s via provider (hypothesis).
- **Tests.** Fixture audio (English and Arabic), kill during recording, permission denial.
- **Acceptance.** AT-VMSG-01, AT-VMSG-02, AT-VMSG-03.
- **DoD.** As standard.
- **Deliverables.** Voice messages.
- **Risks.** On-device Arabic STT availability. Provider route as fallback.

### T-R1-VOICE-04 Live voice session

- **Objective.** The `VoiceTransport` implementations (OpenAI Realtime WebSocket, Gemini Live WebSocket), the session manager, tools bridge, barge-in, reconnect and rollover, the cost meter and caps ([architecture §9.3](../phase-1-architecture.md#93-live-voice-session)).
- **Specs and ADRs.** ADR-016; original ADR-007 semantics (turn generation, no voice approval).
- **Depends on.** T-R1-VOICE-02, T-R1-ORCH-01, T-R1-PROV-07.
- **Components.** `OpenAiRealtimeTransport`, `GeminiLiveTransport`, `VoiceSessionManager`, `VoiceToolBridge` (including `ask_kira`), `CostMeter`.
- **Approach.**
  - Ephemeral secrets.
  - `semantic_vad` by default.
  - Truncation on barge-in.
  - Instructions refreshed by `session.update`.
  - Captions written to the chat.
- **Libraries.** Ktor WebSockets.
- **Data and contracts.** The `VoiceEvent` model. Session records with usage.
- **Security.** Consequential tools only create approval cards. The long-lived key never goes into the socket.
- **Errors and recovery.** Reconnect within 30 s. Rollover before the cap. Fallback offer.
- **Performance.** p95 ≤ 1.2 s to first audio (HW).
- **Tests.**
  - A protocol fixture server that replays recorded Realtime and Live event streams.
  - Fault-proxy tests (drop and latency).
  - Nightly live runs with synthetic audio.
- **Acceptance.** AT-LIVE-01..05.
- **DoD.** HW rows recorded per qualified route.
- **Deliverables.** Live voice.
- **Risks.** K-R04, K-R05, K-R18.

## UI

### T-R1-UI-01 NativeCmpKit integration spike

- **Objective.** Integrate NativeCmpKit `0.1.0-preview.1` in the shells, validate each mapped component ([UI plan §3](../ui-ux-plan.md#3-nativecmpkit-component-mapping)) and record gaps.
- **Specs and ADRs.** ADR-020.
- **Depends on.** T-R1-PLAT-02.
- **Components.** A spike gallery screen.
- **Approach.** Render each adaptive component on Android, iOS and desktop. Check accessibility semantics and RTL. Check that test tags propagate to native identifiers.
- **Libraries.** NativeCmpKit modules.
- **Data and contracts.** Gap list.
- **Security.** n/a.
- **Errors and recovery.** n/a.
- **Performance.** Composition cost per component recorded.
- **Tests.** Gallery UI workflow.
- **Acceptance.** A gap report with decisions: fix upstream, or wrap or replace locally.
- **DoD.** The report is in `docs/spikes/ui-01.md`.
- **Deliverables.** Report, gallery.
- **Risks.** K-R08.

### T-R1-UI-02 Kira design system

- **Objective.** Tokens, typography, icons, wrapped components and domain components ([UI plan §2](../ui-ux-plan.md#2-kira-design-system-uidesignsystem)).
- **Specs and ADRs.** ADR-020.
- **Depends on.** T-R1-UI-01.
- **Components.** `ui/designsystem`.
- **Approach.** Theme via CompositionLocals. Light and dark. Contrast tests on tokens. Fonts bundled for desktop.
- **Libraries.** CMP, NativeCmpKit, Compose resources.
- **Data and contracts.** Token spec.
- **Security.** n/a.
- **Errors and recovery.** n/a.
- **Performance.** No extra recomposition in lists (stable params).
- **Tests.** Screenshot tests (Roborazzi on JVM and Android; desktop snapshot), contrast unit tests.
- **Acceptance.** AT-UI-04 (component part).
- **DoD.** A component catalog page in the debug app.
- **Deliverables.** Design system.
- **Risks.** None.

### T-R1-UI-03 App shell, navigation and adaptive layout

- **Objective.** The navigation graph, adaptive scaffolds, deep links, desktop menu bar and tray shell, and the settings scaffold ([UI plan §4, §10](../ui-ux-plan.md#4-information-architecture-and-navigation)).
- **Specs and ADRs.** ADR-020.
- **Depends on.** T-R1-UI-02, T-R1-CORE-01.
- **Components.** `KiraNavHost`, `AdaptiveShell`, `DeepLinkRouter`, `DesktopTray`.
- **Approach.** Typed routes. Window size classes. Deep links for `kira://` and `https` app links.
- **Libraries.** `navigation-compose` (JetBrains multiplatform).
- **Data and contracts.** Route definitions.
- **Security.** Deep links re-auth through the app lock and load current state.
- **Errors and recovery.** Unknown deep link goes to home with a notice.
- **Performance.** Navigation transition ≤ 16 ms per frame.
- **Tests.** UI workflows for navigation. Adaptive layout tests at 3 window sizes.
- **Acceptance.** AT-UI-03, AT-NOTIFY-02 (deep link part).
- **DoD.** As standard.
- **Deliverables.** Shell.
- **Risks.** `navigation-compose` iOS gesture parity. Recorded in UI-01.

### T-R1-UI-04 Chat screen and composer

- **Objective.** The message list, Markdown rendering, streaming, the composer with attachments, record, voice and route picker, message actions, quick actions, versions and share-in.
- **Specs and ADRs.** Product spec §2–4; UI plan §5–6.
- **Depends on.** T-R1-UI-03, T-R1-CORE-03, T-R1-CORE-02.
- **Components.** `ChatScreen`, `MessageBubble`, `MarkdownBlock`, `Composer`, `RoutePickerSheet`, share-in handlers (Android intent, iOS share extension, macOS service).
- **Approach.** A lazy list with stable keys. A throttled streaming render. Bidi isolation.
- **Libraries.** `multiplatform-markdown-renderer`, Coil 3, NativeCmpKit pickers and share.
- **Data and contracts.** ViewModel UI state.
- **Security.** Lock-screen and task-switcher privacy is inherited.
- **Errors and recovery.** Inline error parts with actions.
- **Performance.** 60 fps scrolling with 5k messages.
- **Tests.** UI workflows `chat-basic`, `chat-restart`, `attachments`.
- **Acceptance.** AT-CHAT-03/04/07/08 (UI part), AT-UI-01.
- **DoD.** As standard.
- **Deliverables.** Chat feature.
- **Risks.** Markdown renderer RTL. Patch or wrap as needed.

### T-R1-UI-05 Chat list and search UI

- **Objective.** The space switcher, chat list, lifecycle actions, the search screen with filters and snippets, and the trash view.
- **Specs and ADRs.** Product spec C-01..C-04.
- **Depends on.** T-R1-UI-03, T-R1-CORE-04.
- **Components.** `ChatListScreen`, `SearchScreen`, `TrashScreen`.
- **Approach.** Paging with SQLDelight queries.
- **Libraries.** n/a.
- **Data and contracts.** n/a.
- **Security.** Incognito chats are excluded from search.
- **Errors and recovery.** n/a.
- **Performance.** First results ≤ 300 ms.
- **Tests.** The `search-ar` workflow, lifecycle workflows.
- **Acceptance.** AT-CHAT-05/06 (UI part).
- **DoD.** As standard.
- **Deliverables.** List and search.
- **Risks.** None.

### T-R1-UI-06 Memory screen, activity trail and approval sheet

- **Objective.** The memory management UI, the "Remembered" chips and confirmation cards, the activity trail, and the approval sheet.
- **Specs and ADRs.** Product spec §6–7; ADR-013, ADR-015.
- **Depends on.** T-R1-UI-04, T-R1-MEM-02, T-R1-SEC-04.
- **Components.** `MemoryScreen`, `MemoryDetail`, `MemoryChip`, `MemoryConfirmCard`, `ActivityTrail`, `ApprovalSheet`.
- **Approach.** The approval sheet renders the CEO payload (pretty and raw), the taint reason, and the options allowed by the standing-rule policy.
- **Libraries.** n/a.
- **Data and contracts.** n/a.
- **Security.** The approve button is enabled only for an unexpired, unconsumed approval. Double-tap is guarded.
- **Errors and recovery.** An expired approval shows re-propose.
- **Performance.** n/a.
- **Tests.** The `memory` workflow, approval UI tests.
- **Acceptance.** AT-AMEM-02/05 (UI), AT-ORCH-03 (UI).
- **DoD.** As standard.
- **Deliverables.** Memory and approval UI.
- **Risks.** None.

### T-R1-UI-07 Machines and threads UI

- **Objective.** The machines list, add-machine wizard, thread list, thread view with "What changed", composer with send modes, interrupt, launch sheet and pending requests banner.
- **Specs and ADRs.** Product spec §8; [T3 report](../t3code-integration.md).
- **Depends on.** T-R1-UI-04, T-R1-T3-04, T-R1-T3-05.
- **Components.** `MachinesScreen`, `AddMachineWizard`, `ThreadListScreen`, `ThreadScreen`, `LaunchSheet`.
- **Approach.** The wizard checks `https` and explains the three remote options. Status pills. Summary cards with cited bullets.
- **Libraries.** n/a.
- **Data and contracts.** n/a.
- **Security.** A Full-access grant is shown in red with an extra confirm.
- **Errors and recovery.** Distinct states for signed out, unreachable and incompatible.
- **Performance.** Thread view paging is smooth with 1,000 items.
- **Tests.** The `t3-pair-desktop`, `t3-ops` and `t3-failure` workflows.
- **Acceptance.** AT-T3-01..07 (UI parts).
- **DoD.** As standard.
- **Deliverables.** T3 feature UI.
- **Risks.** K-R03 (setup friction).

### T-R1-UI-08 Voice UI

- **Objective.** The live voice screen (orb, captions, states, cost meter, PTT, approval overlay) and the recorder UI.
- **Specs and ADRs.** Product spec §4; UI plan §5–6.
- **Depends on.** T-R1-UI-04, T-R1-VOICE-03, T-R1-VOICE-04.
- **Components.** `LiveVoiceScreen`, `VoiceOrb`, `WaveformRecorder`, `CostMeter`.
- **Approach.** Reduced-motion variants. Captions on by default.
- **Libraries.** n/a.
- **Data and contracts.** n/a.
- **Security.** A microphone indicator. The approval overlay never auto-confirms.
- **Errors and recovery.** Reconnecting and fallback states.
- **Performance.** The animation stays off the audio thread.
- **Tests.** The `voice-message` and `live-voice-protocol` workflows.
- **Acceptance.** AT-LIVE-04 (UI), AT-UI-02 (voice captions).
- **DoD.** As standard.
- **Deliverables.** Voice UI.
- **Risks.** None.

### T-R1-UI-09 MCP and integrations settings UI

- **Objective.** The MCP server list, add flows (remote; stdio on desktop), the tool policy editor, digest change review and health.
- **Specs and ADRs.** Product spec §9; ADR-018.
- **Depends on.** T-R1-UI-03, T-R1-MCP-02.
- **Components.** `McpServersScreen`, `AddMcpServerSheet`, `McpToolPolicyScreen`.
- **Approach.** The stdio option is compiled only into desktop.
- **Libraries.** n/a.
- **Data and contracts.** n/a.
- **Security.** The stdio warning, explicit environment variable entry and masked secrets.
- **Errors and recovery.** Auth-required and disabled states.
- **Performance.** n/a.
- **Tests.** The `mcp` workflow.
- **Acceptance.** AT-MCP-01..03 (UI).
- **DoD.** As standard.
- **Deliverables.** MCP UI.
- **Risks.** None.

### T-R1-UI-10 Inbox and reminders UI

- **Objective.** The inbox (grouped, actionable), the reminder create and edit form, the Today card, and notification settings with quiet hours.
- **Specs and ADRs.** Product spec §10.
- **Depends on.** T-R1-UI-03, T-R1-NOTIF-02.
- **Components.** `InboxScreen`, `ReminderSheet`, `TodayCard`, `NotificationSettings`.
- **Approach.** NativeCmpKit date and time pickers.
- **Libraries.** NativeCmpKit.
- **Data and contracts.** n/a.
- **Security.** Redacted previews.
- **Errors and recovery.** Banners when permissions are denied.
- **Performance.** n/a.
- **Tests.** The `reminders` workflow.
- **Acceptance.** AT-REMIND-03/04 (UI).
- **DoD.** As standard.
- **Deliverables.** Inbox UI.
- **Risks.** None.

### T-R1-UI-11 Onboarding

- **Objective.** First-run flow: language, privacy, provider (key, OpenRouter, local server), voice test, first prompt. Skippable and resumable.
- **Specs and ADRs.** Product spec S-01; ADR-019.
- **Depends on.** T-R1-UI-03, T-R1-PROV-06.
- **Components.** `OnboardingFlow`.
- **Approach.** Minimal steps, with progress saved.
- **Libraries.** n/a.
- **Data and contracts.** An onboarding state record.
- **Security.** The privacy summary is accurate to the egress allowlist.
- **Errors and recovery.** Offline: allow skipping, and explain.
- **Performance.** n/a.
- **Tests.** The `onboarding` workflow, plus a moderated usability test.
- **Acceptance.** AT-ONBOARD-01.
- **DoD.** Usability findings addressed or waived.
- **Deliverables.** Onboarding.
- **Risks.** None.

### T-R1-UI-12 Localization and accessibility completion

- **Objective.** Full Arabic strings, an RTL audit, a pluralization audit, screen-reader semantics, dynamic type and keyboard paths across all screens.
- **Specs and ADRs.** UI plan §8–9.
- **Depends on.** T-R1-UI-04, T-R1-UI-05, T-R1-UI-06, T-R1-UI-07, T-R1-UI-08, T-R1-UI-09, T-R1-UI-10, T-R1-UI-11.
- **Components.** `composeResources/values-ar`, accessibility semantics.
- **Approach.** Professional Arabic review of strings. Pseudo-locale tests. A TalkBack and VoiceOver pass.
- **Libraries.** Compose resources.
- **Data and contracts.** String keys.
- **Security.** n/a.
- **Errors and recovery.** n/a.
- **Performance.** n/a.
- **Tests.** The `a11y`, `search-ar` and `dark-largetext` workflows, plus HW screen reader passes.
- **Acceptance.** AT-UI-01, AT-UI-02, AT-UI-04.
- **DoD.** Zero untranslated strings. Accessibility checklist complete.
- **Deliverables.** Localization and accessibility.
- **Risks.** Translation turnaround.
