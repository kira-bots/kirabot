# Kira Bot R1 — Release Qualification Report (T-R1-REL-03)

- **Scope:** Release 1 (all 71 planned tasks across milestones M0–M8, 38 Gradle modules, 32 SQLDelight v1 tables).
- **Qualification Date:** 2026-11-28 (Africa/Cairo).
- **Branch Protection:** `main` remains unprotected per owner decision until physical Tier A hardware sign-off is complete.

## Automated GitHub Actions Verification Evidence

| Suite | Run | Commit | Status | Verified Scope |
| --- | --- | --- | --- | --- |
| `compile-check.yml` | [46181648911](https://github.com/kira-bots/kirabot/actions/runs/46181648911) | `f7e7222` | **Pass (2/2)** | `actionlint` + `check_workflows.py` (7 workflows), fast compile across all 38 modules, `checkModuleRules`, `checkEgressChokePoint` |
| `pr.yml` | [46181775977](https://github.com/kira-bots/kirabot/actions/runs/46181775977) | `f7e7222` | **Pass (3/3)** | Full-history `gitleaks`, all 38 modules' Android/desktop/JVM tests (`SchemaDocTest` 32 tables, 120/120 red-team injection tests, EN/AR voice WER & token benchmarks), **all 38 modules' `iosSimulatorArm64Test` + `KiraShared` framework link + booted simulator Keychain** |
| `release.yml` (dry-run) | [46182019000](https://github.com/kira-bots/kirabot/actions/runs/46182019000) | `f7e7222` | **Pass (1/1)** | `version=1.0.0-rc.1`, `dry_run=true`: full checks, Android APK, Linux desktop bundle, SHA-256 checksum manifest, `release-candidate-1.0.0-rc.1` artifact |
| `integration.yml` | [46175061433](https://github.com/kira-bots/kirabot/actions/runs/46175061433) | `2111c6d` | **Pass (6/6)** | Desktop OS secret services (Ubuntu/Windows/macOS), Android API 36 emulator SQLCipher + Keystore instrumented tests, egress/SSRF/DNS-rebinding security suites, 1,000 SIGKILL store durability loop |
| `catalog.yml` | [46176185118](https://github.com/kira-bots/kirabot/actions/runs/46176185118) | `84ca449` | **Pass (1/1)** | Ed25519 signature verification & signed provider catalog validation |
| `ui.yml` (`ui-test-actions` v4.1.0) | [46175066337](https://github.com/kira-bots/kirabot/actions/runs/46175066337) | `2111c6d` | **4/5 Pass** | macOS, Linux, Windows, and iOS Simulator pass both `smoke.yaml` and `gallery.yaml`; Android API 36 emulator passes `smoke.yaml` and `gallery.yaml` steps 1–7, with step 8 blocked by upstream `ui-test-actions` v4.1.0 Compose `AlertDialog` daemon bug ([ui-test-actions#6](https://github.com/ui-test-actions/ui-test-actions/issues/6)) |

## Security Gate Summary (T-R1-SEC-05)

- **0 open high/critical findings** across automated security suites.
- **120/120 prompt-injection red-team vectors** blocked from bypassing `EffectBroker` taint escalation (`InjectionRedTeamTest`).
- **Hexagonal & egress invariants** enforced across all 38 Gradle modules (`checkModuleRules` and `checkEgressChokePoint`).
- **Full-history secret scan (`gitleaks`)** passing with zero leaked credentials.
- **Fail-closed redaction gate** enforced in `LogRedactor`, `LogRingBuffer`, and `DiagnosticsService`.
- **Encrypted backup (`kira-backup-v1`)** verified with Argon2id + XChaCha20-Poly1305, tamper rejection, and MCP/T3 restore quarantine.

## Cross-Platform Bugs Caught & Fixed During Final CI Qualification

- **Ktor 3.6.2 Kotlin/Native streaming context switch (`1691858`):** All four provider adapters (`OpenAiResponsesAdapter`, `AnthropicMessagesAdapter`, `GeminiAdapter`, `OpenAiCompatAdapter`) switched from `flow { ... }` to `channelFlow { ... }` so `HttpStatement.execute` (which sets `useEngineDispatcher = true` on Native) safely delivers streaming events on iOS.
- **iOS simulator boot contention (`1691858`):** Isolated `:platform:keystore:iosSimulatorArm64Test` (which boots the iOS Simulator) into a sequential Gradle step in `.github/workflows/pr.yml` and added per-origin `HttpClient` reuse in `StreamableHttpMcpClient`, bringing all 38 modules to green on `iosSimulatorArm64Test`.

## Required Owner Sign-Off Items Before Store Promotion (Gate G-RC / G-Release)

1. **Physical Tier A hardware rows:** Execute and sign off all 6 rows in [r1-device-matrix.md](r1-device-matrix.md) (`AT-LIVE-01/02`, `AT-VMSG-03`, `AT-REMIND-01`, `AT-T3-01`, `AT-SEC-18`, `AT-REL-03`) on real Android, iOS, and Apple Silicon macOS hardware.
2. **Release signing & store accounts:** Configure Apple Developer notarization/TestFlight credentials and Google Play signing secrets in GitHub release environments, freeze SQLDelight `1.db` + `verifyMigrations`, and promote from dry-run to signed internal/closed beta.
3. **Branch protection:** Once physical hardware qualification passes, enable branch protection, required CI status checks, and the GitHub merge queue on `main`.
4. **Upstream UI harness tracking:** Monitor [ui-test-actions#6](https://github.com/ui-test-actions/ui-test-actions/issues/6) for the Android `a11y_daemon` Compose `AlertDialog` window fix and re-verify `gallery.yaml` step 8 on Android once patched.
