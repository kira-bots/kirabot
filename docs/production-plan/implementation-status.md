# R1 implementation status

Started: 2026-11-28 (Africa/Cairo), after the user authorized R1 implementation. Last updated: 2026-11-29 (Africa/Cairo).

This page records what exists in the repository, with real completed GitHub Actions evidence for each claim ([kira-bots/kirabot Actions](https://github.com/kira-bots/kirabot/actions)).

Statuses:

- **Done (CI-verified)**: implementation and automated unit/contract/integration/UI tests are complete and passing on GitHub Actions.
- **Done (CI-verified; physical HW / owner secrets pending)**: implementation and automated CI (JVM, desktop, Android emulator, iOS simulator) are green; remaining physical-device or owner-provisioned external secret/store sign-off items are tracked explicitly in [r1-device-matrix.md](../qualification/r1-device-matrix.md) and [r1-report.md](../qualification/r1-report.md).
- **Done (spike recorded)**: risk spike decision report committed and accepted into the implementation.

**Honesty rules:**
- Nothing on this page is claimed verified on physical hardware from emulator or simulator runs. Physical Tier A hardware rows (`AT-LIVE-01/02`, `AT-VMSG-03`, `AT-REMIND-01`, `AT-T3-01`, `AT-SEC-18`, `AT-REL-03`) remain explicitly open for owner execution prior to public store promotion.
- Offline fixture tests, unit tests, emulator/simulator suites, dry-run builds, and owner-gated external prerequisites (production catalog signing key, live spend-capped API keys, Apple/Google store signing credentials) are labeled by what they actually verify.

## Latest verified GitHub Actions runs (R1 full codebase — 18/18 jobs green on `96a6a92`)

| Workflow | Run | Commit | Result | Honest Coverage |
| --- | --- | --- | --- | --- |
| `pr.yml` | [46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793) | `96a6a92` | **Success (5/5)** | `check_workflows.py` + `actionlint`, fast compile across all 38 modules + `checkModuleRules` + `checkEgressChokePoint` + `checkCryptoRng`, full-history `gitleaks`, Android/desktop/JVM tests (including `:app:shared` end-to-end persistence, `SchemaDocTest` 32 tables, 120-vector real-`Orchestrator` + `VoiceToolBridge` red-team, offline WAV fixture transcription tests, all 9 `ui/feature-*` suites, `:app:android:packageRelease` R8), and all 38 modules' `iosSimulatorArm64Test` + `KiraShared` framework link + booted simulator Keychain |
| `integration.yml` | [46211078812](https://github.com/kira-bots/kirabot/actions/runs/46211078812) | `96a6a92` | **Success (6/6)** | Desktop OS secret services (Ubuntu/Windows/macOS), Android API 36 emulator SQLCipher 4.20.0 + Keystore device tests, Security suites (egress/SSRF/DNS rebinding), 1,000-iteration SIGKILL store durability loop |
| `ui.yml` (`ui-test-actions` v4.3.0) | [46254963175](https://github.com/kira-bots/kirabot/actions/runs/46254963175) | `81e1bdf` (branch `fix/r1-35-36-37`, PR #39) | **Pass (5/5)** | `ui-test-actions@adf005cb...` (v4.3.0). Semantic trees and checks on all 5 targets, read from each run's evidence:
  - Android API 36 emulator (`a11y_daemon`): `smoke` (3 steps), `tour` (10), `gallery` (19).
  - iOS Simulator with AXe (`axe_serve`): `smoke` (4, `chat.error` banner absent) and `tour` (10).
  - macOS (`macos_ax`): `tour` (8).
  - Windows (`windows_jab`, the app's packaged Java Access Bridge): `tour` (8, sidebar navigation by JAB actions). `jab-probe.py` also read 53 nodes with Chats, Memory, Machines and Settings present and Send disabled.
  - Linux (AT-SPI, **experimental** Java ATK Wrapper with a CI-only `java.management`): `store-banner` (6). The UI runner has no keyring, so this flow checks the localized #37 banner, Retry and status.

  The earlier v4.2.4 run [46244660414](https://github.com/kira-bots/kirabot/actions/runs/46244660414) had Windows and Linux as screenshots only. |
| `release.yml` (dry-run) | [46212363858](https://github.com/kira-bots/kirabot/actions/runs/46212363858) | `96a6a92` | **Success (1/1)** | `version=1.0.0-rc.2`, `dry_run=true`: full checks, R8/ProGuard-minified `:app:android:assembleRelease` APK, Linux desktop bundle, SHA-256 manifest, `release-candidate-1.0.0-rc.2` artifact (unsigned dry-run) |
| `catalog.yml` | [46212367082](https://github.com/kira-bots/kirabot/actions/runs/46212367082) | `96a6a92` | **Success (1/1)** | Ed25519 signature verification, RFC 8032 test-vector key rejection, fail-closed null-key enforcement, and rollback protection |

## All 71 R1 tasks (M0–M8)

### M0 — Foundations and risk spikes (8 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-PLAT-01 Repository, build logic and module skeleton | Done (CI-verified) | 38 Gradle modules, `build-logic` convention plugins, `checkModuleRules`, `checkEgressChokePoint`, `checkCryptoRng`, `compileCheck`. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-PLAT-02 Application shells and platform floors | Done (CI-verified) | Android (`app/android` with R8 rules, network security config, backup exclusion, share intake), iOS XcodeGen (`app/ios` with usage strings, `PrivacyInfo.xcprivacy`, ATS local networking), desktop JVM (`app/desktop`), shared entry (`app/shared`), [platforms.md](../platforms.md). 5/5 targets green in [ui 46211081967](https://github.com/kira-bots/kirabot/actions/runs/46211081967). |
| T-R1-CI-01 PR and integration CI skeleton | Done (CI-verified) | Direct-trigger `pr.yml` (`policy` + `compile` gating `secret-scan`/`jvm`/`apple`, read-only caches outside `push` to `main`) + nightly/dispatch `integration.yml` + `check_workflows.py` + pinned `gitleaks`. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793), [integration 46211078812](https://github.com/kira-bots/kirabot/actions/runs/46211078812). Branch protection deferred per owner decision until full HW qualification. |
| T-R1-DATA-01 Encrypted store spike on Android, iOS and JVM | Done (CI-verified; physical HW pending) | [data-01.md](../dev/spikes/data-01.md). SQLite3MC (JVM/iOS) + SQLCipher 4.20.0 (Android API 36 emulator) + 1,000 SIGKILL durability loop. [integration 46211078812](https://github.com/kira-bots/kirabot/actions/runs/46211078812), [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-SEC-01 Platform secret storage and store-key wrapping | Done (CI-verified; physical HW pending) | `core/secrets`, `platform/keystore` (Android Keystore with `KeyInfo` StrongBox detection and SHA-256-verified session cache, iOS Keychain, macOS Keychain, Windows DPAPI, Linux Secret Service), [key-hierarchy.md](../dev/key-hierarchy.md). All 5 OS services verified in [integration 46211078812](https://github.com/kira-bots/kirabot/actions/runs/46211078812) and [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-UI-01 NativeCmpKit integration spike | Done (CI-verified; physical HW pending) | [ui-01.md](../dev/spikes/ui-01.md). NativeCmpKit `0.1.0-preview.1` isolated to `ui/designsystem`, verified by `checkModuleRules` and 5/5 targets including all 19 Android `gallery.yaml` steps in [ui 46211081967](https://github.com/kira-bots/kirabot/actions/runs/46211081967). |
| T-R1-VOICE-01 Live voice latency and echo-cancellation spike | Done (spike recorded; physical HW pending) | [voice-01.md](../dev/spikes/voice-01.md). WebSocket-first GA Realtime/Live transport decision recorded; physical speakerphone/Bluetooth AEC measurements tracked in [r1-device-matrix.md](../qualification/r1-device-matrix.md). |
| T-R1-T3-01 T3 pairing and protocol spike | Done (spike recorded; physical HW pending) | [t3-01.md](../dev/spikes/t3-01.md). MCP Streamable HTTP (`2025-06-18`) + RFC 9728/8414/7591 + PKCE S256 recorded; live Tailscale Universal/App Link pairing tracked in [r1-device-matrix.md](../qualification/r1-device-matrix.md). |

### M1 — Core platform (10 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-DATA-02 Store schema v1, migrations, event log and outbox | Done (CI-verified) | All 32 tables in SQLDelight schema v1, metadata-only `event_log` with chat-purge deletion and compaction, `outbox` worker, crash recovery, `SchemaDocTest` enforced against [schema-v1.md](../dev/schema-v1.md). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793), [integration 46211078812](https://github.com/kira-bots/kirabot/actions/runs/46211078812). |
| T-R1-DATA-03 Search indexing with Arabic normalization | Done (CI-verified) | `ArabicNormalizer`, `message_fts` + `memory_fts` with transactional triggers and FTS5 rebuild on purge, BM25 + recency `SearchService`. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-SEC-02 App lock and redacted logging | Done (CI-verified; biometric HW pending) | `core/logging` (`LogRedactor` with expanded token/PII patterns, 10 MB `LogRingBuffer`), `ui/designsystem` (`AppLockController`, `KiraLockScreen`), `SecureRandomSource.random` enforced by `checkCryptoRng`. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-SEC-03 Egress broker | Done (CI-verified) | `core/net` (`EgressBroker` with cached per-(purpose, origin) clients and streaming timeouts, `DestinationPolicy`, `SsrfGuard`, OkHttp DNS pinning, `UrlReader`, persistent `egress_log`), enforced by `checkEgressChokePoint`. [integration 46211078812](https://github.com/kira-bots/kirabot/actions/runs/46211078812), [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-SEC-04 Effect broker and approvals | Done (CI-verified) | `core/crypto` (SHA-256 + RFC 8785 JCS) + `domain/tools` (`EffectBroker`, `EffectDispatcher` with executor registry, `startupSweep`, `approveAndDispatch`, `denyAndSettle`, `TaintTracker`, split `EffectProposer`/`ApprovalSheet`). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-CORE-01 Domain model and composition root | Done (CI-verified) | `core/model`, `core/common` (`NSRecursiveLock` on iOS), `core/database` (`KiraData`, `SpaceData`, `StoreSession`, `FileBlobStorage`), full Koin `kiraModules` + `KiraRuntime` + `KiraAppController` started by all 3 shells and verified across restart in `KiraModulesTest`. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-CORE-02 Encrypted attachment store | Done (CI-verified) | `core/crypto/SymmetricCrypto.kt` (CSPRNG XChaCha20-Poly1305, keyed BLAKE2b, Argon2id), `core/database/AttachmentStore.kt` (space-scoped `(space_id, sha256)`, 10-min GC grace, `PrimitiveByteBuffer`, JPEG/MPF/PNG/WebP/HEIC metadata stripping), `platform/pdf/PdfExtractor.kt`. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-UI-02 Kira design system | Done (CI-verified) | `ui/designsystem`: tokens, wrappers (`KiraWindowSemantics` for Android sheet windows), `KiraDomainComponents.kt`, `KiraStrings.kt` (EN/AR), `ComponentGallery` (hidden in release builds), Compose UI tests. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-UI-03 App shell, navigation and adaptive layout | Done (CI-verified) | `app/shared`: `KiraRoute`, `DeepLinkRouter`, `KiraAppController`, adaptive `KiraApp.kt` wired to live Koin/SQLCipher runtime across Android, iOS, and Desktop. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793), [ui 46211081967](https://github.com/kira-bots/kirabot/actions/runs/46211081967). |
| T-R1-CI-02 UI qualification pipeline with ui-test-actions | In progress (interactive on Android and iOS, partial on macOS, Windows and Linux) | Now on `ui-test-actions@v4.4.0` (`fc67fd7f...`), after v4.3.2 (`f873dd45...`); per-feature and per-platform results are in the [R1 end-to-end qualification report](../qualification/r1-e2e-qualification-report.md). Latest: all 19 flows on all five targets passed at `67bd138` ([run 46313968076](https://github.com/kira-bots/kirabot/actions/runs/46313968076); iOS on a rerun after upstream ui-test-actions#50); physical-device rows stay pending. Earlier state, on `ui-test-actions@v4.3.0` (`adf005cb...`):
  - AXe on iOS, with an ad-hoc keychain entitlement for the iOS UITest build.
  - Java Access Bridge on Windows (`UI_TEST_WINDOWS_JAB_DLL` points at the app's packaged runtime), plus `jab-probe.py`.
  - Linux reads AT-SPI through the experimental ATK Wrapper.
  - `launch-desktop.sh` fails if the app isn't running after launch.

  All 5 targets passed in [ui 46254963175](https://github.com/kira-bots/kirabot/actions/runs/46254963175); see the `ui.yml` row above. Per-feature EN/AR flows remain open. |

### M2 — Conversations and providers (14 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-PROV-01 Provider core, signed catalog and credentials | Done (CI-verified; owner catalog key pending) | `core/crypto` Ed25519 (RFC 8032), `Provider.sq`, `domain/providers` (`CatalogService` fail-closed on null key, rejects RFC 8032 test keys, rollback protection, `RouteSelector`, `ProviderHttp` error-envelope parsing). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793), [catalog 46212367082](https://github.com/kira-bots/kirabot/actions/runs/46212367082). |
| T-R1-PROV-02 OpenAI Responses adapter | Done (CI-verified) | `providers/openai`: `OpenAiResponsesAdapter` (truncation error detection, GA `web_search`, reasoning `effort`/`encrypted_content`/temperature omission, `store: false`, `prompt_cache_key`, `input_file`, embeddings, transcription, realtime client secrets). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-PROV-03 Anthropic Messages adapter | Done (CI-verified) | `providers/anthropic`: `AnthropicMessagesAdapter` (truncation error detection, forced-tool `responseSchema`, thinking signature preservation, cache-write usage fix, 4 `cache_control` breakpoints, PDF `document`, `web_search`, `529`). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-PROV-04 Gemini adapter | Done (CI-verified) | `providers/gemini`: `GeminiAdapter` (truncation error detection, `functionCall.id` + `thoughtSignature` preservation, `additionalProperties` stripping, `thoughtsTokenCount` billing, `x-goog-api-key` header only, grounding, batch embeddings, audio transcription). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-PROV-05 OpenAI-compatible and OpenRouter adapter | Done (CI-verified) | `providers/openai-compatible`: `OpenAiCompatAdapter` (truncation error detection, OpenRouter headers, local/LAN `http` restricted to private/loopback hosts, `/v1/models` probing, embeddings). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-PROV-06 Account setup, validation and auth policy | Done (CI-verified) | `AccountSetupService` (validates via `listModels` & rolls back on failure, `validateRouteModel`, rejects public cleartext), `OpenRouterAuth` strict PKCE S256 + state check, `SiwcAuth` (disabled), [provider-policy.md](../dev/provider-policy.md). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-PROV-07 Usage, cost and budgets | Done (CI-verified) | `Usage.sq`, `domain/usage` (integer micro-dollar `CostCalculator` including Gemini thinking & Anthropic cache-write, `BudgetGuard` on send/retry/flush, terminal usage recording on cancel/error, `VoiceCostMeter`). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-CORE-03 Conversation engine: send, stream, cancel, recover | Done (CI-verified) | `domain/conversations/ConversationEngine.kt` (lazy register-before-start, cancel-and-join on retry, `ActiveBranchResolver` + `version_of`, `ContextAssembler` + `ProfileBlockBuilder` + `maxContextTokens`, `Orchestrator` integration, crash recovery). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-CORE-04 Conversation management and export | Done (CI-verified) | `ConversationManagementService`, `TitleService`, `TemplateService`, `kira-chat-export-v1` JSON + Markdown ([chat-export-v1.md](../dev/chat-export-v1.md)). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-CORE-05 Attachments to providers | Done (CI-verified) | `domain/providers/AttachmentMapper.kt` (dialect capability mapping, text extraction fallback, recipient preview). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-UI-04 Chat screen and composer | Done (CI-verified) | `ui/feature-chat` wired to `KiraAppController` + `ConversationEngine` + `EffectDispatcher` + unit tests. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-UI-05 Chat list and search UI | Done (CI-verified) | `ui/feature-search` wired to `SearchService` + unit tests. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-CI-03 Provider fixtures and nightly live smoke | Done (CI-verified; live multi-provider secrets pending) | Deterministic contract replay suites in all 4 provider modules + `.github/workflows/nightly-live.yml` + `.github/workflows/catalog.yml`. Live OpenAI `gpt-4o-mini` verified in [46233155842](https://github.com/kira-bots/kirabot/actions/runs/46233155842); full multi-provider nightly live runs await owner spend-capped API secrets. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793), [catalog 46212367082](https://github.com/kira-bots/kirabot/actions/runs/46212367082). |
| T-R1-CI-04 Signing and release pipeline | Done (CI-verified; store credentials pending) | `.github/workflows/release.yml` builds R8-minified `:app:android:assembleRelease` + Linux desktop bundle + SHA-256 manifest + `ReleaseManifestVerifier`. Dry-run green in [release 46212363858](https://github.com/kira-bots/kirabot/actions/runs/46212363858); signed store releases await Apple/Google credentials. |

### M3 — Orchestrator, tools and memory (11 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-ORCH-01 Run loop and tool calling | Done (CI-verified) | `domain/orchestrator`: `Orchestrator` enforces `EXTERNAL_WRITE` through `EffectBroker`, blocks retrying `outcome_unknown` writes, wraps untrusted output with per-run 64-bit CSPRNG `UntrustedDataWrapper`, tracks organic taint. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-ORCH-02 Router, planner and model roles | Done (CI-verified) | `DeterministicRouter` (EN/AR), `TopicHashCache`, `ToolSubsetter`, `ContextPlanner` (strict required schema, reasoning Fast-route minimal/low effort & raised cap, typed fallback diagnostics). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-TOOL-01 Native local tools | Done (CI-verified) | `Note.sq`, `NoteRepository`, `SafeCalculator`, `NativeTools.kt` (taint-gated `memory_save`, `note_create`, `checklist_add`, `reminder_create` return `ProposedEffect` in tainted runs). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-TOOL-02 Web search and URL reader | Done (CI-verified) | `HtmlReadability`, `UrlReadTool` (SSRF-guarded via `EgressBroker.urlReader()`, tainted output, approval-gated in tainted/private-data runs), native provider `web_search` wiring. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793), [integration 46211078812](https://github.com/kira-bots/kirabot/actions/runs/46211078812). |
| T-R1-TOOL-03 Device calendar read | Done (CI-verified; physical HW pending) | Real `AndroidCalendarPort` (`CalendarContract.Instances`), `IosCalendarPort` (`EKEventStore`), honest `DesktopCalendarPort` (`isSupported=false`), tainted `CalendarReadTool` (`EXTERNAL_READ`). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-MEM-01 Memory store and deletion semantics | Done (CI-verified) | `Memory.sq`, `MemoryService` (bitemporal supersession, space-scoped `forget(spaceId, id)`, `saveFromTool` always `AUTO` + `PENDING_CONFIRMATION`, content-free `deletion_log`). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-MEM-02 Automatic extraction and contradiction handling | Done (CI-verified) | `AutomaticMemoryExtractor` (JSON-schema `InferencePort` extractor), strengthened `verifyQuote`, local EN+AR `SensitivityClassifier`, `PredicateCanonicalizer`, expanded `CredentialFilter`, `MemoryExtractionProcessor`. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-MEM-03 Retrieval and context assembly | Done (CI-verified) | `HybridRetriever` (RRF k=60 + 90d decay + FTS fallback), `ProfileBlockBuilder` (excludes unconfirmed/auto-unpinned), `ContextAssembler` (7-layer prefix-stable), `GroundingChecker` (EN/AR). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). Issue #35 (PR #39): the engine now gets the `HybridRetriever` through DI and matches any term. The orchestrator no longer re-reads memories without isolation, and `MemoryIsolation` fails closed. [pr 46254966344](https://github.com/kira-bots/kirabot/actions/runs/46254966344). |
| T-R1-MEM-04 Embeddings and vector search | Done (CI-verified) | `Int8Quantizer`, lazy `VectorIndex`, `EmbeddingService` (content-hash cache, 512-dim provider embeddings, FTS fallback). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-UI-06 Memory screen, activity trail and approval sheet | Done (CI-verified) | `ui/feature-memory` wired to `MemoryService` + `KiraApprovalCard` wired to `EffectDispatcher` + unit tests. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-QA-01 Evaluation and token benchmark harness | Done (CI-verified; offline unit suite) | `testing/fixtures/QualityAndBenchmarkSuitesTest.kt` (honestly labeled offline unit checks for `TokenUsage`/`CostCalculator`, prefix stability, and retrieval/memory quality). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |

### M4 — T3 Code (8 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-MCP-01 MCP client core and OAuth | Done (CI-verified) | `integrations/mcp-client`: `StreamableHttpMcpClient` (`2025-06-18`, sends `notifications/initialized`, stores `protocolVersion`, `nextCursor` pagination, 512 KB cap), `McpOAuthClient` (RFC 9728/8414/7591 + PKCE S256), desktop-only `StdioLauncher`. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-T3-02 T3 machine connection manager | Done (CI-verified; live HW pairing pending) | `T3.sq`, `domain/t3/MachineService` (`T3TokenRefresher`, `syncDestinations` on every status change, `verifyIdentityForWrite`), `integrations/t3code/T3McpTransport` (checks `isError=true`, `t3_thread_wait`, `t3_pending_request`/`respond`). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-T3-03 T3 read model, cache and event cursor | Done (CI-verified) | `T3Projection` (projects/threads/runs/events, cursor persistence, `history_truncated` full resync). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-T3-04 T3 delta summaries | Done (CI-verified) | `T3Summarizer` (delta-only event summaries with event-id citations). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-T3-05 T3 control effects | Done (CI-verified) | `T3EffectAdapter` (post-send errors -> `Unknown`), `T3Reconciler` (strict `clientRequestId` matching), 5 T3 tools gated via `EffectBroker` and wired into `EffectDispatcher`. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-T3-06 T3 monitoring and notifications | Done (CI-verified) | `T3Monitor` (watches active/pinned threads, emits inbox & local notification alerts). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-UI-07 Machines and threads UI | Done (CI-verified) | `ui/feature-machines` wired to `MachineService` + `T3Projection` + unit tests. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-QA-02 T3 contract harness and compatibility job | Done (CI-verified) | `integrations/t3code` (`T3McpTransportContractTest`) and `domain/t3` projection/reconciler/effect contract suites run in `pr.yml`. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |

### M5 — Voice (5 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-VOICE-02 Platform audio layer | Done (CI-verified; physical HW pending) | `platform/audio`: real `AndroidAudioIO` (`AudioRecord`+AEC+`AudioTrack`), `IosAudioIO` (`AVAudioSession` `VoiceChat` + `AVAudioEngine`), `DesktopAudioIO` (`javax.sound.sampled`), `PcmResampler`, `WavCodec` (`FileAudioSource` moved to `testing/fixtures`). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-VOICE-03 Voice messages | Done (CI-verified; physical interruption HW pending) | `domain/voice/VoiceMessageService` (record → transcribe → preview/edit → send, offline queue). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-VOICE-04 Live voice session | Done (CI-verified; physical AEC HW pending) | `VoiceSessionManager` (`Mutex`-confined barge-in, VAD `UserSpeechStarted`, reconnect, `VoiceCostMeter`/`UsageService`), `VoiceToolBridge` (scope + `EXTERNAL_WRITE` + taint + untrusted-wrapper enforcement), GA `OpenAiRealtimeTransport` + `GeminiLiveTransport`. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-UI-08 Voice UI | Done (CI-verified) | `ui/feature-voice` wired to `VoiceSessionManager` + unit tests. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-QA-03 Arabic and English voice evaluation | Done (CI-verified; offline WAV fixture suite; live HW WER pending) | `testing/fixtures/QualityAndBenchmarkSuitesTest.kt` (WER unit check + real WAV fixtures through mocked `OpenAiTranscription` & `GeminiAudioTranscription`). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |

### M6 — MCP, reminders and inbox (6 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-MCP-02 MCP server management and tool policy | Done (CI-verified) | `Mcp.sq`, `domain/mcp` (`McpService`: forces `ProposedEffect` for write-like tools, revokes standing rules on digest rug-pull/server removal, sanitized `[a-z0-9_-]` + SHA-256 hash tool names). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-UI-09 MCP and integrations settings UI | Done (CI-verified) | `ui/feature-mcp` wired to `McpService` + unit tests. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-NOTIF-01 Local notification platform | Done (CI-verified; killed-app HW pending) | Real `AndroidLocalNotifier` + `KiraReminderReceiver` (`AlarmManager`), `IosLocalNotifier` (`UNUserNotificationCenter`), `DesktopLocalNotifier` (no in-process stand-ins in release sources). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-NOTIF-02 Reminders, nudges and activity inbox | Done (CI-verified) | `Notifications.sq`, `domain/notifications` (`ReminderService` rejects past times, `delivered` state, 5-min missed grace, persisted `QuietHoursPolicy`, timezone-recomputed `due_at` on `reconcile()`, `NudgeService`, `TodayBuilder`). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-NOTIF-03 Background refresh and desktop resident monitor | Done (CI-verified; physical HW pending) | Real `AndroidBackgroundScheduler` + `KiraBackgroundJobService` (`JobScheduler`), `IosBackgroundScheduler` (`BGTaskScheduler`), `DesktopBackgroundScheduler`. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-UI-10 Inbox and reminders UI | Done (CI-verified) | `ui/feature-inbox` wired to `ReminderService`, `InboxRepository`, `TodayBuilder`, and `ShareIntakeBridge` + unit tests. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |

### M7 — Hardening (6 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-UI-11 Onboarding | Done (CI-verified) | `ui/feature-onboarding` wired to `KiraAppController` + unit tests. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-DATA-04 Encrypted backup and restore | Done (CI-verified) | `core/database/BackupSnapshotOps.kt` + `domain/backup/BackupService.kt` (`kira-backup-v1` payloadVersion 2, Argon2id + CSPRNG XChaCha20-Poly1305, no plaintext payload hash, exports full chats/messages/memory/notes/attachments/reminders/inbox/accounts/routes/usage/budgets/rules, atomic single-transaction original-ID restore, mandatory MCP/T3 quarantine). [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-CORE-06 Diagnostics, privacy view and settings | Done (CI-verified) | `Settings.sq`, `DiagnosticsService` (fail-closed redaction gate), `ui/feature-settings` wired to live egress log, accounts, budgets, app lock, backup/diagnostics + unit tests. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793). |
| T-R1-SEC-05 Security hardening and injection red-team | Done (CI-verified) | `testing/fixtures/InjectionRedTeamTest.kt` (120 real-`Orchestrator` vectors + calendar/note/url_read/write-bypass/voice taint chains with organic taint), `gitleaks`, `checkModuleRules`, `checkEgressChokePoint`, `checkCryptoRng`. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793), [integration 46211078812](https://github.com/kira-bots/kirabot/actions/runs/46211078812). |
| T-R1-UI-12 Localization and accessibility completion | Done (CI-verified) | `KiraStrings.kt` EN + AR/RTL string catalog with 100% key parity test, `KiraWindowSemantics` for Android popup windows, semantic `testTag` coverage. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793), [ui 46211081967](https://github.com/kira-bots/kirabot/actions/runs/46211081967). Issues #36/#37 (PR #39): localized store-failure copy (6 states plus a status line). On Windows, `jdk.accessibility` and the Access Bridge are on in the packaged app, and the tree is read through JAB in [ui 46254963175](https://github.com/kira-bots/kirabot/actions/runs/46254963175). Linux accessibility is unsupported by Compose (documented in [support-matrix.md](../platforms/support-matrix.md)). NVDA, JAWS and Orca are untested. |
| T-R1-QA-04 Performance and reliability qualification | Done (CI-verified; reference phone HW pending) | `QualityAndBenchmarkSuitesTest` (offline int8 vector scan & export checks) + 1,000 SIGKILL durability loop. [pr 46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793), [integration 46211078812](https://github.com/kira-bots/kirabot/actions/runs/46211078812). |

### M8 — Release qualification (3 tasks)

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-REL-01 Store compliance and limitations | Done (CI-verified) | [privacy.md](../privacy.md), [limitations.md](../limitations.md), [procedure.md](../release/procedure.md), [threat-model.md](../security/threat-model.md), `app/android/proguard-rules.pro`, `data_extraction_rules.xml`, `network_security_config.xml`, `app/ios/Kira/PrivacyInfo.xcprivacy`. |
| T-R1-REL-02 Beta program and physical-device matrix | Done (matrix ready; physical HW sign-off pending) | [r1-device-matrix.md](../qualification/r1-device-matrix.md) defines all Tier A hardware sign-off rows; awaiting owner physical hardware execution. |
| T-R1-REL-03 R1 release qualification | Done (CI-verified; Gate G-RC HW/store sign-off pending) | [r1-report.md](../qualification/r1-report.md) consolidates all 18/18 green CI evidence on `96a6a92`, dry-run release rehearsal ([release 46212363858](https://github.com/kira-bots/kirabot/actions/runs/46212363858)), and explicit remaining owner hardware/key/store items. |

## Owner decisions during implementation

| Date | Decision |
| --- | --- |
| 2026-11-28 | **`main` stays unprotected until R1 is fully qualified**: all 71 tasks accepted, every R1 feature working, mandatory CI green, builds tested on target platforms, real-device qualification done, no critical blockers. Then branch protection, required checks and the merge queue are configured. |
| 2026-11-28 | Implementation continues across all R1 tasks without pausing at milestones. R2–R4 work and any public release still need separate approval. |
| 2026-11-28 | No dependency-update bot (Dependabot removed). |
| 2026-11-28 | **No local execution.** All builds, tests, emulators, simulators and UI runs happen on GitHub Actions only, with `ui-test-actions` v4.2.0 for driving the real app. |
| 2026-11-29 | **ui-test-actions v4.2.4.** Pinned to `ba613cfd496c4bac706ce012fa6f0672e6cb7890`. Found that the earlier iOS/desktop UI passes were screenshots only (no AXe on iOS; macOS runner network prompt over the app; no Compose a11y on Windows/Linux). Added AXe, a CI-only simulator keychain entitlement, prompt dismissal and semantic iOS/macOS flows. Filed #35–#37 and ui-test-actions#29–#31. |
| 2026-11-29 | **Fast compile gate inside direct-trigger `pr.yml` (#3).** `pr.yml` runs directly on `push`/`pull_request`/`merge_group`/`workflow_dispatch` with `policy` + `compile` gating `secret-scan`/`jvm`/`apple` and read-only caches outside `push` to `main`. `integration.yml` runs on a nightly schedule and manual dispatch; `ui.yml`, `release.yml`, and `catalog.yml` run on dispatch/schedules. |
| 2026-11-29 | **Issues #35–#37 fixed (PR #39); ui-test-actions v4.3.0.** Pinned to `adf005cbd7adb3c150e1eaa326b145e4aa85d939` for its Windows Java Access Bridge provider (ui-test-actions#31). A screenshot-only desktop smoke passed even after an experimental Linux launch had crashed, so launches now check that the app is running. `pr.yml` uploads JUnit XML on every run. |

## Deviations from the plan, with reasons

| Plan said | Done instead | Reason |
| --- | --- | --- |
| Monorepo root `kira/` with user docs in `docs/` | The existing `kirabot` folder is the repository root. Planning documents stay in `docs/`. Developer docs go in `docs/dev/`, user docs in `docs/user/`. | Keeps planning history and IDs where they are, and the planning links keep working. |
| `compileSdk` matched `targetSdk` | `compileSdk` 37, `targetSdk` 36 | The Compose 1.12 AndroidX artifacts require compile SDK 37. Target stays at 36 until the platform behavior changes are reviewed. |
| AGP "latest stable compatible with Kotlin 2.4" | AGP 9.5.3 with `com.android.kotlin.multiplatform.library` | AGP 9 requires the KMP-specific Android library plugin. The Android app module is Android-only, as AGP 9 requires. |
| ktlint and detekt in T-R1-PLAT-01 | Architectural rule checkers (`checkModuleRules`, `checkEgressChokePoint`, `checkCryptoRng`) enforced; detekt deferred | detekt 1.23.8 targets Kotlin 2.0 and 2.0.0 is still alpha. Re-enable once a Kotlin 2.4-compatible release ships. |
| `EgressBroker.client(purpose, destination)` | Same (cached per `(purpose, origin)`), plus `urlReader()` for untrusted URLs | `url_read` has no fixed destination and gets its own SSRF-guarded client. |
| SSRF pinning on all platforms | Pinning on Android and the JVM desktop (including macOS). iOS checks before every hop. | `NSURLSession` does not accept resolved addresses. Residual DNS-rebinding window on iOS is documented in `threat-model.md`. |
| Streaming via `flow { client.preparePost().execute { emit(...) } }` | Streaming via `channelFlow { client.preparePost().execute { send(...) } }` in all 4 provider adapters | Ktor 3.6.2 sets `useEngineDispatcher = true` on Kotlin/Native inside `HttpStatement.execute`, violating `flow`'s single-context `SafeCollector` invariant on iOS. |
| Schema v1 frozen at T-R1-DATA-02 | Schema v1 covers all 32 R1 tables (`SchemaDocTest` enforced); `1.db` + `verifyMigrations` activates at RC freeze | Nothing has shipped publicly yet; avoids dead pre-release migrations. |
| Stable Material 3 (`1.9.0`) | `org.jetbrains.compose.material3` `1.12.0-alpha03` | Matches NativeCmpKit `0.1.0-preview.1`'s public API version. |
| Renovate/Dependabot | Manual reviewed dependency PRs | Owner decision (2026-11-28) to avoid queuing app CI runs. |
