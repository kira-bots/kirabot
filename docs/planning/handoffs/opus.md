# Opus checkpoint

Owner: Opus 5.5 (High). Planning date: 2026-11-23 (Africa/Cairo). Status: **Stage C/D complete. Neon's formal review and Astra's control-plane inspection are answered in the owned specs ([review §7](../reviews/opus.md#7-final-targeted-revision-after-neon-and-astra-reviews)). The foundation documentary contracts are ready for Sol's adoption check; live proof gates remain open.** Nothing is accepted. Every performance number is a hypothesis with a named proof gate, and no runtime behaviour was observed.

## Files (owned exclusively)

| File | Purpose | State |
| --- | --- | --- |
| [reviews/opus.md](../reviews/opus.md) | Stage C critique of Astra, responses to Astra's objections, ADR disposition table for peer critique | Written |
| [architecture/system.md](../../architecture/system.md) | Trust, component and deployment diagrams, device tiers, F-PLACEMENT | Draft |
| [architecture/authority-and-data.md](../../architecture/authority-and-data.md) | Data model, state machines, transactions, leases, recurrence, recovery, backup, sync (F-DATA, F-SYNC) | Draft |
| [security/trust-and-permissions.md](../../security/trust-and-permissions.md) | Threat model, identity, grants, approvals, encryption, egress (F-IDENTITY, F-TOOLS, F-AUDIT) | Draft |
| [api-specifications/control-plane.md](../../api-specifications/control-plane.md) | Domain interface, host HTTP and event schemas, canonical state names | Draft |
| [decisions/foundations.md](../../decisions/foundations.md) | ADR-001 to ADR-005 | Proposed |
| [implementation-tasks/foundation.md](../../implementation-tasks/foundation.md) | T-* tasks P0–P4, proof gates | Draft |
| [research/koog.md](../../research/koog.md), [agent-frameworks.md](../../research/agent-frameworks.md), [stack.md](../../research/stack.md) | Phase A/B research, with the Stage C corrections appended | Corrected |

No other workstream's files were edited.

## Evidence checks performed in Stage C (2026-11-23, public, unauthenticated)

- **Koog source at tag 1.3.0 (raw files):**
  - `Persistence.kt`: the non-atomic `getLatestCheckpoint + 1` version allocation at L151–159.
  - `AIAgentSubgraphBuilder.kt`: `fork()` at L466, plus the explicit "Checkpoints are not supported in parallel execution" guard at L469–473.
  - `AIAgentGraphStrategy.kt` L213: the restore lookup.
- **Koog issue #2051 (HTML):** open, no PR, last comment 2026-06-09. The `develop` repro is at `6a35c2d`.
- **Koog latest release:** the GitHub release redirect and Maven still show 1.3.0.
- **MAF:**
  - The GitHub repo and `/releases` return 404.
  - `aka.ms/agent-framework` redirects to Learn, which is live.
  - PyPI `agent-framework` 1.26.0 was uploaded 2026-11-12 and `agent-framework-core` carries a Production/Stable classifier. NuGet `Microsoft.Agents.AI` is 1.28.0.
  - The Semantic Kernel README states that MAF is the successor, at 1.0 with long-term support. SK itself is still released (PyPI 1.47.0 on 2026-11-05, NuGet 1.82.0).
  - The AutoGen repo was archived on 2026-11-20 and is read-only.
- **Licenses (raw LICENSE files):** SQLCipher is BSD-style (Zetetic), SQLite3MultipleCiphers MIT, sqlite-vec MIT/Apache dual, SQLDelight Apache-2.0, pgvector PostgreSQL License, cryptography-kotlin Apache-2.0, DBOS Java MIT, Temporal MIT, libsodium ISC, llama.cpp MIT, LiteRT-LM Apache-2.0, MLC-LLM Apache-2.0. The MCP kotlin-sdk is moving from MIT to Apache-2.0.
- **Versions:**
  - Maven Central: sqlcipher-android 4.20.0, SQLDelight 2.4.1, sqlite-jdbc 3.54.1.0, cryptography-kotlin 0.6.0, DBOS 1.3.0, Temporal SDK 1.41.1, MCP kotlin-sdk 0.16.0.
  - Google Maven: Room 2.8.5, Room 3 3.0.3 (with iOS artifacts).
  - PyPI: sqlite-vec 0.1.9.
- **Platform docs:**
  - Apple: Keychain accessibility classes, `completeUntilFirstUserAuthentication`, `BGProcessingTaskRequest`, `BGContinuedProcessingTaskRequest` (iOS 26), Foundation Models (iOS/macOS 26) and its availability reasons (`deviceNotEligible`, `appleIntelligenceNotEnabled`, `modelNotReady`), and APNs token auth, which requires the publisher's Team ID and key.
  - Android: `KeyGenParameterSpec.Builder` (`setUnlockedDeviceRequired`, `setUserAuthenticationParameters`, StrongBox), the WorkManager persistent-work page (exact alarms through AlarmManager), and ML Kit GenAI / AICore.
  - Other: SQLite WAL (no network filesystem), FCM server auth (service account), UnifiedPush home page, and the LiteRT-LM README (Kotlin and C++ stable, Swift early preview).
- **Arithmetic:** both weighted matrices were re-run by script. All totals match, weights sum to 100, and there is no A3 total of 350 (A3 is 340; 350 is ADK).
- **Not done:** GitHub REST API (rate-limited, reset not reached), builds, devices, accounts.

## Baseline decisions proposed (detail in ADRs)

1. One authority per project. Local by default. Explicit transfer: prepare, drain, relinquish, activate. Restore forks the lineage into `recovery`, with a per-connection quarantine lift.
2. A KMP Kira Core runs in-process on Android, iOS and desktop. The same core is the optional headless `kirad` host. The UI is Compose MP with native escape hatches.
3. The run loop, journal and effect broker are Kira-owned. Koog stable prompt executors are an optional adapter. No Koog Persistence, no fork.
4. The product-owned SQLite journal runs everywhere. Postgres, DBOS or Temporal are secondary host adapters with switch triggers. No multi-master sync. Replicas are read caches plus intent submission.
5. Identity is device keys, with no accounts. Pairing uses pinned mTLS, with request signing as the alternative. Approvals are canonical JCS-digest and single-use. All traffic goes through a single egress broker. Untrusted context escalates direct mode to review mode.

## Changes caused by Astra

H2 is no longer a full-product alternative, because standalone is pass/fail. DBOS moves from primary to secondary. Koog is demoted from the runtime to an optional adapter. Content encryption and key custody are now separate requirements. Flutter is dropped as the fallback in favour of native UI over the shared core.

## Changes caused by Neon

Neon's research landed mid-pass and was reviewed in [review §6](../reviews/opus.md#6-review-of-neons-phase-ab-findings).

**Adopted:**

- Polling-first connector modes by placement ([system §7.1](../../architecture/system.md#71-connector-modes-by-placement)). Webhooks are optional and need user-provided ingress.
- A new `privileged` op class, plus the risk-class mapping.
- `spoken_audio_offset_ms` in `voice.turn_commit`.
- Gmail `Message-ID` as a `natural_key` reconcile.
- The SPI `sync` field.
- `kirad` packaging: Developer ID with `SMAppService`, MSIX Full Trust, `systemd --user`, and a headless Linux keyfile or passphrase.
- An Android FGS time cap in T-P0-PLAT-03.
- T-P0-SCOPE-04, the polling budget probe.

**Rejected as the baseline:**

- The Kira Hosted Service as the primary control plane. It is reframed as the optional `kirad`, which is Neon's own fallback.
- Thin mobile clients.
- Desktop-first phase ordering.
- Telegram as an approval channel. It is kept for redacted wake hints only.

**Received from Neon since:** the formal review ([reviews/neon.md](../reviews/neon.md)), RISK-K-03 answered (kotlin-sdk 0.16.0 stops at `2025-11-25`; Neon owns a dual-version adapter), UnifiedPush scoped to P3 Android and Linux, and ADR-007/008 ([decisions](../../decisions/voice-and-connectors.md)), which I accept with conditions C7-1..C7-5 and C8-1..C8-6 ([review §7.3](../reviews/opus.md#73-independent-critique-of-adr-007-and-adr-008)).

**Still open with Neon:** whether Gmail preserves a client `Message-ID`; S2S provider-hosted tool fields; CASA exposure for a bring-your-own OAuth client; AT-CONNECT ID drift and the Android/iOS floor in edge tasks.

## Open uncertainties that require P0 probes (no user-preference gates)

1. Device tier thresholds for local inference (T-P0-PLAT-01).
2. Koog on iOS and R8 (T-P0-RT-01/03).
3. SQLCipher or SQLite3MC with temp store and WAL under canary scan (T-P0-SEC-01).
4. Client certificates on Ktor Darwin and OkHttp (T-P0-SEC-04).
5. Lateness of BGTask and WorkManager wakes (T-P0-PLAT-03).
6. Kotlin/Native core size and memory (T-P0-PLAT-02).
7. FTS5 availability in the bundled SQLite driver on iOS (T-P0-DATA-03).

Each one has a reversible default and a fallback in [foundation tasks](../../implementation-tasks/foundation.md).

## Where other workstreams must adapt

- **Astra:**
  - Use the canonical state names in [control plane §3](../../api-specifications/control-plane.md#3-canonical-names-and-state-owners), for example `dispatch_started` and `outcome_unknown`.
  - Budget scopes have no cross-authority global cap.
  - "Attested local" is not "verified local".
  - Re-resolve the route at dispatch.
  - Remove the remote-push assumption from the baseline.
- **Neon:**
  - Implement connectors against the effect SPI ([control plane §7](../../api-specifications/control-plane.md#7-effect-connector-spi-contract-for-neon)), polling-first, declaring `idempotency`, `reconcile` and `sync` per operation.
  - Replace "Kira Hosted Service" with optional `kirad` in ADR-007 and ADR-008 primaries.
  - Treat phones as full Core clients in the platform matrix.
  - The standalone voice path must not need an SFU.
- **Sol:** reconcile the T-* IDs into the central traceability table. ADR-006, ADR-007 and ADR-008 must not contradict ADR-001 and ADR-005 on credential residence and egress.

## Compatibility observed at handoff (read-only check of peer files)

- **[ADR-006](../../decisions/provider-and-context.md) (Astra) is consistent with ADR-001, ADR-004 and ADR-005.** It adopts:
  - `route_changed` at every attempt;
  - `waiting(credential)`;
  - daemon-attested and OS-attested local as separate tiers;
  - reservations owned by the project authority;
  - no cross-authority cap;
  - a second full reservation before a replacement attempt.
  
  No conflict found.
- **Task IDs.** [Astra's product tasks](../../implementation-tasks/product.md) cite my phased IDs correctly: T-P0-PLAT-01/02, T-P0-RT-01, T-P0-SEC-01, T-P0-SCOPE-01, T-P1-RT-01, T-P1-SEC-01/02 and T-P1-EFF-03. They also use unphased IDs (`T-PLACE-01`, `T-EGRESS-01`, `T-COST-01`, `T-ROUTE-01`) that [foundation tasks](../../implementation-tasks/foundation.md) does not define. **Sol** should map them in the [dependency graph](../../implementation-tasks/dependency-graph.md). My suggested mapping:
  - T-PLACE-01 → T-P2-HOST-04 and T-P0-PLAT-01;
  - T-EGRESS-01 → T-P0-SCOPE-01 and T-P1-SEC-02/04;
  - T-COST-01 → T-P1-EFF-03.
- **External link check.** All 86 cited URLs return 200 except `github.com/microsoft/agent-framework`, which is cited *because* it returns 404.

## Final targeted pass (2026-11-23)

- Edited only the owned files listed in [review §7.7](../reviews/opus.md#77-exact-edits-in-this-pass).
- New IDs: T-P2-EFF-06; AT-DATA-07/08, AT-SEC-12..14, AT-API-07..09. Widened: AT-API-03, AT-PLACE-03. No existing T-* ID was renamed or removed.
- Read-only link and anchor check over all of `docs/` (relative links plus GitHub-style heading slugs): **0 unresolved** after this pass. No external URL fetched.
- No hardware, fault, power-loss, security or provider test was executed. Every pass condition is a future oracle.
