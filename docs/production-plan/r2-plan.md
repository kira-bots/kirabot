# R2 "Kira Home & Reach" preparation plan

Author: Opus 5.5. Date: 2026-11-29 (Africa/Cairo). Status: **proposed draft, not started.**
- The user asked for R2 to be prepared, not implemented. No R2 task has been executed.
- The task and acceptance IDs here are provisional. They are **not** counted in the canonical graphs, catalog or traceability until R2 planning is accepted (§12).
- This plan refines [phased-roadmap.md §3](phased-roadmap.md#3-r2-kira-home--reach). Where the two differ, the roadmap stays authoritative until the proposed decisions in §4 are accepted.

## 1. Why R2 cannot start yet

R1 is not qualified. The independent reviews of 2026-11-28 and 2026-11-29 (commits `dbc2cf0` and `29ba337`) found three things:
- the apps do not start Kira Core (#7);
- several security controls are incomplete (#2, #4, #5, #8, #17);
- the qualification evidence overstates what ran (#6, #16).

R2 builds directly on R1's store, event log, effect broker and orchestrator. Building replication or remote dispatch on top of them before they work would multiply every defect across devices.

**Entry gate G-R2-0.** R2 work begins only when all of the following hold:

1. Every R1 issue labeled high severity is closed with linked GitHub Actions evidence on the commit that closes it: #2, #4, #5, #7, #8, #12, #17, #18, #23.
2. Each medium issue (#9, #10, #11, #13, #14, #15, #19–#22, #24–#30) is closed, or is moved to R1.1 with a written reason.
3. Integration and UI suites, including device tests, pass on the R1 release candidate commit. That includes the Android gallery, after moving ui-test-actions to v4.1.1 or later (#6).
4. The physical-device rows in [r1-device-matrix.md](../qualification/r1-device-matrix.md) are signed off by the owner on real hardware.
5. The owner explicitly authorizes R2 implementation (CLAUDE.md: R2–R4 need approval).

Status update, 2026-11-29: the other agent closed #1–#31 and #34 by `cfb6ee8`. A targeted re-check confirmed the code changes for #17, #19, #23 and #34. It also found that #18's retrieval and the space isolation are not wired in the app (#35, high: an isolated space receives personal memories). Items 1–3 of this gate therefore still need #35, #36 and #37 resolved or moved to R1.1 with a written reason, plus semantic UI evidence on iOS and macOS ([PR #38](https://github.com/kira-bots/kirabot/pull/38)).

## 2. R1.1 closure milestone (prerequisite, part of R1)

This is not R2 work. It is the remaining R1 work, ordered so that R2 inherits a sound base. Each item names its issue.

| Order | Work | Issues |
| --- | --- | --- |
| 1 | Composition root: start Kira Core in all three apps, wire every screen to view models, add the Android permissions | #7, #23 |
| 2 | Security fixes: CSPRNG, OAuth state, catalog key, broker bypass, wrapper escaping, taint for local writes and `url_read` | #2, #4, #5, #8, #17 |
| 3 | Honest outcomes: dispatch after approval, reconcile at startup, T3 `isError`, truncated streams | #9, #12, #15, #26 |
| 4 | Prompt correctness: active branch only, context budget, `ContextAssembler` wired, planner schema | #18, #19, #20 |
| 5 | Money: usage normalization, budget on every path, voice metering | #21 |
| 6 | Robustness: client reuse, turn races, MCP protocol, attachments | #24, #25, #27, #28 |
| 7 | Privacy: event log content, backup completeness, memory extraction | #13, #14, #29 |
| 8 | Platform: real notifier, scheduler, calendar, audio, share-in; LAN servers; release packaging | #10, #22, #23, #30 |
| 9 | Evidence: honest status docs, real red-team and live suites, signed release builds | #1, #3, #6, #16, #31 |
| 10 | Found after the 2026-11-29 fixes: memory isolation and retrieval wiring, desktop accessibility (Windows Access Bridge, Linux limits), store-open failure handling | #35, #36, #37 |

Item 7 matters most for R2, because R2 replicates the event log (§5.2). The event log must hold no plaintext user content, or must hold it encrypted per space, **before** it becomes a replication stream (#29).

## 3. R2 objective, scope and non-goals

**Objective.** Continuity and reach. A user-owned, always-on Kira Home keeps working while phones sleep: T3 monitoring, recurring reminders and connectors. Phones and desktops become first-class clients of it.

**In scope.** All of these come from the roadmap:
- `kirad` on macOS, Linux and Windows, plus a container image;
- pairing;
- moving a space's authority to Home;
- read and write clients;
- presence-signed approvals;
- background T3 monitoring;
- recurrence and missed-run policy;
- Google Calendar (and Gmail, behind a gate);
- a cascaded voice pipeline with local voice-activity detection (VAD);
- on-device embeddings;
- Windows and Linux distribution;
- widgets;
- an evaluation of the Mac App Store.

**Non-goals.** Unchanged from the roadmap:
- multi-master sync;
- workflows;
- a companion app;
- a local LLM (R4);
- any Kira account, telemetry or publisher-run relay in the **baseline**.

## 4. Decisions proposed for R2 (to become ADR-022 onwards)

The user asked for the plan to choose. Each choice gives its reasoning and the condition that would reopen it.

### R2-D1. Push (open since [ADR-011](../decisions/production-phasing.md#adr-011-r1-topology-standalone-devices-with-direct-t3-connections))

**Choice:** options 2 and 3 for the R2.0 baseline, with option 1 designed but shipped only as an opt-in R2.x feature behind its own ADR.
- **Reminders need no push.** Home replicates the reminder schedule to every client, and each client schedules **local** notifications ahead of time, as R1 does. The 64-slot iOS cap is handled by refilling on each sync.
- **Time-sensitive events** (T3 milestones, approvals, connector alerts):
  - desktop clients hold a live event stream to Home;
  - Android uses WorkManager periodic sync (15 min floor), plus an optional user-enabled foreground "stay connected" mode while on Wi-Fi;
  - iOS uses `BGAppRefreshTask` (best effort, no timing guarantee), and the UI says so.
- **Why:** this keeps "no publisher infrastructure". APNs and FCM both need publisher-held credentials.
- **Reopen if:** beta users report that missed T3 or approval events are a top-three complaint. Then build the opt-in minimal push relay (the original P4 relay) under a separate ADR with its own threat model.

### R2-D2. Home reachability

**Choice:** LAN first, plus a user-chosen overlay network (WireGuard or Tailscale) or reverse proxy. Kira runs no relay or rendezvous service.
- Discovery on the LAN uses mDNS (`_kira-home._tcp`).
- Remote access uses an address the user configures.
- **Why:** this is the only option with no publisher service. Overlay networks are common among the target users, who already run T3 Code machines.

### R2-D3. Pairing and transport security

**Choice:**
- Home shows a QR code containing its static public key, its address and a single-use pairing secret valid for 10 minutes.
- The client and Home run an authenticated Noise `XX` handshake that pins Home's key from the QR code. The client's device key is enrolled during that handshake.
- All later traffic is TLS 1.3 with both sides' keys pinned (no web PKI). Device revocation happens on Home.
- **Why:** this gives mutual authentication with no CA and no accounts, and resists a man in the middle on the LAN.
- **Proof gate:** a cryptographic review of the handshake, and an interoperability test across JVM, Android and iOS in CI.

### R2-D4. Authority move and replication

**Choice:** one-way replication from the authority. Clients receive authoritative event-log entries and send **commands**: send message, approve, create reminder and so on. They never send rows.
- Moving a space follows the transfer contract of [ADR-001](../decisions/foundations.md#adr-001-placement-and-project-authority):
  1. freeze the space on the old authority;
  2. ship a snapshot plus the log tail;
  3. bump `epoch` on Home;
  4. make the old device a client.
- Restored or cloned lineages quarantine consequential connections, as in R1.
- A client keeps a read cache and an offline command queue. Commands queued offline carry a `client_command_id` for idempotency and are re-validated by Home on arrival.
- **Why:** this avoids multi-master conflict resolution, which is a non-goal, and reuses the R1 rule of one authority per space.

### R2-D5. Approvals on a remote authority

**Choice:**
- **Signing on the client:** an approval for an effect is signed on the client with a presence-gated device key: biometric or device credential, using Android Keystore `setUserAuthenticationRequired` or iOS Keychain `.userPresence`. The signature covers the exact CEO hash.
- **Checks on Home:** before dispatch, Home checks that the signature is valid, that the device is enrolled and not revoked, that the approval is fresh (under 10 minutes), and that the CEO hash matches.
- **Standing rules:** these stay local to the authority. They can be created only from an untainted run, as in R1.

### R2-D6. Google connectors

**Choice:**
- **Calendar first:** Google Calendar read and write ships first. Writes are external writes through the effect broker.
- **Gmail later:** Gmail is read-only in R2 and is gated on the restricted-scope security assessment (CASA), which has a cost and lead time.
- **Bring your own client:** both connectors also support "bring your own Google Cloud OAuth client", so advanced users are not blocked by verification.
- **Reopen if:** CASA cost or timeline is unacceptable. Gmail then moves to R3.

### R2-D7. Voice cascade and embeddings

**Choice:**
- **VAD:** local voice-activity detection runs on the platform audio layer. Speech-to-text goes through a provider or the platform's on-device engine, and text-to-speech through a provider or the OS. This sits beside R1's native speech-to-speech, not in place of it.
- **Embeddings:** on-device embeddings use a small multilingual model that covers Arabic and English, run through a platform runtime. The model choice is an R2-M0 spike with a measured quality and latency gate. Vectors stay int8 (R1 format), and the model ID is recorded per vector so mixed-model indexes are never compared.

### R2-D8. Distribution

**Choice:**
- **Platforms:** a notarized macOS DMG, a signed Windows MSI, Linux `.deb` and AppImage packages, and a container image for `kirad`, signed with cosign keyless signing from GitHub OIDC.
- **Mac App Store:** an evaluation only (sandbox constraints on `kirad`), with a written outcome.
- **Release manifest:** every artifact is listed in the Ed25519-signed release manifest, which needs a real, owner-held key (see #31).

## 5. Architecture additions

### 5.1 Components

| Component | Module (proposed) | Notes |
| --- | --- | --- |
| Home daemon | `app/home` (`kira.jvm.app`) | Headless Kira Core on the JVM. A service unit for systemd, launchd and Windows services, plus a container entry point. |
| Host API | `core/hostapi` | Implements the [control plane](../api-specifications/control-plane.md) §5 HTTP API and the §6 event stream (cursors, gaps, ordering). |
| Pairing and device keys | `core/pairing` | Noise XX, QR payload, enrollment, revocation list. |
| Replication | `domain/replication` | Authority event feed, client cache, command queue, epoch and lineage checks. |
| Presence approvals | `domain/tools` (extend) | Signed approvals and permit verification (control plane §7.4). |
| Scheduler | `domain/notifications` (extend) | Recurrence (RFC 5545 RRULE subset), missed-run policy, Home-side execution. |
| Google connectors | `integrations/google-calendar`, `integrations/gmail` | Effect connector SPI (control plane §7). |
| Voice cascade | `domain/voice` (extend), `platform/audio` | VAD, STT and TTS ports. |
| Embeddings | `platform/embeddings` | On-device model runtime port. |
| Widgets | `app/android` (Glance), iOS WidgetKit extension | Read-only Today card and quick actions. |

The module rules in `CONTRIBUTING.md` and `checkEgressChokePoint` apply unchanged. Home's listener is **inbound**, which the R1 egress broker never needed. It gets its own choke point (`core/hostapi`), with a lint rule that forbids opening server sockets anywhere else.

### 5.2 Data

- Schema v2 adds `device`, `device_key`, `revocation`, `replication_cursor`, `client_command`, `recurrence` and `connector_account`. Migrations use the R1 snapshot-and-restore path and must pass `verifyMigrations` (frozen `1.db`).
- The event log becomes the replication source. Before that, **#29 must be fixed**: payloads hold IDs and sizes, or are encrypted with a per-space key that is shared with enrolled devices.
- Compaction must never drop events a client has not acknowledged. Instead, a client that falls behind past the horizon gets a snapshot.

### 5.3 Security model additions

- **New attack surface:**
  - an inbound listener;
  - paired-device impersonation;
  - stolen client devices;
  - replay of approvals;
  - a malicious LAN;
  - container escape. Home runs as non-root with a read-only root filesystem.
- **Required tests:**
  - pairing man-in-the-middle;
  - replayed and expired approvals;
  - a revoked device's command;
  - a forged epoch or lineage;
  - oversized and malformed host API input (control plane §10);
  - a fuzzing job for the host API and the Noise handshake.

## 6. Milestones

| Milestone | Goal | Exit evidence (GitHub Actions unless marked) |
| --- | --- | --- |
| R2-M0 | Spikes and decisions: Noise libraries per platform, on-device embedding model, BGAppRefresh and WorkManager behavior, CASA quote, Mac App Store sandbox | Written spike reports with measurements, and ADR-022+ accepted by the owner |
| R2-M1 | Home foundation: `kirad` boots Kira Core, host API skeleton, service units, container image | Host starts on ubuntu, macos and windows runners; the container runs under `docker run` in CI; host API contract tests pass |
| R2-M2 | Pairing and device keys | Interoperability test between JVM, Android emulator and iOS simulator against Home in one workflow; revocation test |
| R2-M3 | Replication and authority move | Two-client test (emulator plus desktop) against Home; move-space test with a kill-loop during the move (extends the R1 durability loop) |
| R2-M4 | Presence approvals and remote dispatch | Signed-approval tests; replay and expiry rejected; effect outcomes stay honest across a Home restart |
| R2-M5 | Background T3 and scheduler | T3 polling on Home against a recorded T3 fixture; recurrence across DST in Africa/Cairo and America/New_York; client local-notification refill |
| R2-M6 | Google Calendar (and Gmail if CASA allows) | Contract tests on recorded fixtures; one budget-capped live test against a test Google account (owner provides) |
| R2-M7 | Voice cascade and on-device embeddings | Arabic and English WER on **real recorded audio fixtures** (not hard-coded strings, see #16); embedding recall and latency against the M0 gate |
| R2-M8 | Distribution and widgets | Signed and notarized artifacts; ui-test-actions smoke on **release** builds on all five targets |
| R2-M9 | Qualification | Full suites green on the RC commit; owner-run physical rows (iPhone, Android phone, Apple Silicon Mac, Windows and Linux host); honest qualification report |

## 7. Provisional task list

The lanes reuse R1 names where they fit. HOST, SYNC and CONN are new. Dependencies are shorthand here; the canonical edge table is written when R2 planning is accepted (§12).

| ID | Task | Depends on |
| --- | --- | --- |
| T-R2-PLAT-01 | R2-M0 spikes and decision records | G-R2-0 |
| T-R2-HOST-01 | `app/home` module, headless Core boot, config, logging | PLAT-01 |
| T-R2-HOST-02 | Host API (control plane §5) with input limits and error model | HOST-01 |
| T-R2-HOST-03 | Event stream with cursors and gap handling (control plane §6) | HOST-02 |
| T-R2-HOST-04 | Service units (systemd, launchd, Windows service) and container image | HOST-01 |
| T-R2-HOST-05 | Inbound listener choke point and lint rule | HOST-02 |
| T-R2-SEC-01 | Device keys with presence gating (Android, iOS, desktop) | PLAT-01 |
| T-R2-SEC-02 | Noise XX pairing, QR payload, enrollment | SEC-01, HOST-02 |
| T-R2-SEC-03 | Mutual pinned TLS and revocation | SEC-02 |
| T-R2-SEC-04 | Host API fuzzing and threat-model tests | HOST-05, SEC-03 |
| T-R2-DATA-01 | Schema v2 and frozen v1 migration tests | PLAT-01 |
| T-R2-DATA-02 | Event-log payload policy (no plaintext, or per-space encryption) | DATA-01 |
| T-R2-SYNC-01 | Authority feed and client read cache | HOST-03, DATA-02 |
| T-R2-SYNC-02 | Client command queue with idempotent `client_command_id` | SYNC-01 |
| T-R2-SYNC-03 | Space authority move (freeze, snapshot, epoch bump, demote) | SYNC-02 |
| T-R2-SYNC-04 | Lineage quarantine for restored or cloned Homes | SYNC-03 |
| T-R2-EFF-01 | Signed approvals and Home-side permit verification | SEC-03, SYNC-02 |
| T-R2-EFF-02 | Remote dispatch with honest outcomes across restarts | EFF-01 |
| T-R2-NOTIF-01 | Recurrence (RRULE subset) and missed-run policy | DATA-01 |
| T-R2-NOTIF-02 | Client local-notification refill from the replicated schedule | NOTIF-01, SYNC-01 |
| T-R2-NOTIF-03 | Android WorkManager sync and optional foreground mode | SYNC-01 |
| T-R2-NOTIF-04 | iOS BGAppRefresh sync and an honest timing UI | SYNC-01 |
| T-R2-T3-01 | Home-side T3 monitoring and milestone fan-out | SYNC-01 |
| T-R2-CONN-01 | Google OAuth (Kira client and bring-your-own client) and the connector account model | DATA-01 |
| T-R2-CONN-02 | Google Calendar read and write connector | CONN-01, EFF-02 |
| T-R2-CONN-03 | Gmail read-only connector (CASA gate) | CONN-01 |
| T-R2-VOICE-01 | Local VAD and cascade pipeline | PLAT-01 |
| T-R2-MEM-01 | On-device embedding runtime and model-tagged vectors | PLAT-01 |
| T-R2-UI-01 | Home pairing, device list, authority move UI | SEC-02, SYNC-03 |
| T-R2-UI-02 | Widgets (Glance, WidgetKit) | SYNC-01 |
| T-R2-REL-01 | Tier B signed distribution and cosign container signing | HOST-04 |
| T-R2-REL-02 | Mac App Store evaluation record | PLAT-01 |
| T-R2-QA-01 | Multi-device CI harness (emulator, simulator, desktop and Home in one workflow) | HOST-03 |
| T-R2-QA-02 | Real-audio WER fixtures and the embedding eval | VOICE-01, MEM-01 |
| T-R2-QA-03 | R2 qualification report and owner device sign-off | every other task |

Provisional totals: 35 tasks. Edge, wave and longest-chain counts are computed only when the graph is accepted.

## 8. Testing and CI (rules carried over from R1)

- **GitHub-hosted runners only.** All execution runs on GitHub-hosted runners (the standing instruction). Real app interaction uses ui-test-actions, pinned to a release that includes the Compose dialog fix (v4.1.1 or later).
- **Multi-device tests:** a single workflow job starts Home (the JVM or the container) and attaches an Android emulator and a desktop client, so replication and approvals are tested end to end. iOS simulator jobs connect to a Home started on the same macOS runner.
- **Live provider and connector checks:** these run only on `schedule` or `workflow_dispatch`, from protected environments, with budget-capped keys and the cheapest suitable models. They never run on pull requests (the R1 workflow policy).
- **Physical devices:** physical-device behavior is never labeled verified unless the owner ran it. The R2 device matrix lists each row and the hardware it needs.

## 9. Acceptance (provisional IDs)

AT-R2-PAIR-01..04, AT-R2-SYNC-01..06, AT-R2-MOVE-01..03, AT-R2-APPROVE-01..04, AT-R2-RECUR-01..03, AT-R2-BG-01..04, AT-R2-CONN-01..05, AT-R2-VOICE-01..03, AT-R2-EMB-01..02, AT-R2-DIST-01..04, AT-R2-SEC-01..06.

These map to the original AT-PLACE-03/04/07, AT-API-*, AT-SYNC-01, AT-CONNECT-01..04, AT-NOTIFY-* and AT-HOST-01 named in the roadmap. Each AT is written with its proof gate when the specs are drafted.

## 10. Risks

| Risk | Impact | Mitigation |
| --- | --- | --- |
| R1 defects carried into replication | High | Gate G-R2-0; DATA-02 before SYNC-01 |
| iOS background limits make T3 alerts late | Medium | Honest UI; desktop live stream; opt-in relay (R2-D1) as the reopen path |
| Pairing or crypto design flaw | High | External review at R2-M2; standard Noise patterns only; fuzzing |
| CASA cost and timeline | Medium | Calendar first; bring your own OAuth client; Gmail can move to R3 |
| Home support burden (OS services, containers, NAS) | Medium | Supported matrix limited to systemd, launchd, Windows service and Docker; diagnostics bundle |
| On-device embedding quality in Arabic | Medium | M0 measured gate; keep the provider-embedding fallback |
| Inbound listener exposed to the internet by mistake | High | Bind to LAN or overlay by default; refuse `0.0.0.0` without confirmation; mutual TLS only |

## 11. What the owner must provide for R2

1. Authorization to start R2 (after G-R2-0).
2. Decisions on ADR-022+ (§4), especially R2-D1 push and R2-D6 Gmail and CASA.
3. Accounts and credentials:
   - Apple Developer (notarization, WidgetKit, BGTask entitlements);
   - Google Cloud project and test Google account for connectors;
   - a Windows code-signing certificate;
   - an Ed25519 release key held by the owner (#31).
4. Hardware for physical rows: a host machine for `kirad` (Mac, Linux or Windows), an iPhone, an Android phone and an Apple Silicon Mac.

## 12. Bookkeeping when R2 planning is accepted

- Move the accepted decisions into `docs/decisions/` as ADR-022 onwards.
- Write `phase-2-task-graph.md` with the canonical edge table, waves and longest chain, plus the R2 task packs whose "Depends on" lines match it.
- Add R2 rows to `testing/traceability.md`, and the R2 AT IDs to the R2 product spec.
- Update the stated totals in `production-plan/README.md`, `planning-status.md` and `CLAUDE.md`.
- Re-run the static link, anchor, DAG and coverage checks described in [cross-review.md §4](cross-review.md#4-validation-performed).
