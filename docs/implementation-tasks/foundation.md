# Foundation implementation tasks (P0–P4)

Owner: Opus 5.5 (High). Date: 2026-11-23. Status: **planning only. No task here has been executed or authorized.** Revised 2026-11-23 after Neon's and Astra's reviews ([change log](../planning/reviews/opus.md#7-final-targeted-revision-after-neon-and-astra-reviews)); task IDs are unchanged, one task (T-P2-EFF-06) is added. The [full-plan reconciliation](../planning/reviews/full-plan-reconciliation.md) of 2026-11-23 adds T-P0-SEC-05, T-P0-SCOPE-05, T-P1-DATA-07, T-P1-SEC-09, T-P1-RT-04, T-P2-DATA-08, T-P2-SEC-10 and T-P2-HOST-05, and the exact prerequisites below match the [dependency graph](dependency-graph.md). Every task requires a later implementation authorization. P0 tasks are proof probes whose results can change the ADRs. Each P0 task names a reversible default and its own fallback, so that no decision waits on a user preference.

- IDs: `T-<phase>-<lane>-<nn>`.
- Lanes: `PLAT` (platform/engine), `RT` (runtime adapters), `DATA` (journal/storage), `SEC` (security), `SCOPE` (scope/egress probes), `CORE` (shared SDK), `EFF` (effects/policy), `HOST` (optional host), `SYNC`, `DELIV`, `MVP`.
- Complexity: S ≤ 3 days, M ≤ 2 weeks, L ≤ 6 weeks, XL > 6 weeks (one engineer, rough).
- Acceptance IDs link to [system](../architecture/system.md), [authority and data](../architecture/authority-and-data.md), [trust](../security/trust-and-permissions.md), [control plane](../api-specifications/control-plane.md) and the [test strategy](../testing/strategy.md).
- **Other owners:** Astra's tasks are `T-P*-PROD-*` in the [product pack](product.md) (registry, profiles, product UX). Provider adapters beyond the first OpenAI-compatible one are T-P1-RT-04 here, and the embedding store is T-P2-DATA-08. Neon's tasks are `T-P*-NEON-*` in the [edge pack](edge.md), covering connectors (polling-first, against the effect SPI), voice and media, platform shells, notifications, packaging, and store review gates (Play FGS video, App Store 2.5.4/4.5.4, notarization). This plan only specifies the interfaces they consume.

## Dependency graph

```mermaid
flowchart LR
  subgraph P0["P0 proof (parallel lanes)"]
    PL1[T-P0-PLAT-01 tiers] ; PL2[T-P0-PLAT-02 K/N core] ; PL3[T-P0-PLAT-03 OS wake] ; PL4[T-P0-PLAT-04 UI matrix]
    RT1[T-P0-RT-01 Koog vs direct] ; RT2[T-P0-RT-02 Koog regress] ; RT3[T-P0-RT-03 R8/align]
    D1[T-P0-DATA-01 driver] ; D2[T-P0-DATA-02 crash+rate] ; D3[T-P0-DATA-03 FTS/vec] ; D4[T-P0-DATA-04 tz]
    S1[T-P0-SEC-01 canary enc] ; S2[T-P0-SEC-02 crypto/KDF] ; S3[T-P0-SEC-03 key classes] ; S4[T-P0-SEC-04 mTLS] ; S5[T-P0-SEC-05 first-packet egress]
    SC1[T-P0-SCOPE-01 egress harness] ; SC2[T-P0-SCOPE-02 push scope] ; SC3[T-P0-SCOPE-03 asset licences] ; SC4[T-P0-SCOPE-04 polling budget] ; SC5[T-P0-SCOPE-05 native deps]
  end
  subgraph P1["P1 standalone MVP"]
    C1[T-P1-CORE-01/02 domain+contracts]
    DA[T-P1-DATA-01..05, 07]
    SE[T-P1-SEC-01..06, 09]
    RT[T-P1-RT-01/02, 04]
    EF[T-P1-EFF-01..05]
    MVP[T-P1-MVP-01]
  end
  subgraph P2["P2 host"]
    H[T-P2-HOST-01..05]
    R6[T-P2-DATA-06 recurrence] ; V8[T-P2-DATA-08 embeddings] ; S10[T-P2-SEC-10 supersede]
    S7[T-P2-SEC-07 handoff]
    E6[T-P2-EFF-06 holder permit]
  end
  subgraph P3["P3"]
    SY[T-P3-SYNC-01..03] ; DL[T-P3-RT-03 delegation] ; UP[T-P3-DELIV-01] ; PK[T-P3-SEC-08]
  end
  subgraph P4["P4 (triggered)"]
    PG[T-P4-HOST-01 Postgres] ; DE[T-P4-HOST-02 durable engine] ; RL[T-P4-DELIV-02 relay]
  end
  PL2 --> C1 ; D1 --> DA ; D2 --> DA ; S1 --> SE ; S2 --> SE ; S3 --> SE ; SC1 --> SE ; SC1 --> S5 ; S5 --> SE ; SC5 --> SE
  PL1 --> RT ; RT1 --> RT ; RT3 --> RT ; SC3 --> RT ; C1 --> DA & EF & RT ; D3 --> V8 ; DA --> V8 ; RT --> V8
  DA --> EF ; SE --> EF ; EF --> MVP ; RT --> MVP ; PL4 --> MVP
  MVP --> H ; S4 --> H ; D4 --> R6 ; PL3 --> R6 ; H --> S7 & SY ; EF --> DL ; SC2 --> UP
  H --> PG & DE ; SC2 --> RL ; H --> E6 ; EF --> E6 ; H --> S10 ; DA --> S10 ; S10 --> H ; R6 --> H
```

**Parallel lanes in P0.** PLAT, RT, DATA, SEC and SCOPE are independent and can run at the same time. Inside P1, CORE comes first, then DATA, SEC and RT run in parallel, then EFF, then MVP. The lane boxes above are a summary; `H` stands for HOST-01..05 in order, and the arrows into and out of it (SEC-10 before HOST-04, DATA-06 before HOST-05) attach to the named member. The [dependency graph](dependency-graph.md) table is the exact edge list. T-P0-SCOPE-04 feeds T-P2-NEON-05 (edge pack), not the host.

## P0: proof gates (full probes, not executed)

Common rules:

- Release-build artifacts on **physical** devices. A simulator is acceptable only for non-hardware UI checks.
- Synthetic data, and a local mock OpenAI-compatible server on the LAN for remote-path fixtures. No paid accounts.
- Raw samples are archived, with seed, device, OS, build digest and ambient temperature.

**Reference set (proposal):**

- Android: a 6 GB mid-range arm64 phone at an older supported API level, and a 12 GB current flagship at the latest API level.
- iPhone: a 6 GB older model on the minimum supported iOS, and an 8 GB current model on the latest iOS.
- Desktop: Mac M-series 16 GB, Windows x64 16 GB, Linux x64 16 GB.

Neon's platform matrix may replace this set.

| Task | Objective and method | Metrics and pass gate (hypotheses) | Reversible default and fallback | Output | Cx | Links |
| --- | --- | --- | --- | --- | --- | --- |
| **T-P0-PLAT-01** Device tiers and local engines | On each reference device, run llama.cpp (Android, iOS, desktop) and LiteRT-LM (Android, desktop). Use the Foundation Models API where available. On iOS, add the memory and co-residency cells of [native dependencies §4](../platforms/native-dependencies-and-notices.md#4-ios-memory-and-co-residency) (model plus voice engine plus app under the jetsam limit, with and without the increased-memory entitlement). Models: one 1–2B, one 3–4B and one 7–9B open-weight candidate with licenses checked in T-P0-SCOPE-03. 4-bit quantization. 20 runs per cell. | TTFT for a 512-token prompt, decode tok/s, peak RSS, OS-kill count, tok/s after 10 min (thermal), battery % per 10 min, and tool-call JSON validity on a 100-case grammar-constrained fixture. T1 gate: ≥ 8 tok/s, ≤ 5% kills. T2 gate: ≥ 10 tok/s, ≥ 95% valid calls. | Default llama.cpp. Switch Android to LiteRT-LM if it beats llama.cpp by ≥ 30% on decode or thermal. Demote a tier on failure. A device in no tier is T0. | Tier table v1 and engine choice per OS | L | AT-PLACE-01, AT-PLACE-02, [system §4](../architecture/system.md#4-device-tiers-and-local-inference) |
| **T-P0-PLAT-02** Kotlin/Native core budget | Build a skeleton Core (journal TX1–TX6 on SQLCipher through cinterop, the crypto wrapper and a llama.cpp binding) into an iOS release app and an Android R8 app | Added iOS app size ≤ 12 MB, excluding model and SQLCipher. Idle RSS ≤ 40 MB. Cold-start overhead ≤ 300 ms. No interop crash in 1,000 TX cycles. | Default KMP. On failure, run **T-P0-PLAT-02b**, a Rust core (UniFFI) spike of the same skeleton, and compare. | Go/no-go for the KMP core | M | ADR-002 |
| **T-P0-PLAT-03** OS wake reality | 7-day soak: Android WorkManager periodic and expedited work, iOS `BGAppRefreshTask` and `BGProcessingTask` for unattended opportunities. Separately, `BGContinuedProcessingTaskRequest` (iOS 26) **only** for finishing a local run the user started in the foreground by a direct action: submission from the foreground, system progress UI, user cancel, expiry handling, and background GPU use only on devices that report background GPU support (otherwise CPU or pause). Locked, unlocked, low battery, low-power mode. Android: the foreground-service type and time cap for continuing a user-started local run (Neon reports a 6 h `dataSync` cap and API 36 job quotas). | Lateness distribution per device and mode, number of wakes per day, runtime budget per wake. Continued-processing completion rate and expiry behaviour. Zero exact-time language in UI. | Default "no SLO, show expected lateness". Use the data only for UI estimates. Continued processing is never a scheduling mechanism; if the entitlement or behaviour fails, user-started runs stop at background as today. | Wake model for `core.tick` budgets | M | AT-JOBS-04 (Astra), AT-PLAT-02 (Neon), [system §3](../architecture/system.md#3-components-and-module-lifetimes) |
| **T-P0-PLAT-04** UI accessibility and input matrix | Compose MP on iOS, Android and macOS: approval card, stream view, inbox. Test VoiceOver and TalkBack, Arabic and English mixed RTL, Arabic and CJK IMEs, dynamic type, keyboard-only use, and reduced motion. | Every check in the [test strategy's](../testing/strategy.md#release-matrix-and-performance) accessibility row passes per surface | Default Compose. A failing surface moves to native SwiftUI or Android views over the same API. | Surface-by-surface verdict | M | ADR-002 |
| **T-P0-RT-01** Koog adapter vs direct adapter | The same streamed chat with two tools against the mock server, on iOS and Android release builds: (a) a Koog stable OpenAI client with an injected broker client, and (b) a Kira direct adapter. Cancel mid-stream. Inject canaries. | Size delta ≤ 5 MB for Koog. Tool-delta parity with the fixture. Cancellation stops bytes within 200 ms. Zero un-brokered sockets. | Default: direct adapter for P1. Koog is enabled per provider only if it passes. | Adapter verdict per target | M | ADR-003, AT-SEC-01 |
| **T-P0-RT-02** Koog regression record | JVM: Koog Persistence on Postgres with a `parallel` node, kill -9 (EXP-K3) | Documents whether #2051 reproduces at 1.3.x | None needed, because Persistence is excluded. A record only. | Issue note | S | [koog.md §8](../research/koog.md#8-experiments-required-before-acceptance-pre-implementation-proof-gates) |
| **T-P0-RT-03** Android hardening and version alignment | R8 release on the declared Android floor (API 31 per the [support matrix](../platforms/support-matrix.md#2-support-tiers-os-floors--device-reference-matrix)) and the latest API, with Koog clients (EXP-K2). Older levels only if the floor is lowered. Koog 1.3.x with Kotlin 2.4.x and Ktor 3.6.x in one build (EXP-K6). | No crash. Keep rules documented. The build compiles without downgrading the app. | On failure, the direct adapter for the affected provider | Compatibility note | S | ADR-003 |
| **T-P0-DATA-01** DB access layer and codec | SQLDelight 2.4.1 and Room 3.0.x, each with SQLCipher and with SQLite3MultipleCiphers drivers on iOS, Android and JVM. Migrations v1→v2, FTS5 table. | Opens encrypted, migrates, and runs TX1–TX6 on every target | Default SQLDelight with SQLCipher. Fallback to Room 3, then SQLite3MC. | Driver choice | M | ADR-004 |
| **T-P0-DATA-02** Journal crash consistency, power-loss durability and throughput | A fault harness kills at every TX boundary (1,000 seeded runs per target). **Real power cuts** (a controllable supply for host and desktop; battery-pull or forced hard power-off where the phone allows it, otherwise the closest documented equivalent recorded as such) at random points, 200 cycles per target, while the fixture issues admissions, decisions, revocations, transfers and dispatches. All authoritative transactions use `synchronous=FULL`; Apple targets set `fullfsync` and `checkpoint_fullfsync`. Measure the FULL commit rate on phone and host SSD with ephemeral progress coalescing on. | Matches the reference model. Zero duplicate `dispatch_started`. Every acknowledged transition survives a power cut (AT-DATA-07). Host FULL commit rate recorded for the Postgres switch trigger. | Default SQLite with FULL. A failed flush gate keeps consequential effects disabled on that target. It is not a reason to switch store on the phone. | Harness reused in CI; per-target flush-gate verdict | L | AT-DATA-01, AT-DATA-07 |
| **T-P0-DATA-03** Search availability | FTS5 and the sqlite-vec extension in the chosen encrypted build on each target | Both load. 10k-record keyword query p95 ≤ 300 ms on T1 (Astra's hypothesis). | Default FTS5. Fallback: a Kira inverted index. Vectors are optional (P2). | Search verdict | S | AT-MEMORY-01 |
| **T-P0-DATA-04** Timezone and recurrence | kotlinx-datetime zone rules on iOS, Android and JVM against the DST fixture set (gap and overlap) for 10 zones. Read the tzdb version. | Matches the reference expansion | Default kotlinx-datetime. Fallback: platform zone APIs through expect/actual. | Recurrence library note | S | AT-DATA-06 |
| **T-P0-SEC-01** Content encryption effectiveness | Canary records and blobs. Run crash, migration, `VACUUM`, `VACUUM INTO`, the online backup API, restore and a large sort. Scan the whole app container, caches and the OS temp directory for canaries. Do this for SQLCipher (temp store 2 and 3) and SQLite3MC. | Zero plaintext hits | Default SQLCipher with `SQLITE_TEMP_STORE=3`. Fallback SQLite3MC. | Encryption verdict and build flags | M | AT-SEC-02 |
| **T-P0-SEC-02** Crypto primitives and KDF | Compare platform AEAD through a Kira wrapper, libsodium (cinterop and JNI) and cryptography-kotlin 0.6.0. Check Argon2id availability per target, and KDF time on T1 at the chosen parameters. | AEAD interoperates across targets. KDF ≤ 2 s on T1 with memory ≥ 64 MiB (proposal). | Default: platform AEAD plus libsodium Argon2id. Fallback: PBKDF2-SHA256 with parameters set from the probe. | Crypto profile v1 | S | [trust §5](../security/trust-and-permissions.md#5-storage-encryption-and-secrets) |
| **T-P0-SEC-03** Key classes under lock and reboot | iOS Keychain `WhenUnlocked` vs `AfterFirstUnlock`, and the Data Protection class, with background wake before and after the first unlock. Android `setUnlockedDeviceRequired`. Presence key signing with biometric and with device credential. Desktop presence per OS (`LAContext`, `UserConsentVerifier`, Linux `polkit` or passphrase), run jointly with Neon's T-P0-NEON-02, which also covers headless Linux `systemd-creds` and passphrase custody. | Behaviour matches the [trust spec §5.2](../security/trust-and-permissions.md#52-key-hierarchy-and-key-classes) table and the §5.4 per-OS presence list | Default: the `background` class for scheduled projects. Desktop without a system prompt uses the app-lock passphrase, recorded as `presence_method`. | Key-class table v1, desktop presence table | S | AT-SEC-10 |
| **T-P0-SEC-04** Client-cert TLS and alternatives | mTLS with self-signed client certificates on Ktor Darwin, Ktor OkHttp, URLSession and the JVM. Check TLS-exporter availability. RFC 9421 signing through a TLS-terminating proxy. | Handshake works with pinned SPKI on every target | Default mTLS. Fallback RFC 9421. Last resort: a Noise IK channel. | Transport auth verdict | S | AT-SEC-07, AT-API-05 |
| **T-P0-SCOPE-01** Standalone and egress harness | Build the AT-EGRESS-01 harness: per-target socket and DNS observation (pcap on a controlled AP plus OS network logs), canary injector, log, crash and telemetry scanner. Run AT-PLACE-01 on the PLAT-01 prototype in airplane mode. | Harness detects a planted leak (positive control) and shows zero leaks on the prototype | – | CI-usable harness | M | AT-SEC-01, AT-PLACE-01 |
| **T-P0-SCOPE-02** Delivery scope (with Neon) | Confirm the APNs and FCM publisher-credential requirement. Assess UnifiedPush with self-hosted ntfy on Android. | Written verdict with sources | Default: no remote push in the baseline | Delivery scope note | S | [review §3.6](../planning/reviews/opus.md#36-delivery) |
| **T-P0-SCOPE-04** Polling-first connector budget (with Neon) | For Gmail, Calendar and one Slack-class connector: delta-pull quota cost per hour at 5, 15 and 60 min intervals on a `kirad`, plus cursor expiry and resync cost | Fits the per-user quotas Neon documented, with at least 50% headroom | Default: polling. Webhook wake hints are only for users with ingress. | Polling schedule defaults | S | [system §7.1](../architecture/system.md#71-connector-modes-by-placement) |
| **T-P0-SEC-05** First-packet egress enforcement per target | On each target and library build, route HTTP, WSS and (where proposed) WebRTC through the broker's admission path. Plant private, loopback, link-local and off-allowlist ICE candidates and STUN/TURN servers, DNS-rebinding answers and an iOS `URLSession` redirect. Observe with the SCOPE-01 harness. | With a deny-all policy, **zero** packets leave (no SYN, DNS query or UDP datagram). With a single-host policy, only that host's IPs receive packets. A check that validates after connect fails the gate ([native transport §2](../security/native-transport-egress.md#2-rule)). | Default: brokered WSS for voice and the HTTP broker for everything else. WebRTC stays off on any target that fails. | Per-target eligibility table | M | AT-EGRESS-02, AT-SEC-06 |
| **T-P0-SCOPE-05** Native dependency and licence inventory (with Neon and Astra) | For every component in [native dependencies §2](../platforms/native-dependencies-and-notices.md#2-component-inventory-assumed-to-be-confirmed): pinned version, licence text from the shipped artifact, transitive natives (FFmpeg, espeak-ng, ggml copies), export-classification note and owner | Every row confirmed or removed. No GPL or unknown licence in a default build. | Default: drop the component and use the listed fallback | Inventory v1 feeding SBOM and store notices | S | AT-LIC-01 |
| **T-P0-SCOPE-03** Asset catalog v0 (with Astra) | For each candidate model: license text, redistribution terms, digest, size, chat template and tool-calling support | Only license-cleared assets are listed | – | `asset catalog v0` | S | [system §4](../architecture/system.md#4-device-tiers-and-local-inference) |

P0 rows carry no prerequisite column; their hard edges (for example PLAT-02 after DATA-01 and SEC-02) are in the [dependency graph](dependency-graph.md).

**P0 exit.** Every ADR falsifier has been evaluated, including the per-target first-packet table (SEC-05) and the native inventory (SCOPE-05). Every fallback that fired is recorded and the ADRs are updated. The tier table and the egress harness exist.

## P1: standalone MVP

Exit: the standalone profile passes AT-PLACE-01/02, AT-DATA-01..05, 07, 09 and 10, AT-SEC-01..05, 08, 10..13 and 15..17, AT-API-01, 03 and 07 (in-process, fixture connector), AT-LOCAL-NOTE-01 (including kill -9 at TX5), AT-AUDIT-01 and AT-DIAG-01, Astra's AT-CHAT-01, AT-MEMORY-01/02, AT-LIFE-01..03 and AT-UX-01, and AT-LIC-01 on the declared Tier A targets. AT-COST-02 gates shared connection caps. AT-STORE-01 gates the Play artifact. AT-API-06 (voice turns) is a P2 gate. AT-SEC-10 is in P1 because T-P1-DATA-03 supplies the timers it needs.

| Task | Prerequisites | Output and interfaces | Cx | Tests | Exit and fallback |
| --- | --- | --- | --- | --- | --- |
| T-P1-CORE-01 Domain model and state machines | PLAT-02 | Pure Kotlin types and transition functions for every [§3 entity](../api-specifications/control-plane.md#3-canonical-names-and-state-owners). Property tests against an independent reference model. | M | Model-based tests | Every illegal transition is rejected |
| T-P1-CORE-02 Contracts module | CORE-01 | Domain interface ([control plane §4](../api-specifications/control-plane.md#4-domain-interface-in-process)), `@1` event types, error codes, ID minting | S | Schema snapshot tests | Frozen as API 1.0 |
| T-P1-DATA-01 Journal store | P0 DATA-01/02, CORE-01 | Schema v1, TX1–TX7 all at `synchronous=FULL`, acknowledge-after-commit, sessions, run leases, outbox, dispatch attempts, watch and cursor tables, ephemeral progress ring outside the journal | L | AT-DATA-01, AT-DATA-07 | Harness green |
| T-P1-DATA-02 Recovery on open | DATA-01 | [Recovery procedure](../architecture/authority-and-data.md#9-transaction-boundaries-and-crash-recovery), idempotent | M | AT-DATA-01 | – |
| T-P1-DATA-03 Timers and durable waits | DATA-01 | Wait records, deadline timers, `core.tick` budget handling | M | Fault harness | – |
| T-P1-DATA-04 Memory store | DATA-01, P0 DATA-03 | Records, revisions, FTS, tombstones and manifest, receipts, derived invalidation | M | AT-DATA-04, AT-MEMORY-02 | FTS fallback ready |
| T-P1-DATA-05 Backup, restore and export | DATA-01, DATA-07, SEC-01, P0 SEC-02 | Archive format v1, lineage fork, quarantine, promotion checklist, watch invalidation and cursor `needs_full_resync`, no reuse of channel or route IDs; tombstone-manifest export and standalone attestation ([node state §7](../architecture/node-state-and-recovery.md#7-standalone-restore-without-peers)) | M | AT-DATA-02, AT-DATA-03, AT-DATA-05, AT-DATA-08 (restore half), AT-DATA-09, AT-SEC-11 | – |
| T-P1-DATA-07 Node journal, registry and budget slices | DATA-01, SEC-01 | `node.db` under `K_nodedb` at FULL durability: connections, consents, device registry, notification rules, connection allocations and recoverable slices (`slc_`) whose closure preserves period spend and unresolved liabilities; project registry with rename, archive and delete ([node state §2–§4](../architecture/node-state-and-recovery.md#2-node-journal)). No transaction spans two files. | M | AT-COST-02, AT-DATA-10, AT-PLACE-08 | Without a passing crash harness, connection-level caps stay per project |
| T-P1-SEC-01 Key hierarchy and keystore adapters | P0 SEC-01/02/03, P0 NEON-02 | `K_db`, `K_secret`, `K_dev`, `K_presence` adapters per OS, key classes | M | AT-SEC-10 | – |
| T-P1-SEC-02 Egress broker | SCOPE-01, P0 SEC-05 | The only HTTP client, destination policy, SSRF and rebinding checks, dependency lint | M | AT-SEC-01/06 | – |
| T-P1-SEC-03 App lock and presence signing | SEC-01 | Biometric or credential prompt, approval signatures | S | AT-SEC-03 | – |
| T-P1-SEC-04 Canary and egress CI | SCOPE-01, SEC-01, SEC-02 | Harness in CI on device farm runs | S | AT-SEC-01/02 | Blocks the release on a hit |
| T-P1-SEC-05 Audit log and diagnostics | DATA-01 | Security-class events with the correlation tuple, browse and export with redaction; local redacted log and user-initiated diagnostic bundle ([lifecycle §5](../features/lifecycle-settings-and-diagnostics.md#5-diagnostics-without-telemetry)) | S | AT-AUDIT-01, AT-DIAG-01 | – |
| T-P1-SEC-06 Supply chain | P0 SCOPE-05 | Gradle dependency verification, SBOM including natives, SCA and licence gate in CI, asset digest pinning | S | AT-LIC-01 | Blocks the release on a planted GPL or unknown licence |
| T-P1-SEC-09 Presence matrix, signing domains and vectors | SEC-03, CORE-02 | `K_presence` registration format, the intent authorization matrix, domain-separated JCS signing (`kira-decision-v1`, `kira-intent-v1`, `kira-supersede-v1` and the rest) and published test vectors ([presence and intent authorization](../security/presence-and-intent-authorization.md)) | M | AT-SEC-15, AT-SEC-16 (local half), AT-SEC-17 | – |
| T-P1-RT-01 Run loop and inference port | CORE-02, PLAT-01, P0 RT-01, P0 RT-03, SEC-02 | Local engine adapter (llama.cpp), OpenAI-compatible direct adapter, and the Koog adapter *only if* RT-01 passes | L | AT-PLACE-01, AT-CHAT-01 | Direct-only fallback |
| T-P1-RT-02 Asset catalog and import | SCOPE-03, SEC-02 | Catalog in the build, download through the broker, resumable chunk-verified download, file import, digest verification, license acceptance | S | AT-PLACE-01, AT-LIFE-03 | – |
| T-P1-RT-04 Anthropic and Gemini direct text adapters | RT-01 | Direct adapters behind the inference port, routed through the egress broker; no SDK with its own HTTP stack | M | AT-ROUTE-01, AT-EGRESS-01 | Release leaf: ship each adapter only when its own fixtures pass; not an MVP prerequisite |
| T-P1-EFF-01 Effect broker and approvals | DATA-01, SEC-01/03 | CEO with resolution evidence, JCS digest, render model, preflight then TX5 rechecks, consumption, pre-send cancellation fence, `first_byte_at`, not-sent re-dispatch, automatic HTTP retries off for effects | L | AT-SEC-03, AT-SEC-04, AT-API-03 | – |
| T-P1-EFF-02 Grants, modes and taint | EFF-01, SEC-09 | Intersection logic, mode ceilings, sticky taint labels with union propagation, unknown-metadata fail-closed, declassification by CEO approval or presence-signed attestation only | M | AT-SEC-05, AT-SEC-12 | – |
| T-P1-EFF-03 Budgets and reservations | DATA-01, DATA-07 | Scopes from [authority and data §6](../architecture/authority-and-data.md#6-budgets-and-reservations), `cost_ceiling` in the CEO and the reservation in TX5, `uncertain` handling, connection slices from DATA-07 | M | AT-COST-01, AT-COST-02 | – |
| T-P1-EFF-04 Connector SPI and fixture connector | EFF-01 | SPI per [control plane §7](../api-specifications/control-plane.md#7-effect-connector-spi-contract-for-neon) including `resolution_reads`, `auth_prepare` with single-flight and rotating refresh, `watch_lifecycle` and the split reconcile modes, plus one synthetic connector with idempotent, non-idempotent, reconcilable and rotating-token operations | M | AT-CORE-FAULT-01, AT-SEC-13, AT-API-07 | Neon builds real connectors on it (T-P1-NEON-02) |
| T-P1-EFF-05 Reconcile and user resolution | EFF-04 | `reconciling` and `user_resolved` paths. Negative heuristic queries stay `outcome_unknown`; `reconciled_by_query` only on a correlation token; replay checks per [control plane §7.3](../api-specifications/control-plane.md#73-outcome-classification-and-reconciliation) | S | AT-JOBS-02, Neon's AT-CONNECT-03 on the fixture | – |
| T-P1-MVP-01 Standalone integration | Every P1 task above except RT-04, plus PLAT-04, the Astra P1 tasks except optional PROD-02, and NEON-01/03. Add NEON-04 when qualifying an applicable store artifact. [Exact dependencies](dependency-graph.md) | Android, iOS and macOS apps on the domain API | L | P1 exit list | – |

## P2: core (optional host, recurrence)

| Task | Prerequisites | Output | Cx | Tests | Exit and fallback |
| --- | --- | --- | --- | --- | --- |
| T-P2-HOST-01 `kirad` packaging | MVP-01, P0 NEON-02 | Headless JVM Core, data-dir lock, key custody options (a), (b) and (c) ([system §5.1](../architecture/system.md#51-optional-self-host-one-user-run-authoritative-process)), signed `host.meta`, `locked_after_reboot` state with local console or SSH TTY unlock, separate control and webhook ingress listeners, service units for systemd and launchd (Windows service optional) | M | Host matrix, AT-SEC-14, AT-API-09 | – |
| T-P2-HOST-02 Pairing and device auth | P0 SEC-04, HOST-01, P1 SEC-09 | QR pairing with presence-key registration in `pair.claim`, host-selected role, mTLS, RFC 9421 alternative, presence-signed revoke, key rotation | M | AT-SEC-07, AT-API-05, AT-SEC-16 | Noise IK if both transports fail |
| T-P2-HOST-03 Host API and event stream | HOST-02 | [§5–§9 of the control plane](../api-specifications/control-plane.md#5-host-http-api), SSE, cursors, `POST /v1/lineage-notices` | L | AT-API-02, AT-API-03, AT-API-04, AT-API-05 | – |
| T-P2-HOST-04 Project transfer | HOST-03, DATA-05, DATA-07, SEC-10 | The [transfer protocol](../architecture/authority-and-data.md#53-planned-transfer), including watch teardown during drain, epoch-fenced ingress routes, cursor verification on the target, slice closure and retained source liabilities before relinquish, and `next_auth_pubkey` custody | M | AT-PLACE-03, AT-PLACE-05, AT-PLACE-07, AT-DATA-08 | – |
| T-P2-HOST-05 Host SLO measurement | HOST-04, DATA-06, NEON-09 | Lateness, event propagation and transfer measurements on the declared host matrix ([system §9](../architecture/system.md#9-f-placement-where-work-runs)) | S | AT-PERF-HOST-01 | A miss changes UI estimates only |
| T-P2-DATA-06 Recurrence and standing approvals | P0 DATA-04, PLAT-03, P1 DATA-03, EFF-02 | RRULE subset, DST policies, missed-run policies, standing approvals | M | AT-DATA-06, AT-PLACE-06 | – |
| T-P2-SEC-07 Credential handoff | HOST-02, P1 SEC-01 | Per-connection encrypted handoff to `K_host`, then delete at the source | S | AT-PLACE-04 | – |
| T-P2-SEC-10 Supersede notices and pre-wake check | HOST-02, DATA-05 | Presence-signed `lineage.supersede` (`kira-supersede-v1`), device-held notice delivered on connect, the `supersede_check_wait` pre-wake check in `kirad`, and old-authority self-quarantine ([node state §6](../architecture/node-state-and-recovery.md#6-superseded-lineage-containment)). It does not fence an isolated former owner. | M | AT-PLACE-05 (b) | Without it, AT-PLACE-05 relies on case (a), credential rotation |
| T-P2-DATA-08 Embedding store and index | P0 DATA-03, DATA-04, RT-01 | Per-project vector table (sqlite-vec or brute-force fallback), embedding revision and dimension, invalidation from tombstones, explicit embedding route through the inference port | M | AT-MEMORY-01, AT-PRIVACY-01 | Keyword-only search if the probe fails |
| **T-P2-EFF-06** Remote-holder dispatch permit | HOST-03, EFF-01, EFF-04, P1 NEON-01 | [Control plane §7.4](../api-specifications/control-plane.md#74-remote-holder-dispatch-permit). Bind each signed permit to a fresh live holder session and a monotonic challenge deadline measured from before the request. Define durable consumption, no-send proof, and reconciliation. This task owns the holder-side logic in Kira Core (challenge, deadline, durable consume, result report) for every holder. Neon's T-P3-NEON-03 integrates it into the companion and depends on this task; T-P2-NEON-05 does not claim AT-API-08. | M | AT-API-08 | Keep consequential remote-holder dispatch disabled until the holder passes the delay, skew, suspend, and receipt fixtures. The authority can use an independently re-authorized credential. |

## P3: advanced

| Task | Prerequisites | Output | Cx | Tests |
| --- | --- | --- | --- | --- |
| T-P3-SYNC-01 Read replicas | HOST-03 | Snapshot plus stream, tombstones applied first, acknowledgements, purge on unpair | M | AT-SYNC-01 |
| T-P3-SYNC-02 Delegated run lease | SYNC-01, EFF-03 | Lease, allowance, expiry, late-result reconciliation | L | AT-SYNC-02, AT-CORE-FAULT-02 |
| T-P3-SYNC-03 Lineage conflict UX support | SYNC-01 | Device-side superseded handling | S | AT-PLACE-05 |
| T-P3-RT-03 Delegation and parallel steps | P1 EFF-03, P1 RT-01 | Branch budgets, join rules, cancellation cascade ([lifecycle](../runtime-agents/agent-lifecycle.md)) | L | Astra AT scenario 4 |
| T-P3-DELIV-01 UnifiedPush (Android, optional) | SCOPE-02, P2 PROD-02 | Wake hint through a user-run distributor | S | AT-NOTIFY-02, AT-NOTIFY-FAULT-01 |
| T-P3-SEC-08 PAKE short-code pairing and viewer role | HOST-02 | SPAKE2 or CPace code pairing, read-only role | M | AT-SEC-07 |

## P4: long-term (trigger-gated)

| Task | Trigger | Output |
| --- | --- | --- |
| T-P4-HOST-01 Postgres journal adapter and migration tool | A [switch trigger](../architecture/system.md#51-optional-self-host-one-user-run-authoritative-process) fires | The same journal interface on Postgres. Offline export, import and verify. |
| T-P4-HOST-02 DBOS or Temporal adapter | More than 10k armed timers, or cross-language workers | Engine-backed scheduler behind the same effect semantics. External outcomes are still reconciled by Kira. |
| T-P4-DELIV-02 Optional publisher wake relay | A product decision to offer it, plus a separate authorization | An opaque-token relay, separately consented and never required |
| T-P4-A2A-01 External agent exchange | Astra-led R-AGENT-03 | A2A child records mapped to Run and Step |

## Acceptance traceability (owned IDs)

| AT | Defined in | Task(s) |
| --- | --- | --- |
| AT-PLACE-01..07, AT-PERF-HOST-01 | [system §9](../architecture/system.md#9-f-placement-where-work-runs) | PLAT-01, SCOPE-01, MVP-01, HOST-04, DATA-06, SEC-10 (AT-PLACE-05 b), HOST-05 |
| AT-PLACE-08, AT-COST-02, AT-DATA-09, AT-DATA-10 | [node state §8](../architecture/node-state-and-recovery.md#8-acceptance) | P1-DATA-07, P1-DATA-05, P1-EFF-03 |
| AT-SEC-15..17 | [presence §6](../security/presence-and-intent-authorization.md#6-acceptance) | P1-SEC-09, P2-HOST-02 |
| AT-EGRESS-02 | [native transport §5](../security/native-transport-egress.md#5-acceptance) | P0-SEC-05, P1-SEC-02 |
| AT-LIC-01 | [native dependencies §5](../platforms/native-dependencies-and-notices.md#5-acceptance) | P0-SCOPE-05, P1-SEC-06 |
| AT-AUDIT-01, AT-DIAG-01, AT-LIFE-03 | [lifecycle §6](../features/lifecycle-settings-and-diagnostics.md#6-acceptance) | P1-SEC-05, P1-RT-02 |
| AT-DATA-01..06, AT-SYNC-01..02 | [authority and data §14](../architecture/authority-and-data.md#14-f-data-and-f-sync-specification-summary) | DATA-*, SYNC-* |
| AT-DATA-07 (power loss), AT-DATA-08 (watches and cursors) | Same | P0-DATA-02, P1-DATA-01 / P1-DATA-05, P2-HOST-04 |
| AT-SEC-01..11 | [trust §11](../security/trust-and-permissions.md#11-acceptance-criteria) | SEC-*, EFF-* |
| AT-SEC-12 (sticky taint), AT-SEC-13 (canonicalization), AT-SEC-14 (locked host) | Same | P1-EFF-02, P1-EFF-04, P2-HOST-01 |
| AT-API-01..06 | [control plane §12](../api-specifications/control-plane.md#12-acceptance) | CORE-02, HOST-03, P1-EFF-01 (AT-API-03); AT-API-06 is a P2 gate with Neon's T-P2-NEON-03 |
| AT-API-07 (refresh), AT-API-08 (holder permit), AT-API-09 (ingress listener) | Same | P1-EFF-04, P2-EFF-06, P2-HOST-01 |
| AT-CORE-FAULT-01/02, AT-COST-01, AT-EGRESS-01 | [test strategy](../testing/strategy.md) | EFF-04, SYNC-02, EFF-03, SCOPE-01 |
