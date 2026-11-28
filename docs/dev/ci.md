# Continuous integration

Repository: [kira-bots/kirabot](https://github.com/kira-bots/kirabot). Full pipeline design: [ci-and-testing.md](../production-plan/ci-and-testing.md).

## Workflows

| Workflow | Trigger | Jobs |
| --- | --- | --- |
| [`compile-check.yml`](../../.github/workflows/compile-check.yml) | `push` (`main`), `pull_request`, `merge_group`, manual | `policy` (`check_workflows.py` and `actionlint`), `compile` (`./gradlew compileCheck --continue` on `ubuntu-24.04`: fast JVM/desktop + Android main/test compilation, build-logic unit tests, `checkModuleRules`, `checkEgressChokePoint`). Gates `pr.yml` so broken commits never burn macOS or emulator minutes. |
| [`pr.yml`](../../.github/workflows/pr.yml) | `workflow_run` (after `compile-check` succeeds), manual | `secret-scan` (pinned `gitleaks` over full history), `jvm` (`./gradlew build checkAll` across all 38 modules on `ubuntu-24.04`), `apple` (standalone `iosSimulatorArm64Test` + `:app:shared:linkDebugFrameworkIosSimulatorArm64`, followed sequentially by `:platform:keystore:iosSimulatorArm64Test` inside a booted simulator on `macos-15`). |
| [`integration.yml`](../../.github/workflows/integration.yml) | `merge_group`, manual (dispatched after `compile-check` passes) | `security` (egress broker, SSRF vectors, OkHttp DNS rebinding), `store-durability` (1,000 SIGKILL iterations), `android-device` (headless API 36 emulator SQLCipher + Android Keystore instrumented tests), `secret-service` (`SecretStore` contract on `ubuntu-24.04`, `macos-15`, `windows-2025`). |
| [`ui.yml`](../../.github/workflows/ui.yml) | `merge_group`, nightly schedule, manual (dispatched after `compile-check` passes) | Five-target real-app UI qualification with `ui-test-actions@v4.1.0` (Android API 36 emulator with `a11y_daemon`, iOS simulator, macOS, Linux, Windows) using compact snapshots, structural diffs, and `ui.settle`. |
| [`catalog.yml`](../../.github/workflows/catalog.yml) | `push` (catalog paths), `pull_request`, manual | Verifies Ed25519 signature & schema tests (`:core:crypto:desktopTest`, `:domain:providers:desktopTest`). |
| [`nightly-live.yml`](../../.github/workflows/nightly-live.yml) | Nightly schedule, manual | Live provider contract smoke (skipped cleanly when live API secrets are absent). |
| [`release.yml`](../../.github/workflows/release.yml) | Manual (`version`, `dry_run` defaulting to `true`) | Full qualification, Android APK + desktop package assembly, SHA-256 checksum manifest generation, and `release-candidate-<version>` artifact upload (dry-run safe; never publishes externally without explicit signing secrets and release promotion). |

## Policies

The [policy script](../../testing/ci/check_workflows.py) enforces these rules (with `--self-test`):

- No `pull_request_target` trigger anywhere.
- Every action is pinned to a full commit SHA, with the tag in a comment. Docker images are pinned by digest.
- Every workflow declares top-level `permissions:`.
- PR and merge-queue workflows reference no secrets, so fork PRs run unchanged.

Other rules:

- Checkouts use `persist-credentials: false`.
- The `gitleaks` binary is downloaded at a pinned version with SHA-256 verification and findings are redacted in logs.
- The Gradle cache is written only from `main`; PR runs read it.
- Failed jobs upload test reports for 7 days.

## Required checks for `main` (to enable after physical-device qualification)

`compile-check / Workflow policy and lint`, `compile-check / Fast compile and rules (Android, desktop, JVM)`, `pr / Secret scan`, `pr / Build, rules and tests (Android, desktop, JVM)`, `pr / iOS simulator tests and framework`, `integration / Security suites (egress, SSRF, DNS rebinding)`, `integration / Store durability (1,000 SIGKILL iterations)`, `integration / Android emulator device tests (SQLCipher store, Keystore)`, `integration / Desktop secret services (*)`. Then turn on the merge queue, protect tags, and allow no direct pushes to `main`.
