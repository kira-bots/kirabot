# Koog deep dive

Owner: Opus 5.5 (High). Status: Phase A/B research draft. It contains evidence and a candidate position. It is not an accepted decision.
Planning date: 2026-11-23 (Africa/Cairo). Every source below was accessed on 2026-11-23 through public, unauthenticated HTTP. No code was compiled or run, and no account was used.

## 1. Pinned baseline

| Item | Observed value | Evidence |
| --- | --- | --- |
| Repository | `JetBrains/koog`, Apache-2.0, default branch `develop`, created 2025-05-01, not archived, about 4.7k stars, 266 open issues and PRs | GitHub REST `repos/JetBrains/koog` |
| Latest stable release | **1.3.0**, published 2026-09-24, tag commit `3acc88cf8ce70b87d8afbd3cf184844a50aa504e` | GitHub releases and tags API |
| Previous releases | 1.2.0 (2026-08-28), 1.1.1 (2026-07-20), 1.0.0 (2026-05-21, the first stable release), 0.8.0 (2026-04-11) | GitHub releases API |
| `develop` head | `709079e4…` (2026-10-28, "report Gemini cached and thinking tokens to Langfuse"). Last push was 2026-11-10. | GitHub commits API |
| Maven Central | `ai.koog:koog-agents` latest/release `1.3.0` (lastUpdated 2026-09-23). `ai.koog:agents-mcp` is `1.3.0-beta`. | `repo1.maven.org/maven2/ai/koog/*/maven-metadata.xml` |
| Toolchain at 1.3.0 | Kotlin 2.3.10, coroutines 1.10.2, Ktor 3.3.3, MCP kotlin-sdk 0.11.1, OTel-Kotlin 0.3.0, OTel-JVM 1.61.0, Exposed 0.61.0, JDK 17, AGP 8.12.3, Android compileSdk 36 and minSdk 23 | `gradle/libs.versions.toml` and `convention-plugin-ai/.../ai.kotlin.multiplatform.gradle.kts` at tag 1.3.0 |
| Docs | `docs.koog.ai` (Material for MkDocs) has the same navigation as `docs/docs/*.md` at tag 1.3.0, including Skills and Bedrock AgentCore. The rendered site does not show a version number, so this report cites tag-1.3.0 sources as the pinned reference. | Site HTML and repo tree |
| Product page | `jetbrains.com/koog` describes Koog as "JVM (Kotlin or Java), Android, iOS, JavaScript, and WebAssembly". It also lists Spring and Ktor, tracing, GOAP, MCP and A2A. This is marketing copy and is not counted as module-level evidence. | Page text |

**Drift observed.** At planning time the current releases were Kotlin 2.4.21, Ktor 3.6.1 and MCP kotlin-sdk 0.16.0 (Maven Central). Koog 1.3.0 is one Kotlin minor, three Ktor minors and five MCP-SDK minors behind. Kira would have to pin these to Koog's versions or test upgrades itself. *Open gap:* nobody has checked whether `develop` has upgraded them since then.

### 1.1 Versioning and stability policy

`docs/docs/module-versioning.md` at 1.3.0 says:

- The project uses SemVer. A major release happens at most yearly, a minor at most monthly and a bugfix at most weekly.
- A deprecated API stays until the next major release.
- ABI validation runs in CI for stable modules only (1.1.1 notes, #2082).
- Modules are split into stable and beta streams. A beta module (`X.Y.Z-beta`) "may" change across minors.

These Kira-relevant modules are **beta**: `agents-mcp`, `agents-mcp-server`, all `a2a-*`, `agents-features-acp`, `agents-features-longterm-memory(-aws)`, `agents-planner`, `agents-ext`, `rag-vector`, `prompt-executor-google-client`, `-mistralai-client`, `-deepseek-client`, `-dashscope-client`, `-litert-client`, `-llms-all`, `koog-ktor`, `koog-spring-boot-starter`, `prompt-cache-redis`.

These are **stable**: `agents-core`, `agents-tools`, `agents-features-{event-handler,opentelemetry,trace,snapshot,sql,persistence-jdbc,chat-memory-sql,chat-history-jdbc,memory,tokenizer}`, `agents-test`, the OpenAI, Anthropic, Bedrock, Ollama and OpenRouter clients, `prompt-*`, `rag-base`, `embeddings-*`, `http-client-*`, and `serialization-*`.

Consequence: **MCP, A2A, Google Gemini, long-term memory and planners are all beta at 1.3.0.** Kira would depend on beta Koog modules for its central connector protocol and for one of its main providers.

## 2. Target matrix (module level)

The convention plugin `ai.kotlin.multiplatform` declares these targets: `iosArm64`, `iosSimulatorArm64`, `iosX64`, `androidTarget` (release variant published), `jvm`, `js(IR)` browser, and `wasmJs` browser and node (with a per-module opt-out). `ai.kotlin.multiplatform.server` declares **JVM only**.

No target is declared for macOS-native, Linux-native, Windows (mingw), watchOS or tvOS. Maven Central has no `-macos*`, `-linux*` or `-mingw*` artifacts. **Desktop support therefore means the JVM**, for example a Compose Desktop app or a JVM daemon.

A published per-target artifact does **not** prove the feature works on that target. Several modules publish iOS and JS artifacts while their implementation lives only in `jvmMain` or `androidMain`, with a `commonMain` stub. The table below counts non-test `.kt` files per source set at tag 1.3.0, from the repo tree.

| Capability (module) | Stability | commonMain | jvmCommon (JVM+Android) | JVM only | Android only | Apple/JS/Wasm | Classification by target |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Agent runtime, graph DSL, sessions, parallel nodes (`agents-core`) | stable | 151 | 38 | – | – | nonJvmCommon 22 | **Verified full (declared)** on Android, iOS, JVM, JS. Runtime on iOS has not been exercised by us. |
| Tools API, annotations (`agents-tools`) | stable | 14 | 6 | – | – | 2 | Full on all targets. Reflection-based annotation tools are in jvmCommon, so iOS needs class-based tools: **partial** on iOS. |
| HTTP abstraction (`http-client-core`, `-ktor`) | stable | yes | – | `-java`, `-okhttp`, `-spring-webclient` are JVM-only | – | Ktor engines per platform | Full. The engine choice per target belongs to Kira. |
| OpenAI, Anthropic, Ollama, OpenRouter clients | stable | 5–12 | 1 | – | – | via common | Full (declared) on all targets |
| Google Gemini client | **beta** | 8 | 1 | – | – | via common | Full (declared), beta API |
| Bedrock client | stable | 1 (stub) | – | 17 | – | stub | **JVM-only**. Unsupported on Android, iOS and JS despite the published artifacts. |
| LiteRT on-device client | **beta** | 1 (stub) | – | – | 5 | stub | **Android only**. iOS on-device (Apple Foundation Models) is an open feature request, #2102. AICore/Gemini Nano is open, #2066. |
| MCP client (`agents-mcp`) | **beta** | 3 | – | 1 (stdio) | – | via common | Streamable HTTP and SSE are in common code. **stdio is JVM-only** (it wraps `java.lang.Process`). |
| MCP server (`agents-mcp-server`) | **beta** | 1 | – | 1 | – | none (server plugin) | JVM-only |
| Persistence, checkpoints (`agents-features-snapshot`) | stable | 13 | 1 | 5 (incl. `JVMFilePersistenceStorageProvider`) | 1 | 2 | In-memory works on all targets. The **file provider is JVM-only** (not jvmCommon, so not Android). Mobile needs a custom `PersistenceStorageProvider`: **extension-based**. |
| SQL/JDBC persistence (`agents-features-sql`, `-persistence-jdbc`) | stable | 2 (interfaces) | – | 7 / 8 (Exposed, Postgres, MySQL, H2) | – | – | **JVM-only** (backend) |
| Chat memory SQL (`agents-features-chat-memory-sql`) | stable | 2 | – | 6 | – | – | JVM-only |
| Long-term memory (`agents-features-longterm-memory`) | **beta** | 14 (incl. `InMemoryRecordStorage`) | – | – | – | – | Common API with an in-memory store only. A real store is **custom-needed**, except AWS AgentCore (`-aws`, JVM-only). |
| RAG / vector (`rag-base` stable, `rag-vector` beta) | mixed | 24 / 10 | – | 2 / 4 (file backends) | – | – | Common in-memory store. File storage is JVM-only. Production vector DB is **custom-needed**. |
| OpenTelemetry (`agents-features-opentelemetry`) | stable | 48 | 6 | – | – | 4 | Android, iOS, JVM and JS through an OTLP/JSON exporter (1.0.0, #1942). **wasmJs is opted out** (OTel-Kotlin 0.3.0 has no wasm build). Custom exporters (`addSpanExporter`) are JVM-only extensions. |
| Tracing / event handler (`-trace`, `-event-handler`) | stable | 7 / 4 | 2 / 1 | – | – | 2 / 1 | Full |
| A2A client/server (`a2a-*`, `agents-features-a2a-*`) | **beta** | yes | – | – | – | via common | Declared on all targets. Server-side hosting is realistic only on the JVM. |
| ACP (`agents-features-acp`) | **beta** | 1 | – | 2 | – | – | Effectively JVM |
| Ktor / Spring Boot integration (`koog-ktor`, `koog-spring-*`) | beta | – | – | yes | – | – | Backend only |
| Bedrock AgentCore runtime (`koog-bedrock-agentcore-runtime`) | beta | – | – | 2 | – | – | JVM, AWS-specific |

**iOS packaging.** An XCFramework named `Koog` is built only on request (`-Pkoog.build.xcframework=true`, `XCFrameworkConfig.kt`). No prebuilt Swift package or CocoaPod was found. In practice Kira would either call Koog from Kotlin in a KMP shared module, which is the expected path, or build and export its own framework. *Unverified:* binary size, memory use, cold start and Ktor-Darwin engine behaviour inside an iOS app with Koog. There is no public benchmark, so an experiment is required (§8).

**Android signals.** Open issues #1068 (R8/ProGuard crash from reflection, 2025-11, still open) and #2185 (`List.removeLast()` NoSuchMethodError on API 31 when compiled against Java 21 library code, in the DeepSeek client) show that Android hardening is incomplete. Kira's Android plan must include R8 keep-rule tests and an API-level matrix.

## 3. Capability classification

Classification scale: **Verified full** means documented or present in the source for the target. **Partial** means a gap is present. **Extension-based** means an official interface exists and Kira supplies the implementation. **Custom-needed** means no framework support. **Unsupported**. **Unverified**. "Verified" means checked in docs and source at tag 1.3.0. It never means runtime-tested.

| Area | Class | Evidence and limits | Kira impact |
| --- | --- | --- | --- |
| Providers | **Verified full** for OpenAI (incl. Azure), Anthropic, Bedrock (JVM), Ollama, OpenRouter. **Beta** for Google, Mistral, DeepSeek, DashScope. **Android-only beta** for LiteRT | `llm-providers.md` capability table. 1.3.0 added model definitions for current models. `MultiLLMPromptExecutor` and `RoutingLLMPromptExecutor` provide fallback. `DynamicPromptExecutor.resolveModel` (1.1.1) exposes model choice to decorators. | Astra's provider registry should treat Koog's `LLModel` catalogue as a convenience and keep pricing and capabilities as product-owned data, because Koog's models are hard-coded and only updated in releases. Realtime and voice models are **not** covered (no realtime client found): voice is out of Koog's scope. |
| Tools | **Verified full** | Annotation-based, class-based and custom-schema tools. `ToolCallMetadata` side channel (1.0.0). Multimodal tool results (1.1.1). Built-ins: `SayToUser`, `AskUser`, `ExitTool`, and file read/edit/list/write tools. | The file tools are console- and filesystem-oriented. Kira's device actions need product-owned tools with permission checks. |
| Tool approval / human-in-the-loop | **Extension-based / partial** | 24 pipeline interceptors, including `interceptToolCallStarting`. `AskUser` exists. *Unverified:* whether an interceptor can veto or rewrite a call. If it cannot, approval is implemented as a tool-wrapper decorator or a graph node. | The approval policy is product-owned (Sol/Astra contract) whichever way this resolves. |
| MCP transports | **Partial (beta)** | Streamable HTTP (recommended, `McpToolRegistryProvider.streamableHttp`), SSE, and stdio (JVM). The docs prose still mentions only stdio and SSE, which disagrees with the source. Built on MCP kotlin-sdk 0.11.1. | Streamable HTTP is usable from mobile. stdio-launched local servers need a JVM desktop or a companion. |
| MCP auth | **Custom-needed** | No OAuth 2.1, PKCE, token refresh or authorization-server discovery in `agents-mcp`. The only hook is a caller-supplied Ktor `HttpClient`, for example with default headers or Ktor Auth bearer. *Unverified:* the authorization support in kotlin-sdk 0.11–0.16. | Kira's connector layer (Neon) owns the MCP OAuth flow, token vault and refresh. Koog only receives an authenticated client. |
| MCP feature coverage | **Partial** | The registry converts **tools** only. Resources, prompts, sampling, elicitation and roots are not mapped (none found in `agents-mcp` sources). | Elicitation and sampling would require direct kotlin-sdk use. |
| Exposing tools as MCP server | **Partial (beta, JVM)** | `agents-mcp-server` | Possible for a desktop or companion surface |
| Orchestration | **Verified full** | Single-run, functional, graph and planner strategies (GOAP, LLM planner, beta). Subgraphs with `freshHistory`. `subgraphWithTask`. History compression. | Strong for in-process agent logic |
| Delegation / multi-agent | **Verified full (in-process)**, **beta (remote A2A)** | Agent-as-tool and subgraphs. `CliAIAgent` wraps external CLI agents (1.1.1). A2A client and server are beta. ACP is beta. | Remote delegation to a server agent fits A2A, but A2A is beta. |
| Parallelism | **Partial** | `parallel` nodes with merge strategies (`selectBy`, `selectByMax`, `selectByIndex`, `fold`). `nodeExecuteTools(parallel = true)`. Open bugs: **#2051** (parallel plus JDBC auto-checkpoint hits duplicate `persistence_id/version`, open since 2026-05-20), #2236 (span nesting), #2153 (filtered `onToolCalls` breaks parallel tools). | Do not combine parallel nodes with automatic SQL checkpointing until #2051 is fixed, or sequence the checkpoints. |
| Concurrency safety | **Partial** | Sessions use read/write locks (`sessions.md`). `withPrompt` was moved to a write lock in 1.0.0. One agent instance runs one strategy. *Unverified:* guidance on sharing an `AIAgentService` across many concurrent users. | Kira should run one agent run per job or conversation turn and treat Koog objects as non-shared. |
| Streaming | **Verified full** | `Flow<StreamFrame>` with delta and complete frames, reasoning frames, and tool-call delta merging. Many fixes across 1.0–1.1 (#2002). Streaming interceptors. | Good for text UI streaming. Not a voice transport. |
| Short-term memory / chat history | **Verified full (JVM SQL)**, **extension-based (mobile)** | `ChatHistoryProvider`: Postgres, MySQL, H2, Oracle (1.0.0), AWS (beta). | On a device, implement a provider over SQLDelight or Room |
| Long-term memory / retrieval | **Extension-based (beta)** | `LongTermMemory` with `SearchQueryProvider`, `DocumentExtractor`, `FailurePolicy`, and an in-memory record store. Bedrock AgentCore backend (JVM). `rag-base` and `rag-vector` provide in-memory and file storage. | Kira owns its memory store, scoping, deletion and consent. Koog provides the hook points only. |
| Checkpoints / restart | **Verified (in-process) / extension-based (durable)** | `Persistence` feature: checkpoint after each node (default on when installed), manual checkpoints, `rollbackToCheckpoint`, `runFromCheckpoint` without the feature (1.0.0), `RollbackToolRegistry` for compensating side effects, `AIAgentStorage` saved in checkpoints, with non-serializable values **silently dropped**. Providers: in-memory, file (JVM), JDBC Postgres/MySQL/H2 (JVM). Planner agents are supported (1.0.0). | See §4. Checkpoint/resume is not a durable workflow engine. |
| Production durability (timers, retries, leases, exactly-once, scheduled jobs) | **Unsupported / custom-needed** | No scheduler, durable timer, worker lease, outbox or idempotency keys found. Restoring re-executes from the last node, and side effects depend on Kira's compensation or idempotency. | Needs a workflow engine or a Postgres job design (stack.md §6) |
| Tracing / observability | **Verified full** | OTel GenAI semantic conventions (`gen_ai.input/output.messages`), metrics (`gen_ai.client.token.usage`, `operation.duration`, `tool.count`), Langfuse, Weave and Datadog exporters on all targets except wasm. Cache-token reporting (1.3.0). | Kira must redact message content in spans before export, because GenAI conventions put prompts into attributes (§6). |
| Testing | **Verified full** | `agents-test`: mock LLM responses, mock tool calls, graph-structure, node and edge tests, `withTesting()`. `KoogClock` virtual time (1.0.0). | Good basis for deterministic agent tests |
| Structured output | **Verified full** | `executeStructured` and JSON-schema generators per provider, with fixes for sealed types and nullable lists | – |
| Security features | **Partial** | Content-moderation nodes (OpenAI, Bedrock, Mistral, Ollama). API key masking in Spring logs (1.0.0). **No root `SECURITY.md`** at 1.3.0 (404). **GitHub security-advisories list is empty.** No sandboxing, tool permission model or secret store. | Kira owns its threat model, sandboxing and secret handling. CVE monitoring has to be transitive (Ktor, Netty, Jackson, Exposed, AWS SDK). |
| Extension points | **Verified full** | `AIAgentFeature` and pipeline interceptors, `PersistenceStorageProvider`, `ChatHistoryProvider`, `LLMClient` / `PromptExecutor`, `KoogHttpClient.Factory`, `SpanAdapter`, custom nodes, subgraphs and strategies, `ToolDescriptor` schema, and the Agent Skills catalogue (1.2.0). | Most Kira needs can be met in Kira-owned code without forking (§5) |

## 4. Durability, product policy and client compatibility are separate questions

1. **Framework feature (Koog):** in-process graph execution with node-level checkpoints. A run that resumes picks up after the last persisted node.
2. **Production durability (not Koog):** surviving deploys and crashes with guaranteed progress, timers ("remind me tomorrow"), retries with backoff, leasing so that two workers never run one job, at-most-once or idempotent side effects, and long waits for approvals. Kira needs these for delegated jobs and automation. Koog provides none of them. They belong to the backend job layer (stack.md §6). Koog checkpoints can be stored inside that layer's transaction, but #2051 and the silent dropping of non-serializable data have to be handled.
3. **Product-owned policy:** approval rules, permission grants, memory scope and retention, data-residency and provider-routing consent (Astra), and notification policy. Koog has hooks for these but must not be their source of truth.
4. **Client runtime compatibility:** whether Koog runs inside an iOS or Android app under OS background limits, R8, app size and battery constraints (Neon). The declared targets exist. Runtime behaviour on those targets has not been checked.

## 5. Escalation ladder: adapter → companion → upstream → fork

| Level | When | Kira cost | Example |
| --- | --- | --- | --- |
| 0. Configuration | A stable API covers the need | None | Model routing, OTel exporter |
| 1. Adapter in Kira code | An extension interface exists | Kira-owned code plus contract tests run on every Koog bump | `PersistenceStorageProvider` over SQLDelight, MCP OAuth-aware `HttpClient`, approval decorator, redacting `SpanAdapter`, `ChatHistoryProvider` on device |
| 2. Companion library or module | The gap is wide but separate from Koog internals | A separate Kira module with its own versioning | Kira "durable job runner" that wraps Koog runs in a workflow engine. iOS on-device `LLMClient` over Apple Foundation Models through Swift interop. |
| 3. Upstream contribution | A bug or missing hook in Koog | Review latency. Apache-2.0 contributions are covered by JetBrains' CLA or contribution rules (*unverified: CONTRIBUTING.md terms*). | Fix #2051, an interceptor veto API, MCP elicitation mapping |
| 4. Conditional fork | Only if a blocking defect lacks an upstream fix within an agreed SLA **and** levels 1–3 cannot work around it | High, see below | Patch to `agents-core` concurrency or persistence internals |

### 5.1 Conditional fork assessment (documented, currently **rejected**)

- **Fork surface.** Keep it minimal: `agents-core` (151 + 38 + 22 files), `agents-features-snapshot`, and possibly `agents-mcp`. Publish under a Kira group ID such as `kira.koog:*`, rebasing every Koog minor (at most monthly per the policy).
- **Test matrix to keep a fork honest:** JVM 17 and 21 on macOS, Linux and Windows. Android API 23, 26, 31 and latest, with and without R8. iOS arm64 device and arm64 simulator. Run Koog's own `jvmTest` and `commonTest`, ABI validation (`checkLegacyAbi`), and Kira's contract tests for persistence, MCP, streaming and tool approval.
- **License and notice duties (Apache-2.0 §4).** Keep `LICENSE.txt` and `license/NOTICE.txt` (present at the 1.3.0 root), mark modified files prominently, and carry NOTICE attributions into distributed apps, including the in-app open-source notices screen on mobile. Bundled dependency notices (Ktor, kotlinx, OTel) apply whether or not Kira forks.
- **Update and CVE model.** Koog has no `SECURITY.md` and no advisories, so Kira must monitor transitive CVEs (Ktor, Netty 4.2.9, Jackson 2.21.3, Exposed, AWS SDK, OkHttp) itself with an SCA tool in CI. A fork additionally moves the job of backporting Koog's own fixes onto Kira.
- **Ongoing cost estimate (rough, unvalidated).** Without a fork, expect about 0.5–1 engineer-day per Koog minor for the bump and contract tests. With a fork, add about 2–5 days per minor for rebase and matrix, plus security triage. The fork is warranted only for a production-blocking defect with no workaround.

## 6. Security notes for later threat modelling

- OTel GenAI conventions place prompts and outputs in span attributes. Kira must apply redaction and opt-out before export, especially for memory and personal data.
- Tool-call arguments come from the LLM. Every device-action tool needs Kira-side authorization checks before it executes, whatever Koog's validation does.
- MCP over Streamable HTTP with caller-managed auth: Kira's connector layer holds the tokens. Koog must never log headers. Sanitizing the `HttpClient` logging plugin needs verification.
- `CliAIAgent` (1.1.1) launches local CLI agents. It must be disabled outside the desktop or companion trust boundary.
- Checkpoints contain full message history and storage. Encrypt them at rest, and give them the same retention and deletion rules as conversation data.

## 7. Candidate position

**Candidate (conditional):** use Koog 1.3.x **stable** modules as the in-process agent runtime for a Kotlin codebase shared across the backend (JVM) and the clients (Android, iOS through KMP, desktop through the JVM). Wrap the beta MCP module behind a Kira `ToolSource` interface, and run durable jobs on a separate workflow or job layer.

Conditions that would reverse this:
- the iOS runtime experiment fails its budget (§8);
- #2051-class persistence defects persist and block the job design;
- or the product decides on a TypeScript or Python-first backend (agent-frameworks.md, stack.md).

**Runner-up in the Kotlin ecosystem:** Google ADK for Kotlin 1.6.0 (JVM and Android, no iOS), compared in agent-frameworks.md.

## 8. Experiments required before acceptance (pre-implementation proof gates)

| ID | Experiment | Pass criterion (proposal) | Disconfirming result |
| --- | --- | --- | --- |
| EXP-K1 | Minimal KMP iOS app (Compose MP) with `agents-core` plus the OpenAI/Anthropic client over Ktor Darwin: streaming chat with one tool | Builds with the pinned Kotlin; added app size under ~15 MB (proposal); first token latency within 10% of a plain Ktor call | Link or runtime failures, or large size or memory overhead |
| EXP-K2 | Android release build with R8, API 23/26/31/latest, using reflection-based tools | No crash. Keep rules documented. | Repeats #1068 or #2185 |
| EXP-K3 | JVM backend: `Persistence` plus Postgres provider, kill -9 in the middle of a run, then resume. Repeat with a `parallel` node. | Resumes after the last node. Parallel either works or is clearly excluded. | Corrupted or duplicate checkpoint (#2051) |
| EXP-K4 | MCP Streamable HTTP to an OAuth-protected server with a Kira-supplied token client, on JVM and iOS | Tools listed and called. Token refresh handled outside Koog. | Transport cannot carry auth or lacks a reconnection path |
| EXP-K5 | Interceptor veto test: can `interceptToolCallStarting` deny or rewrite a call? | Documented behaviour, otherwise a decorator design | – |
| EXP-K6 | Version-alignment test: Koog 1.3.0 alongside Kotlin 2.4.x and Ktor 3.6.x in one Gradle build | Compiles and tests pass | Forced to pin older Kotlin or Ktor for the whole app |

## 9. Open gaps

- No runtime evidence on any target, because nothing was built or run.
- No public performance benchmarks for Koog (latency overhead, memory, iOS size). A benchmark gap, not negative evidence.
- Can interceptors veto calls? (EXP-K5)
- MCP OAuth support in kotlin-sdk versions after 0.11.1, and when Koog will upgrade.
- JetBrains' commercial support or LTS offering for Koog was not found or verified.
- Whether `docs.koog.ai` serves `develop` or the latest release could not be determined from the page.

## 10. Stage C corrections and pinned references (2026-11-23)

**What changed.** After [Astra's review](../planning/reviews/astra.md) and the [Opus Stage C review](../planning/reviews/opus.md), §7's candidate position no longer holds as written. Koog is **not** the Kira runtime. It is an optional inference adapter that uses only stable prompt-executor clients built with Kira's egress-broker HTTP client. The Kira journal replaces Koog `Persistence` entirely, and there is no fork. See [ADR-003](../decisions/foundations.md#adr-003-agent-runtime-adapters-koog-optional-no-fork). §4 point 2, "Koog checkpoints can be stored inside that layer's transaction", is withdrawn.

**#2051, verified at the pinned tag.** The defect is present in the 1.3.0 source, not only in the issue text.

- Auto-persistence allocates `version = getLatestCheckpoint(runId)?.version + 1` as a non-atomic read-then-write ([Persistence.kt L151–159](https://github.com/JetBrains/koog/blob/1.3.0/agents/agents-features/agents-features-snapshot/src/commonMain/kotlin/ai/koog/agents/snapshot/feature/Persistence.kt#L151-L159)).
- Parallel branches run in forked contexts ([AIAgentSubgraphBuilder.kt L466](https://github.com/JetBrains/koog/blob/1.3.0/agents/agents-core/src/commonMain/kotlin/ai/koog/agents/core/dsl/builder/AIAgentSubgraphBuilder.kt#L466)). Branch rollback explicitly throws "Checkpoints are not supported in parallel execution" ([L469–473](https://github.com/JetBrains/koog/blob/1.3.0/agents/agents-core/src/commonMain/kotlin/ai/koog/agents/core/dsl/builder/AIAgentSubgraphBuilder.kt#L469-L473)).
- Restore fails for paths missing from `nodesMap` ([AIAgentGraphStrategy.kt L213](https://github.com/JetBrains/koog/blob/1.3.0/agents/agents-core/src/commonMain/kotlin/ai/koog/agents/core/agent/entity/AIAgentGraphStrategy.kt#L213)).
- Issue state on 2026-11-23: open, labelled bug, no assignee, no linked PR, last comment 2026-06-09. The deterministic fake-provider repro was on `develop` at `6a35c2d`, not at 1.3.0.

**Pinned references (clickable).**

| Item | Link |
| --- | --- |
| Release 1.3.0 and tag tree | [release](https://github.com/JetBrains/koog/releases/tag/1.3.0), [tree](https://github.com/JetBrains/koog/tree/1.3.0), [tag commit 3acc88c](https://github.com/JetBrains/koog/commit/3acc88cf8ce70b87d8afbd3cf184844a50aa504e) |
| Toolchain pins | [libs.versions.toml](https://github.com/JetBrains/koog/blob/1.3.0/gradle/libs.versions.toml), [convention plugins](https://github.com/JetBrains/koog/tree/1.3.0/convention-plugin-ai) |
| Stability policy | [module-versioning.md](https://github.com/JetBrains/koog/blob/1.3.0/docs/docs/module-versioning.md) |
| Docs at the tag | [llm-providers](https://github.com/JetBrains/koog/blob/1.3.0/docs/docs/llm-providers.md), [parallel nodes](https://github.com/JetBrains/koog/blob/1.3.0/docs/docs/parallel-node-execution.md), [MCP](https://github.com/JetBrains/koog/blob/1.3.0/docs/docs/model-context-protocol.md), [rendered site](https://docs.koog.ai/) |
| MCP module | [agents-mcp at 1.3.0](https://github.com/JetBrains/koog/tree/1.3.0/agents/agents-mcp) |
| License | [LICENSE.txt at 1.3.0](https://github.com/JetBrains/koog/blob/1.3.0/LICENSE.txt) (Apache-2.0). `SECURITY.md` at the tag returns 404. |
| Issues | [#2051](https://github.com/JetBrains/koog/issues/2051), [#1068](https://github.com/JetBrains/koog/issues/1068), [#2185](https://github.com/JetBrains/koog/issues/2185), [#2236](https://github.com/JetBrains/koog/issues/2236), [#2153](https://github.com/JetBrains/koog/issues/2153), [#2102](https://github.com/JetBrains/koog/issues/2102), [#2066](https://github.com/JetBrains/koog/issues/2066) |
| Maven | [koog-agents](https://repo1.maven.org/maven2/ai/koog/koog-agents/) (release 1.3.0, lastUpdated 2026-09-23), [agents-mcp](https://repo1.maven.org/maven2/ai/koog/agents-mcp/) (1.3.0-beta) |
| Product page (marketing only) | [jetbrains.com/koog](https://www.jetbrains.com/koog/) |

`releases/latest` still redirected to 1.3.0 on 2026-11-23. MCP kotlin-sdk is now 0.16.0, and its [LICENSE](https://github.com/modelcontextprotocol/kotlin-sdk/blob/main/LICENSE) describes a transition from MIT to Apache-2.0 with mixed provenance. That closes the earlier "NOASSERTION" gap as a license-review item for Neon's connector ADR.

**EXP disposition.**

| Experiment | New status | Proof task |
| --- | --- | --- |
| EXP-K1 | Becomes the Koog-versus-direct comparison | T-P0-RT-01 |
| EXP-K2 and EXP-K6 | Unchanged | T-P0-RT-03 |
| EXP-K3 | A regression record only | T-P0-RT-02 |
| EXP-K4 | Moves to Neon's connector work, because Koog MCP is not on the baseline path | – |
| EXP-K5 | Moot, because tools are Kira proxies into the effect broker | – |
