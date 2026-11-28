# Stack and architecture alternatives

Owner: Opus 5.5 (High). Status: Phase A/B research draft. It holds candidates and evidence, not ADRs.
Planning date: 2026-11-23 (Africa/Cairo). Sources were accessed on 2026-11-23 through public package registries and docs. Nothing was installed or run.
Related: [koog.md](koog.md), [agent-frameworks.md](agent-frameworks.md). Platform OS constraints, connectors and voice belong to Neon (`platforms.md`, `connectors.md`, `voice.md`). The provider registry belongs to Astra (`providers.md`).

## 1. Kira needs that drive the stack (taken from `planning-status.md`)

1. Clients on Android, iOS and desktop (macOS, Windows, Linux), with a shared UX.
2. Configurable agents and providers, so provider calls run on either the server or the device.
3. Conversations and **live voice** with a low-latency media transport.
4. **Permissioned device actions**, which have to execute on the device.
5. **Delegated jobs, automation and approvals** that outlive any single process or app session. Timers too.
6. Notifications across devices.
7. Memory: personal and scoped, with local and server parts, retrieval, and deletion.
8. Separate trust boundaries: device, provider, hosted service and companion.

## 2. Observed versions (registry evidence, 2026-11-23)

| Component | Latest observed | Licence | Source |
| --- | --- | --- | --- |
| Kotlin | 2.4.21 | Apache-2.0 | Maven Central `kotlin-stdlib` |
| Compose Multiplatform | `ui` 1.12.2 stable (1.13.0-rc01 exists) | Apache-2.0 | Maven Central `org.jetbrains.compose` |
| KMP / Compose stability | KMP: Android, iOS, desktop JVM and server JVM **Stable**. Wasm Beta. Compose MP: Android, iOS and desktop **Stable**, web Beta. | – | kotlinlang.org "supported platforms" |
| Ktor | 3.6.1 | Apache-2.0 | Maven Central |
| SQLDelight / Room (KMP) | 2.4.1 / 2.8.5 | Apache-2.0 | Maven Central, Google Maven |
| Flutter | 3.50.1 stable (2026-11-20), Dart 3.14.0 | BSD-3 | Flutter releases JSON |
| React Native / Expo | 0.88.1 / 58.0.26 | MIT | npm |
| RN desktop | `react-native-macos` 0.83.0, `react-native-windows` 0.85.2. Both **lag core RN**. | MIT | npm |
| Tauri | `@tauri-apps/api` 2.12.5 | Apache-2.0 OR MIT | npm |
| Electron | 45.4.1 | MIT | npm |
| Temporal | Server MIT. Java SDK 1.41.1, Python 1.36.1, TS 1.26.0 | MIT | GitHub, Maven, PyPI, npm |
| Restate | Kotlin SDK 2.11.0, TS 1.18.4, Py 1.5.4. **Server under Business Source License 1.1.** | BSL 1.1 (server) | repo LICENSE |
| DBOS | Transact Java 1.3.0, Py 3.6.0, TS 5.6.0. Postgres-backed library, no separate server. | MIT | Maven, PyPI, npm |
| Inngest | npm `inngest` 4.26.2 (Apache-2.0 SDK). **Server under SSPL 1.0 with a delayed Apache-2.0 licence.** | SSPL / Apache | repo LICENSE |
| LiveKit | client JS 2.25.0, Android 2.30.0, agents 1.8.13 | Apache-2.0 | npm, Maven, PyPI |
| MCP SDKs | Kotlin 0.16.0, TS 1.32.2 | MIT/other (*Kotlin SDK licence shows NOASSERTION in the GitHub API, so the file needs checking*) | Maven, npm |

## 3. Cross-platform UI options

| Option | Android | iOS | macOS | Windows | Linux | Shares agent/runtime code with backend | Notes and risks |
| --- | --- | --- | --- | --- | --- | --- | --- |
| **KMP + Compose MP** | Stable | Stable | Stable (JVM) | Stable (JVM) | Stable (JVM) | Yes, Kotlin, including Koog | The desktop app is a JVM app (bundle size, startup). iOS native-feel widgets need SwiftUI interop for some surfaces. |
| KMP shared logic + native UI (SwiftUI, Compose Android, Compose Desktop) | ✔︎ | ✔︎ | ✔︎ | ✔︎ | ✔︎ | Yes | Best platform fidelity, but roughly 1.5–2× UI effort |
| Flutter | ✔︎ | ✔︎ | ✔︎ | ✔︎ | ✔︎ | No (Dart). The agent runtime would have to live on the server or in a sidecar. | Mature UI. No Dart agent framework is in the candidate set. |
| React Native + Expo (+ RN macOS/Windows) | ✔︎ | ✔︎ | lagging fork | lagging fork | ✘ | TS shared with a Node backend | RN desktop versions trail core RN (0.83/0.85 compared with 0.88). No Linux. |
| Tauri 2 | mobile support (*maturity unverified*) | same | ✔︎ | ✔︎ | ✔︎ | Rust core plus web UI | Small desktop footprint. Mobile plugins for background or voice work are unverified. |
| Electron (desktop) + RN (mobile) | – | – | ✔︎ | ✔︎ | ✔︎ | TS | Two UI stacks and a heavy desktop runtime |

Background execution, voice capture, notification and accessibility constraints differ by OS and are Neon's to verify. Any UI choice still needs native modules for device actions.

## 4. Backend language and deployment

| Option | Agent framework fit | Durable jobs | Ops / deployment | Notes |
| --- | --- | --- | --- | --- |
| **Kotlin/JVM (Ktor)** | Koog (stable), ADK Kotlin/Java, LangChain4j, Spring AI | Temporal Java, DBOS Java, Restate Kotlin | Containers. JVM memory footprint. | Shares models and tools with KMP clients |
| Python | PydanticAI, LangGraph, MAF, OpenAI Agents, ADK | Temporal Py, DBOS Py, plus engine integrations in PydanticAI | Containers. GIL and async concerns. | Fastest AI ecosystem uptake |
| TypeScript/Node | LangGraph JS, OpenAI Agents JS, Mastra, Vercel AI, ADK TS | Temporal TS, DBOS TS, Inngest, Restate | Containers or serverless | Shares code with RN, Tauri or Electron |
| Go | ADK Go, MAF Go (preview) | Temporal Go | Small binaries | Thin agent ecosystem |
| .NET | MAF | Durable Task | Azure lean | – |

## 5. Data: local, server and vector

- **Server:** Postgres as the system of record (identity, jobs, approvals, audit), with **pgvector** for server memory retrieval (*pgvector current version not checked this round*). DBOS and Koog JDBC persistence both run on Postgres, which reduces moving parts.
- **Device:** SQLite through SQLDelight (KMP: Android, iOS, JVM) or Room KMP. Use an encrypted database (SQLCipher or OS keystore-wrapped keys) for personal memory. On-device vector search (sqlite-vec or a custom store) is *unverified on iOS and Android with KMP*, so this is an experiment.
- **Sync:** decide later between a custom op-log or CRDT over the Kira API and an off-the-shelf sync product. Product candidates were not researched this round, which is an open gap. The memory scope ("device-only", "synced", "server-only") must be an explicit field, because it ties into Astra's consent rules on data destination.

## 6. Queue, timers and durable workers

| Option | Licence | Infra | Fit |
| --- | --- | --- | --- |
| **Temporal** (self-host or Cloud) | MIT | Separate cluster (server, plus Cassandra, Postgres or MySQL) | Strongest semantics: timers, signals for approvals, retries, versioning. Highest ops cost. |
| **DBOS Transact** | MIT | Library on Postgres | Durable workflows, queues and scheduled jobs inside the app process, with low ops. Smaller ecosystem. |
| Restate | **BSL 1.1 server** | Separate server | Good semantics. Licence review needed before production use. |
| Inngest | **SSPL server** | Separate server or SaaS | Self-hosting has licence implications |
| Postgres queue (SKIP LOCKED) built by Kira | – | Postgres | Kira builds and owns leases, retries and timers. Cheap to start, expensive to harden. |

**Candidate:** DBOS on Postgres when the backend is JVM or Python and the team is small. **Runner-up:** Temporal, if job complexity, the multi-language worker mix or scale grows. **Disconfirming evidence for DBOS** would be workflow-versioning pain or missing signal/approval primitives, to be tested in EXP-F1. Reversal cost is moderate, provided jobs are modelled in Kira terms (`Job`, `Step`, `Approval`, `Timer`) with an engine adapter.

## 7. Voice and control transport (boundary only; Neon owns the details)

- **Media:** WebRTC through an SFU (LiveKit, Apache-2.0, with Android, iOS and JS SDKs) or direct provider realtime APIs (WebRTC or WebSocket). The OpenAI Agents Python SDK documents server WebSocket and SIP for realtime and says browser WebRTC is not in the Python SDK.
- **Control plane:** keep agent tool calls, approvals and device-action requests on a separate authenticated channel (WebSocket or gRPC, or the LiveKit data channel), so that permission checks do not depend on the media path.
- No agent framework in the candidate set, including Koog, provides a voice transport. Voice is a separate component whichever stack is chosen.

## 8. Auth, sync, observability and testing (rough)

- **Auth:** OIDC/OAuth with PKCE on clients. Device-bound refresh tokens. A separate per-connector token vault on the server (MCP OAuth is Kira-owned, koog.md §3). Device-action grants are signed and scoped (Sol contract).
- **Observability:** OpenTelemetry everywhere. Koog emits GenAI conventions natively. Redaction is required. The exporter target (Langfuse, Datadog or a self-hosted collector) is still open.
- **Testing:** Koog `agents-test` mocks plus `KoogClock` virtual time. Run contract tests against recorded provider fixtures. Use workflow-engine test harnesses (Temporal test server, or DBOS with Postgres in Testcontainers). Device tests run on an emulator, simulator and desktop matrix (koog.md §5.1).

## 9. Candidate architectures

The four trust and failure boundaries are D (device), P (provider), H (hosted Kira service) and C (companion).

### A1. Kotlin everywhere: KMP clients plus a Kotlin backend, Koog on both sides
- Clients: Compose MP on Android, iOS and desktop. Koog runs on the device for local or offline agents and on-device models (LiteRT, Android only). Device-action tools are native.
- Backend: Ktor plus Koog, Postgres and pgvector, and DBOS or Temporal (Java) for jobs. Remote agents are exposed over the Kira API, with A2A later.
- Strengths: one language, shared tool schemas and domain types, Koog stable core.
- Risks: Koog iOS runtime untested, MCP module beta, JVM desktop footprint, smaller AI ecosystem than Python.

### H2. Hybrid: KMP clients plus a Python agent backend
- Clients: as in A1. The on-device agent is limited (a local tool executor plus an optional small Koog loop).
- Backend: Python with PydanticAI or LangGraph and Temporal or DBOS. Kotlin is optional for the API gateway.
- Strengths: the best server agent and durable-engine ecosystem.
- Risks: two languages, duplicated tool schemas (mitigated by generating them from JSON Schema), and possibly diverging behaviour between device agents and server agents.

### A3. TypeScript everywhere
- RN plus Expo on mobile, Tauri or Electron on desktop, and Node with OpenAI Agents JS, LangGraph JS or Mastra plus Temporal TS.
- Strengths: one language, large web talent pool.
- Risks: RN desktop lag, no Linux through RN, JS agent loops on mobile are unproven (*unverified*), and Mastra's licence has carve-outs.

### A4. Offline-first with a companion
- A desktop or home-server **companion** (JVM daemon) runs agents, local models through Ollama, stdio MCP servers and long jobs on the user's machine. Phones pair with it and fall back to the hosted service.
- Strengths: privacy, local tools, and Koog's JVM-only features (stdio MCP, file persistence, ACP) work there.
- Risks: pairing, NAT traversal and auth are complex. Availability depends on the companion being on. Two execution backends to keep consistent.
- A4 is best treated as an **optional profile on top of A1 or H2**, not as a standalone architecture.

### A5. Flutter clients plus any backend
- The best mature single-codebase UI across five OSes, but no shared agent runtime with the backend and no on-device agent framework among the candidates.

### Weighted comparison (proposed weights; judgement scores 1–5)

| Criterion | W | A1 | H2 | A3 | A4 (+A1) | A5 |
| --- | --- | --- | --- | --- | --- | --- |
| Platform coverage (5 OS) | 15 | 5 | 5 | 3 | 5 | 5 |
| On-device agent and device-action fit | 15 | 4 | 3 | 2 | 5 | 2 |
| Server agent and durability ecosystem | 15 | 3 | 5 | 4 | 3 | 4 |
| Code sharing and single source of tool schemas | 10 | 5 | 3 | 4 | 5 | 2 |
| Voice integration path | 10 | 4 | 4 | 4 | 4 | 4 |
| Team and ecosystem risk | 10 | 3 | 4 | 4 | 2 | 3 |
| Ops cost | 10 | 4 | 3 | 4 | 2 | 3 |
| Security-boundary clarity | 10 | 4 | 4 | 3 | 3 | 4 |
| Reversal cost (higher = cheaper) | 5 | 3 | 4 | 3 | 2 | 3 |
| **Total (/500)** | 100 | **395** | **395** | 340 | 365 | 340 |

Arithmetic:

- A1: 75+60+45+50+40+30+40+40+15 = 395.
- H2: 75+45+75+30+40+40+30+40+20 = 395.
- A3: 45+30+60+40+40+40+40+30+15 = 340.
- A4: 75+75+45+50+40+20+20+30+10 = 365.
- A5: 75+30+60+20+40+30+30+40+15 = 340.

**Totals: A1 395, H2 395, A4 365, A3 340, A5 340.** A1 and H2 are tied, and the scores are too coarse to separate them. The deciding question is the same one as in agent-frameworks.md §4: **are on-device agents (offline, privacy, local tools) a product requirement, or are only device-side tools needed?**

### Conditional recommendation
- **If on-device agents are required:** **A1**, with **A4 as an optional companion profile**. Runner-up: H2.
- **If only device-side tools are needed:** **H2**. Runner-up: A1.
- In both cases, KMP plus Compose MP is the client baseline. Flutter is the UI fallback if EXP-K1 shows Compose MP or Koog on iOS is unworkable, at the cost of losing shared runtime code.

**Experiments:** EXP-K1–K6, EXP-F1–F2, plus:

- **EXP-S1:** Compose MP desktop packaging on macOS, Windows and Linux. Measure installer size, cold start and notarization.
- **EXP-S2:** an on-device encrypted SQLite plus vector search prototype on iOS and Android.
- **EXP-S3:** DBOS compared with Temporal for an approval that waits 24 hours, a cancellation, and a timer.

**Reversal cost:** client language is the most expensive choice to reverse (a full UI rewrite). Backend agent framework and job engine are moderate to reverse, given Kira-owned domain types and adapters. The data store is low to reverse (Postgres either way).

## 10. Inter-workstream boundaries (rough; specifications come later)

| Boundary | Owner | What this workstream assumes | Questions |
| --- | --- | --- | --- |
| Provider registry ↔ agent runtime | Astra | The registry yields `{provider, model, endpoint, region, capabilities, price, data-policy}`, and the runtime maps it to a Koog `LLModel` and `LLMClient` or an equivalent. Koog's built-in catalogue is not authoritative. | Who resolves the fallback route, the registry or `RoutingLLMPromptExecutor`? Can a consent change mid-run force a model switch? |
| Device-action tools ↔ OS | Neon | Tools run only on the device after a grant check. The server agent requests them through the control channel. | iOS and Android background limits on executing a requested action. Desktop sandbox (macOS TCC). |
| MCP connectors | Neon | Kira owns OAuth, token vault, refresh and per-user scoping. The agent runtime receives an authenticated transport. | Remote MCP only, or also local stdio through the companion? Is elicitation needed? |
| Voice session ↔ agent | Neon | The media path is separate from the control and tool path. A realtime provider may host its own tool calls, so a bridge is needed. | Does a realtime voice turn use the same tool registry and approval policy as a text turn? |
| Jobs and approvals | Sol (reconciliation) | The durable engine owns job state. Agent checkpoints are only an optimization inside a step. | Approval expiry, delegation identity, and notification fan-out |
| Memory | Astra (product) / this stream (store) | A scope field on every record, deletion propagating to every replica, checkpoints treated as memory for retention purposes | Is server memory opt-in? Is embedding generation on the device or the server? |

## 11. Stage C corrections (2026-11-23)

**Arithmetic.**

- A script recomputed every total: A1 395, H2 395, A3 340, A4 365, A5 340. Weights sum to 100.
- The A3 line in §9 (45+30+60+40+40+40+40+30+15 = 340) is correct. No A3 total of 350 exists. The 350 figure is ADK's in [agent-frameworks.md](agent-frameworks.md).
- **Interpretation correction.** H2 and A5 fail the standalone pass/fail requirement, because they have no local agent on phones, so they are not full-product alternatives. The matrix is historical judgement, not a decision input. The decision is [ADR-002](../decisions/foundations.md#adr-002-client-and-local-engine-split).

**Superseded candidates.**

| Earlier candidate | Superseded by |
| --- | --- |
| DBOS on Postgres as the job layer | A product-owned SQLite journal on every node. DBOS and Temporal become secondary host-only adapters with measured switch triggers ([ADR-004](../decisions/foundations.md#adr-004-data-durable-jobs-and-sync), [system §5.1](../architecture/system.md#51-optional-self-host-one-user-run-authoritative-process)). |
| Flutter as the UI fallback | Native UI per surface over the shared Kotlin core |
| Rust core (new) | Added as the measured fallback if the Kotlin/Native core gate fails (T-P0-PLAT-02) |
| §8 auth "OIDC/OAuth with PKCE on clients" and "token vault on the server" | Device-key identity with no accounts, and credentials held per node ([ADR-005](../decisions/foundations.md#adr-005-trust-permissions-and-policy)) |

**Storage and encryption libraries: licenses and maturity (checked 2026-11-23 against LICENSE files and registries).**

| Library | License | Latest observed | Target maturity and caveat |
| --- | --- | --- | --- |
| [SQLCipher](https://github.com/sqlcipher/sqlcipher) community edition | BSD-style (Zetetic) | `net.zetetic:sqlcipher-android` 4.20.0 (Maven, 2026-10-27) | Android artifact published. iOS and JVM builds come from source or packages. The README requires `SQLITE_TEMP_STORE` 2 or 3, otherwise temporary files may be unencrypted. Major versions change defaults (3→4 is not readable by default). |
| [SQLite3MultipleCiphers](https://github.com/utelle/SQLite3MultipleCiphers) | MIT | – | Alternative codec, with SQLCipher-compatible schemes. Kotlin bindings must be built (T-P0-DATA-01). |
| [SQLDelight](https://github.com/sqldelight/sqldelight) | Apache-2.0 | 2.4.1 (android, native and sqlite drivers) | Stable on Android, iOS and JVM. A codec needs a custom driver or a linked SQLCipher build. |
| Room / Room 3 | Apache-2.0 | `androidx.room` 2.8.5. **`androidx.room3` 3.0.3** with iOS artifacts. | Room 3 is new since the Phase B check. The [Room KMP docs](https://developer.android.com/kotlin/multiplatform/room) reference `room3`. `androidx.sqlite` bundled 2.8.0 is still alpha. |
| [sqlite-vec](https://github.com/asg017/sqlite-vec) | MIT or Apache-2.0 | 0.1.9 (PyPI, 2026-03-31) | Pre-1.0. Optional, P2. |
| [pgvector](https://github.com/pgvector/pgvector) | PostgreSQL License | – | Host Postgres adapter only (P4) |
| [cryptography-kotlin](https://github.com/whyoleg/cryptography-kotlin) | Apache-2.0 | 0.6.0 | Pre-1.0 |
| [libsodium](https://github.com/jedisct1/libsodium) | ISC | – | A C library through cinterop or JNI. Provides Argon2id. |
| sqlite-jdbc (xerial) | Apache-2.0 | 3.54.1.0 | JVM |
| [DBOS Transact Java](https://github.com/dbos-inc/dbos-transact-java) | MIT | 1.3.0 (Maven, 2026-11-12) | Postgres-only |
| [Temporal](https://github.com/temporalio/temporal) | MIT | SDK 1.41.1 | Cluster |

**Local inference engines (new).** [llama.cpp](https://github.com/ggml-org/llama.cpp) (MIT), [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) (Apache-2.0; Kotlin and C++ "Stable", Swift "Early Preview" per its README), [MLC-LLM](https://github.com/mlc-ai/mlc-llm) (Apache-2.0, not selected), and Apple [Foundation Models](https://developer.apple.com/documentation/foundationmodels) (iOS and macOS 26+). Tiers and choice: [system §4](../architecture/system.md#4-device-tiers-and-local-inference).
