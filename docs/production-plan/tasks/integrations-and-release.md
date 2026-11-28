# R1 integrations, quality and release task pack

Author: Opus 5.5 (High). Date: 2026-11-28 (Africa/Cairo). Status: planned. **No task has started.**

This pack holds 22 tasks in the T3, MCP, NOTIF, QA, CI and REL lanes. Dependencies must match the [canonical table](../phase-1-task-graph.md#4-exact-hard-dependencies-canonical). The [standard Definition of Done](../phase-1-task-graph.md#2-standard-definition-of-done) applies to every task.

---

## T3 Code

### T-R1-T3-01 T3 pairing and protocol spike

- **Objective.** Prove the following against a real T3 `v0.1.13` server, before M4:
  - MCP session from Kotlin (SDK 0.16.0, protocol `2025-06-18`).
  - OAuth DCR with PKCE and pairing-code approval from desktop (loopback) and from phones (https App Link or Universal Link, and the in-app loopback variant).
  - `events/poll` via raw JSON-RPC.
  - `clientRequestId` replay.
- **Specs and ADRs.** ADR-017; [T3 report §5](../t3code-integration.md#5-authentication-and-pairing).
- **Depends on.** T-R1-PLAT-02.
- **Components.** Spike client; static link domain files (AASA, assetlinks) on a test domain.
- **Approach.**
  - Run T3 with a fake ACP agent on a Mac reachable over Tailscale HTTPS.
  - Measure the pairing steps.
  - Record every request and response, sanitized, as future fixtures.
- **Libraries.** MCP kotlin-sdk 0.16.0, Ktor.
- **Data and contracts.** Recorded fixtures.
- **Security.** Spike tokens are revoked after the spike. No real repositories are used.
- **Errors and recovery.** n/a.
- **Performance.** Record list and read latencies.
- **Tests.** Manual and scripted spike runs.
- **Acceptance.** Report pass or fail per platform and redirect method. A failure on mobile triggers the K-R02 fallback decision.
- **DoD.** Report saved in `docs/spikes/t3-01.md`.
- **Deliverables.** Report, fixtures.
- **Risks.** K-R02, K-R03.

### T-R1-T3-02 T3 machine connection manager

- **Objective.** Add, pair, identify, list, check health, rename and remove machines. Token custody, expiry reminders and revocation detection ([T3 report §5–6](../t3code-integration.md#6-machine-identity-discovery-and-management)).
- **Specs and ADRs.** ADR-017.
- **Depends on.** T-R1-T3-01, T-R1-MCP-01.
- **Components.** `MachineService`, `T3Pairing` (uses the MCP OAuth client), `MachineIdentityVerifier`, `MachineHealth`.
- **Approach.**
  - Bind `environmentId`, origin and client ID at pairing.
  - Verify the binding on every connect.
  - Set the `T3-Mode-Limit` header from the per-machine settings.
- **Libraries.** `integrations/mcp-client`.
- **Data and contracts.** `t3_machine` table; `secret_ref t3/<machineId>`.
- **Security.**
  - Default access is Supervised.
  - Full access requires an extra confirmation.
  - Tokens are kept only in the keystore.
- **Errors and recovery.** States: signed out, unreachable, incompatible, identity mismatch.
- **Performance.** Health check takes ≤ 1 s on a warm connection.
- **Tests.** Real-T3 contract tests (QA-02) for pairing, mismatch and revocation.
- **Acceptance.** AT-T3-01, AT-T3-02, AT-T3-07.
- **DoD.** Default and connection states documented.
- **Deliverables.** Machine management.
- **Risks.** T3 auth changes (K-R01).

### T-R1-T3-03 T3 read model, cache and event cursor

- **Objective.** Projects and threads listing, paged reads with positions, a bounded item cache, `last_seen` tracking, an `events/poll` cursor with truncation resync, and fallback list polling ([T3 report §7, §9](../t3code-integration.md#7-read-model-cache-and-deltas)).
- **Specs and ADRs.** ADR-017.
- **Depends on.** T-R1-T3-02, T-R1-DATA-02.
- **Components.** `T3Client` read wrappers, `T3Projection`, `T3EventPoller`.
- **Approach.**
  - Typed DTOs.
  - Write the cache transactionally together with the cursor.
  - Cadence policy per app state.
- **Libraries.** kotlinx.serialization.
- **Data and contracts.** `t3_*` cache tables.
- **Security.** T3 content is marked tainted at the tool boundary. Caches are deleted on machine removal.
- **Errors and recovery.** Truncation triggers a resync. Backoff on 429 and 5xx.
- **Performance.** Status for 3 machines in ≤ 2.5 s at p95 warm (AT-T3-09).
- **Tests.** Contract tests, including forced truncation (more than 1,000 milestones).
- **Acceptance.** AT-T3-03 (read part), AT-T3-09.
- **DoD.** As standard.
- **Deliverables.** Read model.
- **Risks.** Event buffer semantics change; contract tests catch it.

### T-R1-T3-04 T3 delta summaries

- **Objective.** Incremental "what changed" summaries with checkpoints, cited bullets and deterministic multi-machine status tables ([T3 report §10](../t3code-integration.md#10-summaries-meaningful-not-dumps)).
- **Specs and ADRs.** ADR-017, ADR-015 (token policy).
- **Depends on.** T-R1-T3-03, T-R1-ORCH-02.
- **Components.** `T3Summarizer`, `StatusAggregator`, `t3_status` and `t3_read_changes` tools.
- **Approach.**
  - Fast route with a JSON schema.
  - New checkpoint = previous checkpoint + delta.
  - Drop uncited claims.
- **Libraries.** n/a.
- **Data and contracts.** `t3_summary_checkpoint`.
- **Security.** Summaries are derived from tainted input and stay tainted for tool-escalation purposes.
- **Errors and recovery.** If summarization fails, show the raw delta.
- **Performance.** A 200-item delta is summarized in ≤ 8 s (hypothesis).
- **Tests.** T3-summary eval (W5), checkpoint correctness.
- **Acceptance.** AT-T3-03.
- **DoD.** Eval results recorded.
- **Deliverables.** Summaries.
- **Risks.** Summary accuracy; citations and eval mitigate it.

### T-R1-T3-05 T3 control effects

- **Objective.** Launch, send (with modes and `outputSchema`), bounded wait and interrupt as effects. Covers approvals, standing rules, `clientRequestId` and reconciliation ([T3 report §8](../t3code-integration.md#8-operations-read-create-send-interrupt)).
- **Specs and ADRs.** ADR-017, ADR-013.
- **Depends on.** T-R1-T3-03, T-R1-ORCH-01.
- **Components.** `T3EffectAdapter`, `T3Reconciler`, tools `t3_launch`, `t3_send`, `t3_interrupt`.
- **Approach.**
  - CEO kinds: `t3.launch`, `t3.send`, `t3.interrupt`.
  - Modes never exceed the machine settings.
  - Interrupt by `runId` only.
- **Libraries.** n/a.
- **Data and contracts.** Effect records.
- **Security.** Taint escalation, approval binding, no `stop:true` by default.
- **Errors and recovery.** `outcome_unknown` is reconciled by reading the thread. A resend reuses the same ID.
- **Performance.** n/a.
- **Tests.**
  - Crash between dispatch and response (fault proxy).
  - Replay idempotency against real T3.
  - Interrupt targets the correct run.
- **Acceptance.** AT-T3-04, AT-T3-05, AT-ORCH-03.
- **DoD.** As standard.
- **Deliverables.** Control.
- **Risks.** Replay window semantics; verified in QA-02.

### T-R1-T3-06 T3 monitoring and notifications

- **Objective.** Watchers, milestone-to-notification mapping, de-duplication, the desktop resident monitor and opportunistic mobile refresh.
- **Specs and ADRs.** ADR-017, ADR-011.
- **Depends on.** T-R1-T3-03, T-R1-NOTIF-01, T-R1-NOTIF-03.
- **Components.** `T3Monitor`, `MilestoneMapper`, a seen-set.
- **Approach.** Cadence from T3 report §9. `needs_input` triggers a high-priority notification with "Open in T3".
- **Libraries.** n/a.
- **Data and contracts.** Inbox items.
- **Security.** Notification text is redacted on the lock screen.
- **Errors and recovery.** Watchers survive restarts (persisted watch set).
- **Performance.** Notification within ≤ 10 s on desktop while running.
- **Tests.** Real-T3 milestone generation, de-duplication.
- **Acceptance.** AT-T3-06.
- **DoD.** As standard.
- **Deliverables.** Monitoring.
- **Risks.** K-R13 (phones).

## MCP

### T-R1-MCP-01 MCP client core and OAuth

- **Objective.** Wrap the kotlin-sdk client, with Streamable HTTP over the egress broker, the MCP authorization flow (RFC 9728, RFC 8414, RFC 7591, PKCE), sessions, raw JSON-RPC extension calls, and stdio on desktop.
- **Specs and ADRs.** ADR-018; original ADR-008 (MCP boundaries).
- **Depends on.** T-R1-SEC-01, T-R1-SEC-03.
- **Components.** `McpConnection`, `McpOAuthClient`, `McpExtensionCaller`, `StdioLauncher` (desktop).
- **Approach.**
  - Discover protected-resource metadata from the 401 `WWW-Authenticate` header.
  - Use DCR when no client ID is configured.
  - Use refresh tokens where they are issued.
- **Libraries.** `io.modelcontextprotocol:kotlin-sdk-client` 0.16.0, Ktor.
- **Data and contracts.** `mcp_server` table; `secret_ref mcp/<serverId>`.
- **Security.**
  - Tokens live only in the keystore.
  - The stdio child gets a scrubbed environment, an explicit working directory and no inherited secrets.
  - No `Origin` header.
- **Errors and recovery.** Session re-init after server restart. Auth failure leads to re-auth.
- **Performance.** Connect plus `tools/list` in ≤ 1.5 s.
- **Tests.** Fixture servers: no auth, header auth, OAuth against a local authorization server; plus stdio.
- **Acceptance.** AT-MCP-01, AT-MCP-03.
- **DoD.** Protocol versions documented.
- **Deliverables.** `integrations/mcp-client`.
- **Risks.** SDK API churn before 1.0; wrap it.

### T-R1-MCP-02 MCP server management and tool policy

- **Objective.** Server CRUD, tool discovery, per-tool allow/ask/deny, digest pinning, per-space enablement, result caps and taint, health and auto-disable.
- **Specs and ADRs.** ADR-018; product spec §9.
- **Depends on.** T-R1-MCP-01, T-R1-ORCH-01.
- **Components.** `McpServerService`, `McpToolProvider` (registers tools into `ToolRegistry`), `ToolDigest`, `McpPolicy`.
- **Approach.**
  - The digest is SHA-256 over the canonical JSON of name, description, input schema and annotations.
  - A digest change resets the tool to "ask".
- **Libraries.** n/a.
- **Data and contracts.** `mcp_tool`, `mcp_tool_policy`.
- **Security.** Annotations are hints only. Write-like tools default to "ask". Results are tainted.
- **Errors and recovery.** Repeated failures lead to auto-disable with a notice.
- **Performance.** Tool schemas are cached.
- **Tests.** Malicious-server fixtures, policy enforcement.
- **Acceptance.** AT-MCP-02, AT-MCP-04.
- **DoD.** As standard.
- **Deliverables.** MCP management.
- **Risks.** None.

## Notifications and reminders

### T-R1-NOTIF-01 Local notification platform

- **Objective.** `LocalNotifier` on iOS, Android and macOS: categories and actions, exact-alarm handling, reschedule on boot and timezone change, redaction, quiet hours, deep links ([architecture §11](../phase-1-architecture.md#11-notifications-and-reminders-area-20)).
- **Specs and ADRs.** ADR-011; original R-NOTIFY-01/02.
- **Depends on.** T-R1-PLAT-02, T-R1-CORE-01.
- **Components.** `platform/notifications`, `NotificationReconciler`.
- **Approach.**
  - The OS schedule is a projection rebuilt from rows.
  - The iOS 64-notification limit is handled by refill.
- **Libraries.** UNUserNotificationCenter, AlarmManager, NotificationManager.
- **Data and contracts.** `notification_log`.
- **Security.** Redacted content by default.
- **Errors and recovery.** Detect permission denied or exact-alarm denied and explain it.
- **Performance.** n/a.
- **Tests.** Logic tests (timezone, DST), emulator and simulator tests, HW killed-app tests.
- **Acceptance.** AT-REMIND-01 (HW), AT-REMIND-02, AT-REMIND-03, AT-NOTIFY-02.
- **DoD.** Play exact-alarm declaration prepared.
- **Deliverables.** Notifications.
- **Risks.** OEM battery managers on Android; documented.

### T-R1-NOTIF-02 Reminders, nudges and activity inbox

- **Objective.** The reminder engine (create, snooze, done, missed), commitment nudges, the Today card and the inbox model.
- **Specs and ADRs.** Product spec N-01..N-09.
- **Depends on.** T-R1-NOTIF-01, T-R1-TOOL-01, T-R1-MEM-02.
- **Components.** `ReminderService`, `NudgeService`, `TodayBuilder`, `InboxService`.
- **Approach.**
  - Store the intended local time and zone.
  - Nudges come from memory `commitment` items and are offered, never scheduled automatically.
- **Libraries.** kotlinx-datetime.
- **Data and contracts.** `reminder`, `inbox_item`.
- **Security.** n/a.
- **Errors and recovery.** Missed reminders appear in the inbox.
- **Performance.** The Today card builds in ≤ 100 ms.
- **Tests.** Engine tests, nudge eval fixture.
- **Acceptance.** AT-REMIND-02, AT-REMIND-04.
- **DoD.** As standard.
- **Deliverables.** Reminders and inbox.
- **Risks.** None.

### T-R1-NOTIF-03 Background refresh and desktop resident monitor

- **Objective.** WorkManager periodic work, `BGAppRefreshTask`, the desktop menu-bar or tray residency (with App Nap prevention while monitoring), and launch at login.
- **Specs and ADRs.** ADR-011; [architecture §12](../phase-1-architecture.md#12-background-execution-and-offline-behavior).
- **Depends on.** T-R1-NOTIF-01.
- **Components.** `BackgroundScheduler` SPI with platform implementations.
- **Approach.** Background work runs bounded jobs: notification refill, T3 poll, purge. No promise of timing.
- **Libraries.** WorkManager, BackgroundTasks.
- **Data and contracts.** n/a.
- **Security.** Background jobs respect the app lock (no UI) and never unwrap secrets for user-content display.
- **Errors and recovery.** Jobs are idempotent.
- **Performance.** Battery: background job ≤ 5 s wall time.
- **Tests.** WorkManager test harness, desktop residency test.
- **Acceptance.** Supports AT-T3-06 (desktop part).
- **DoD.** Background limits documented in user docs.
- **Deliverables.** Background layer.
- **Risks.** K-R13.

## Quality

### T-R1-QA-01 Evaluation and token benchmark harness

- **Objective.** The `testing/eval` harness with datasets, scorers, baselines (naive, T1-off, default), fixture and live modes, and reports ([memory plan §9, §11](../memory-and-token-efficiency.md#9-benchmarks-and-targets)).
- **Specs and ADRs.** ADR-015, ADR-013.
- **Depends on.** T-R1-MEM-02, T-R1-MEM-03, T-R1-ORCH-02.
- **Components.** Harness CLI (JVM), datasets W1–W10, scorers, LLM-judge config.
- **Approach.**
  - Deterministic fixture replay in CI.
  - Nightly live runs with budget caps.
  - Regression thresholds.
- **Libraries.** JVM test tooling.
- **Data and contracts.** Versioned datasets plus an eval changelog.
- **Security.** Synthetic data only.
- **Errors and recovery.** n/a.
- **Performance.** CI eval run ≤ 15 min.
- **Tests.** Self-tests of the scorers.
- **Acceptance.** Produces evidence for AT-AMEM-01/03/04, AT-ORCH-01/02, AT-TOK-01..05.
- **DoD.** Baselines published per milestone.
- **Deliverables.** Harness, datasets.
- **Risks.** Judge variance; fixed judge plus human spot checks.

### T-R1-QA-02 T3 contract harness and compatibility job

- **Objective.** A real T3 server in CI (pinned npm `t3`), the deterministic fake ACP agent, contract suites, and a nightly compatibility run against T3 latest stable and nightly ([T3 report §13, §15](../t3code-integration.md#13-compatibility-and-versioning)).
- **Specs and ADRs.** ADR-017, ADR-021.
- **Depends on.** T-R1-CI-01, T-R1-T3-01.
- **Components.** `testing/fake-acp-agent`, `testing/ci/start-t3.sh`, contract suite, `t3-compat.json` updater.
- **Approach.**
  - The fake agent implements ACP: scripted replies, tool activity, approvals, long runs.
  - Automated pairing through the T3 sign-in page with a pairing code.
- **Libraries.** Node runtime for T3; Kotlin for the agent (or a small TypeScript agent; chosen by license and simplicity).
- **Data and contracts.** Scripted scenarios.
- **Security.** Runs on localhost only.
- **Errors and recovery.** n/a.
- **Performance.** Suite ≤ 10 min.
- **Tests.** The harness is the test.
- **Acceptance.** Evidence for AT-T3-01..09 (CI parts).
- **DoD.** Compatibility artifact published nightly.
- **Deliverables.** Harness.
- **Risks.** T3 CI setup needs provider CLIs; avoided by using the ACP fake.

### T-R1-QA-03 Arabic and English voice evaluation

- **Objective.** Voice qualification suites per route: transcription WER, intent accuracy, latency, Arabic dialect samples, and the per-route language status.
- **Specs and ADRs.** ADR-016; [CI plan §6](../ci-and-testing.md#6-evaluation-suites-quality-not-just-correctness).
- **Depends on.** T-R1-VOICE-03, T-R1-VOICE-04.
- **Components.** `testing/eval/arabic-voice`, HW protocol.
- **Approach.**
  - Synthetic utterances nightly.
  - Consented native-speaker recordings for HW.
  - Thresholds: WER ≤ 15% for MSA and ≤ 25% for Egyptian (hypotheses), intent accuracy ≥ 90%.
- **Libraries.** n/a.
- **Data and contracts.** Per-route status in the catalog.
- **Security.** Consent records. Recordings stored privately, not in public artifacts.
- **Errors and recovery.** n/a.
- **Performance.** n/a.
- **Tests.** The suite.
- **Acceptance.** AT-LIVE-06, AT-VMSG-01 (Arabic part).
- **DoD.** Status labels set from the evidence.
- **Deliverables.** Suite, report.
- **Risks.** K-R05.

### T-R1-QA-04 Performance and reliability qualification

- **Objective.** Measure the non-functional targets ([product spec §11](../phase-1-product-spec.md#11-settings-onboarding-data-privacy-and-quality)): startup, scroll, memory, search, battery, plus a chaos suite (kills, network faults, storage full).
- **Specs and ADRs.** ADR-021.
- **Depends on.** T-R1-CORE-03, T-R1-VOICE-04, T-R1-T3-06, T-R1-DATA-04.
- **Components.** Macrobenchmark (Android), XCTest metrics (iOS), JVM benchmarks, the chaos runner.
- **Approach.** Reference devices from the HW matrix; CI regression tracking on the emulator and simulator.
- **Libraries.** androidx.benchmark, XCTest.
- **Data and contracts.** Benchmark reports.
- **Security.** n/a.
- **Errors and recovery.** n/a.
- **Performance.** This task measures performance.
- **Tests.** Benchmarks.
- **Acceptance.** Targets met, or a waiver recorded.
- **DoD.** Report published.
- **Deliverables.** Benchmarks, report.
- **Risks.** Device availability.

## CI/CD and release

### T-R1-CI-01 PR and integration CI skeleton

- **Objective.** `pr.yml` and `integration.yml`, caching, branch protection, secret scanning, dependency verification ([CI plan §2](../ci-and-testing.md#2-pipeline-architecture)).
- **Specs and ADRs.** ADR-021.
- **Depends on.** T-R1-PLAT-01.
- **Components.** Workflows, `testing/ci/*` scripts.
- **Approach.** Pinned action SHAs, minimal `GITHUB_TOKEN` permissions, merge queue.
- **Libraries.** `gradle/actions`, gitleaks.
- **Data and contracts.** Required checks list.
- **Security.** No fork secrets. A `pull_request_target` ban check.
- **Errors and recovery.** Flaky-test quarantine label with a tracked issue (never silently skipped).
- **Performance.** PR wall time ≤ 25 min.
- **Tests.** Workflow lint (actionlint).
- **Acceptance.** AT-CI-01 (policy part), AT-CI-04 (job).
- **DoD.** CI documented in `docs/ci.md`.
- **Deliverables.** Workflows.
- **Risks.** macOS runner minutes cost; restrict macOS jobs to the necessary ones.

### T-R1-CI-02 UI qualification pipeline with ui-test-actions

- **Objective.** `ui.yml` with ui-test-actions pinned at `1c0d90de…`, `transport: local`, background replay observer, evidence redaction, and five targets ([CI plan §4](../ci-and-testing.md#4-ui-qualification-with-ui-test-actions)).
- **Specs and ADRs.** ADR-021.
- **Depends on.** T-R1-CI-01, T-R1-PLAT-02, T-R1-UI-03.
- **Components.** `ui.yml`, `replay-observer.sh`, `collect-evidence.sh`, the workflow YAML catalog (grows with features).
- **Approach.**
  - One-time token per job.
  - The observer starts before the action.
  - The session is closed through `POST /v1/session/close`.
- **Libraries.** ui-test-actions v4.0.0.
- **Data and contracts.** Workflow catalog.
- **Security.** Synthetic data, masked tokens, artifact scan.
- **Errors and recovery.** On divergence, keep the failing-prefix evidence (private artifact).
- **Performance.** Full matrix ≤ 60 min.
- **Tests.** A smoke workflow per platform from M1.
- **Acceptance.** AT-CI-02.
- **DoD.** Owner action recorded: add a LICENSE to ui-test-actions.
- **Deliverables.** UI pipeline.
- **Risks.** K-R09.

### T-R1-CI-03 Provider fixtures and nightly live smoke

- **Objective.** Fixture recording and sanitizing tools, the fixture replay server, `nightly-live.yml` with the protected environment and budget caps.
- **Specs and ADRs.** ADR-021, ADR-019.
- **Depends on.** T-R1-CI-01, T-R1-PROV-02, T-R1-PROV-03, T-R1-PROV-04, T-R1-PROV-05.
- **Components.** `testing/fixtures/recorder`, `fixture-server`, `nightly-live.yml`.
- **Approach.**
  - Recording is manual (`workflow_dispatch`) and sanitized: keys, IDs and organization names are stripped.
  - Live smoke runs minimal prompts.
- **Libraries.** Ktor server (test only).
- **Data and contracts.** Fixture format.
- **Security.** The `live-providers` environment; spend caps at each provider.
- **Errors and recovery.** Live failures open an issue and do not block PRs.
- **Performance.** n/a.
- **Tests.** Fixture schema validation.
- **Acceptance.** AT-PROV-01/05 (live part), AT-TOK-02, AT-LIVE-05 (live part).
- **DoD.** As standard.
- **Deliverables.** Fixtures pipeline.
- **Risks.** Provider ToS on automated testing; minimal, legitimate API use.

### T-R1-CI-04 Signing and release pipeline

- **Objective.** `release.yml` and `catalog.yml`: build once, qualify, sign, notarize, upload (Play internal, TestFlight, GitHub Release DMG), SBOM, attestations, signed release manifest ([CI plan §8](../ci-and-testing.md#8-packaging-signing-and-distribution)).
- **Specs and ADRs.** ADR-021, ADR-009.
- **Depends on.** T-R1-CI-01, T-R1-PLAT-02.
- **Components.** Workflows, `docs/release/procedure.md`, the update-check client (`ReleaseManifestVerifier`).
- **Approach.**
  - Temporary keychain on macOS.
  - Play App Signing.
  - `notarytool`.
  - Ed25519 manifest signing in the `catalog` environment.
- **Libraries.** fastlane is not needed; use the official CLIs and APIs (`xcodebuild`, `notarytool`, App Store Connect API, Play Developer API), with an alternative noted.
- **Data and contracts.** `release-manifest.json` schema.
- **Security.** Environments with required reviewers; certificates deleted after jobs.
- **Errors and recovery.** Failed notarization blocks the release.
- **Performance.** Release job ≤ 90 min.
- **Tests.** Dry runs to internal tracks, manifest tamper test.
- **Acceptance.** AT-REL-01, AT-REL-04, AT-CI-03.
- **DoD.** Release procedure rehearsed once end to end.
- **Deliverables.** Release pipeline.
- **Risks.** Apple and Google account readiness (external dependency).

### T-R1-REL-01 Store compliance and limitations

- **Objective.** Privacy labels, the data safety form, export compliance, permission strings, the Play AI-report flow with the ADR-009 intake, the limitations page, privacy policy, support page and licenses screen.
- **Specs and ADRs.** ADR-009 (proposed, acceptance needed for Play), ADR-021.
- **Depends on.** T-R1-CI-04, T-R1-CORE-06, T-R1-UI-11.
- **Components.** Store metadata, `docs/privacy.md`, `docs/limitations.md`, the intake endpoint (smallest compliant, per ADR-009), in-app report entry.
- **Approach.** Answers derived from the actual egress allowlist and data flows.
- **Libraries.** n/a.
- **Data and contracts.** Report payload: content hash, category, optional text.
- **Security.** The intake keeps a minimal record with 90-day retention and no account.
- **Errors and recovery.** n/a.
- **Performance.** n/a.
- **Tests.** Checklist review; intake round-trip test.
- **Acceptance.** AT-REL-02, AT-STORE-01.
- **DoD.** User sign-off on store answers.
- **Deliverables.** Compliance pack.
- **Risks.** K-R07.

### T-R1-REL-02 Beta program and physical-device matrix

- **Objective.** Internal and closed testing (Play internal or closed, TestFlight external), DMG beta, the physical-device matrix execution, and a feedback loop.
- **Specs and ADRs.** ADR-021.
- **Depends on.** T-R1-CI-02, T-R1-CI-04, T-R1-QA-04, T-R1-UI-12.
- **Components.** `docs/qualification/r1-device-matrix.md`, beta notes.
- **Approach.** Run the HW procedures and record dated rows.
- **Libraries.** n/a.
- **Data and contracts.** Evidence template.
- **Security.** Testers use their own keys; no shared credentials.
- **Errors and recovery.** n/a.
- **Performance.** n/a.
- **Tests.** HW procedures.
- **Acceptance.** AT-REL-03, plus the HW parts of AT-LIVE-01/02, AT-REMIND-01, AT-T3-01, AT-SEC-18, AT-VMSG-03.
- **DoD.** Matrix complete for every Tier A platform.
- **Deliverables.** Evidence records.
- **Risks.** K-R20.

### T-R1-REL-03 R1 release qualification

- **Objective.** Assemble the acceptance report, review waivers, check gate G-RC, and give the go or no-go for production with user sign-off.
- **Specs and ADRs.** ADR-010, ADR-021; [CI plan §7](../ci-and-testing.md#7-cross-platform-acceptance-procedure).
- **Depends on.** T-R1-CI-03, T-R1-CORE-05, T-R1-QA-01, T-R1-QA-02, T-R1-QA-03, T-R1-REL-01, T-R1-REL-02, T-R1-SEC-05, T-R1-TOOL-03.
- **Components.** `docs/qualification/r1-report.md`.
- **Approach.** Generate the acceptance map, then attach the evidence.
- **Libraries.** n/a.
- **Data and contracts.** Report format.
- **Security.** Final security sign-off from SEC-05.
- **Errors and recovery.** No-go produces a list of blocking IDs.
- **Performance.** n/a.
- **Tests.** n/a.
- **Acceptance.** Every R1 acceptance ID passes or has an approved waiver.
- **DoD.** User sign-off recorded.
- **Deliverables.** Qualification report, production promotion.
- **Risks.** None beyond upstream items.
