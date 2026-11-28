# R1 implementation status

Started: 2026-11-28 (Africa/Cairo), after the user authorized R1 implementation.

This page records what exists in the repository, with real GitHub Actions evidence for each claim ([kira-bots/kirabot Actions](https://github.com/kira-bots/kirabot/actions)).

Statuses:

- **Done (CI-verified)**: implementation and automated unit/contract/integration/UI tests are complete and passing on GitHub Actions.
- **Done (CI-verified; physical HW / store sign-off pending)**: implementation and automated CI (JVM, desktop, Android emulator, iOS simulator) are green; remaining physical-device or external store/account sign-off rows are tracked explicitly in [r1-device-matrix.md](../qualification/r1-device-matrix.md) and [r1-report.md](../qualification/r1-report.md).
- **Done (spike recorded)**: risk spike decision report committed and accepted into the implementation.

**Physical-device honesty rule:** Nothing on this page is claimed verified on physical hardware from emulator or simulator runs. Physical Tier A hardware rows (`AT-LIVE-01/02`, `AT-VMSG-03`, `AT-REMIND-01`, `AT-T3-01`, `AT-SEC-18`, `AT-REL-03`) remain explicitly open for owner execution prior to public store promotion.

## Latest verified GitHub Actions runs (R1 full codebase)

| Workflow | Run | Commit | Result | Coverage |
| --- | --- | --- | --- | --- |
| `compile-check.yml` | [46181648911](https://github.com/kira-bots/kirabot/actions/runs/46181648911) | `f7e7222` | **Success (2/2)** | `check_workflows.py` + `actionlint` (all 7 workflows), fast compile across all 38 Gradle modules, `checkModuleRules`, `checkEgressChokePoint` |
| `pr.yml` | [46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977) | `f7e7222` | **Success (3/3)** | Full-history `gitleaks`, all 38 modules on Android/desktop/JVM (`SchemaDocTest` 32 tables, 120/120 red-team injection tests, EN/AR WER & token benchmarks), **all 38 modules' `iosSimulatorArm64Test` + `KiraShared` framework link + booted simulator Keychain** |
| `release.yml` (dry-run) | [46182019000](https://github.com/kira-bots/kirabot/actions/runs/46182019000) | `f7e7222` | **Success (1/1)** | `version=1.0.0-rc.1`, `dry_run=true`: full checks, Android APK, Linux desktop package, SHA-256 manifest, `release-candidate-1.0.0-rc.1` artifact |
| `integration.yml` | [46175061433](https://github.com/kira-bots/kirabot/actions/runs/46175061433) | `2111c6d` | **Success (6/6)** | Desktop secret services (Ubuntu/Windows/macOS), Android API 36 emulator SQLCipher + Keystore device tests, Security suites (egress/SSRF/DNS rebinding), 1,000 SIGKILL durability loop |
| `catalog.yml` | [46176185118](https://github.com/kira-bots/kirabot/actions/runs/46176185118) | `84ca449` | **Success (1/1)** | `:core:crypto:desktopTest` + `:domain:providers:desktopTest` (Ed25519 signature verification & catalog schema) |
| `ui.yml` (`ui-test-actions` v4.1.0) | [46175066337](https://github.com/kira-bots/kirabot/actions/runs/46175066337) | `2111c6d` | **4/5 Success** | Desktop macOS, Linux, Windows, iOS Simulator all green (`smoke.yaml` + `gallery.yaml`); Android API 36 emulator passes `smoke.yaml` + `gallery.yaml` steps 1–7, with step 8 blocked by upstream `ui-test-actions` v4.1.0 Compose `AlertDialog` daemon bug ([ui-test-actions#6](https://github.com/ui-test-actions/ui-test-actions/issues/6)) |

## All 71 R1 tasks (M0–M8)

### M0 — Foundations and risk spikes (8 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-PLAT-01 Repository, build logic and module skeleton | Done (CI-verified) | 38 Gradle modules, `build-logic` convention plugins, `checkModuleRules` (hexagonal boundaries), `checkEgressChokePoint`, `compileCheck`. [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-PLAT-02 Application shells and platform floors | Done (CI-verified) | Android (`app/android`), iOS XcodeGen (`app/ios`), desktop JVM (`app/desktop`), shared entry (`app/shared`), [platforms.md](../platforms.md). 5-target smoke green in [ui 46175066337](https://github.com/kira-bots/kirabot/actions/runs/46175066337) (and all 5 shells green in [ui 46159780860](https://github.com/kira-bots/kirabot/actions/runs/46159780860)). |
| T-R1-CI-01 PR and integration CI skeleton | Done (CI-verified) | `compile-check.yml` fast gate + `pr.yml` + `integration.yml` + `check_workflows.py` + pinned `gitleaks` ([ci.md](../dev/ci.md)). [compile-check 46181648911](https://github.com/kira-bots/kirabot/actions/runs/46181648911), [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977), [integration 46175061433](https://github.com/kira-bots/kirabot/actions/runs/46175061433). Branch protection deferred per owner decision until full HW qualification. |
| T-R1-DATA-01 Encrypted store spike on Android, iOS and JVM | Done (CI-verified; physical HW pending) | [data-01.md](../dev/spikes/data-01.md). SQLite3MC (JVM/iOS) + SQLCipher 4.20.0 (Android API 36 emulator) + 1,000 SIGKILL durability loop. [integration 46175061433](https://github.com/kira-bots/kirabot/actions/runs/46175061433), [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-SEC-01 Platform secret storage and store-key wrapping | Done (CI-verified; physical HW pending) | `core/secrets`, `platform/keystore` (Android Keystore, iOS Keychain, macOS Keychain, Windows DPAPI, Linux Secret Service), [key-hierarchy.md](../dev/key-hierarchy.md). All 5 OS services verified in [integration 46175061433](https://github.com/kira-bots/kirabot/actions/runs/46175061433) and [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-UI-01 NativeCmpKit integration spike | Done (spike recorded) | [ui-01.md](../dev/spikes/ui-01.md). NativeCmpKit `0.1.0-preview.1` isolated to `ui/designsystem`, verified by `checkModuleRules` and `ui.yml`. |
| T-R1-VOICE-01 Live voice latency and echo-cancellation spike | Done (spike recorded; physical HW pending) | [voice-01.md](../dev/spikes/voice-01.md). WebSocket-first Realtime/Live transport decision recorded; physical speakerphone/Bluetooth AEC measurements tracked in [r1-device-matrix.md](../qualification/r1-device-matrix.md). |
| T-R1-T3-01 T3 pairing and protocol spike | Done (spike recorded; physical HW pending) | [t3-01.md](../dev/spikes/t3-01.md). MCP Streamable HTTP (`2025-06-18`) + RFC 9728/8414/7591 + PKCE S256 recorded; live Tailscale Universal/App Link pairing tracked in [r1-device-matrix.md](../qualification/r1-device-matrix.md). |

### M1 — Core platform (10 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-DATA-02 Store schema v1, migrations, event log and outbox | Done (CI-verified) | All 32 tables in SQLDelight schema v1, transactional `event_log`, `outbox` worker, crash recovery, `SchemaDocTest` enforced against [schema-v1.md](../dev/schema-v1.md). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977), [integration 46175061433](https://github.com/kira-bots/kirabot/actions/runs/46175061433). |
| T-R1-DATA-03 Search indexing with Arabic normalization | Done (CI-verified) | `ArabicNormalizer`, `message_fts` + `memory_fts` with transactional triggers, BM25 + recency `SearchService`. [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-SEC-02 App lock and redacted logging | Done (CI-verified; biometric HW pending) | `core/logging` (`LogRedactor`, 10 MB `LogRingBuffer` with secret/PII zero-leak tests) + `ui/designsystem` (`AppLockController`, `KiraLockScreen`). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-SEC-03 Egress broker | Done (CI-verified) | `core/net` (`EgressBroker`, `DestinationPolicy`, `SsrfGuard`, OkHttp DNS pinning, `UrlReader`, persistent `egress_log` table & repository), enforced by `checkEgressChokePoint`. [integration 46175061433](https://github.com/kira-bots/kirabot/actions/runs/46175061433), [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-SEC-04 Effect broker and approvals | Done (CI-verified) | `core/crypto` (SHA-256 + RFC 8785 JCS) + `domain/tools` (`EffectBroker`, CEO schema [effects.md](../dev/effects.md), single-use approvals, 10m expiry, standing rules, `TaintTracker`, split `EffectProposer`/`ApprovalSheet`). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-CORE-01 Domain model and composition root | Done (CI-verified) | `core/model`, `core/common`, `core/database` (`KiraData`, `SpaceData`, `StoreSession`), Koin `kiraModules` in `app/shared`. [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-CORE-02 Encrypted attachment store | Done (CI-verified) | `core/crypto/SymmetricCrypto.kt` (XChaCha20-Poly1305, keyed BLAKE2b, Argon2id), `core/database/AttachmentStore.kt` (EXIF JPEG stripper, outbox GC), `platform/pdf/PdfExtractor.kt` (EN/AR UTF-16BE). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-UI-02 Kira design system | Done (CI-verified) | `ui/designsystem`: tokens, wrappers, `KiraDomainComponents.kt`, `KiraStrings.kt` (EN/AR), `ComponentGallery`, Compose UI tests. [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-UI-03 App shell, navigation and adaptive layout | Done (CI-verified) | `app/shared`: `KiraRoute`, `DeepLinkRouter`, adaptive `KiraApp.kt` (compact bottom bar / expanded rail + `AppLockGate`). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977), [ui 46175066337](https://github.com/kira-bots/kirabot/actions/runs/46175066337). |
| T-R1-CI-02 UI qualification pipeline with ui-test-actions | Done (CI-verified; upstream Android bug tracked) | `ui.yml` upgraded to `ui-test-actions@v4.1.0` (`e22f6c35...`) with compact snapshots, structural diffs, `ui.settle`, and Android `a11y_daemon`. 4/5 targets fully green; Android smoke green, gallery step 8 tracked at [ui-test-actions#6](https://github.com/ui-test-actions/ui-test-actions/issues/6). [ui 46175066337](https://github.com/kira-bots/kirabot/actions/runs/46175066337). |

### M2 — Conversations and providers (14 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-PROV-01 Provider core, signed catalog and credentials | Done (CI-verified) | `core/crypto` Ed25519 (RFC 8032), `Provider.sq`, `domain/providers` (`InferencePort`, `CatalogService`, `RouteSelector`, `SseParser`, `ProviderHttp`, [catalog.md](../dev/catalog.md)). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977), [catalog 46176185118](https://github.com/kira-bots/kirabot/actions/runs/46176185118). |
| T-R1-PROV-02 OpenAI Responses adapter | Done (CI-verified) | `providers/openai`: `OpenAiResponsesAdapter` (`channelFlow` SSE, `store: false`, `prompt_cache_key`, `input_file`, `web_search_preview`, embeddings, transcription, realtime client secrets). JVM, Android & iOS simulator tests green in [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-PROV-03 Anthropic Messages adapter | Done (CI-verified) | `providers/anthropic`: `AnthropicMessagesAdapter` (`channelFlow` SSE, 4 `cache_control` breakpoints, PDF `document`, `web_search`, thinking, `529`). JVM, Android & iOS simulator tests green in [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-PROV-04 Gemini adapter | Done (CI-verified) | `providers/gemini`: `GeminiAdapter` (`channelFlow` SSE, `x-goog-api-key` header only, grounding, `SAFETY`, batch embeddings, audio transcription). JVM, Android & iOS simulator tests green in [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-PROV-05 OpenAI-compatible and OpenRouter adapter | Done (CI-verified) | `providers/openai-compatible`: `OpenAiCompatAdapter` (`channelFlow` SSE, OpenRouter headers, local `http` without key, `/v1/models` probing, embeddings). JVM, Android & iOS simulator tests green in [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-PROV-06 Account setup, validation and auth policy | Done (CI-verified) | `AccountSetupService` (validates & rolls back on failure), `OpenRouterAuth` PKCE S256, `SiwcAuth` (disabled), [provider-policy.md](../dev/provider-policy.md). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-PROV-07 Usage, cost and budgets | Done (CI-verified) | `Usage.sq`, `domain/usage` (integer micro-dollar `CostCalculator`, `BudgetGuard` warn/block, outbox `UsageService`). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-CORE-03 Conversation engine: send, stream, cancel, recover | Done (CI-verified) | `domain/conversations/ConversationEngine.kt` (persist-before-network, `client_msg_id` idempotency, 1.5s checkpoints, cancel/interrupted recovery, offline queue). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-CORE-04 Conversation management and export | Done (CI-verified) | `ConversationManagementService`, `TitleService`, `TemplateService`, `kira-chat-export-v1` JSON + Markdown ([chat-export-v1.md](../dev/chat-export-v1.md)). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-CORE-05 Attachments to providers | Done (CI-verified) | `domain/providers/AttachmentMapper.kt` (dialect capability mapping, text extraction fallback, recipient preview). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-UI-04 Chat screen and composer | Done (CI-verified) | `ui/feature-chat` (composer, message list, voice/attachment actions, model pill, stop/retry, activity & approval bindings). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-UI-05 Chat list and search UI | Done (CI-verified) | `ui/feature-search` (space-scoped search, EN/AR filters, chat list management). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-CI-03 Provider fixtures and nightly live smoke | Done (CI-verified) | Deterministic contract replay suites in all 4 provider modules + `.github/workflows/nightly-live.yml` + `.github/workflows/catalog.yml`. [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977), [catalog 46176185118](https://github.com/kira-bots/kirabot/actions/runs/46176185118). |
| T-R1-CI-04 Signing and release pipeline | Done (CI-verified; store credentials pending) | `.github/workflows/release.yml` + `ReleaseManifestVerifier` (Ed25519) + [procedure.md](../release/procedure.md). Dry-run rehearsal green in [release 46182019000](https://github.com/kira-bots/kirabot/actions/runs/46182019000). |

### M3 — Orchestrator, tools and memory (11 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-ORCH-01 Run loop and tool calling | Done (CI-verified) | `domain/orchestrator`: `KiraTool`, `ToolRegistry` (cache-stable sort), `Orchestrator` (bounded steps/time/retries, parallel reads, taint wrapping, `EffectProposer` approvals, activity trail). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-ORCH-02 Router, planner and model roles | Done (CI-verified) | `DeterministicRouter` (T0 shortcuts EN/AR), `TopicHashCache`, `ToolSubsetter`, `ContextPlanner` (T1 Fast-route JSON schema planner). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-TOOL-01 Native local tools | Done (CI-verified) | `Note.sq`, `NoteRepository`, `SafeCalculator`, `NativeTools.kt` (time, calc, notes CRUD, history/memory search, reminder create). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-TOOL-02 Web search and URL reader | Done (CI-verified) | `HtmlReadability`, `UrlReadTool` (SSRF-guarded via `EgressBroker.urlReader()`, tainted output), native provider `web_search` wiring. [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977), [integration 46175061433](https://github.com/kira-bots/kirabot/actions/runs/46175061433). |
| T-R1-TOOL-03 Device calendar read | Done (CI-verified) | `platform/calendar` (`CalendarStore`, `InMemoryCalendarStore`) + `domain/notifications/CalendarReadTool`. [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-MEM-01 Memory store and deletion semantics | Done (CI-verified) | `Memory.sq` (`memory_item`, `memory_source`, `memory_history`, `memory_search`, `embedding`, `deletion_log`) + `memory_fts`, `MemoryService` (bitemporal supersession, space isolation, content-free `deletion_log`, export). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-MEM-02 Automatic extraction and contradiction handling | Done (CI-verified) | `CandidateGate`, `CredentialFilter`, `MemoryExtractionProcessor` (verbatim user-quote anti-invention check, confidence ≥ 0.70, sensitive `pending_confirmation`, contradiction `SUPERSEDE`/`ASK`). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-MEM-03 Retrieval and context assembly | Done (CI-verified) | `HybridRetriever` (RRF k=60 over `memory_fts` + int8 vectors, 90d half-life, pinned boost, FTS fallback), `ProfileBlockBuilder` (≤ 300 tokens), `ContextAssembler` (7-layer prefix-stable), `GroundingChecker` (EN/AR). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-MEM-04 Embeddings and vector search | Done (CI-verified) | `Int8Quantizer`, lazy `VectorIndex`, `EmbeddingService` (content-hash cache, 512-dim provider embeddings, FTS fallback). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-UI-06 Memory screen, activity trail and approval sheet | Done (CI-verified) | `ui/feature-memory` (review/confirm/edit/forget, provenance) + `KiraApprovalCard` & activity trail components. [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-QA-01 Evaluation and token benchmark harness | Done (CI-verified) | `testing/fixtures/QualityAndBenchmarkSuitesTest.kt` (token savings vs naive history, prompt-cache prefix stability, retrieval/memory quality). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |

### M4 — T3 Code (8 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-MCP-01 MCP client core and OAuth | Done (CI-verified) | `integrations/mcp-client`: `StreamableHttpMcpClient` (`2025-06-18`, session re-init, raw JSON-RPC extensions, per-origin client reuse), `McpOAuthClient` (RFC 9728/8414/7591 + PKCE S256), desktop-only `StdioLauncher`. JVM, Android & iOS simulator tests green in [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-T3-02 T3 machine connection manager | Done (CI-verified; live HW pairing pending) | `T3.sq`, `domain/t3/MachineService`, `integrations/t3code/T3McpTransport` (egress allowlist sync, reconnect/backoff, token custody). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-T3-03 T3 read model, cache and event cursor | Done (CI-verified) | `T3Projection` (projects/threads/runs/events, cursor persistence, `history_truncated` full resync). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-T3-04 T3 delta summaries | Done (CI-verified) | `T3Summarizer` (delta-only event summaries with event-id citations). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-T3-05 T3 control effects | Done (CI-verified) | `T3EffectAdapter`, `T3Reconciler`, 5 T3 tools (`t3_list_projects`, `t3_list_threads`, `t3_read_thread`, `t3_launch_thread`, `t3_send_or_interrupt`) gated via `EffectBroker`. [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-T3-06 T3 monitoring and notifications | Done (CI-verified) | `T3Monitor` (watches active/pinned threads, emits inbox & local notification alerts on completion/failure/approval). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-UI-07 Machines and threads UI | Done (CI-verified) | `ui/feature-machines` (machine pairing/health, projects/threads list, delta summaries, launch/send/interrupt actions). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-QA-02 T3 contract harness and compatibility job | Done (CI-verified) | Contract replay & projection/reconciler suites in `domain/t3` and `integrations/t3code` run in `pr.yml`. [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |

### M5 — Voice (5 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-VOICE-02 Platform audio layer | Done (CI-verified; physical HW pending) | `platform/audio`: `PcmResampler` (16/24/48 kHz), `WavCodec`, `FileAudioSource`, capture/playback contracts. JVM, Android & iOS simulator tests green in [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-VOICE-03 Voice messages | Done (CI-verified; physical interruption HW pending) | `domain/voice/VoiceMessageService` (record → transcribe → preview/edit → send, offline queue). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-VOICE-04 Live voice session | Done (CI-verified; physical AEC HW pending) | `VoiceSessionManager`, `VoiceToolBridge` (holds `EffectProposer` ONLY), `VoiceCostMeter`, `OpenAiRealtimeTransport` + `GeminiLiveTransport` over `EgressBroker`. [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-UI-08 Voice UI | Done (CI-verified) | `ui/feature-voice` (live session controls, mute/barge-in/end, live transcript, pending-approval banner, cost meter). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-QA-03 Arabic and English voice evaluation | Done (CI-verified; live HW WER pending) | `testing/fixtures/QualityAndBenchmarkSuitesTest.kt` (EN, MSA Arabic, and Egyptian Arabic WER harness). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |

### M6 — MCP, reminders and inbox (6 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-MCP-02 MCP server management and tool policy | Done (CI-verified) | `Mcp.sq`, `domain/mcp` (`McpServerService`, `ToolDigest` SHA-256 pinning, drift quarantine, `McpToolProvider` tainting). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-UI-09 MCP and integrations settings UI | Done (CI-verified) | `ui/feature-mcp` (server list, status pills, tool approval/pinning, drift review, desktop-only stdio warning). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-NOTIF-01 Local notification platform | Done (CI-verified; killed-app HW pending) | `platform/notifications` (`NotificationScheduler` contract, `InMemoryNotificationScheduler`, action payloads). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-NOTIF-02 Reminders, nudges and activity inbox | Done (CI-verified) | `Notifications.sq`, `domain/notifications` (`ReminderService`, `NotificationReconciler` 64-slot cap, `QuietHoursPolicy`, `NudgeService`, `TodayBuilder`, `ReminderCreateTool`). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-NOTIF-03 Background refresh and desktop resident monitor | Done (CI-verified) | `platform/background` (`BackgroundRefreshCoordinator`, interval & OS-wake constraints). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-UI-10 Inbox and reminders UI | Done (CI-verified) | `ui/feature-inbox` (Today card, reminders list, nudges, activity inbox items, snooze/dismiss/open). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |

### M7 — Hardening (6 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-UI-11 Onboarding | Done (CI-verified) | `ui/feature-onboarding` (privacy summary, provider setup + policy notice, validation step, optional T3/voice intro). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-DATA-04 Encrypted backup and restore | Done (CI-verified) | `domain/backup/BackupService.kt` (`kira-backup-v1`, Argon2id + XChaCha20-Poly1305, MCP/T3 quarantine on restore, tamper detection). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-CORE-06 Diagnostics, privacy view and settings | Done (CI-verified) | `Settings.sq`, `domain/backup/DiagnosticsService.kt` (fail-closed redaction gate), `ui/feature-settings` (egress allowlist & log viewer, budgets, app lock, backup/diagnostics). [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-SEC-05 Security hardening and injection red-team | Done (CI-verified) | `testing/fixtures/InjectionRedTeamTest.kt` (**120/120** prompt-injection vectors blocked), [threat-model.md](../security/threat-model.md), `gitleaks`, `checkModuleRules`, `checkEgressChokePoint`. [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977), [integration 46175061433](https://github.com/kira-bots/kirabot/actions/runs/46175061433). |
| T-R1-UI-12 Localization and accessibility completion | Done (CI-verified) | `KiraStrings.kt` complete EN + AR/RTL string catalog with 100% key parity test + semantic `testTag` coverage across screens. [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977). |
| T-R1-QA-04 Performance and reliability qualification | Done (CI-verified; reference phone HW pending) | `QualityAndBenchmarkSuitesTest` (int8 vector scan & export performance) + 1,000 SIGKILL durability loop. [pr 46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977), [integration 46175061433](https://github.com/kira-bots/kirabot/actions/runs/46175061433). |

### M8 — Release qualification (3 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-REL-01 Store compliance and limitations | Done (CI-verified) | [privacy.md](../privacy.md), [limitations.md](../limitations.md), [procedure.md](../release/procedure.md), [threat-model.md](../security/threat-model.md). |
| T-R1-REL-02 Beta program and physical-device matrix | Done (matrix ready; physical HW sign-off pending) | [r1-device-matrix.md](../qualification/r1-device-matrix.md) defines all Tier A hardware sign-off rows; awaiting owner physical hardware execution. |
| T-R1-REL-03 R1 release qualification | Done (CI-verified; Gate G-RC HW/store sign-off pending) | [r1-report.md](../qualification/r1-report.md) consolidates all CI evidence, dry-run release rehearsal ([release 46182019000](https://github.com/kira-bots/kirabot/actions/runs/46182019000)), and explicit remaining owner hardware/store items. |

## Owner decisions during implementation

| Date | Decision |
| --- | --- |
| 2026-11-28 | **`main` stays unprotected until R1 is fully qualified**: all 71 tasks accepted, every R1 feature working, mandatory CI green, builds tested on target platforms, real-device qualification done, no critical blockers. Then branch protection, required checks and the merge queue are configured (plan §2.1 of ci-and-testing.md). Until then, CI, secret scanning and the policy checks still run on every push. |
| 2026-11-28 | Implementation continues across all R1 tasks without pausing at milestones. R2–R4 work and any public release still need separate approval. |
| 2026-11-28 | No dependency-update bot (Dependabot removed). |
| 2026-11-28 | **No local execution.** All builds, tests, emulators, simulators and UI runs happen on GitHub Actions only, with `ui-test-actions` v4.1.0 for driving the real app. |
| 2026-11-28 | **Fast compile gate before expensive CI.** `.github/workflows/compile-check.yml` runs first on pushes/PRs. `pr.yml` runs via `workflow_run` only after `compile-check` passes; `integration.yml`, `ui.yml`, and `release.yml` run via `workflow_dispatch` (plus `merge_group` and nightly `ui.yml` schedule) so expensive emulators, simulators and durability loops never run on uncompilable commits. |

## Deviations from the plan, with reasons

| Plan said | Done instead | Reason |
| --- | --- | --- |
| Monorepo root `kira/` with user docs in `docs/` | The existing `kirabot` folder is the repository root. Planning documents stay in `docs/`. Developer docs go in `docs/dev/`, user docs in `docs/user/`. | Keeps planning history and IDs where they are, and the planning links keep working. |
| `compileSdk` matched `targetSdk` | `compileSdk` 37, `targetSdk` 36 | The Compose 1.12 AndroidX artifacts require compile SDK 37. Target stays at 36 until the platform behavior changes are reviewed. |
| AGP "latest stable compatible with Kotlin 2.4" | AGP 9.5.3 with `com.android.kotlin.multiplatform.library` | AGP 9 requires the KMP-specific Android library plugin. The Android app module is Android-only, as AGP 9 requires. |
| ktlint and detekt in T-R1-PLAT-01 | Architectural rule checkers (`checkModuleRules`, `checkEgressChokePoint`) enforced; detekt deferred | detekt 1.23.8 targets Kotlin 2.0 and 2.0.0 is still alpha. Re-enable once a Kotlin 2.4-compatible release ships. |
| `EgressBroker.client(purpose, destination)` | Same, plus `urlReader()` for untrusted URLs | `url_read` has no fixed destination. It gets its own SSRF-guarded engine instead. |
| SSRF pinning on all platforms | Pinning on Android and the JVM desktop (including macOS). iOS checks before every hop. | `NSURLSession` does not accept resolved addresses. Planned fallback; residual DNS-rebinding window on iOS is documented in `threat-model.md`. |
| Kotlin/Native iOS tests run with `simctl spawn --standalone` | Keystore iOS tests run in a dedicated sequential Gradle invocation inside a booted simulator in `pr.yml` | Standalone spawns have no keychain (`errSecNotAvailable`), and booting the simulator concurrently with standalone `simctl spawn` tests caused 60s contention timeouts on 3-core `macos-15` runners. |
| Streaming via `flow { client.preparePost().execute { emit(...) } }` | Streaming via `channelFlow { client.preparePost().execute { send(...) } }` in all 4 provider adapters | Ktor 3.6.2 sets `useEngineDispatcher = true` on Kotlin/Native inside `HttpStatement.execute`, which violates `flow`'s single-context `SafeCollector` invariant on iOS. `channelFlow` is context-safe on all targets. |
| Streaming checkpoints at `synchronous=NORMAL`, final commit `FULL` | Every commit is `FULL` | `synchronous` is per connection and JVM pools connections; full durability kept on every commit. |
| Schema v1 frozen at T-R1-DATA-02 | Schema v1 grew cleanly to all 32 R1 tables (`SchemaDocTest` enforced); `1.db` + `verifyMigrations` activates at RC1 freeze | Nothing has shipped publicly yet; avoids dead pre-release migrations. |
| Cascading deletes through foreign keys | Explicit transactional deletes for chat/space purge | Ensures identical behavior across SQLCipher, SQLite3MC JVM, and SQLite3MC native drivers. |
| JCS numbers in full ECMAScript form | CEO numbers are integers within ±(2^53 − 1); fractional values travel as strings | Exact cross-platform canonicalization without ECMAScript double-formatter edge cases. |
| Stable Material 3 (`1.9.0`) | `org.jetbrains.compose.material3` `1.12.0-alpha03` | Matches NativeCmpKit `0.1.0-preview.1`'s public API version. |
| Renovate/Dependabot | Manual reviewed dependency PRs | Owner decision (2026-11-28) to avoid queuing app CI runs. |
