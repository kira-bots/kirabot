# Agent framework comparison

Owner: Opus 5.5 (High). Status: Phase A/B research draft, not a decision. Planning date: 2026-11-23 (Africa/Cairo). All sources were accessed on 2026-11-23 over public HTTP. No code was run and no account was used. Koog details are in [koog.md](koog.md).

**Evidence limits.** The unauthenticated GitHub API hit its rate limit (60 requests per hour) partway through, so for most projects the release data comes from the package registries (PyPI, npm, Maven Central, NuGet) instead of GitHub releases. `github.com/microsoft/agent-framework` returned **404** to both the API and raw README requests, although PyPI metadata still points there. The packages are live (PyPI `agent-framework` 1.26.0, NuGet `Microsoft.Agents.AI` 1.28.0) and Learn docs are live. Possible causes are a rename, a move, or a transient error. **Resolution:** re-check before Gate C.

## 1. Present status (versions, maintenance, licence)

| Framework | Languages / latest observed | Released | Licence | Status and migration signal |
| --- | --- | --- | --- | --- |
| **Koog** | Kotlin/Java, KMP. `koog-agents` 1.3.0 | 2026-09-24 | Apache-2.0 | 1.0 stable since 2026-05. Stable/beta module split. MCP and A2A are beta. |
| **LangGraph** | Python `langgraph` 1.2.24. JS `@langchain/langgraph` 1.7.5 | 2026-11-20 / 2026-11-17 | MIT | "Production/Stable" classifier. `langgraph-checkpoint-postgres` 3.2.1. Deployment ("Agent Server") is a LangChain product. *Unverified:* current pricing and licence for self-hosting the server. |
| **LangChain** | Python `langchain` 1.5.2, `langchain-core` 1.8.4. JS `langchain` 1.6.7 | 2026-11 | MIT | 1.x line. The agent runtime is LangGraph underneath. |
| **Microsoft Agent Framework (MAF)** | Python `agent-framework` 1.26.0. .NET `Microsoft.Agents.AI` 1.28.0. Go in public preview (`agent-framework-go`) | 2026-11-12 | MIT (PyPI classifier) | Successor to both Semantic Kernel and AutoGen. The SK README says "Semantic Kernel is now Microsoft Agent Framework… 1.0… long-term support" and links an SK migration guide. The Go preview lacks declarative agents, CodeAct and functional workflows. |
| **Semantic Kernel** | Python 1.47.0. .NET 1.82.0 | 2026-11 | MIT | Maintained, but positioned as superseded by MAF. New projects should not choose it. |
| **AutoGen** | `autogen-agentchat` 0.7.5 | 2025-09-30 | MIT code (the repo shows CC-BY-4.0 for docs) | **Archived.** The README says "no bug fixes, security fixes, new features, or support… advise against production use." Ruled out. |
| **CrewAI** | Python `crewai` 1.15.44 | 2026-11-19 | MIT | Very frequent releases. Python 3.10–3.13. Crews plus Flows. A commercial platform is separate (*not evaluated*). |
| **OpenAI Agents SDK** | Python `openai-agents` 0.25.0. JS `@openai/agents` 0.22.0 | 2026-11-18 / 2026-11-12 | MIT | Still 0.x, so semver does not guarantee stability. Provider-agnostic through a model interface. Realtime and voice agents included. |
| **Google ADK** | Python `google-adk` 2.15.0. TS `@google/adk` 2.5.0. Java `com.google.adk:google-adk` 1.15.0. **Kotlin `google-adk-kotlin-core` 1.6.0**. Go | 2026-11 | Apache-2.0 | Docs moved to `adk.dev` (redirects from `google.github.io/adk-docs`). Kotlin artifacts cover **JVM and Android** (core, LiteRT-LM, ML Kit, Firebase AI Logic on Android). **No iOS.** |
| **PydanticAI** | Python `pydantic-ai` 2.71.0 | 2026-11-19 | MIT | 2.x, stable classifier. Broad support for durable engines (§3). |
| Mastra | TS `@mastra/core` 1.85.0 | 2026-11 | Apache-2.0 for core. The repo LICENSE carves out `ee/` directories under a separate licence. | Fast-moving TypeScript. Check the licence per package. |
| Vercel AI SDK | TS `ai` 7.0.179 | 2026-11 | Apache-2.0 | Model and stream layer plus agent loop. Strong UI streaming. Not durable on its own. |
| LangChain4j | Java `langchain4j` 1.24.0 | 2026-11-18 | Apache-2.0 | JVM-only. No mobile story. |
| Spring AI | `spring-ai-model` 2.1.0 | 2026-11-19 | Apache-2.0 (*from memory, repo check was rate-limited*) | JVM server only. Koog has starters for it. |
| Embabel | `embabel-agent-api` 1.5.4 | 2026-10-28 | Apache-2.0 | JVM/Spring, GOAP-style planning. Small community. |
| LiveKit Agents / Pipecat | `livekit-agents` 1.8.13 (Apache-2.0). `pipecat-ai` 1.16.0 (BSD-2) | 2026-11 | as listed | Voice and realtime pipelines in Python and JS. Complementary to any agent framework. Handed to Neon. |

## 2. Capability comparison (documentation-verified items marked ✔︎)

| Dimension | Koog | LangGraph | MAF | OpenAI Agents SDK | Google ADK | PydanticAI | CrewAI |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Runs **inside** Android/iOS apps | ✔︎ declared Android+iOS (KMP); runtime untested | ✘ (Python/JS server) | ✘ (.NET MAUI path *unverified*) | ✘ (JS in RN *unverified*) | Android ✔︎ (Kotlin 1.6.0), iOS ✘ | ✘ | ✘ |
| Desktop | JVM | Python/JS sidecar | .NET/Python | Python/JS sidecar | JVM/Python/Go/TS | Python sidecar | Python sidecar |
| Orchestration model | Graph, functional, planner (GOAP), subgraphs ✔︎ | Graph (Pregel super-steps), functional API ✔︎ | Agents plus graph and functional workflows, "Harness Agent" ✔︎ | Agent loop, handoffs, agents-as-tools ✔︎ | LLM, sequential, parallel and loop agents, workflows ✔︎ | Agent loop, graphs, multi-agent | Crews (roles) plus Flows ✔︎ |
| Checkpoint / resume | Node checkpoints, in-mem/file/JDBC ✔︎ | Checkpointers (InMemory, SQLite, Postgres), threads, time travel ✔︎ | `CheckpointManager` at superstep end, entry checkpoints since Py 1.13.0 ✔︎ | `RunState` resume, sessions (SQLAlchemy, SQLite, Redis, Mongo, Dapr, Encrypted) ✔︎ | `ResumabilityConfig` (Py ≥1.16, Kotlin ≥0.1.0). Custom agents need code. ✔︎ | `StepPersistence` (harness) ✔︎ | `@persist` with SQLite by default ✔︎ |
| Durable-engine integration | None (custom) | Agent Server manages it. *Temporal integration unverified* | Durable Task / Azure Functions (*not re-verified this round*) | "Durable execution integrations" page exists. Engines not enumerated in our extract. | *Unverified* | ✔︎ Temporal, DBOS, Prefect, Restate, AWS Lambda, Absurd, pgtask, Azure Durable Task, Airflow | *Unverified* |
| Human-in-the-loop | AskUser, interceptors (veto unverified) | `interrupt` plus checkpointer ✔︎ | Request/response events in workflows ✔︎ | Approvals, HITL docs ✔︎ | Confirmations, long-running functions ✔︎ | Deferred tools (*not re-verified*) | Human input in flows |
| MCP | Client (Streamable HTTP, SSE, stdio-JVM), server-JVM, **beta**, no OAuth | via `langchain-mcp-adapters` (*not re-verified*) | MCP clients ✔︎ | MCP servers and manager ✔︎ | MCP tools ✔︎ | ✔︎ (*not re-verified*) | ✔︎ (*not re-verified*) |
| A2A | Beta client and server | *Unverified* | ✔︎ (SK README: "interoperability via A2A and MCP") | *Unverified* | ✔︎ A2A extension, Kotlin quickstart | *Unverified* | *Unverified* |
| Realtime voice | ✘ | ✘ | *Unverified* | ✔︎ realtime agents (server WebSocket, SIP; Python SDK has no browser WebRTC) | ✔︎ "Live and Voice Agents" section | ✘ | ✘ |
| Providers | OpenAI, Anthropic, Google (β), Bedrock, Ollama, OpenRouter, Mistral (β), DeepSeek (β), DashScope (β), LiteRT | Very broad through LangChain integrations | Foundry, Azure OpenAI, OpenAI, Anthropic, Ollama and more ✔︎ | OpenAI first. Others through the model interface or LiteLLM (*not re-verified*) | Gemini first, plus OpenAI, Ollama, vLLM, LiteLLM, LiteRT-LM, Apigee gateway ✔︎ (docs nav). Kotlin: Anthropic and Spring are JVM-only. | Very broad ✔︎ (*not re-verified*) | Broad through LiteLLM (*not re-verified*) |
| Observability | OTel GenAI, Langfuse, Weave, Datadog ✔︎ | LangSmith first. OTel *unverified* | OTel ✔︎ (*not re-verified*) | Built-in tracing (OpenAI dashboard), custom processors ✔︎ | Observability section, BigQuery plugin (Kotlin) | Logfire/OTel | Own telemetry |

## 3. Durability: what each framework actually provides

**Checkpointing** saves state so a run can resume. **Durable execution** journals each step and replays it after a crash, with retries, timers and worker failover. Kira's delegated jobs, reminders and approvals that wait for days need **durable execution or an equivalent job design**, whichever framework is chosen.

- Durable engines are integrated as first-class options only by **PydanticAI**. The others offer checkpoint and resume, and leave the job system to the application or to their vendor's hosted runtime: LangGraph Agent Server, MAF on Azure, ADK on Cloud Run or Agent Engine (*the last unverified*).
- Kotlin can use Temporal Java SDK 1.41.1, Restate Kotlin SDK 2.11.0 or DBOS Transact Java 1.3.0 directly (Maven Central). Koog has no adapter for any of them, so Kira would wrap a Koog run, or each LLM and tool step, as an activity or step itself (koog.md §5, level 2).

## 4. Weighted matrix (judgement grounded in Kira needs)

Scores run from 1 (poor) to 5 (strong). The weights reflect Kira's stated scope: cross-platform clients, live voice, delegated durable jobs, permissioned device actions and many providers. The **weights are proposals for Sol's challenge in Gate C**, and scores are evidence-informed judgement, not measurement.

| Criterion | Weight | Koog | LangGraph (Py/JS) | MAF (.NET/Py) | OpenAI Agents (Py/JS) | ADK (Kotlin+Py) | PydanticAI | CrewAI |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| On-device / mobile runtime fit | 20 | 4 | 1 | 1 | 2 | 3 | 1 | 1 |
| Shared code with backend | 10 | 5 | 3 (JS) | 3 | 3 (JS) | 4 | 2 | 1 |
| Resumability and durability path | 15 | 3 | 4 | 4 | 3 | 3 | 5 | 2 |
| Provider breadth and routing | 10 | 4 | 5 | 4 | 3 | 4 | 5 | 4 |
| MCP / A2A maturity | 10 | 2 (beta) | 4 | 4 | 4 | 4 | 4 | 3 |
| Realtime voice fit | 5 | 1 | 1 | 2 | 4 | 4 | 1 | 1 |
| Maintenance and API stability | 10 | 4 | 4 | 4 | 3 (0.x) | 4 | 4 | 3 |
| Security and extension points | 10 | 4 | 4 | 4 | 3 | 3 | 4 | 2 |
| Observability and testing | 5 | 5 | 4 | 4 | 4 | 4 | 4 | 3 |
| Licence and vendor neutrality | 5 | 5 | 4 | 3 (Azure lean) | 4 | 3 (Gemini lean) | 5 | 4 |
| **Weighted total (/500)** | 100 | **370** | 325 | 315 | 305 | **350** | 335 | 220 |

Totals are Σ weight × score. For example, Koog = 80+50+45+40+20+5+40+40+25+25 = 370, and ADK = 60+40+45+40+40+20+40+30+20+15 = 350.

**Sensitivity check.** The ranking depends on the mobile-runtime weight. Suppose on-device agents are not required, because every client is thin and agents run only on the server. Drop that weight from 20 to 5 and raise durability from 15 to 30. The totals become PydanticAI 395, LangGraph 370, MAF 360, Koog 355, ADK 350 and OpenAI Agents 320. **The leader flips to a Python server framework.** The Gate C question for Astra and Neon is therefore whether Kira needs agent execution on the device (for offline use, privacy or local tools), or only device-side tool execution invoked from a server agent.

## 5. Conditional recommendation

- **If an on-device or offline agent is a requirement:** Koog (stable modules) for the shared Kotlin runtime. **Runner-up: Google ADK Kotlin** (Android and JVM, with stronger voice and A2A signals but no iOS). The iOS gap is the main disconfirming factor for ADK, and Koog's beta MCP plus untested iOS runtime are the main risks for Koog.
- **If agents are server-only (thin clients):** PydanticAI or LangGraph on a Python backend, with a durable engine. Kotlin and KMP remain the client choice. This hybrid is architecture H2 in stack.md.
- **Never:** AutoGen (archived). Semantic Kernel for a new build (superseded).

**Experiment criteria (disconfirmers).** EXP-K1 to EXP-K6 in koog.md, plus:

- **EXP-F1:** the same three-tool agent with a 24-hour approval wait on Koog wrapped in Temporal or DBOS (Kotlin), compared with PydanticAI plus Temporal. Measure lines of glue code, crash-resume correctness and test time.
- **EXP-F2:** ADK Kotlin on Android with LiteRT-LM compared with Koog LiteRT. Measure parity and binary size.

**Reversal cost.** The cost stays low if Kira keeps framework types out of its domain model: own `AgentRun`, `ToolCall`, `Approval` and `MemoryRecord` types, with framework adapters at the edge. Switching the server runtime then costs roughly one agent-adapter rewrite. Switching *client* language (KMP to Flutter or React Native) is the expensive reversal (stack.md).

## 6. Reuse candidates and ownership

| Need | Reuse candidate | Build / own | Reason |
| --- | --- | --- | --- |
| LLM client and streaming | Koog clients / provider SDKs | Kira provider registry (Astra) | Pricing, capabilities and consent are product policy |
| Agent loop and graphs | Koog / ADK | Thin Kira orchestration contracts | Avoid framework lock-in in the domain |
| Durable jobs | Temporal / DBOS / Restate / Postgres queue | Kira job model | Approvals and timers are product semantics |
| MCP client | Koog `agents-mcp` or kotlin-sdk directly | Kira OAuth, token vault and connector registry (Neon) | Auth is unsupported upstream |
| Voice | LiveKit / Pipecat / provider realtime APIs | Kira session policy | Framework-independent (Neon) |
| Memory | pgvector / on-device SQLite with vector extension | Kira memory scopes and deletion | Privacy and retention are product-owned |

## 7. Benchmark gap

None of these frameworks publishes a comparable benchmark of runtime overhead, memory use or mobile footprint that we could find. Performance claims on vendor pages ("fault-tolerant", "enterprise-grade") are not evidence. Kira has to measure for itself (EXP-K1, EXP-F1).

## 8. Stage C corrections and references (2026-11-23)

**Arithmetic re-verified by script.**

- Both scenarios: every weight column sums to 100.
- Baseline totals: Koog 370, ADK 350, PydanticAI 335, LangGraph 325, MAF 315, OpenAI Agents 305, CrewAI 220.
- Sensitivity (on-device 20→5, durability 15→30): PydanticAI 395, LangGraph 370, MAF 360, Koog 355, ADK 350, OpenAI Agents 320, CrewAI 235. Astra's corrected figures agree.
- No table contains a 350 total for "A3". A3 is a stack architecture scored at 340 in [stack.md](stack.md). The 350 figure is ADK's here.

**Interpretation changed.** Standalone local operation is a **pass/fail requirement** ([Astra review](../planning/reviews/astra.md)). Server-only frameworks (PydanticAI, LangGraph, MAF, CrewAI) are therefore ineligible for the client path whatever their score. The weighted totals are kept as historical judgement only. A Kira-owned direct adapter is added as a first-class candidate, and it is the P1 default unless the Koog adapter passes T-P0-RT-01 ([ADR-003](../decisions/foundations.md#adr-003-agent-runtime-adapters-koog-optional-no-fork)).

**Maintenance status, stated precisely (checked 2026-11-23).**

- **Microsoft Agent Framework.**
  - [`github.com/microsoft/agent-framework`](https://github.com/microsoft/agent-framework) and its `/releases` page still return **404** to unauthenticated requests. Nothing public says whether the repo is private, renamed or removed.
  - [`aka.ms/agent-framework`](https://aka.ms/agent-framework) redirects to [Learn](https://learn.microsoft.com/en-us/agent-framework/overview/), which is live.
  - [PyPI `agent-framework`](https://pypi.org/project/agent-framework/) 1.26.0 was uploaded 2026-11-12, and `agent-framework-core` 1.26.0 carries "Development Status :: 5 - Production/Stable" and MIT classifiers. Its project URLs still point at the 404 repo.
  - [NuGet `Microsoft.Agents.AI`](https://www.nuget.org/packages/Microsoft.Agents.AI) is at 1.28.0.
- **Semantic Kernel.**
  - The [README](https://github.com/microsoft/semantic-kernel) says "Semantic Kernel is now Microsoft Agent Framework… version 1.0… commitment to long-term support" and links a [migration guide](https://learn.microsoft.com/en-us/agent-framework/migration-guide/from-semantic-kernel).
  - SK is still being released: [PyPI 1.47.0](https://pypi.org/project/semantic-kernel/) on 2026-11-05, and NuGet `Microsoft.SemanticKernel` 1.82.0.
  - Status: maintained, superseded.
- **AutoGen.**
  - The [repo](https://github.com/microsoft/autogen) was archived by its owner on 2026-11-20 and is read-only.
  - The README contradicts itself: it says "no longer maintained" and also "maintenance mode, contributions limited to bug fixes, security patches". The archive flag settles it.
  - The last [PyPI `autogen-agentchat`](https://pypi.org/project/autogen-agentchat/) release is 0.7.5 (2025-09-30). There is a [migration guide](https://learn.microsoft.com/en-us/agent-framework/migration-guide/from-autogen/).

**Comparative references (clickable).**

| Framework | References |
| --- | --- |
| LangGraph | [PyPI](https://pypi.org/project/langgraph/), [npm @langchain/langgraph](https://registry.npmjs.org/@langchain/langgraph/latest) (1.7.5 confirmed), [persistence docs](https://docs.langchain.com/oss/python/langgraph/persistence) |
| PydanticAI | [PyPI](https://pypi.org/project/pydantic-ai/), [durable execution](https://ai.pydantic.dev/durable_execution/overview/) |
| OpenAI Agents | [PyPI](https://pypi.org/project/openai-agents/), [npm @openai/agents](https://registry.npmjs.org/@openai/agents/latest), [docs](https://openai.github.io/openai-agents-python/) |
| Google ADK | [PyPI google-adk](https://pypi.org/project/google-adk/), [Kotlin core on Maven](https://repo1.maven.org/maven2/com/google/adk/google-adk-kotlin-core/), [adk-kotlin repo](https://github.com/google/adk-kotlin), [adk.dev](https://adk.dev/) |
| CrewAI | [PyPI](https://pypi.org/project/crewai/), [flows](https://docs.crewai.com/concepts/flows) |
| Mastra | [npm @mastra/core](https://registry.npmjs.org/@mastra/core/latest) |
| MAF, SK, AutoGen | As linked above |

`npmjs.com` package pages return 403 to scripted requests, so the registry JSON endpoints are cited instead.
