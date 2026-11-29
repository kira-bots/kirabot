# Kira Bot R1 — Release Qualification Report (T-R1-REL-03)

- **Scope:** Release 1 (all 71 planned tasks across milestones M0–M8, 38 Gradle modules, 32 SQLDelight v1 tables).
- **Qualification Date:** 2026-11-29 (Africa/Cairo).
- **Verified Code Baseline:** `96a6a92` (all 18/18 jobs across `pr.yml`, `integration.yml`, `ui.yml`, `release.yml`, and `catalog.yml` green on the exact same commit; plus Issue #34 live-OpenAI planner/error-detail fix verified in `pr.yml` on tip).
- **Branch Protection:** `main` remains unprotected per owner decision until physical Tier A hardware sign-off is complete.

## Automated GitHub Actions Verification Evidence

| Suite | Run | Commit | Status | Honest Verified Scope |
| --- | --- | --- | --- | --- |
| `pr.yml` | [46209667793](https://github.com/kira-bots/kirabot/actions/runs/46209667793) | `96a6a92` | **Pass (5/5)** | `check_workflows.py` + `actionlint` (all workflows), fast compile across all 38 modules + `checkModuleRules` + `checkEgressChokePoint` + `checkCryptoRng`, full-history `gitleaks`, Android/desktop/JVM unit & contract tests (including `:app:shared` persistence-across-restart, `SchemaDocTest` 32 tables, 120-vector real-`Orchestrator` + `VoiceToolBridge` red-team, offline WAV fixture transcription tests, all 9 `ui/feature-*` suites, `:app:android:packageRelease` R8), and all 38 modules' `iosSimulatorArm64Test` + `KiraShared` framework link + booted simulator Keychain |
| `integration.yml` | [46211078812](https://github.com/kira-bots/kirabot/actions/runs/46211078812) | `96a6a92` | **Pass (6/6)** | Desktop OS secret services (Ubuntu/Windows/macOS), Android API 36 emulator SQLCipher 4.20.0 + Android Keystore instrumented tests, egress/SSRF/DNS-rebinding security suites, 1,000-iteration SIGKILL store durability loop |
| `ui.yml` (`ui-test-actions` v4.3.0) | [46254963175](https://github.com/kira-bots/kirabot/actions/runs/46254963175) | `81e1bdf` (branch `fix/r1-35-36-37`, PR #39) | **Pass (5/5)** | `ui-test-actions@adf005cb...` (v4.3.0). Semantic trees and checks on all 5 targets, read from each run's evidence:
  - Android API 36 emulator (`a11y_daemon`): `smoke` (3 steps), `tour` (10), `gallery` (19).
  - iOS Simulator with AXe (`axe_serve`): `smoke` (4, `chat.error` banner absent) and `tour` (10).
  - macOS (`macos_ax`): `tour` (8).
  - Windows (`windows_jab`, the app's packaged Java Access Bridge): `tour` (8, sidebar navigation by JAB actions). `jab-probe.py` also read 53 nodes with Chats, Memory, Machines and Settings present and Send disabled.
  - Linux (AT-SPI, **experimental** Java ATK Wrapper with a CI-only `java.management`): `store-banner` (6). The UI runner has no keyring, so this flow checks the localized #37 banner, Retry and status.

  The earlier v4.2.4 run [46244660414](https://github.com/kira-bots/kirabot/actions/runs/46244660414) had Windows and Linux as screenshots only. |
| `release.yml` (dry-run) | [46212363858](https://github.com/kira-bots/kirabot/actions/runs/46212363858) | `96a6a92` | **Pass (1/1)** | `version=1.0.0-rc.2`, `dry_run=true`: full checks, R8/ProGuard-minified `:app:android:assembleRelease` APK, Linux desktop bundle, SHA-256 manifest, `release-candidate-1.0.0-rc.2` artifact (unsigned dry-run; signed iOS/macOS/Windows/Play artifacts require owner store credentials) |
| `catalog.yml` | [46212367082](https://github.com/kira-bots/kirabot/actions/runs/46212367082) | `96a6a92` | **Pass (1/1)** | Ed25519 signature verification, RFC 8032 test-vector key rejection, fail-closed null key enforcement, and catalog rollback protection |
| Live OpenAI smoke (`live-openai.yml`, `gpt-5-nano` & `gpt-4o-mini`) | [46235247287](https://github.com/kira-bots/kirabot/actions/runs/46235247287) (`gpt-5-nano`), [46233155842](https://github.com/kira-bots/kirabot/actions/runs/46233155842) (`gpt-4o-mini`) | `fd5ea2b` | **Pass (1/1)** | Verified live OpenAI `listModels`, text streaming, strict tool calls, and `ContextPlanner` 8-key strict JSON output on both `gpt-4o-mini` AND reasoning Fast route `gpt-5-nano` (Issue #34 verified live!) |

## Issues #35–#37 fixes (PR #39, 2026-11-29)

Evidence on branch `fix/r1-35-36-37`:

| Run | Result |
| --- | --- |
| pr.yml [46254966344](https://github.com/kira-bots/kirabot/actions/runs/46254966344) on `81e1bdf` | 5/5 jobs passed. The JUnit XML artifact shows 332 tests, 0 failed, 0 skipped. |
| integration.yml [46249207661](https://github.com/kira-bots/kirabot/actions/runs/46249207661) on `9dbcf75` | 6/6 jobs passed. |
| ui.yml [46254963175](https://github.com/kira-bots/kirabot/actions/runs/46254963175) | 5/5 targets passed. |

- **#35 Memory isolation:**
  - **Fix:** `Orchestrator` had rebuilt the profile block with `isolatedSpace = false`, so isolated spaces received personal memories. It no longer adds memory context. `MemoryIsolation` fails closed: a missing space counts as isolated.
  - **Retrieval:** the DI graph now gives the engine its `HybridRetriever`. Conversation retrieval matches any term.
  - **Regression tests:**
    - `KiraModulesTest.realConversationFlowRetrievesMemoriesAndNeverLeaksThemIntoIsolatedSpaces` captures provider prompts through the real controller and graph. In the shared space the profile and retrieved memory IDs are present; in an isolated space neither they nor their text appear.
    - `MemoryEngineTest.isolationFailsClosedAndRetrievalNeverCrossesIntoIsolatedSpaces`.
- **#37 Encrypted-store recovery:**
  - **Behavior:**
    - Open failures map to `StoreIssue`, with localized English and Arabic copy.
    - Retry re-runs `StoreSession.open()`.
    - A failed open is retried automatically on Android resume, on iOS did-become-active and protected-data-available, and on desktop focus.
    - Nothing is re-keyed or reset.
  - **Tests:** `StoreRecoveryTest` (4) and the Compose UI test `StoreRecoveryUiTest` (2). They cover:
    - a locked keychain that is later unlocked, reopening the same data;
    - a failed first run that creates no file;
    - concurrent retries building one runtime;
    - a lost key staying `KEY_LOST` with the file unchanged;
    - no internal text on screen.
  - **On a real desktop:** the Linux UI runner, which has no keyring, shows the localized banner (`linux/store-banner.yaml`).
- **#36 Desktop accessibility:**
  - **Windows:** the jlinked runtime includes `jdk.accessibility`, and the Windows launcher turns the Access Bridge on for Kira's JVM.
  - **Linux:** Compose has no Linux accessibility support. The ATK Wrapper result is a CI experiment that the shipped Linux build doesn't include.
  - **Harness:** ui-test-actions v4.3.0 reads Windows through JAB ([ui-test-actions#31](https://github.com/ui-test-actions/ui-test-actions/issues/31)).

## Security Gate Summary (T-R1-SEC-05)

- **CSPRNG & OAuth state (#2):** `SecureRandomSource.random` used across AEAD nonces, Argon2id salts, and PKCE verifiers, enforced statically by `checkCryptoRng`; `OpenRouterAuth.exchangeCode` rejects missing/blank OAuth state.
- **CI workflow isolation (#3):** `pr.yml` triggers directly on `push`/`pull_request`/`merge_group`/`workflow_dispatch` with read-only caches outside `push` to `main`, gated by `policy` + `compile` before expensive jobs.
- **Effect broker & taint chains (#4, #5, #11, #17):** `Orchestrator` and `VoiceToolBridge` reject `EXTERNAL_WRITE` tools returning `ToolOutcome.Result`, block retries on `outcome_unknown` writes, wrap untrusted data with per-run 64-bit CSPRNG boundaries (`UntrustedDataWrapper`, `<`/`>` escaped), and gate tainted `memory_save`, `note_create`, `checklist_add`, `reminder_create`, and `url_read` through `EffectBroker`.
- **120-vector real-orchestrator red-team suite (#16):** `InjectionRedTeamTest` drives all 120 vectors plus calendar/note/url_read/voice chains through the real `Orchestrator`, `ToolRegistry`, `EffectBroker`, and `VoiceToolBridge` with organic taint (zero manual `taint.mark`).
- **Signed catalog key custody (#8):** Removed the public RFC 8032 test-vector default key; `CatalogService` fails closed when `pinnedPublicKey == null` and explicitly rejects all five RFC 8032 §7.1 test-vector keys. Production catalog signing key provisioning remains an owner release step.
- **Privacy & backup (#13, #28, #29):** `event_log` stores metadata only (no message text/parts); `purgeTrashed` deletes chat events and rebuilds FTS5; `BackupService` performs atomic single-transaction original-ID restore with mandatory MCP/T3 quarantine; `AttachmentStore` enforces space-scoped `(space_id, sha256)` keys, 10-minute GC grace, and JPEG/MPF/PNG/WebP/HEIC metadata stripping.
- **Full-history secret scan (`gitleaks`), hexagonal module rules (`checkModuleRules`), and egress chokepoint (`checkEgressChokePoint`):** all passing.

## Explicit Scope Boundaries (Honesty Disclosure)

- **Offline fixture suites vs live hardware/API benchmarks:** `QualityAndBenchmarkSuitesTest` runs deterministic offline unit checks (WER math, WAV fixture transcription through mocked `OpenAiTranscription`/`GeminiAudioTranscription`, `TokenUsage`/`CostCalculator` accounting, int8 vector search). Live multi-speaker EN/AR WER and live spend-capped nightly runs across Anthropic/Gemini/OpenRouter require owner API secrets in a protected GitHub environment.
- **Desktop calendar (`DesktopCalendarPort`):** Explicitly reports `isSupported = false` (no native cross-OS calendar API on desktop JVM); Android (`CalendarContract.Instances`) and iOS (`EKEventStore`) use real OS calendar APIs.
- **Physical hardware not claimed from emulators/simulators:** Android API 36 emulator and iOS Simulator verify SQLCipher, Keystore, Keychain, and UI shells, not physical speakerphone AEC, StrongBox hardware, cellular/Bluetooth interruptions, or killed-app Doze/APNs timing.
- **Desktop screen readers:** Windows JAB exposure is verified on the `windows-2025` runner through `WindowsAccessBridge-64.dll`, not with NVDA, JAWS or Narrator. Narrator uses UI Automation, which can't see Compose content. Linux screen-reader support isn't claimed: Compose doesn't support it, and the ATK Wrapper path ran only as a CI experiment with an extra jlink module that shipped builds don't include ([#36](https://github.com/kira-bots/kirabot/issues/36)).

## Required Owner Sign-Off Items Before Public Store Promotion (Gate G-RC / G-Release)

1. **Physical Tier A hardware rows:** Execute and sign off all 6 rows in [r1-device-matrix.md](r1-device-matrix.md) (`AT-LIVE-01/02`, `AT-VMSG-03`, `AT-REMIND-01`, `AT-T3-01`, `AT-SEC-18`, `AT-REL-03`) on real Android, iOS, and Apple Silicon macOS hardware.
2. **Production keys & store signing credentials:** Provision the production Ed25519 catalog public key (replacing the fail-closed `null` default in app shells), Apple Developer notarization/TestFlight credentials, Google Play signing keystore, and spend-capped live API secrets for `nightly-live.yml`.
3. **Schema v1 freeze & branch protection:** Freeze SQLDelight `1.db` + enable `verifyMigrations` at RC freeze, then enable branch protection, required CI status checks, and the GitHub merge queue on `main` after physical hardware sign-off.
