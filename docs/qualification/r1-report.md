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
| `ui.yml` (`ui-test-actions` v4.2.0) | [46211081967](https://github.com/kira-bots/kirabot/actions/runs/46211081967) | `96a6a92` | **Pass (5/5)** | Real-app UI runs on all 5 targets (`ui-test-actions@v4.2.0`, SHA `92b60e16...`): Android API 36 emulator passes `smoke.yaml`, `tour.yaml`, and all 19 steps of `gallery.yaml` (including `AlertDialog` and `ModalBottomSheet` — upstream `ui-test-actions#6` resolved); iOS Simulator, macOS, Linux, and Windows pass launch `smoke.yaml` (note: multi-screen EN/AR feature workflows on iOS/desktop remain follow-up UI coverage items) |
| `release.yml` (dry-run) | [46212363858](https://github.com/kira-bots/kirabot/actions/runs/46212363858) | `96a6a92` | **Pass (1/1)** | `version=1.0.0-rc.2`, `dry_run=true`: full checks, R8/ProGuard-minified `:app:android:assembleRelease` APK, Linux desktop bundle, SHA-256 manifest, `release-candidate-1.0.0-rc.2` artifact (unsigned dry-run; signed iOS/macOS/Windows/Play artifacts require owner store credentials) |
| `catalog.yml` | [46212367082](https://github.com/kira-bots/kirabot/actions/runs/46212367082) | `96a6a92` | **Pass (1/1)** | Ed25519 signature verification, RFC 8032 test-vector key rejection, fail-closed null key enforcement, and catalog rollback protection |
| Live OpenAI smoke (`live-openai.yml`, `gpt-5-nano` & `gpt-4o-mini`) | [46235247287](https://github.com/kira-bots/kirabot/actions/runs/46235247287) (`gpt-5-nano`), [46233155842](https://github.com/kira-bots/kirabot/actions/runs/46233155842) (`gpt-4o-mini`) | `fd5ea2b` | **Pass (1/1)** | Verified live OpenAI `listModels`, text streaming, strict tool calls, and `ContextPlanner` 8-key strict JSON output on both `gpt-4o-mini` AND reasoning Fast route `gpt-5-nano` (Issue #34 verified live!) |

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

## Required Owner Sign-Off Items Before Public Store Promotion (Gate G-RC / G-Release)

1. **Physical Tier A hardware rows:** Execute and sign off all 6 rows in [r1-device-matrix.md](r1-device-matrix.md) (`AT-LIVE-01/02`, `AT-VMSG-03`, `AT-REMIND-01`, `AT-T3-01`, `AT-SEC-18`, `AT-REL-03`) on real Android, iOS, and Apple Silicon macOS hardware.
2. **Production keys & store signing credentials:** Provision the production Ed25519 catalog public key (replacing the fail-closed `null` default in app shells), Apple Developer notarization/TestFlight credentials, Google Play signing keystore, and spend-capped live API secrets for `nightly-live.yml`.
3. **Schema v1 freeze & branch protection:** Freeze SQLDelight `1.db` + enable `verifyMigrations` at RC freeze, then enable branch protection, required CI status checks, and the GitHub merge queue on `main` after physical hardware sign-off.
