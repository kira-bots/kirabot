# R1 implementation status

Owner: Opus 5.5 (High). Started: 2026-11-28 (Africa/Cairo), after the user authorized R1 implementation.

This page records what exists in the repository, with the evidence for each claim. "Done" means the task's acceptance and DoD are met, with evidence linked. Statuses:

- **Not started**
- **In progress**
- **Done locally**: built and tested on this Mac only.
- **Done**: CI evidence on GitHub ([kira-bots/kirabot Actions](https://github.com/kira-bots/kirabot/actions)).

Nothing on this page has been checked on a physical device. From 2026-11-28 all evidence comes from GitHub Actions runs (owner decision below).

## Environment used for local evidence

| Item | Value |
| --- | --- |
| Host | Apple Silicon Mac, macOS 27.0 |
| JDK | Homebrew OpenJDK 21.0.11 |
| Xcode | 27.0 (27A266a) |
| Android SDK | compile platform 37, build tools 36.1.0 |
| Gradle | 9.9.3 (wrapper with SHA-256 verification) |

## Wave 0 and wave 1

| Task | Status | Evidence and notes |
| --- | --- | --- |
| T-R1-PLAT-01 Repository and module skeleton | Done locally | `./gradlew build checkAll` passes on macOS for all targets (Android, iOS device and simulator, JVM desktop), with tests running on the JVM, Android host and iOS simulator. The rule checkers have unit tests, and they caught a real bug in their own wiring during setup. CI: [pr run 46148198049](https://github.com/kira-bots/kirabot/actions/runs/46148198049) is green on ubuntu-24.04 and macos-15. Remaining: generate `gradle/verification-metadata.xml` once the dependency set settles; ktlint and detekt are not yet wired in (see deviations). |
| T-R1-SEC-03 Egress broker | In progress | 21 tests pass on the JVM; the same common suites (all except the real-OkHttp DNS tests) pass on the iOS simulator. `core/net`: destination policy, SSRF guard, IP classifier, egress log, URL reader with per-hop checks, and OkHttp DNS pinning. Tests cover SSRF vectors, DNS rebinding against real OkHttp, allowlist and purpose enforcement, revocation, redirects and log contents. Remaining: the persistent `egress_log` sink (needs T-R1-DATA-02), and certificate pinning for the static domain (needs the domain). |
| T-R1-CI-01 PR and integration CI | In progress | [`pr.yml`, `integration.yml`](../dev/ci.md) run green on GitHub: [pr](https://github.com/kira-bots/kirabot/actions/runs/46148198049), [integration](https://github.com/kira-bots/kirabot/actions/runs/46148197991) (including 1,000 SIGKILL iterations on ubuntu-24.04). Remaining: wall-time measurement against the 25-minute target. Branch protection and the merge queue are **postponed by the owner's decision** (see below). |
| T-R1-PLAT-02 Application shells | In progress | Android debug build installs and launches on the Android 16 emulator (cold start about 1.0 s by `am start -W`, emulator only). The placeholder renders unthemed black text on the dark system background, which UI-01 fixes. The desktop window and the iOS `KiraShared` framework entry point compile. Not yet done: the Xcode host project, flavors, launch checks and the floors document. |
| T-R1-DATA-01 Encrypted store spike | Done locally | [Spike report](../dev/spikes/data-01.md). The full contract passes on JVM (SQLite3MC 2.4.0), the Android 16 emulator (SQLCipher 4.20.0) and the iOS simulator (SQLite3MC 2.7.1, built from a pinned source and embedded through cinterop). 1,000 SIGKILL iterations pass locally and in CI. Findings: Arabic search needs Kira-side normalization, and library versions differ from the plan. The Android emulator run is not in CI yet (needs T-R1-CI-02). No physical-device run. |
| T-R1-SEC-01 Secret storage | In progress | `core/secrets` (`SecretStore`, `SecretRef` naming), `StoreKeyProvider` in `core/database`, and `platform/keystore` for Android Keystore, iOS Keychain, macOS Keychain, Windows DPAPI and Linux Secret Service ([key hierarchy](../dev/key-hierarchy.md)). Local runs: the shared contract passes against the real macOS login keychain (JVM) and inside a booted iOS 27 simulator; the store-key tests pass on the JVM. CI jobs added for the Android emulator, the iOS simulator and the three desktop secret services; CI evidence pending. Remaining: unwrap-time measurement, and app-lock access control (T-R1-SEC-02). |

## Owner decisions during implementation

| Date | Decision |
| --- | --- |
| 2026-11-28 | **`main` stays unprotected until R1 is fully qualified**: all 71 tasks accepted, every R1 feature working, mandatory CI green, builds tested on target platforms, real-device qualification done, no critical blockers. Then branch protection, required checks and the merge queue are configured (plan §2.1 of ci-and-testing.md). Until then, CI, secret scanning and the policy checks still run on every push. |
| 2026-11-28 | Implementation continues across all R1 tasks without pausing at milestones. R2–R4 work and any public release still need separate approval. |
| 2026-11-28 | No dependency-update bot (Dependabot removed). |
| 2026-11-28 | **No local execution.** All builds, tests, emulators, simulators and UI runs happen on GitHub Actions only, with ui-test-actions for driving the real app. Local runs recorded above, before this decision, are kept as history; from now on evidence is CI runs only. |

## Deviations from the plan, with reasons

| Plan said | Done instead | Reason |
| --- | --- | --- |
| Monorepo root `kira/` with user docs in `docs/` | The existing `kirabot` folder is the repository root. Planning documents stay in `docs/`. Developer docs go in `docs/dev/`, user docs in `docs/user/`. | Keeps planning history and IDs where they are, and the planning links keep working. |
| `compileSdk` matched `targetSdk` | `compileSdk` 37, `targetSdk` 36 | The Compose 1.12 AndroidX artifacts require compile SDK 37. Target stays at 36 until the platform behavior changes are reviewed. |
| AGP "latest stable compatible with Kotlin 2.4" | AGP 9.5.3 with `com.android.kotlin.multiplatform.library` | AGP 9 requires the KMP-specific Android library plugin. The Android app module is Android-only, as AGP 9 requires. |
| ktlint and detekt in T-R1-PLAT-01 | Deferred inside PLAT-01 | detekt 1.23.8 targets Kotlin 2.0, and 2.0.0 is still an alpha. The rule checkers that guard the architecture (module rules, egress choke point) are in place. Lint tools are added before PLAT-01 is marked Done. |
| `EgressBroker.client(purpose, destination)` | Same, plus `urlReader()` for untrusted URLs | `url_read` has no fixed destination. It gets its own SSRF-guarded engine instead. |
| SSRF pinning on all platforms | Pinning on Android and the JVM desktop (including macOS). iOS checks before every hop. | `NSURLSession` does not accept resolved addresses. This was the planned fallback. The residual DNS-rebinding window on iOS is tracked under T-R1-SEC-03. |
| Kotlin/Native iOS tests run with `simctl spawn --standalone` | The keystore iOS tests run inside a booted simulator, which the test task boots first | A standalone spawn gets no keychain (`errSecNotAvailable`, -25291). |
| Renovate or Dependabot opens update PRs (architecture §2) | No update bot. Dependency updates are manual, reviewed PRs. | The user asked to stop Dependabot so its runs don't queue the app's workflows (2026-11-28). Automatic security-fix PRs are also off. |
