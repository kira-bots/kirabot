# Continuous integration

Owner: Opus 5.5. Date: 2026-11-28 (Africa/Cairo). Status: workflows written and checked locally (`actionlint`, the policy script, gitleaks). Repository: [kira-bots/kirabot](https://github.com/kira-bots/kirabot).

This describes the workflows that exist today. The full pipeline design is in [ci-and-testing.md](../production-plan/ci-and-testing.md); workflows for UI, nightly-live, release and catalog are added by T-R1-CI-02, T-R1-CI-03 and T-R1-REL-*.

## Workflows

| Workflow | Trigger | Jobs |
| --- | --- | --- |
| [`compile-check.yml`](../../.github/workflows/compile-check.yml) | `push` (`main`), `pull_request`, `merge_group`, manual | `policy` (workflow policy script and actionlint), `compile` (`./gradlew compileCheck --continue` on ubuntu-24.04: fast JVM/desktop + Android main/test compilation, build-logic unit tests, module rules, egress rule — no packaging or slow test suites). Gates `pr.yml` so broken commits never burn macOS or emulator minutes. |
| [`pr.yml`](../../.github/workflows/pr.yml) | `workflow_run` (after `compile-check` succeeds), manual | `secret-scan` (pinned gitleaks over full history), `jvm` (`./gradlew build checkAll` on ubuntu-24.04: Android, desktop and JVM targets, module rules, egress rule, unit tests), `apple` (iOS simulator tests, including the Keychain contract inside a booted simulator, and the `KiraShared` framework link on macos-15) |
| [`integration.yml`](../../.github/workflows/integration.yml) | `merge_group`, manual (dispatched after `compile-check` passes) | `security` (egress broker suites: SSRF vectors, DNS rebinding against real OkHttp, allowlist enforcement), `store-durability` (1,000 SIGKILL iterations against the encrypted JVM store), `android-device` (a headless API 36 emulator started by [`android-emulator.sh`](../../testing/ci/android-emulator.sh), then the SQLCipher store and Android Keystore instrumented tests), and `secret-service` (the `SecretStore` contract against the real OS service on ubuntu-24.04 with gnome-keyring, macos-15 with the login keychain, and windows-2025 with DPAPI). Further suites join as their tasks land. |
| [`ui.yml`](../../.github/workflows/ui.yml) | `merge_group`, nightly schedule, manual (dispatched after `compile-check` passes) | Five-target real-app UI qualification with `ui-test-actions` (Android API 36 emulator, iOS simulator, macOS, Linux, Windows). |

## Policies

The [policy script](../../testing/ci/check_workflows.py) enforces these rules (it has a `--self-test`):

- No `pull_request_target` trigger anywhere.
- Every action is pinned to a full commit SHA, with the tag in a comment. Docker images are pinned by digest.
- Every workflow declares top-level `permissions:`. Today all workflows use `contents: read`.
- PR and merge-queue workflows reference no secrets. Fork PRs therefore run the same checks and receive nothing.

Other rules:

- Checkouts use `persist-credentials: false`.
- The gitleaks binary is downloaded at a pinned version and its SHA-256 is verified before it runs. Findings are redacted in logs.
- The Gradle cache is written only from `main`. PR runs read it.
- Failed jobs upload test reports for 7 days. Reports contain test names and assertion messages, never secrets: tests use no real credentials.
- A flaky test is quarantined only with a `flaky` label and a tracked issue. It is never silently skipped.

## Required checks for `main` (to configure once the repository is on GitHub)

`pr / Workflow policy and lint`, `pr / Secret scan`, `pr / Build, rules and tests (Android, desktop, JVM)`, `pr / iOS simulator tests and framework`, `integration / Security suites (egress, SSRF, DNS rebinding)`, `integration / Store durability (1,000 SIGKILL iterations)`, `integration / Android emulator device tests (SQLCipher store, Keystore)`, `integration / Desktop secret services (*)`. Then turn on the merge queue, protect tags, and allow no direct pushes to `main`.

## Emulator, simulator and UI tests

Device-level tests run in GitHub Actions, not only on a developer machine. Library tests that need an OS service use plain emulator and simulator jobs. App UI qualification uses ui-test-actions in `ui.yml` (T-R1-CI-02), once the app has screens to drive.

## Running the same checks locally

```bash
./gradlew build checkAll
```

```bash
python3 testing/ci/check_workflows.py --self-test && python3 testing/ci/check_workflows.py
```

```bash
testing/ci/gitleaks.sh
```
