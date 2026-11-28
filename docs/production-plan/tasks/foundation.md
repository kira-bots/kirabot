# R1 foundation task pack

Author: Opus 5.5 (High). Date: 2026-11-28 (Africa/Cairo). Status: planned. **No task has started.** Implementation needs the user's separate authorization.

This pack holds 16 tasks in the PLAT, DATA, SEC and CORE lanes. Dependencies must match the canonical table in the [task graph](../phase-1-task-graph.md#4-exact-hard-dependencies-canonical). The [standard Definition of Done](../phase-1-task-graph.md#2-standard-definition-of-done) applies to every task, in addition to the task-specific DoD.

---

### T-R1-PLAT-01 Repository, build logic and module skeleton

- **Objective.** Create the monorepo described in [architecture §2](../phase-1-architecture.md#2-repository-structure-and-project-initialization-area-1). It must build empty modules for every target.
- **Specs and ADRs.** [Architecture §2–3](../phase-1-architecture.md#2-repository-structure-and-project-initialization-area-1); ADR-002, ADR-010, ADR-020, ADR-021.
- **Depends on.** None within this graph.
- **Components.**
  - `build-logic` convention plugins: `kira.kmp.library`, `kira.kmp.compose`, `kira.android.app`, `kira.quality`.
  - Version catalog.
  - Module skeletons.
  - A dependency-rule checker.
- **Approach.**
  - Gradle wrapper with checksum.
  - Configuration cache on.
  - Targets: `androidTarget`, `iosArm64`, `iosSimulatorArm64`, `jvm("desktop")`.
  - Turn on `verification-metadata.xml`.
  - Add the lint rule that forbids `HttpClient(` outside `core/net`.
  - Record the license, NOTICE and CODEOWNERS.
- **Libraries.** Kotlin 2.4.21, CMP 1.12.2, AGP (latest stable compatible with Kotlin 2.4), ktlint, detekt.
- **Data and contracts.** Module dependency rules (the architecture §2 list).
- **Security.** Dependency verification. No secrets in the repository. A gitleaks pre-commit config.
- **Errors and recovery.** n/a.
- **Performance.** A clean build of empty modules finishes in ≤ 5 min on CI.
- **Tests.** The build itself. The dependency-rule checker has its own unit tests.
- **Acceptance.** `./gradlew build` passes on ubuntu-24.04 and macos-15. A rule violation fails the build.
- **DoD.** README with setup. `CONTRIBUTING.md` with the module rules.
- **Deliverables.** The repository skeleton.
- **Risks.** AGP and Kotlin 2.4 compatibility. Re-check versions on the day of creation.

### T-R1-PLAT-02 Application shells and platform floors

- **Objective.** Create launchable Android, iOS and macOS apps, plus Windows and Linux CI builds, showing a placeholder screen through `app/shared`. Confirm the minimum OS floors.
- **Specs and ADRs.** [Product spec §1](../phase-1-product-spec.md#1-scope-and-platforms); ADR-011, ADR-020.
- **Depends on.** T-R1-PLAT-01.
- **Components.**
  - `app/android` (single activity, Compose).
  - `app/ios`: Xcode project, SwiftUI host with `ComposeUIViewController`, the KMP framework via direct integration.
  - `app/desktop`: Compose Desktop window, tray or menu-bar stub, jpackage config.
- **Approach.**
  - Bundle IDs `dev.kira.app` (names to be confirmed by the user).
  - Debug, `uiTest` and release flavors.
  - The `uiTest` flavor adds a test fixture entry and points provider endpoints at the fixture server. It is compiled out of release builds.
  - Confirm the floors: Android API 29, iOS 17, macOS 14 versus the CMP, NativeCmpKit and SQLCipher minimums.
- **Libraries.** CMP, AndroidX activity-compose, lifecycle.
- **Data and contracts.** Flavor matrix, applicationId suffixes.
- **Security.** Release flavor: no debuggable flag, no test entry, R8 on.
- **Errors and recovery.** n/a.
- **Performance.** Cold start baseline recorded.
- **Tests.** Smoke launch on emulator, simulator and desktop in CI.
- **Acceptance.** All five targets launch in CI. Version floors documented.
- **DoD.** Floors recorded in `docs/platforms.md`.
- **Deliverables.** Shells and flavors.
- **Risks.** iOS framework integration mode; the spike picks between direct integration and SPM.

### T-R1-DATA-01 Encrypted store spike on Android, iOS and JVM

- **Objective.** Prove the encrypted-store choice in [architecture §5.1](../phase-1-architecture.md#51-engine-per-platform) before schema work starts.
- **Specs and ADRs.** ADR-014; original [ADR-004](../../decisions/foundations.md#adr-004-data-durable-jobs-and-sync).
- **Depends on.** T-R1-PLAT-01.
- **Components.** A `core/database` driver factory per platform. A spike test suite.
- **Approach.**
  - Build or link SQLCipher 4.20.0 on Android (`sqlcipher-android`) and iOS (amalgamation with FTS5 and CommonCrypto, linked for SQLiter).
  - Use SQLite3MultipleCiphers 2.7.1 through sqlite-jdbc on JVM in SQLCipher-compatible mode.
  - Verify `cipher_version`, FTS5 `unicode61 remove_diacritics 2`, WAL with `synchronous=FULL`, and the kill-loop durability test (1,000 iterations).
  - Cross-open a file between platforms (informational only).
  - Measure open time and insert throughput.
- **Libraries.** SQLDelight 2.4.1, SQLiter 1.4.0, sqlcipher-android 4.20.0, sqlite-jdbc with SQLite3MC.
- **Data and contracts.** A spike schema with an FTS table.
- **Security.** The app refuses to open the database unencrypted (empty `cipher_version` is fatal).
- **Errors and recovery.** Corrupt-file detection uses `PRAGMA integrity_check` on a snapshot.
- **Performance.** Open ≤ 50 ms. 1k inserts in one transaction ≤ 100 ms (hypothesis).
- **Tests.** The spike suite runs in CI on each platform (iOS simulator, Android emulator, JVM).
- **Acceptance.** A pass or fail report per platform. A failure names the fallback (for example SQLite3MC on iOS).
- **DoD.** The spike report is committed under `docs/spikes/data-01.md`.
- **Deliverables.** Driver factories and the report.
- **Risks.** System SQLite linkage conflicts on iOS.

### T-R1-DATA-02 Store schema v1, migrations, event log and outbox

- **Objective.** Implement the [schema](../phase-1-architecture.md#53-schema-v1-core-tables), [durability rules](../phase-1-architecture.md#54-durability-rules) and [migrations](../phase-1-architecture.md#55-migrations).
- **Specs and ADRs.** ADR-014; original ADR-001 (lineage and epoch columns) and ADR-004.
- **Depends on.** T-R1-DATA-01, T-R1-SEC-01.
- **Components.**
  - SQLDelight database.
  - `StoreKeyProvider`.
  - `EventLogWriter` (in the same transaction as each write).
  - `Outbox` with a worker.
  - `SchemaGuard` (downgrade refusal).
  - `SnapshotManager`.
- **Approach.**
  - All authoritative writes go through repository methods that append `event_log` rows in the same transaction.
  - The outbox worker runs jobs after commit, with at-least-once semantics and idempotent handlers.
  - Make a pre-migration snapshot.
  - `verifyMigrations` runs in CI.
- **Libraries.** SQLDelight, kotlinx.serialization.
- **Data and contracts.** The table set in architecture §5.3. The `event_log` op vocabulary. `outbox.kind` registry.
- **Security.** Store key from SEC-01. No secrets in tables. The repository layer is the only database access path, and models get no SQL surface.
- **Errors and recovery.**
  - On a newer schema, refuse and prompt an update.
  - On failed migration, restore the snapshot and show an error with a diagnostics export.
  - On start, stale `sending` and `streaming` messages become `interrupted`, and `dispatching` effects become `outcome_unknown`.
- **Performance.** A message checkpoint write ≤ 5 ms at p95 on the reference phone.
- **Tests.**
  - Migration tests from v1 (and every later version).
  - Kill-loop durability.
  - Event log completeness (each write produces an event).
  - Outbox idempotency.
- **Acceptance.** AT-CI-04, plus the AT-CHAT-03 store part.
- **DoD.** Schema docs are generated.
- **Deliverables.** `core/database` v1.
- **Risks.** Event log growth. The 90-day compaction job is included.

### T-R1-DATA-03 Search indexing with Arabic normalization

- **Objective.** FTS5 search over messages and memory, with Arabic and English normalization and snippet mapping ([architecture §5.6](../phase-1-architecture.md#56-full-text-search-with-arabic)).
- **Specs and ADRs.** ADR-014; product spec C-03.
- **Depends on.** T-R1-DATA-02.
- **Components.** `ArabicNormalizer`, `SearchIndexer` (transactional FTS maintenance), `SearchService` (query parsing, filters, ranking, snippets).
- **Approach.**
  - External-content FTS tables over a normalized column.
  - The normalizer is pure Kotlin with an offset map.
  - Prefix matching on the last token.
  - Ranking is bm25 plus recency.
  - Light-stemming experiment behind a flag, evaluated on the search set.
- **Libraries.** None beyond SQLDelight.
- **Data and contracts.** `message_fts`, `memory_fts`, and the query DSL (space, date range, role, has-attachment).
- **Security.** Queries are scoped by space and by incognito exclusion.
- **Errors and recovery.** Index rebuild runs as a resumable outbox job, with an integrity check at start.
- **Performance.** ≤ 300 ms on 100k messages on the reference phone.
- **Tests.** Normalizer property tests (idempotence, offset mapping). Search relevance set in English and Arabic. Deletion removes FTS rows.
- **Acceptance.** AT-CHAT-05, AT-CHAT-06 (FTS part).
- **DoD.** Search eval results recorded.
- **Deliverables.** The search module.
- **Risks.** Arabic recall without stemming. The eval decides.

### T-R1-DATA-04 Encrypted backup and restore

- **Objective.** Encrypted backup export and import ([architecture §5.7](../phase-1-architecture.md#57-backup-format-t-r1-data-04)), with restore quarantine.
- **Specs and ADRs.** ADR-014; original R-DATA-01 and AT-DATA-02/05.
- **Depends on.** T-R1-DATA-02, T-R1-MEM-01, T-R1-CORE-02, T-R1-SEC-01.
- **Components.** `BackupWriter`, `BackupReader`, `RestoreCoordinator` (fresh store, then atomic swap), `QuarantineMarker`.
- **Approach.**
  - A logical JSONL export per table plus encrypted blobs.
  - Argon2id key derivation, then XChaCha20-Poly1305.
  - A manifest with per-entry hashes.
  - Restore into a temporary store, validate, then swap.
  - Mark T3 and MCP connections quarantined.
  - A backup reminder schedule.
- **Libraries.** libsodium bindings or an equivalent KMP crypto library (selected in the task, with a license check). Kotlin ZIP via okio.
- **Data and contracts.** `kira-backup-v1` format spec.
- **Security.**
  - Credentials are excluded by default.
  - The passphrase strength is checked.
  - A tampered archive is rejected (AEAD plus manifest).
  - The archive's contents are never logged.
- **Errors and recovery.** A wrong passphrase fails safely. A partial restore never replaces the live store. Interrupted exports leave no partial file.
- **Performance.** 1 GB of attachments streams without loading into memory.
- **Tests.** Round-trip equivalence, tamper tests, cross-platform restore (JVM to iOS simulator and Android emulator), quarantine.
- **Acceptance.** AT-BACKUP-01, AT-BACKUP-02, AT-DATA-02, AT-DATA-05.
- **DoD.** The format spec is in `docs/formats/backup-v1.md`.
- **Deliverables.** The backup module and its UI hooks.
- **Risks.** Crypto library choice on Kotlin/Native.

### T-R1-SEC-01 Platform secret storage and store-key wrapping

- **Objective.** A `SecretStore` and store-key wrapping on all platforms ([architecture §5.2](../phase-1-architecture.md#52-keys)).
- **Specs and ADRs.** ADR-014; original [ADR-005](../../decisions/foundations.md#adr-005-trust-permissions-and-policy) and ADR-006 (credential custody).
- **Depends on.** T-R1-PLAT-01.
- **Components.** The `SecretStore` interface with `put`, `get`, `delete` and `list(prefix)`. Implementations: Android Keystore (AES-GCM wrapping key, StrongBox when available) with EncryptedFile-free storage; iOS and macOS Keychain; Windows DPAPI; Linux Secret Service.
- **Approach.**
  - The store key is generated once and wrapped.
  - Access control (user presence) is added when app lock is on (SEC-02).
  - Secret references are opaque strings.
- **Libraries.** Platform APIs through `expect`/`actual`.
- **Data and contracts.** `secret_ref` naming: `provider/<accountId>`, `t3/<machineId>`, `mcp/<serverId>`.
- **Security.**
  - No secret is ever written to the database, logs or backups by default.
  - Keychain items use `ThisDeviceOnly`.
- **Errors and recovery.**
  - Keystore invalidation (for example after biometric re-enrollment) is detected. The user sees a "Secrets need re-entry" flow, and the store-key path has a recovery via backup.
- **Performance.** Key unwrap ≤ 50 ms.
- **Tests.** Unit tests on JVM with a fake keystore. Platform instrumented tests on the emulator and simulator.
- **Acceptance.** AT-SEC-18 (part).
- **DoD.** A key-hierarchy doc.
- **Deliverables.** `core/secrets`, `platform/keystore`.
- **Risks.** Android Keystore device bugs. Fall back to TEE and record it.

### T-R1-SEC-02 App lock and redacted logging

- **Objective.** Optional biometric or passcode lock, task-switcher blur, and redacted logging.
- **Specs and ADRs.** Product spec S-02; ADR-014.
- **Depends on.** T-R1-SEC-01, T-R1-UI-03.
- **Components.** `AppLock` (BiometricPrompt, LocalAuthentication), a lock screen, a `RedactingLogFormatter` (Kermit).
- **Approach.**
  - Lock on cold start and after a timeout.
  - When lock is on, the key unwrap requires authentication.
  - Logging redacts patterns (keys, bearer tokens, emails, pairing codes) and suppresses content in release builds.
- **Libraries.** androidx.biometric, LocalAuthentication, Kermit.
- **Data and contracts.** Lock settings.
- **Security.** Lock-screen notification redaction defaults (with NOTIF-01). A brute-force fallback goes to the OS passcode.
- **Errors and recovery.** If biometrics become unavailable, fall back to the device credential.
- **Performance.** Unlock to content ≤ 500 ms.
- **Tests.** Redaction unit tests with an adversarial corpus. Lock flows in UI workflows (simulated biometric). HW biometric check.
- **Acceptance.** AT-SEC-18, AT-DIAG-02 (log part).
- **DoD.** The redaction corpus is versioned.
- **Deliverables.** The lock and logging modules.
- **Risks.** None significant.

### T-R1-SEC-03 Egress broker

- **Objective.** The single HTTP and WebSocket client factory, with destination policy, SSRF guards and a request log ([architecture §13](../phase-1-architecture.md#13-security-privacy-and-credential-management-area-21)).
- **Specs and ADRs.** Original AT-EGRESS-01; [native transport egress](../../security/native-transport-egress.md); ADR-011.
- **Depends on.** T-R1-PLAT-01.
- **Components.** `EgressBroker.client(purpose, destination)`, `DestinationPolicy`, `SsrfGuard` (resolve, check, pin), `EgressLog`.
- **Approach.**
  - Ktor engines: OkHttp (Android and JVM) and Darwin (iOS and macOS).
  - The allowlist is computed from configured accounts, servers and machines.
  - `url_read` uses an SSRF-guarded client with IP checks after DNS resolution, plus redirect re-checks.
  - WebSocket support is included for voice.
- **Libraries.** Ktor 3.6.2.
- **Data and contracts.** `egress_log` (destination, bytes, status, purpose; no bodies).
- **Security.** Blocks private, loopback, link-local and metadata IPs for untrusted fetches. TLS from the system store. No proxies are injected.
- **Errors and recovery.** Typed errors mapped to `KiraError.Network`.
- **Performance.** ≤ 2 ms of overhead per request.
- **Tests.** SSRF vector suite, DNS rebinding simulation, allowlist enforcement, and lint enforcement of the single factory.
- **Acceptance.** AT-SEC-19, AT-EGRESS-01.
- **DoD.** The privacy view data source is exposed.
- **Deliverables.** `core/net`.
- **Risks.** Platform DNS APIs for pinning on Darwin. Fall back to connect-time checks.

### T-R1-SEC-04 Effect broker and approvals

- **Objective.** Canonical effect objects, single-use approvals, standing rules, taint escalation, effect states and the reconciliation SPI ([architecture §6.4–6.6](../phase-1-architecture.md#64-effect-broker-and-approvals)).
- **Specs and ADRs.** ADR-013; original ADR-005 and the [effect lifecycle](../../architecture/authority-and-data.md).
- **Depends on.** T-R1-DATA-02.
- **Components.** `EffectBroker`, `CeoCanonicalizer` (RFC 8785), `ApprovalService`, `StandingRules`, the `Reconciler` SPI, `TaintTracker`.
- **Approach.**
  - States: proposed, approved, dispatching, then succeeded, failed or `outcome_unknown`, then reconciled.
  - The approval is consumed in the same transaction as the move to `dispatching`.
  - Proposals expire after 10 min.
  - Approval requests are exposed as a `Flow` for the UI.
  - Voice sessions have no approve capability (type-level).
- **Libraries.** kotlinx.serialization (JCS implementation in Kotlin with property tests).
- **Data and contracts.** The `effect`, `approval` and `standing_rule` tables. The CEO schema.
- **Security.** The hash binds the exact payload. Replay is impossible after consumption. Taint forces fresh approval.
- **Errors and recovery.** Crash during dispatch leads to `outcome_unknown` and reconcile on start. Expired approval leads to re-propose.
- **Performance.** Approval round-trip ≤ 10 ms internally.
- **Tests.** State machine property tests, replay, expiry, taint escalation, and crash-at-every-step tests.
- **Acceptance.** AT-ORCH-03, AT-ORCH-04, AT-LIVE-04 (broker part).
- **DoD.** The CEO schema is documented.
- **Deliverables.** `domain/tools` effect core.
- **Risks.** JCS edge cases (numbers). Property tests against the RFC vectors.

### T-R1-SEC-05 Security hardening and injection red-team

- **Objective.** Threat model, red-team suites, dependency audit and SBOM review before RC.
- **Specs and ADRs.** [Architecture §13](../phase-1-architecture.md#13-security-privacy-and-credential-management-area-21); ADR-013, ADR-017, ADR-018.
- **Depends on.** T-R1-SEC-04, T-R1-ORCH-01, T-R1-MCP-02, T-R1-T3-05, T-R1-TOOL-02.
- **Components.** `testing/eval/injection`, the threat model doc, a security checklist.
- **Approach.**
  - STRIDE per data flow.
  - Build 120 injection cases across web, MCP, T3 transcripts and PDF.
  - Malicious MCP server fixtures: tool description change, oversized output, prompt in schema.
  - Backup tamper cases.
  - Review the egress allowlist.
  - Audit the SBOM licenses.
- **Libraries.** n/a.
- **Data and contracts.** Threat model.
- **Security.** This task is the security gate.
- **Errors and recovery.** Every finding gets a severity, and fixes are tracked to closure before G-RC.
- **Performance.** n/a.
- **Tests.** The red-team suite runs in CI.
- **Acceptance.** AT-SEC-20, AT-T3-08, AT-MCP-04.
- **DoD.** No open high or critical findings.
- **Deliverables.** Threat model, suites, findings log.
- **Risks.** Late findings. Mitigated by running the suite in CI from M3.

### T-R1-CORE-01 Domain model and composition root

- **Objective.** Domain entities, repositories, error model, ID and time utilities, Koin modules and the ViewModel pattern ([architecture §3](../phase-1-architecture.md#3-shared-kotlin-multiplatform-architecture-area-2)).
- **Specs and ADRs.** ADR-013, ADR-014.
- **Depends on.** T-R1-DATA-02.
- **Components.**
  - `core/model` entities: Space, Chat, Message, Part, Attachment, Run, ToolCall, Effect.
  - Repositories, `KiraError`, `Outcome`, `UlidFactory`, `Clock`.
  - The Koin composition in `app/shared`.
  - A base `KiraViewModel`.
- **Approach.** Pure Kotlin domain. Repositories expose `Flow`. Services own their scopes.
- **Libraries.** Koin 4.2.2, kotlinx-datetime, androidx.lifecycle KMP.
- **Data and contracts.** Entity definitions, matching the DATA-02 schema.
- **Security.** Space scoping enforced in repositories.
- **Errors and recovery.** Uniform error mapping.
- **Performance.** n/a.
- **Tests.** Repository tests on the JVM driver.
- **Acceptance.** Supports AT-CHAT-*.
- **DoD.** An architecture decision log entry for any deviation.
- **Deliverables.** The domain core.
- **Risks.** None.

### T-R1-CORE-02 Encrypted attachment store

- **Objective.** Content-addressed encrypted blob storage with metadata extraction ([product spec §3](../phase-1-product-spec.md#3-attachments)).
- **Specs and ADRs.** ADR-014; original R-CHAT-02.
- **Depends on.** T-R1-CORE-01.
- **Components.** `AttachmentStore` (put stream returns sha256, get, ref-count, GC), `ImageProcessor` (downscale, EXIF strip), `PdfInfo` and `PdfTextExtractor` (PDFBox on Android and JVM, PDFKit on iOS and macOS via interop).
- **Approach.** AES-GCM per-blob keys derived via HKDF from the store key. Streaming I/O. GC through the outbox when references drop to 0.
- **Libraries.** okio, PDFBox (Apache-2.0; on Android `pdfbox-android`), platform image APIs.
- **Data and contracts.** The `attachment` table.
- **Security.** EXIF location is stripped by default. Blobs are never stored in plaintext.
- **Errors and recovery.** Partial writes go to a temporary file, then an atomic rename. Corrupt blob detection uses the hash.
- **Performance.** A 20 MB image is processed in ≤ 1.5 s on the reference phone.
- **Tests.** Hash and dedupe, GC, EXIF strip, PDF extraction on fixtures (English and Arabic PDFs).
- **Acceptance.** AT-CHAT-08 (store part), AT-CHAT-06 (GC part).
- **DoD.** Size limits are configurable.
- **Deliverables.** The attachment store.
- **Risks.** Arabic PDF text extraction quality. If it fails, prefer native PDF to providers.

### T-R1-CORE-03 Conversation engine: send, stream, cancel, recover

- **Objective.** The turn state machine, with idempotent send, streaming checkpoints, cancel, retry, regenerate, edit-branch, offline queue and crash recovery ([architecture §8](../phase-1-architecture.md#8-text-streaming-and-conversation-execution-area-9)).
- **Specs and ADRs.** ADR-013, ADR-014; product spec C-05..C-10.
- **Depends on.** T-R1-CORE-01, T-R1-PROV-01.
- **Components.** `MessageService`, `TurnRunner` (hosts the orchestrator later), `StreamCheckpointer`, `OfflineQueue`, `RecoveryOnStart`.
- **Approach.**
  - Persist before network.
  - A cold `Flow` per stream inside the service scope.
  - Checkpoint every 1.5 s.
  - Cancel closes the stream and marks the message `stopped`.
  - On start, mark interrupted.
  - Before ORCH-01 lands, the runner calls the provider directly. ORCH-01 then replaces the inner call.
- **Libraries.** Coroutines.
- **Data and contracts.** Message states.
- **Security.** No content in logs.
- **Errors and recovery.** Network errors leave the message `interrupted`. Provider errors produce typed failure parts. Auth errors open the account fix flow.
- **Performance.** UI-observed token latency ≤ 50 ms after provider bytes arrive. Checkpoint I/O is off the main thread.
- **Tests.**
  - The kill-loop test: 1,000 random kills across states, then invariants checked (no lost or duplicate message).
  - Cancel timing.
  - Offline queue behavior.
- **Acceptance.** AT-CHAT-03, AT-CHAT-04, AT-CHAT-07 (engine part), AT-CHAT-01.
- **DoD.** Invariants documented and enforced by tests.
- **Deliverables.** `domain/conversations` engine.
- **Risks.** Platform background kill timing. Covered by recovery.

### T-R1-CORE-04 Conversation management and export

- **Objective.** Spaces and chats: create, rename, auto-title, pin, move, archive, trash, restore, purge. Per-space settings. Export as Markdown and JSON. Quick-action templates.
- **Specs and ADRs.** Product spec C-01..C-04, C-11..C-13.
- **Depends on.** T-R1-CORE-03, T-R1-DATA-03.
- **Components.** `ChatService`, `SpaceService`, `TitleService` (uses the Fast role once ORCH-02 exists; until then a heuristic first line), `ExportService`, `TemplateService`.
- **Approach.** Trash purge is a scheduled outbox job. Export streams to a user-chosen file through the file picker.
- **Libraries.** NativeCmpKit file picker and share (via the UI).
- **Data and contracts.** Export JSON schema `kira-chat-export-v1`.
- **Security.** Exports are plaintext by user choice, with a warning shown.
- **Errors and recovery.** Purge is idempotent. Export failure leaves no partial file.
- **Performance.** Exporting 10k messages takes ≤ 5 s.
- **Tests.** Lifecycle tests, purge derived-data checks, export schema validation.
- **Acceptance.** AT-CHAT-06, AT-CHAT-09.
- **DoD.** Export format documented.
- **Deliverables.** Management services.
- **Risks.** None.

### T-R1-CORE-06 Diagnostics, privacy view and settings

- **Objective.** The diagnostics screen data, a redacted bundle export, the privacy view (destinations), and the settings store ([product spec S-04, S-05, S-08](../phase-1-product-spec.md#11-settings-onboarding-data-privacy-and-quality)).
- **Specs and ADRs.** Original R-AUDIT-01 and AT-DIAG-01; ADR-011.
- **Depends on.** T-R1-CORE-01, T-R1-SEC-02, T-R1-SEC-03.
- **Components.** `DiagnosticsService` (versions, store size, health checks), `BundleExporter`, `PrivacyViewModel` (from `egress_log`), `SettingsRepository`.
- **Approach.** On-demand health checks. The bundle is a ZIP of the redacted log ring and metadata. Content is excluded unless the user ticks to include it.
- **Libraries.** n/a.
- **Data and contracts.** Bundle manifest.
- **Security.** A redaction scan runs before writing the bundle.
- **Errors and recovery.** A failed health check shows its cause.
- **Performance.** n/a.
- **Tests.** Bundle redaction tests with seeded secrets.
- **Acceptance.** AT-DIAG-02.
- **DoD.** Support doc on how to share a bundle.
- **Deliverables.** Diagnostics.
- **Risks.** None.
