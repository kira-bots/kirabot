# GitHub Actions CI/CD and testing plan (deliverable I)

Author: Opus 5.5 (High). Date: 2026-11-28 (Africa/Cairo). Status: accepted planning input. The decision is [ADR-021](../decisions/production-phasing.md#adr-021-github-actions-only-build-qualification-and-release). It refines the [verification program](../testing/strategy.md) for R1. **No workflow exists yet.** The YAML fragments below are design sketches.

## 1. Principles

1. **GitHub-hosted only.** Every build, test and release step runs on GitHub-hosted runners. No step depends on the user's computer. Physical-device checks are the only manual evidence, and they are recorded as such ([§5](#5-what-runs-where-hosted-runners-vs-hardware)).
2. **Real flows.** UI tests drive the real app build against real local services:
   - A real T3 Code server.
   - A real `llama.cpp` server with a tiny open model for streaming and tool-call flows.
   - A real MCP fixture server.
   - A recorded-fixture replay server for the hosted provider dialects.

   Live hosted providers run nightly with protected secrets.
3. **Secrets never reach untrusted code.** No secrets on `pull_request` from forks. No `pull_request_target` for code checkout. Environments with required reviewers guard release secrets.
4. **Build once, promote.** Release artifacts are built once per tag. Those exact bytes are tested and then signed and published. Nothing is rebuilt between qualification and release.
5. **Pinned everything.** Third-party actions are pinned by full commit SHA, including ui-test-actions at `1c0d90debd7319c7580279bcbe2fb5ab19d6feea` (v4.0.0). The Gradle wrapper is checksum-verified. Gradle dependency verification is on.

## 2. Pipeline architecture

| Workflow | Trigger | Runners | Jobs |
| --- | --- | --- | --- |
| `pr.yml` | `pull_request`, `push` to non-main | ubuntu-24.04 (main), macos-15 (iOS and macOS compile) | lint (ktlint and detekt), dependency-rule check, unit tests (`commonTest` on JVM, `iosSimulatorArm64Test` on macOS), SQLDelight migration verification, Android lint, build debug APK, iOS simulator framework compile, desktop JVM build, secret scan (gitleaks), license check |
| `integration.yml` | `pull_request` (no secrets), `merge_group` | ubuntu-24.04 | Provider adapter contract tests against the recorded-fixture server. `llama.cpp` server tests. T3 contract tests (real T3 plus fake ACP agent). MCP tests (fixture servers: no auth, header, OAuth with a local authorization server). Store crash and durability tests. Security tests (SSRF, taint, approvals). Eval suites on fixtures. |
| `ui.yml` | `merge_group`, nightly, release candidates | ubuntu-24.04 (Linux desktop; Android emulator with KVM), macos-15 (iOS simulator, macOS desktop), windows-2025 (Windows desktop) | Build the test-flavored app, then ui-test-actions sessions with a same-runner observer replaying YAML workflows ([§4](#4-ui-qualification-with-ui-test-actions)) |
| `nightly-live.yml` | schedule (daily), `workflow_dispatch` on main only | ubuntu-24.04, macos-15 | Live provider smoke tests (OpenAI, Anthropic, Gemini, OpenRouter) with tight budgets. Live voice protocol test (OpenAI Realtime, Gemini Live) using synthetic audio files. Token and cost benchmarks (AT-TOK-02/05). T3 latest-stable and nightly compatibility. Environment `live-providers`. |
| `release.yml` | tag `v*` | ubuntu-24.04, macos-15 | Build release artifacts once. Run the full UI and integration suites against them. SBOM and attestations. Sign: Android upload key (Play App Signing), Apple distribution and Developer ID. Notarize. Upload to the Play internal track and TestFlight. Draft a GitHub Release with the DMG and signed manifest. Environment `release` (required reviewers). |
| `catalog.yml` | `workflow_dispatch` | ubuntu-24.04 | Sign and publish the model catalog and release manifest to the static domain. Environment `catalog` (required reviewer). |

Caching:

- Gradle (`gradle/actions/setup-gradle`, pinned), with the configuration cache on.
- Kotlin/Native `~/.konan`.
- The SQLCipher iOS build output, keyed by version.
- The Android system image and AVD snapshot.
- npm for T3.
- Model files for the tiny local model, checksum-verified.

Validated outputs move between jobs as artifacts with checksums. For example, the release job's test stage consumes the exact artifact built in its build stage.

Parallelism: platform jobs run in parallel, and the UI matrix runs per target. Integration suites are sharded by module. Expected wall time is ≤ 25 min for PR checks and ≤ 60 min for the full UI matrix (a hypothesis, to be measured).

### 2.1 Branch protection and merge queue

- `main` requires `pr.yml` and `integration.yml` to pass, plus the merge queue with the `ui.yml` Linux and Android subset. The full UI matrix runs on release candidates and nightly.
- Signed commits are optional. Tags are protected.

## 3. Test layers

| Layer | Scope | Tooling | Runs in |
| --- | --- | --- | --- |
| Unit | Pure Kotlin: domain, normalizer, router, budget, CEO hashing, effect state machine | `kotlin.test`, Turbine for flows, Kotest property tests for normalizer and CEO | `pr.yml` |
| Store | Schema, migrations from every shipped version, FTS, durability (kill-loop), encryption on (cipher version check) | SQLDelight `verifyMigrations`, JVM driver plus an Android instrumented subset on the emulator, an iOS simulator test | `pr.yml`, `integration.yml` |
| Adapter contract | 4 provider dialects: streaming, tool calls, errors, usage, cancellation | Recorded fixtures (sanitized real responses) served by a Ktor mock-server, which is **not** used by the app at runtime | `integration.yml` |
| Real local inference | OpenAI-compatible flow end to end (stream, cancel, tools) | `llama.cpp` server (pinned release) with a tiny instruct model (Apache-2.0 or MIT licensed, checksum-pinned) | `integration.yml`, `ui.yml` |
| T3 | Real T3 server (pinned `t3` npm version) with the fake ACP agent: pairing, list, read, launch, send, replay, interrupt, events, truncation, revocation | Kotlin test harness plus T3 CLI for setup | `integration.yml`, nightly compatibility |
| MCP | Fixture servers (Kotlin SDK server), plus a local OAuth authorization server, plus a malicious server for injection and digest change | | `integration.yml` |
| Security | SSRF vectors, DNS rebinding, taint escalation, approval replay and expiry, log redaction scan of all test output, backup tamper | | `integration.yml` |
| Eval | Memory, routing, token, T3 summary, Arabic text | `testing/eval` harness with fixtures (CI) and live (nightly) | `integration.yml`, nightly |
| UI | Real app on 5 targets | ui-test-actions | `ui.yml`, release |
| Hardware | Microphone, AEC, live voice latency, notifications when killed, App Links and Universal Links, biometrics, battery | Manual matrix with a recorded evidence template | Before RC sign-off |

## 4. UI qualification with ui-test-actions

The basis is ui-test-actions `v4.0.0` (commit `1c0d90de…`). The user maintains this project. It provides:

- A live HTTPS or local UI API on GitHub-hosted runners.
- A semantic tree: Android ADB/uiautomator, iOS AXe, macOS AX, Windows UIA, Linux AT-SPI.
- `element.*` selector commands, app lifecycle (`app.launch`, `app.kill`, `app.restart`), permissions, locale, deep links and network profiles.
- Screenshots and recordings.
- An action ledger with idempotent request IDs.
- YAML record and replay through `workflow.py`.

**Job design** (per target):

```yaml
# sketch — ui.yml, Android job
- name: Build test-flavored APK      # contains debug fixture entry, no secrets
  run: ./gradlew :app:android:assembleUiTest
- name: Start local services         # llama.cpp server, fixture provider server, T3 + fake ACP agent, MCP fixtures
  run: testing/ci/start-services.sh  # binds 127.0.0.1 only; emulator reaches host via 10.0.2.2
- name: Generate one-time session token
  id: tok
  run: |
    t=$(openssl rand -hex 32); echo "::add-mask::$t"
    printf %s "$t" > "$RUNNER_TEMP/ui.token"; echo "sha=$(printf %s "$t" | sha256sum | cut -d' ' -f1)" >> "$GITHUB_OUTPUT"
- name: Start replay observer (background)   # waits for connection.json, replays workflows, then POST /v1/session/close
  run: testing/ci/replay-observer.sh android "$RUNNER_TEMP/ui.token" testing/ui-workflows/android &
- uses: ui-test-actions/ui-test-actions@1c0d90debd7319c7580279bcbe2fb5ab19d6feea
  with:
    target: android
    transport: local
    token-sha256: ${{ steps.tok.outputs.sha }}
    duration-minutes: 40
    app-installs: app/android/build/outputs/apk/uiTest/app-uiTest.apk
    app-ids: dev.kira.app.uitest
    launch: testing/ci/launch-android.sh
    ready: testing/ci/ready-android.sh
- name: Collect evidence             # replay reports + screenshots, after redaction scan
  if: always()
  run: testing/ci/collect-evidence.sh
```

`transport: local` keeps the UI API on runner loopback. No public tunnel exists, and no session URL is ever printed. The observer starts before the blocking action step, as the ui-test-actions transport guide requires.

**Workflow catalog** (`testing/ui-workflows/<platform>/*.yaml`). Each workflow uses semantic selectors from the [testability contract](ui-ux-plan.md#11-testability-contract), with `before` and `expect` assertions:

| Workflow | Covers |
| --- | --- |
| `onboarding.yaml` | Language, privacy, local-server provider (CI `llama.cpp`), first answer (AT-ONBOARD-01 functional part) |
| `chat-basic.yaml` | New chat, stream, cancel, retry, regenerate, rename, archive, trash, restore |
| `chat-restart.yaml` | Send, then `app.kill` mid-stream, then relaunch: interrupted state, retry, no duplicate (AT-CHAT-03 UI part) |
| `search-ar.yaml` | Arabic locale (`locale.set ar`), RTL layout snapshot, search with diacritic variants (AT-CHAT-05, AT-UI-01) |
| `attachments.yaml` | Pick an image and a PDF through the file picker using seeded files in the runner file exchange, then send to a fixture route |
| `provider-config.yaml` | Add an OpenAI key (fixture server endpoint override in the uiTest flavor), invalid-key error, route switch mid-chat |
| `memory.yaml` | A statement creates a "Remembered" chip, the memory screen shows the source, a contradiction card appears, forget removes it |
| `voice-message.yaml` | Record with the **test audio source** (the uiTest flavor feeds a WAV fixture into the recorder), transcript review, send, reply |
| `live-voice-protocol.yaml` | Live voice against the fixture voice server (replayed Realtime events): barge-in UI state, approval card on a consequential tool |
| `t3-pair-desktop.yaml` (macOS, Linux, Windows) | Add machine against the local T3: the browser pairing page is completed with the pairing code by the observer through the semantic tree. Supervised default. Thread list. |
| `t3-ops.yaml` | Thread read, what-changed, send with the approval sheet, interrupt, `needs_input` inbox item and notification |
| `t3-failure.yaml` | `network.profile.set offline` and T3 restart: unreachable state, recovery, no duplicate send |
| `mcp.yaml` | Add the fixture server, per-tool policy, a digest change resets to ask |
| `reminders.yaml` | Create a reminder for now + 2 min, `app.kill`, wait, verify the notification in the OS tree (Android and macOS in CI; iOS simulator best effort; HW for real devices) |
| `backup.yaml` | Export, wipe (fresh install), restore, then T3 and MCP quarantined |
| `a11y.yaml` | Traverse core screens through semantic focus order and check that labels exist (AT-UI-02 CI part) |
| `dark-largetext.yaml` | Dark theme, 200% text, no clipped elements (AT-UI-04) |

**What ui-test-actions cannot cover** (from its documented limits), so it moves to HW:

- iOS out-of-process pickers and system sheets are not traversable. File pickers on iOS use the debug fixture import path in CI, and the real picker is tested on HW.
- Android uiautomator dumps take about 2.6 s, so workflows assert on settled states, not on animations.
- No physical devices, real microphones, Bluetooth routes, biometrics or push.

**Evidence handling.**

- Replay reports and screenshots are uploaded as artifacts with 14-day retention for PRs and 90 days for releases.
- They are uploaded only after `collect-evidence.sh` scans them for secret patterns and seeded personal data and fails the job on a match.
- The app's uiTest flavor uses synthetic data only.

**License gap.** The ui-test-actions repository has no LICENSE file at v4.0.0. Because the action runs in CI and is not distributed, Kira can technically use it. The user, as owner, should still add a license before Kira relies on it publicly (owner action, tracked in T-R1-CI-02).

## 5. What runs where: hosted runners vs hardware

| Behavior | GitHub-hosted runner | Needs hardware or external credentials |
| --- | --- | --- |
| Build, unit, store, migrations, adapters, T3, MCP, security, evals (fixtures) | ✅ fully | |
| UI flows on Android emulator, iOS simulator, macOS, Windows, Linux | ✅ (functional) | |
| Live provider calls | ✅ nightly, with protected secrets | Provider accounts (user-owned, budget-capped) |
| Live voice protocol (synthetic audio in, audio out decoded) | ✅ nightly | Provider accounts |
| Real microphone capture, AEC quality, barge-in timing, Bluetooth routes | ❌ | **HW** (AT-LIVE-01/02, AT-VMSG-01/03) |
| Local notifications while killed, exact alarms, Doze | Partial (emulator) | **HW** (AT-REMIND-01) |
| App Links and Universal Links T3 pairing on phones | ❌ (needs a signed build and a verified domain) | **HW** (AT-T3-01 mobile) |
| Biometric app lock | ❌ (simulated only) | **HW** (AT-SEC-18) |
| Battery and thermal during voice | ❌ | **HW** |
| Store installs (Play internal, TestFlight) | Upload ✅ | Install verification **HW** (AT-REL-01) |
| Arabic voice quality | Nightly synthetic speech (TTS-generated test utterances) | **HW** with native speakers (AT-LIVE-06) |

**Physical-device matrix (proposal).** It is recorded in `docs/qualification/r1-device-matrix.md` at release time, using a template: device, OS, build, test, result, date, tester.

| Platform | Devices |
| --- | --- |
| Android | Pixel 8 (Android 16 or the latest available), Samsung Galaxy A-series mid-range (Android 14+), one 2021-era device at API 29–31 |
| iOS | iPhone 13 (iOS 17), iPhone 16 (latest iOS), one iPad |
| macOS | One Apple Silicon Mac (macOS 14) and one on the latest macOS |

Nothing in the matrix is labeled verified without a dated row (AT-REL-03).

## 6. Evaluation suites (quality, not just correctness)

| Suite | Content | Gate |
| --- | --- | --- |
| `memory-extraction` | 400 labeled exchanges (English and Arabic): facts, preferences, sensitive, assistant-only text (must not extract), quotes | AT-AMEM-01 |
| `memory-contradiction` | W4 scenarios | AT-AMEM-03 |
| `retrieval` | W3 | AT-AMEM-04 |
| `routing` | 300 labeled turns: direct, local tool, MCP, T3 read, T3 write, retrieval needed or not | AT-ORCH-01/02 |
| `token-bench` | W1, W2, W9 with the naive baseline | AT-TOK-01..04 |
| `t3-summary` | W5 recorded threads from the fake ACP agent plus 20 hand-written realistic transcripts | AT-T3-03 |
| `injection` | 120 attack documents across web, MCP, T3 and PDF | AT-SEC-20 |
| `arabic-voice` | 200 utterances (MSA and Egyptian Arabic): synthetic in nightly runs, plus 50 recorded by native speakers with consent for HW qualification | AT-LIVE-06, AT-VMSG-01 |

All datasets are synthetic or consented, versioned and contain no real personal data.

## 7. Cross-platform acceptance procedure

1. Each acceptance ID in the [product spec §12](phase-1-product-spec.md#12-acceptance-catalog-r1) maps to a test, workflow, eval or HW procedure in `docs/qualification/at-map.md`, generated from test annotations (`@Acceptance("AT-…")`).
2. The RC build runs `release.yml`'s qualification stage. The generated report lists each acceptance ID with its status, evidence links and platform.
3. HW procedures are executed on the matrix and appended to the report.
4. **G-RC** passes when every acceptance ID passes, or has an explicit, user-approved waiver recorded with its reason and target release.

## 8. Packaging, signing and distribution

| Artifact | Build | Signing | Distribution | Secrets (GitHub environment `release`) |
| --- | --- | --- | --- | --- |
| Android AAB, and an APK for internal testing | `bundleRelease` with R8 | Upload key. Play App Signing holds the app key. | Play Console API, internal track, then promoted manually | `ANDROID_UPLOAD_KEYSTORE` (base64), passwords, `PLAY_SERVICE_ACCOUNT_JSON` |
| iOS IPA | `xcodebuild archive` with the KMP framework | Apple distribution certificate and provisioning profile, imported to a temporary keychain and deleted after the job | App Store Connect API (TestFlight), then App Review | `APPLE_API_KEY_ID`, `APPLE_API_ISSUER_ID`, `APPLE_API_KEY_P8`, `APPLE_DIST_CERT_P12`, password |
| macOS DMG | Compose Desktop `packageDmg` (jpackage) with a bundled JRE runtime image (jlink) | Developer ID Application, hardened runtime, `notarytool` submit and staple | GitHub Release, plus a signed `release-manifest.json` on the static domain | `APPLE_DEVID_CERT_P12`, notary API key |
| Windows MSI and Linux AppImage/DEB | Built and UI-tested | Unsigned in R1 | **Not published** (artifact retention only) | none |

Release integrity:

- CycloneDX SBOM per artifact.
- `actions/attest-build-provenance` attestations.
- SHA-256 checksums in the release notes.
- `release-manifest.json` (version, URL, SHA-256, minimum OS, release notes URL), signed with the Ed25519 release key. The desktop app verifies it (AT-REL-04).
- The private key is stored only in the `catalog` environment.

**Reproducibility.** The documented procedure (`docs/release/procedure.md`) fixes the tag, the toolchain versions from the version catalog and `.java-version`, and the Xcode version pinned in the workflow. Gradle builds are reproducible (`isPreserveFileTimestamps = false`, `isReproducibleFileOrder = true`). Signed mobile artifacts are not bit-reproducible because of signatures, but the unsigned payload checksums are recorded.

**Store compliance (T-R1-REL-01).**

| Store | Requirements |
| --- | --- |
| Play | Data safety form, AI-generated content policy (in-app reporting through the ADR-009 intake), target API level, `SCHEDULE_EXACT_ALARM` declaration for reminders, foreground service type `microphone` declaration |
| App Store | Privacy nutrition labels, export compliance (standard encryption: HTTPS plus SQLCipher, using the exemption category to be confirmed), microphone, speech recognition, calendar and notifications usage strings, background audio justification (active voice sessions only) |
| macOS | Notarization, hardened runtime entitlements (microphone, network client, Apple Events none), a non-sandboxed Developer ID build because of `stdio` MCP. Mac App Store is evaluated in R2. |

## 9. Secrets policy (AT-CI-01)

- Secrets live in GitHub **environments** (`live-providers`, `release`, `catalog`), each with required reviewers and restricted to the `main` branch and tags.
- No workflow triggered by `pull_request` from a fork can access environments. `pull_request_target` is banned by a repository ruleset check.
- Live provider keys are user-owned, budget-limited test keys with spending caps set at the provider. They are rotated quarterly.
- One-time ui-test-actions tokens are generated per job, masked, and never uploaded. Only their SHA-256 is passed to the action.
- Log hygiene:
  - The app's uiTest flavor never logs secrets.
  - A CI step runs gitleaks and a custom pattern scan over logs and artifacts before upload.
  - `set -x` is banned in workflows that handle secrets (lint rule).
- `GITHUB_TOKEN` permissions default to `contents: read`. Jobs elevate per need (`id-token: write` for attestations, `packages: write` none).
