# System architecture and F-PLACEMENT

Owner: Opus 5.5 (High). Date: 2026-11-23. Status: **selected planning baseline after peer review** ([change log](../planning/reviews/opus.md#7-final-targeted-revision-after-neon-and-astra-reviews)). Decisions are recorded in [foundations ADRs](../decisions/foundations.md). Data semantics are in [authority and data](authority-and-data.md), security in [trust and permissions](../security/trust-and-permissions.md), and interfaces in [control plane](../api-specifications/control-plane.md). Numbers are hypotheses with a proof gate from [foundation tasks](../implementation-tasks/foundation.md). Nothing here was built or measured.

Requirements covered: R-RUNTIME-01 and R-RUNTIME-02 (F-PLACEMENT), and the architecture side of R-PLATFORM-01. The catalog is [feature catalog](../product/feature-catalog.md). Neon owns the platform matrix, media and connectors. Astra owns product UX and route policy.

## 1. Baseline in one paragraph

Every Kira client embeds the same **Kira Core**: a Kotlin Multiplatform library holding the domain model, the per-project journal (encrypted SQLite), policy, the run loop, the effect and egress brokers, the scheduler and local inference adapters. A project has exactly one **authority**, which is the Core instance that owns its journal. By default the authority is the device that created the project. The user may run the same Core headless as **`kirad`** on hardware they own and explicitly *move* a project there. No Kira-operated account, relay, store, scheduler, telemetry or key escrow exists in any baseline profile. The only publisher-operated endpoint is the Play-build report intake required by Google Play, which receives a report only when the user taps send and is never needed for core use ([ADR-009](../decisions/distribution-and-licensing.md)). Remote providers, connectors and an optional host are each separately enabled by the user. The UI is Compose Multiplatform, with per-surface native escape hatches.

## 2. Trust domains

```mermaid
flowchart LR
  subgraph D["D · User device (one per phone/desktop)"]
    UI["UI shell<br/>(Compose MP / native surface)"]
    CORE["Kira Core<br/>(journal, policy, runtime, brokers)"]
    LE["Local inference engine<br/>(in-process, outputs untrusted)"]
    KS[("OS keystore / keychain")]
    OSS["OS scheduler &<br/>notification system"]
    UI --- CORE
    CORE --- LE
    CORE --- KS
    OSS -. wake hint .-> CORE
  end
  subgraph H["H · Optional user host (kirad)"]
    HCORE["Kira Core (headless)<br/>authority for moved projects"]
    HKS[("Host secret store")]
    HCORE --- HKS
  end
  subgraph P["P · Model providers (user accounts)"]
    PR["Remote LLM / embedding / voice APIs"]
  end
  subgraph C["C · Connectors & MCP servers (user accounts)"]
    CN["Gmail, Calendar, Slack, MCP …"]
  end
  subgraph M["M · Asset sources"]
    AS["Model weight hosts<br/>(download on user action)"]
  end
  subgraph N["N · User network path (optional)"]
    VPN["LAN / user VPN / user reverse proxy"]
  end
  CORE -- "egress broker only" --> PR
  CORE -- "effect broker → egress broker" --> CN
  CORE -- "user-initiated, digest-verified" --> AS
  CORE <-- "paired mTLS (pinned keys)" --> VPN <--> HCORE
  HCORE -- "egress broker only" --> PR
  HCORE -- "effect broker" --> CN
```

| Domain | Trusted for | Not trusted for | Failure boundary |
| --- | --- | --- | --- |
| D device app process | Policy enforcement, journal writes for projects it holds, rendering approvals, holding device-bound keys | Content it ingests (prompts, files, connector output, model output) | Process death, OS suspension, lock state, uninstall, loss or theft |
| D local engine | Producing tokens | Anything: its output is untrusted text, the same as a remote model's | OOM or OS kill. Treated as a failed inference attempt. |
| D OS scheduler and notifications | Delivering a wake *opportunity* and showing a notification | Timing, or delivery guarantees | Opportunity deferred or denied without notice |
| H user host | Authority for projects moved to it. Holds the credentials the user placed there. | Credentials it was not given. Devices' private keys. | Host down, partitioned, restored from backup |
| P providers | Executing the operation the user consented to | Retention promises beyond their published terms. Idempotency unless documented. | Timeout, lost response (uncertain charge), refusal, quota |
| C connectors and MCP | Performing the requested operation | Their output (prompt-injection source), their redirects, and their tool descriptions | Lost receipt (outcome unknown), token expiry, revoked scope |
| M asset sources | Serving bytes | Integrity. A digest match is required before an asset is enabled. | Unavailable. The user can import from a file instead. |
| N network path | Carrying ciphertext | Confidentiality or authenticity (TLS with pinned keys provides both) | Partition. Clients show stale views with their as-of time. |

The optional publisher push relay (domain **R**) is **not** in any baseline. See [§7](#7-availability-consent-auth-and-timing-are-separate).

## 3. Components and module lifetimes

```mermaid
flowchart TB
  subgraph Shell["Platform shell (per OS)"]
    UIc["UI surfaces"]
    NAT["Native adapters: keystore, biometrics,<br/>audio session (Neon), notifications,<br/>WorkManager / BGTask / launchd / systemd"]
  end
  subgraph Core["Kira Core (KMP commonMain unless noted)"]
    API["Domain API (in-process)<br/>= control-plane operations"]
    RT["Runtime: run loop, workflow steps,<br/>delegation, cancellation"]
    POL["Policy: grants, approvals,<br/>budgets, taint, route checks"]
    J["Journal: SQLite store,<br/>events, outbox, migrations"]
    SCH["Scheduler: timers, recurrence,<br/>occurrence ids, lease loop"]
    MEM["Memory: records, FTS index,<br/>optional vector index"]
    INF["Inference port"]
    EFF["Effect broker + connector SPI"]
    EG["Egress broker (only HTTP client)"]
    SEC["Secrets: wrapped keys, handles"]
    AUD["Audit & local telemetry"]
    LINK["Host link client (paired mode)"]
  end
  subgraph Adapters["Inference adapters"]
    LL["Local engine adapter<br/>(llama.cpp primary)"]
    DA["Direct provider adapters<br/>(Kira-owned)"]
    KA["Koog adapter (optional)<br/>stable prompt executors"]
  end
  HOST["kirad only: host server (Ktor),<br/>pairing, event stream"]
  UIc --> API
  NAT --> API
  API --> RT & POL & J & MEM & SCH
  RT --> INF & EFF & POL & J
  INF --> LL & DA & KA
  DA & KA --> EG
  EFF --> EG
  POL --> J
  SCH --> RT
  SEC --> J & EG & EFF
  LINK --> EG
  HOST --> API
```

| Module | Lifetime on mobile | Lifetime on desktop app | Lifetime in `kirad` |
| --- | --- | --- | --- |
| Domain API, Policy, Runtime | Created when the process starts (UI launch or OS wake) and closed on process death. In-memory state is disposable. | Same, with the app open | Process lifetime (systemd, launchd or Windows service) |
| Journal | One writer per project per device, enforced by a file lock plus an `authority_session` row ([authority and data §5](authority-and-data.md#5-leases-fencing-and-single-writer)). App extensions (share, notification service) never open it for writing: they append to an *intake* file in the app group, which the Core imports. | Same | Same. Projects held by a host are not opened by the desktop app on the same machine, which acts as a client of `kirad`. |
| Scheduler | Runs while the process lives. Registers the *next due* time with the OS (WorkManager or BGTask) as a hint. On each wake it runs due timers inside the OS time budget, then checkpoints. | Runs while the app is open. "Keep working when closed" means installing `kirad`. | Continuous loop with lease renewal |
| Local engine | Loaded on demand, unloaded on memory pressure or background. **iOS:** no unattended background inference in any profile. `BGContinuedProcessingTaskRequest` (iOS 26) is evaluated only to *finish* a run the user started in the foreground by a direct action, with the system's progress UI, user cancellation and expiry handling; GPU use needs the background GPU entitlement proved for the shipping build. It is never a schedule or cron mechanism, and no timing is promised (T-P0-PLAT-03). **Android:** a user-started run may continue in an allowed foreground service type within its time cap. | Loaded on demand | Loaded on demand. May stay warm by policy. |
| Host server | – | – | Started with `kirad`. Binds only to configured interfaces. |

**OS scope, reconciled with Neon's [support matrix §2](../platforms/support-matrix.md#2-support-tiers-os-floors--device-reference-matrix).** The matrix is canonical for OS floors and reference devices.

| Tier | Targets | Conditions |
| --- | --- | --- |
| **A (P1)** | Android arm64, iOS arm64, macOS arm64 desktop app | macOS ships as Developer ID with Hardened Runtime and notarization, not the Mac App Store sandbox. Signing covers every bundled JRE and native library (T-P0-NEON-01). |
| **B (P2)** | Windows x64 and Linux x64 desktop apps (JVM); `kirad` on Linux x64/arm64 and macOS arm64 | Windows arm64 is **conditional** on native JNI builds of SQLCipher and llama.cpp passing; until then it is T0 under emulation at most. Linux arm64 desktop is secondary. `kirad` as a Windows service is optional (P2/P3), not part of the P2 floor. |
| Unsupported | watchOS, tvOS, web clients (Compose web is Beta per [kotlinlang supported platforms](https://kotlinlang.org/docs/multiplatform/supported-platforms.html)), a 32-bit Android local engine | – |

**Platform-specific presence** differs by target ([trust §5.4](../security/trust-and-permissions.md#54-native-unlock)). Phones and desktop apps can sign approvals with `K_presence`; `kirad` cannot, so host projects are approved from paired devices.

## 4. Device tiers and local inference

The standalone acceptance bar: **a phone with downloaded or imported, approved model assets completes a local run with airplane mode on**, with no Kira service, provider or companion involved (AT-PLACE-01). Tier thresholds are **hypotheses that T-P0-PLAT-01 measures**. The fallback gate is stated per row.

| Tier | Proposed eligibility (to be measured) | Local generation offered | Tools in local runs | If the device fails this tier |
| --- | --- | --- | --- | --- |
| **T0: no local generation** | Below T1, or no supported engine | None. The full local product floor still works: projects, records, keyword search, agent configuration, drafts, job and inbox views, export and backup. | – | State "Local generation unavailable on this device: <reason>". Offer a user-keyed remote provider or a paired host as explicit choices. Never auto-route. |
| **T1: compact** | arm64, ≥6 GB RAM. Model ≈1–2B params, 4-bit (≈1 GB asset), context ≤4K. | Short chat, summarise a selected record, rewrite | At most 3 read-only tools, grammar-constrained JSON. Writes always go to review mode. | Drop to T0 if the probe shows an OS kill rate above 5% over 20 runs or decode below 8 tok/s |
| **T2: standard** | ≥8 GB RAM, recent GPU or NPU. Model ≈3–4B, 4-bit (≈2–3 GB), context ≤8K. | General chat, multi-turn tasks, local tool loops | Declared tool set with constrained decoding. Tool-call validity ≥95% on the fixture set. | Drop to T1 if validity or thermal gates fail |
| **T3: desktop or host** | ≥16 GB RAM (unified or VRAM). Model ≈7–9B, 4-bit (≈5 GB). | Full local agent, embeddings | Full tool set subject to policy | Drop to T2 model sizes |
| **T-OS: system model** | iOS or macOS 26+ with [Foundation Models](https://developer.apple.com/documentation/foundationmodels) available. Android devices with [AICore / ML Kit GenAI](https://developers.google.com/ml-kit/genai). | Short tasks with no download | Platform tool calling (Apple), subject to Kira policy | Apple reports `deviceNotEligible`, `appleIntelligenceNotEnabled` or `modelNotReady`. Show the reason and fall back to T0–T2. |

**Engines (one primary, reversible).**

| Engine | License / maturity (checked 2026-11-23) | Role | Switch gate |
| --- | --- | --- | --- |
| [llama.cpp](https://github.com/ggml-org/llama.cpp) (GGUF) | MIT. One asset format across Android, iOS (Metal) and desktop. | **Primary** on all targets. Kira-owned binding (JNI or cinterop) behind `LocalEngine`. | Android: switch to LiteRT-LM if T-P0-PLAT-01 shows ≥30% better decode or thermal on the reference T1/T2 device |
| [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) | Apache-2.0. Kotlin and C++ "Stable", Swift "Early Preview" per its README. | Secondary on Android and desktop | iOS only if Swift reaches stable and passes the same probe |
| OS system models (Foundation Models, Gemini Nano) | OS-provided. Additional terms apply to [ML Kit GenAI](https://developers.google.com/ml-kit/genai). | Optional T-OS route | Classed **OS-attested local**: Kira cannot observe the OS's own egress |
| Ollama or LM Studio daemon (desktop) | Third-party daemon | Optional route | Classed **attested local**, because the daemon may proxy to cloud ([Ollama cloud](https://docs.ollama.com/cloud)). Excluded from strict local-only. |

**Assets.** An in-app, release-pinned *asset catalog* lists each approved model: ID, upstream URL, SHA-256, size, license identifier and URL, redistribution note, engine, quantization, max context, chat-template digest and tool-calling capability. "Approved" means listed in the signed app build and accepted by the user after the license is shown. Downloading is a user-initiated network action to that host only, through the egress broker. It is resumable and verified against the digest before being enabled. An airplane-mode user imports the file from local storage, and the same digest check applies. Custom assets are allowed with an "unverified" label and are never auto-selected. Assets are excluded from backups because they can be re-obtained. Kira hosts no assets.

## 5. Deployment profiles

```mermaid
flowchart LR
  subgraph S["Profile S · standalone phone or desktop"]
    s1["App + Kira Core<br/>authority for all its projects"]
  end
  subgraph PH["Profile PH · phone + user host"]
    p1["Phone Core<br/>authority: phone projects<br/>client: host projects"]
    h1["kirad<br/>authority: moved projects"]
    p1 <-- "paired mTLS" --> h1
  end
  subgraph MD["Profile MD · several devices (P3)"]
    a["Phone"] <-- paired --> k["kirad"]
    b["Laptop"] <-- paired --> k
  end
```

| Profile | Who is authority | Unattended work | Needs network for | Never needs |
| --- | --- | --- | --- | --- |
| **S standalone** (P1) | The device, for every project | Opportunistic only: OS wake or app open | Nothing, if assets are present. Remote providers and connectors only when the user enables them. | OAuth, accounts, local auth server, push, background delivery, any Kira service |
| **PH phone plus host** (P2) | Phone for its projects; `kirad` for moved projects | Host projects run on schedule while the host is up | Phone↔host link only for host projects | Kira relay. The phone reaches the host over LAN, the user's VPN or the user's reverse proxy. |
| **MD multi-device** (P3) | Unchanged: still one authority per project | Same as PH | Same | Multi-master merge |

Devices never talk to each other directly. A phone-owned project is reachable only on that phone until the user moves it to `kirad` ([node state §5](node-state-and-recovery.md#5-cross-device-access-to-a-phone-owned-project), AT-PLACE-08). A desktop app and `kirad` on the same machine are two nodes with separate keys, journals and pairing, never one trust domain.

### 5.1 Optional self-host: one user-run authoritative process

- **Placement.** Something the user owns or rents: an always-on desktop, a home server, or a VPS. Exactly **one** `kirad` process per data directory, enforced by a lock file plus the `authority_session` row.
- **Credentials it holds**, each listed in the host's credential inventory screen:
  - its host identity key (P-256) and self-signed TLS certificate, whose fingerprint is pinned by paired devices;
  - per-connection provider and connector credentials that the user entered *on the host* or handed off explicitly ([trust spec §5.3](../security/trust-and-permissions.md#53-credential-placement-and-handoff));
  - the DB key.
- **DB key custody options and trade-off.**
  - (a) OS keyring (macOS Keychain, Windows DPAPI, Linux Secret Service). Unattended restart works when the user session exists.
  - (b) `systemd-creds` or TPM-sealed. Unattended restart on that hardware.
  - (c) A passphrase at start. Strongest at-rest protection, but every restart blocks until unlocked, and jobs show `waiting(executor)` with `wait_detail=host_locked_after_reboot`.
  - A rented VPS defaults to (c), because the disk is the provider's.
- **Locked after reboot** (Neon §2.4, D-09). The host keeps a signed `host.meta` file outside every project DB: node identity, the `K_host` certificate and the paired-device pins and revocations, with no project data ([trust §5.2](../security/trust-and-permissions.md#52-key-hierarchy-and-key-classes)). Before unlock, paired devices can see only `host_state=locked_after_reboot` and `locked_since`. No project opens, no schedule runs and the webhook listener stays off. Unlock is at the local console only ([control plane §5.1](../api-specifications/control-plane.md#51-host-states-and-listeners)). Missed occurrences then follow their `missed_policy`.
- **Packaging** (Neon evidence, [platforms §2](../research/platforms.md#2-detailed-per-os-constraint-evaluation)):
  - macOS: Developer ID with Hardened Runtime and notarization, using `SMAppService` for the agent. Not Mac App Store, because the sandbox forbids the needed automation.
  - Windows (optional, not in the P2 floor): MSIX Full Trust or a signed Win32 installer, run as a Worker Service or scheduled task.
  - Linux: `.deb`, `.rpm` or AppImage with a `systemd --user` unit (linger is optional).
  - Headless Linux without `org.freedesktop.secrets` uses DB key option (c), a passphrase, or a 0600 keyfile on an encrypted disk.
- **Operations the user owns:** uptime, OS patching, disk encryption, encrypted backup schedule ([authority and data §8](authority-and-data.md#8-backup-export-and-clone-safe-restore)), and exposure. The default bind is LAN only. A VPN or reverse proxy is the user's choice and is documented.
- **Two listeners.** The private control listener (LAN, VPN or loopback; mTLS or RFC 9421) is separate from the optional public **webhook ingress listener**, which accepts only signed provider routes, rejects every `/v1/*` path and never serves project data ([control plane §5.1](../api-specifications/control-plane.md#51-host-states-and-listeners)). Enabling one never enables the other.

**Single-node journal reuse compared with Postgres or a durable engine.**

| Criterion | SQLite journal (same code as devices) | Postgres journal adapter | DBOS or Temporal adapter |
| --- | --- | --- | --- |
| Code paths to keep correct | 1 | 2 (same interface, different store) | 2 plus engine semantics |
| Ops burden for one user | A file and a backup | A DB server | A DB plus engine (Temporal: a cluster) |
| HA or several host processes | No (single writer) | Yes | Yes |
| Network filesystem | **Not allowed**: [WAL does not work over a network filesystem](https://www.sqlite.org/wal.html) | Yes | Yes |
| Durable timers at scale | Table scan with an index. Fine for thousands. | Same | Native |
| Licenses | SQLite public domain. SQLCipher BSD-style or SQLite3MC MIT. | PostgreSQL License | DBOS MIT, Temporal MIT |
| Verdict | **Baseline** | Secondary | Secondary, for heavy workflows only |

**Switch triggers** (measured, never preference-based). Move a host to the Postgres adapter when any of these holds:

1. Active-standby or more than one host process is required.
2. The data directory must live on NFS or SMB.
3. The projected peak commit rate exceeds 50% of the SQLite rate measured in T-P0-DATA-02 on that host class.

Add the DBOS or Temporal adapter only when any of these holds:

1. More than 10,000 concurrently armed durable timers.
2. Workers in another language must share jobs.
3. A multi-user, team-operated host appears (out of baseline scope).

Exactly one journal backend is active per deployment. Switching is an offline export, import and verify step (T-P4-HOST-01), not a dual write.

## 6. Recommended stack

| Layer | Choice | License (checked) | Viable secondary | Proof gate |
| --- | --- | --- | --- | --- |
| Shared core | Kotlin Multiplatform (Kotlin 2.4.x) | Apache-2.0 | – (a second core is the costliest reversal) | T-P0-PLAT-02 size and memory |
| UI | Compose Multiplatform 1.12.x | Apache-2.0 | Native SwiftUI or Android views per surface over the same core | T-P0-PLAT-04 accessibility, RTL and IME matrix |
| Device DB | SQLite with **SQLCipher** (Android `net.zetetic:sqlcipher-android` 4.20.0; iOS and JVM builds of the same codec) | BSD-style (Zetetic) | **SQLite3MultipleCiphers** (MIT) | T-P0-SEC-01 canary, WAL and temp-store probe |
| DB access | SQLDelight 2.4.1 | Apache-2.0 | Room 3 (`androidx.room3` 3.0.3, iOS artifacts present) | T-P0-DATA-01 driver with a custom codec on iOS |
| Full-text search | SQLite FTS5 | public domain | Kira-owned inverted index | T-P0-DATA-03 FTS5 in the bundled build |
| Vectors (optional, P2) | sqlite-vec 0.1.9 | MIT / Apache-2.0 | Brute-force cosine over a small table | T-P2-DATA-08 (owner of the embedding store). Pre-1.0 risk. |
| Media transport | Brokered WSS for voice; native WebRTC per target only after T-P0-SEC-05 | Per [native dependencies](../platforms/native-dependencies-and-notices.md) | Text or local PTT | T-P0-SEC-05, AT-EGRESS-02 ([native transport](../security/native-transport-egress.md)) |
| Native libraries | Pinned inventory with owners and licences | Per [native dependencies](../platforms/native-dependencies-and-notices.md) | – | T-P0-SCOPE-05, AT-LIC-01 |
| Crypto primitives | Platform AEAD (CryptoKit or CommonCrypto, JCA) through a thin Kira wrapper | – | libsodium (ISC) via cinterop or JNI; cryptography-kotlin 0.6.0 (Apache-2.0, pre-1.0) | T-P0-SEC-02 |
| HTTP | Ktor client 3.x (OkHttp engine on Android and JVM, Darwin on iOS), wrapped by the egress broker | Apache-2.0 | Platform URLSession through expect/actual | T-P0-SEC-04 client certificates |
| Host server | Ktor server in `kirad` (JVM 21) | Apache-2.0 | – | T-P2-HOST-01 |
| Local inference | llama.cpp | MIT | LiteRT-LM (Apache-2.0) | T-P0-PLAT-01 |
| Agent runtime | Kira run loop, plus Koog 1.3.x *stable* prompt executors as an optional adapter | Apache-2.0 | Kira direct adapters | T-P0-RT-01/03 |
| Telemetry | Local redacted event log and user-initiated diagnostic bundle ([lifecycle §5](../features/lifecycle-settings-and-diagnostics.md#5-diagnostics-without-telemetry)). No OTLP export in P1–P2; deferred. | – | – | AT-EGRESS-01, AT-DIAG-01 |

## 7. Availability, consent, auth and timing are separate

These five properties are independent, so the UI and the job states never collapse them into one "connected" flag.

| Property | Question it answers | Who controls it | Baseline behaviour when absent | State or field |
| --- | --- | --- | --- | --- |
| **Relay or path availability** | Can device and host exchange bytes right now? | The user's network, VPN or reverse proxy | Client shows its cached view with as-of time. Intents queue locally as drafts. | `link_state`, `as_of_cursor` |
| **Provider consent** | May this content go to this destination and be billed to this payer? | User, per connection and data class (Astra's registry) | Route is ineligible: `route_denied(consent)` | Consent record version |
| **Authentication** | Does a valid credential exist at the executor for that account? | Credential holder and issuer | `waiting(credential)` with the holder named | Credential handle state |
| **OS scheduling opportunity** | Will the OS run our process now? | OS (WorkManager, BGTask, launchd or systemd) | Work waits for the next opportunity or app open | `next_wake_hint`, `last_wake_at` |
| **Guaranteed timing** | Will it run at exactly T? | Only an always-on host that is up | **Never promised on phones** (R-JOBS-03 unsupported). A host gives a lateness SLO hypothesis (below). | Schedule shows "runs on <owner>, expected lateness" |

### 7.1 Connector modes by placement

This follows Neon's evidence ([connectors §5](../research/connectors.md#5-cross-cutting-connector-engineering-controls), [platforms §1](../research/platforms.md#1-cross-platform-executive-summary-matrix)). Connectors are **polling-first**. Webhooks are an optional optimization, never a dependency.

| Placement of the project authority | Connector sync | Durable automations | Voice | Needs public ingress |
| --- | --- | --- | --- | --- |
| Phone (standalone) | **Foreground and opportunistic** delta pulls (`historyId`, `syncToken`, `deltaLink`) while the app is open or OS-woken | Opportunistic only, with no SLO. Watch-style subscriptions are not used. | On-device STT/VAD (Apple `SpeechAnalyzer`, Android `SpeechRecognizer`, Silero VAD) or direct device→provider realtime with a locally minted ephemeral token | No |
| Desktop app (open) | Delta pulls while open | While open | Same as phone. A desktop `whisper.cpp` option is possible (Neon). | No |
| `kirad`, LAN or VPN only (default) | **Scheduled delta pulls 24/7**. Cursors and expiries are stored in the journal, as Neon's watch ledger. | Yes, with host SLO hypotheses | Same direct paths as the phone by default. An optional Kira voice worker in `kirad`, and optional self-hosted LiveKit, only when the user selects them. Tools go through the effect broker. | No |
| `kirad` with a user-provided reverse proxy or tunnel | Webhooks, Pub/Sub or Socket Mode as **wake hints** followed by a delta pull. At-least-once, deduplicated by provider event ID. Received on the separate ingress listener, with routes fenced per lineage and epoch. | Yes | Same | Yes, and the user configures it. Disclosed. |

A user with no host and no open app gets no near-real-time connector updates. The UI says "updates when Kira is open" and shows the last sync time. Kira-hosted connector infrastructure is excluded from the baseline. Neon's hosted control plane is reframed as this optional `kirad` ([review §6](../planning/reviews/opus.md#6-review-of-neons-phase-ab-findings)).

### 7.2 Push

Remote push is **outside the baseline**. iOS APNs requires the app publisher's Team ID and signing key ([APNs token connection](https://developer.apple.com/documentation/usernotifications/establishing-a-token-based-connection-to-apns)), and FCM requires the publisher's service account ([FCM server auth](https://firebase.google.com/docs/cloud-messaging/auth-server)). A user-run host therefore cannot push to the store build on its own. Optional later paths, both pending Neon: UnifiedPush with a user-run distributor on Android (P3), and a separately consented publisher wake relay carrying only opaque tokens (P4). Neither may ever be required. A user who builds the app from source with their own Team ID or Firebase project holds their own push credentials; that self-built path is out of scope for the store builds and needs no Kira service.

## 8. Failure boundaries and fallbacks

| Failure | Detected by | Effect on work | User sees |
| --- | --- | --- | --- |
| App process killed mid-step | Lease expiry on next open or wake | Pure step re-attempted (new `attempt_id`). A `dispatch_started` effect becomes `outcome_unknown`. | Timeline with the re-attempt and any unknown effect |
| Device locked with a strict key class | Key unavailable | Project cannot open in the background. Its jobs wait. | "Waiting for unlock on <device>" |
| Host unreachable | Link heartbeat or request failure | Host projects keep running on the host. The phone cannot admit new work there. | Stale banner with as-of time. Drafts queue. |
| Host restored from backup | Lineage mismatch on reconnect | New lineage in `recovery`. Effects are quarantined. | Recovery checklist ([authority and data §8](authority-and-data.md#8-backup-export-and-clone-safe-restore)) |
| Local engine OOM or kill | Engine adapter error or process death | Inference attempt fails and is re-attempted at most once on a smaller context; otherwise `failed(local_resources)` | Reason and alternatives |
| Provider lost response | Timeout after send | Attempt `charge_state=uncertain`. No automatic retry unless policy allows a *new* attempt with its own reservation. | "Response lost; you may have been charged" |
| Connector lost receipt | Timeout after `dispatch_started` | `outcome_unknown`. Reconcile if declared, else manual. | Astra's outcome-unknown UX |
| Disk full | SQLite error | Journal refuses writes. Runs pause with `waiting(storage)`. | Free-space prompt. No data loss. |
| Power loss | Recovery on open | Every acknowledged transition is durable under FULL and the flush gate ([authority and data §9](authority-and-data.md#9-transaction-boundaries-and-crash-recovery)). Ephemeral progress frames are lost. | Timeline resumes from the last decision |
| Host rebooted with passphrase custody | `host_state=locked_after_reboot` | Nothing runs on the host. Occurrences wait for unlock and then follow `missed_policy`. | "Host locked since <time>. Unlock at the console." |
| Remote credential holder offline, locked, or not yet permit-proven | Holder session absent, or permit rejected | `waiting(credential)` with the holder named. No queued permit, no key copy, no substitute payer. | Named holder and what to do |
| Desktop companion locked, asleep, revoked or partitioned | Lease not renewed, OS lock event | Companion kills its child processes at lease expiry. The authority shows `waiting(executor)` with `wait_detail`. Writes made before the kill are not undone. | Companion state and a Resume action |

## 9. F-PLACEMENT: where work runs

**IDs:** F-PLACEMENT covers R-RUNTIME-01 and R-RUNTIME-02. Acceptance criteria are AT-PLACE-01 to AT-PLACE-07. Related: [F-JOBS](../features/tasks-and-notifications.md) and [F-RUNTIME](../runtime-agents/agent-lifecycle.md).

**User value.** A person can see where every project and job runs, what that place holds and needs, and move work deliberately. Nothing moves, copies keys or starts running elsewhere by itself.

**Stories.**

1. As a phone-only user, I want to create a project and get a local answer on a plane.
2. As a user with a home server, I want my nightly digest to run while my phone is off, and to see that the server holds my Calendar token.
3. As a user who lost a laptop that hosted projects, I want to restore on new hardware without the old laptop sending anything again.

**Requirements.**

| ID | Requirement |
| --- | --- |
| PL-1 | Every project displays its authority (device or host name), lineage short ID and freshness. Every job displays its executor, its credential holders and what must be online. |
| PL-2 | Creating a project never requires network, account, OAuth or a host. |
| PL-3 | Moving a project is an explicit, previewed operation listing the records, attachments, schedules and connection *references* that move. Credentials do not move unless the user hands each one off. |
| PL-4 | A move drains in-flight work ([authority and data §5.3](authority-and-data.md#53-planned-transfer)) and is atomic from the user's view: the project is either here or there, never both. |
| PL-5 | A job whose executor cannot reach a required credential becomes `waiting(credential)` and names the holder. It never copies the key. |
| PL-6 | No automatic failover between authorities. Recovery after loss uses a restore with quarantine. |
| PL-7 | Incompatible devices (T0) keep the whole non-generative floor and state the reason for no local generation. |

**Flows.** (1) *Move to host:* select project, choose host, preview, confirm with user presence, drain, transfer snapshot and journal, host activates, phone becomes a client. (2) *Move back:* the same in reverse. (3) *Host lost:* restore the backup onto new hardware, which creates a new lineage in `recovery`; work through the checklist, then activate.

**UX requirements for Astra.**

- Owner chip on project and job headers.
- A "needs online" list per job.
- Move preview with credential checklist.
- Quarantine checklist with per-connection status.
- Plain-language tier reason on T0 devices.
- No exact-time language for phone-owned schedules.

**Interfaces.** Project transfer operations in the [control plane §5](../api-specifications/control-plane.md#5-host-http-api). Placement fields on the job projection.

**Security and background boundary.** Transfer requires a paired, unrevoked device and user presence on the initiating device. Background work on phones runs only within OS opportunities and key-class policy.

**Cost, scale and performance hypotheses.**

- Standalone has zero Kira-side cost.
- Host cost is the user's hardware or VPS.
- Host-owned schedule lateness p95 ≤ 60 s while the host is up.
- Host→client event propagation p95 ≤ 1 s on LAN.
- A transfer of a 1 GB project completes in ≤ 5 min on LAN.
- Phone-owned schedules have **no** SLO.
- All are measured in T-P2-HOST-05 (AT-PERF-HOST-01) on the declared host matrix.

**Edge cases and fallbacks.**

- Transfer interrupted mid-copy: the old authority stays active, because the relinquish record is written only after the host acknowledges a verified copy.
- Host clock skew above 5 min: refuse activation.
- Host full disk: refuse transfer up front with a size estimate.

**Dependencies.** [ADR-001](../decisions/foundations.md#adr-001-placement-and-project-authority), [ADR-004](../decisions/foundations.md#adr-004-data-durable-jobs-and-sync), pairing ([trust spec §3](../security/trust-and-permissions.md#3-identity-pairing-and-revocation)), Neon's [support matrix](../platforms/support-matrix.md) and [device and proactivity spec](../features/device-and-proactivity.md).

**Implementation sequence.** T-P0-PLAT-01 → T-P1-CORE-* (standalone) → T-P2-HOST-01..04 (kirad, pairing, transfer) → T-P3-SYNC-01 (read replicas, delegated run lease). See [foundation tasks](../implementation-tasks/foundation.md).

**Sourced assumptions.**

1. OS wake is opportunistic ([Android persistent work](https://developer.android.com/develop/background-work/background-tasks/persistent), [Apple background strategies](https://developer.apple.com/documentation/backgroundtasks/choosing-background-strategies-for-your-app)).
2. Keychain item availability depends on its accessibility class (§2 of [trust spec](../security/trust-and-permissions.md)).
3. SQLite WAL requires processes on one host.

**Acceptance.**

| ID | Scenario | Pass condition |
| --- | --- | --- |
| AT-PLACE-01 | Fresh T1/T2 phone, airplane mode, asset imported from a file. Create a project and run a chat turn. | Answer produced. Zero sockets opened (egress monitor). No account prompt. |
| AT-PLACE-02 | T0 device | All non-generative flows pass. The reason is shown. No automatic remote route. |
| AT-PLACE-03 | Move a project to the host while one effect is `awaiting_approval`, one is `dispatch_started`, and a connection has an active provider watch | Approval is expired with reason `authority_transferred`. The unknown effect is carried over as `outcome_unknown`. Zero duplicate dispatches. Watch teardown is attempted during drain, orphans are listed with expiry, and old ingress routes wake nothing (AT-DATA-08). |
| AT-PLACE-04 | Host job needs a phone-only key, and the phone is locked | `waiting(credential)` names the phone. No key material on the host (canary scan). |
| AT-PLACE-05 | Restore the host backup on new hardware while the old host is offline, then bring the old host back. (a) The user rotates connector credentials before the old host returns. (b) No rotation; a paired device holds a presence-signed `lineage.supersede` notice. | New lineage in `recovery`. The old host's schedules on the restored lineage stay disabled. Paired devices refuse the old lineage after re-pairing. (a) The old host's sends fail at the provider. (b) The old host self-quarantines when a device delivers the notice on connect, or after `supersede_check_wait` on wake; sends it makes while isolated and before any contact are listed as a residual risk, not as fenced. Zero duplicate sends in the fixture after contact. |
| AT-PLACE-06 | Host down for 2 h over a scheduled occurrence with policy `coalesce` | Exactly one occurrence runs after restart. The skipped logical times are listed. |
| AT-PLACE-07 | Interrupt the transfer at each step (copy, verify, relinquish, activate) | Exactly one active authority after recovery, in every case |
| AT-PERF-HOST-01 | On each declared host (Linux x64 VPS, Linux arm64 SBC, macOS arm64), run 200 schedules over 24 h with a host restart, a 1 GB transfer on LAN and a paired client streaming events | Records lateness p50/p95, event propagation p95 and transfer time against the hypotheses above. A miss changes the UI estimate, not the promise; phones are excluded. |

AT-PLACE-08 (cross-device access to a phone-owned project) is defined in [node state §8](node-state-and-recovery.md#8-acceptance).
