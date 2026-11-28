# Original master plan assessment (deliverable A)

Author: Opus 5.5 (High), sole owner of the production-planning mission. Date: 2026-11-28 (Africa/Cairo). Status: **accepted planning input**. It drives the decisions in [ADR-010 to ADR-021](../decisions/production-phasing.md). Nothing here has been built or measured.

Scope reviewed: all 54 Markdown files under `docs/` as of 2026-11-28 (the directive refers to a 53-document set; the 2026-11-23 audit counted 53) and `CLAUDE.md`. That covers 30 requirements, ADR-001 to ADR-009, the specifications, the 101-task graph with 240 hard edges, the 110 acceptance IDs, nine research reports, five reviews and three handoffs. External evidence was refreshed on 2026-11-28 against the upstream sources cited in [§10](#10-explicit-decisions-backed-by-evidence).

## 1. What the original plan is

The original plan describes a user-owned assistant platform. Its core rule is **one authority per project**: an encrypted SQLite journal owns jobs, approvals and effects. A Kira-owned run loop sends every external write through an effect broker using canonical, single-use approvals. A single egress broker sends every byte. Local inference through `llama.cpp` runs on phones and is the pass/fail gate for the whole product (AT-PLACE-01). An optional host, `kirad`, takes over projects through an explicit transfer protocol with lineages, epochs, relinquish records, presence-key signatures and dispatch permits.

The plan is rigorous, and its correctness reasoning is often very good. It was written to answer a different question from the one now asked. It optimized for **provable safety across a multi-node, multi-authority topology**. The new directive optimizes for **a smaller, production-grade daily assistant released first, with expansion that needs no rewrite**.

## 2. Existing architecture evaluation

| Area | Original decision | Fit with the production-first direction | Verdict |
| --- | --- | --- | --- |
| Client stack | KMP core and Compose Multiplatform UI with native escape hatches ([ADR-002](../decisions/foundations.md#adr-002-client-and-local-engine-split)) | Strong. The user's own NativeCmpKit targets exactly this stack. Kotlin 2.4.21 and CMP 1.12.2 are stable on Android, iOS and desktop. | **Keep** |
| Local inference on phones | `llama.cpp` in-process as the primary engine. The standalone pass/fail gate needs an offline generated answer on a phone. | Poor fit for R1. Cinterop/JNI for SQLCipher and `llama.cpp`, an asset catalog, tiers and thermal probes are the costliest P0 lane. The Phase 1 brief centers on the user's own providers and their quality. | **Defer to R4**. In R1, "local models" means OpenAI-compatible local servers (Ollama, LM Studio, `llama.cpp` server). [ADR-012](../decisions/production-phasing.md#adr-012-in-process-local-inference-moves-to-r4) |
| Project authority | One authority per project. Explicit transfer, lineage/epoch fencing, restore quarantine ([ADR-001](../decisions/foundations.md#adr-001-placement-and-project-authority)). | The single-writer invariant is right and cheap to keep. The transfer, supersede, presence-signature and dispatch-permit machinery is only needed when a second node exists, and R1 has none. | **Keep the invariant and its schema fields. Defer the protocol** to R2. [ADR-011](../decisions/production-phasing.md#adr-011-r1-topology-standalone-devices-with-direct-t3-connections) |
| Storage layout | One encrypted journal file per project plus a node journal. No transaction spans two files ([node state](../architecture/node-state-and-recovery.md)). | Per-file isolation makes cross-space search, personal memory and a single migration path awkward, and those are central to the new brief. | **Revise**: one encrypted store per device, with a `space_id` scope on every row and per-space export. [ADR-014](../decisions/production-phasing.md#adr-014-one-encrypted-store-per-device-with-scoped-rows) |
| Durability | `synchronous=FULL` on authoritative transitions. Event log and state in one transaction. Outbox ([ADR-004](../decisions/foundations.md#adr-004-data-durable-jobs-and-sync)). | Correct, and it directly serves "never lose or duplicate messages". Cheap on modern flash. | **Keep** |
| Agent runtime | Kira-owned run loop. Koog optional and excluded from durable checkpoints ([ADR-003](../decisions/foundations.md#adr-003-agent-runtime-adapters-koog-optional-no-fork)). | Correct. Koog 1.3.0 is still the latest release; its checkpoint issue #2051 and beta MCP modules are unchanged. | **Keep. R1 uses no Koog dependency at all.** [ADR-013](../decisions/production-phasing.md#adr-013-kira-orchestrator-with-tiered-routing) |
| Approvals | Canonical effect object (JCS + SHA-256), single use, consumed at `dispatch_started`. Signed by `K_presence` for consequential classes ([ADR-005](../decisions/foundations.md#adr-005-trust-permissions-and-policy)). | The canonical object and single-use consumption are essential for T3 sends and MCP writes. Presence signatures only add security when the approving device differs from the dispatching node. | **Keep the CEO and single-use. Defer signatures** to R2 (nullable field kept). |
| Egress broker | One HTTP client with destination policy, SSRF and DNS-rebinding guards, and first-packet proof before WebRTC. | The single-client choke point is valuable for privacy disclosure and tests. The first-packet proof program is R2+ work. | **Keep a simplified broker**: allowlist derived from configured connections, plus SSRF rules. |
| Voice | Deferred to P2. WSS baseline, no SFU, client-side function tools only, two turn commits with `turn_generation` ([ADR-007](../decisions/voice-and-connectors.md#adr-007-voice-and-media-transport-client-custody-and-optional-sfu)). | The timing conflicts: the new brief needs voice messages and live voice in R1. The safety semantics (turn generation, no voice approval of consequential acts, no silent vendor switch) remain right. | **Move into R1 and keep the semantics.** [ADR-016](../decisions/production-phasing.md#adr-016-r1-voice-voice-messages-and-live-native-speech-to-speech) |
| Connectors | Polling-first, effect SPI, Gmail/Calendar/Binance P2, T3 read-only P3 ([ADR-008](../decisions/voice-and-connectors.md#adr-008-connector-deployment-public-ingress-and-mcpacp-boundaries)). | The T3 priority conflicts: the brief makes T3 *control* the main R1 integration. Gmail and Binance are not R1 priorities. | **Revise**: T3 read+control in R1 ([ADR-017](../decisions/production-phasing.md#adr-017-t3-code-is-the-r1-external-agent-integration-read-and-control)). Gmail, Google Calendar and read-only Binance market data stay together in R2 under R-CONNECT-01. |
| MCP | Dual-version adapter. Remote MCP P2, `stdio` only in a P3 companion. | The brief wants usable MCP management in R1. The Kotlin SDK 0.16.0 negotiates up to `2025-11-25`, which is enough for T3 (it offers `2025-06-18`). | **Revise**: remote MCP on all platforms in R1, `stdio` on desktop in R1. [ADR-018](../decisions/production-phasing.md#adr-018-mcp-client-in-r1-official-kotlin-sdk-kira-owned-oauth-and-policy) |
| Memory | Four modes (off, session, selective, persistent). Keyword first. Embeddings optional P2. Explicit-only writes. | This conflicts with "remember useful things without being told" and "retrieve automatically". The provenance and deletion semantics remain excellent. | **Revise**: automatic extraction with provenance, hybrid retrieval in R1, and the deletion semantics kept. [ADR-015](../decisions/production-phasing.md#adr-015-automatic-provenance-first-personal-memory-with-hybrid-retrieval) |
| Providers | Signed static catalog, evidence expiry, SIWC conditional, strict route disclosure ([ADR-006](../decisions/provider-and-context.md)). | Mostly right. The UI burden must shrink: a daily user needs "pick provider, paste key, done", with disclosure on demand. | **Keep, simplified**. [ADR-019](../decisions/production-phasing.md#adr-019-r1-provider-set-and-authentication-methods) |
| Background execution | Phones never promise exact timing. Hosts give SLOs. No remote push in the baseline. | Correct and still true. R1 reminders use OS-scheduled *local notifications*, which fire on time without the app running. Live monitoring is foreground or desktop only. | **Keep and state it plainly in the UI** |
| Sync | No multi-master. Read replicas and run leases in P3. | Correct, but users will expect phone and Mac to share chats. R1 accepts the limitation explicitly. R2 delivers Kira Home with client devices. | **Keep the model. Pull multi-device into R2.** |
| Delivery model | P0 proof → P1 MVP → P2 Core → P3 → P4. Many P0 probes with "remove the tier if it fails". | Conflicts with "every phase is a complete product". P0 probes are internal risk spikes, not releases. | **Replace** with R1–R4 production releases. [ADR-010](../decisions/production-phasing.md#adr-010-production-first-releases-replace-p0p4-as-delivery-units) |

## 3. Strengths and weaknesses

### Strengths worth preserving

1. **Failure-state honesty.** `outcome_unknown`, `charge_state=uncertain`, "never auto-resend", and never translating stream completion into a confirmed effect. These give exactly the "no duplicated messages, no lost chats" property the user wants, applied to external effects.
2. **Single-writer durability.** FULL sync for acknowledged transitions, intent IDs that survive restarts, a transactional outbox.
3. **Approval binding.** Approve the exact canonical payload, not model prose. That is the right defense against prompt-injected T3 or MCP actions.
4. **Taint.** Content from tools, web pages and T3 transcripts is untrusted. A consequential tool proposed in a tainted context escalates to review.
5. **No mandatory central service, user custody of keys.** These are compatible with every R1 requirement.
6. **Evidence discipline.** Dated sources, documented versus verified, and proof gates. This plan keeps it.
7. **T3 research quality.** The 2026-11-23 desk check of T3's outside-agent API (scopes, retry namespace, interrupt semantics) was accurate. This assessment re-verified it against v0.1.13.

### Weaknesses

1. **Proof-first sequencing never reaches a usable product.** The first user-visible release depends on 25 P0 probes, including the costliest (phone `llama.cpp`, Kotlin/Native SQLCipher plus `llama.cpp` interop, presence matrix).
2. **The complexity budget went to the multi-node case.** About 40% of the P1 task cut (SEC-09 presence matrix, DATA-07 node journal and budget slices, lineage/epoch, supersede notices) protects scenarios that cannot occur while one device holds all data.
3. **The intelligence layer is thin.** Memory is explicit-only. Routing, token budgeting, summarization, contradiction handling and proactive help are barely specified.
4. **The product surface is under-specified.** No screen inventory, design system, onboarding flow, conversation management or voice UI specification exists.
5. **No CI/CD design.** Testing strategy lists evidence layers but no pipelines, runners, signing or release automation.
6. **Store/runtime facts aged quickly.** Model names, T3 events (now stable in v0.1.13), OpenAI TTS deprecations (`gpt-4o-mini-tts`, `tts-1*` shut down on 2027-01-06) and GPT-Live (released 2026-11) moved within a week.
7. **Vocabulary density.** CEO, `K_presence`, `DispatchPermit`, TX1–TX7, lineage and epoch are precise but costly for implementers. Phase 1 documents use plain names and link to the original contracts for the formal semantics.

## 4. Technical risks and architectural gaps

| ID | Gap or risk | Impact | Where resolved |
| --- | --- | --- | --- |
| G-01 | No orchestration design: when to answer, use a tool or delegate | Core product value | [Architecture §6](phase-1-architecture.md#6-orchestrator-and-routing), [ADR-013](../decisions/production-phasing.md#adr-013-kira-orchestrator-with-tiered-routing) |
| G-02 | No automatic memory extraction, contradiction or temporal model | Core product value | [Memory plan](memory-and-token-efficiency.md) |
| G-03 | No token budget or context-assembly algorithm | Cost and latency | [Memory plan §6](memory-and-token-efficiency.md#6-context-assembly-and-token-budget) |
| G-04 | T3 *control* was out of scope until P3+ | Main R1 integration missing | [T3 report](t3code-integration.md) |
| G-05 | T3 OAuth redirect must be `https` or loopback (verified in `McpOAuth.ts` at v0.1.13). Mobile custom schemes are refused. | Mobile pairing would fail | [T3 report §5](t3code-integration.md#5-authentication-and-pairing) |
| G-06 | Voice was absent in the first release | Required by the brief | [ADR-016](../decisions/production-phasing.md#adr-016-r1-voice-voice-messages-and-live-native-speech-to-speech) |
| G-07 | No CI, signing or distribution pipeline | Cannot publish | [CI and testing](ci-and-testing.md) |
| G-08 | No UI system or screen specification | Polish requirement | [UI/UX plan](ui-ux-plan.md) |
| G-09 | Phone and desktop data are disjoint without sync | User expectation | Explicit R1 limit, R2 Kira Home ([roadmap](phased-roadmap.md)) |
| G-10 | Play's in-app AI report needs a publisher intake ([ADR-009](../decisions/distribution-and-licensing.md)) | Play listing blocked without it | [Risks K-R07](missing-features-and-risks.md#3-risk-register-phase-1) |
| G-11 | Arabic speech support is undocumented for OpenAI Realtime. Gemini Live lists 99 languages but its Arabic entry needs confirmation. | Bilingual voice promise | Arabic qualification suite in [CI and testing §6](ci-and-testing.md#6-evaluation-suites-quality-not-just-correctness) |
| G-12 | NativeCmpKit is `0.1.0-preview.1`. Its media, notification and maps modules are absent, and navigation is experimental (its own matrix). | UI dependency maturity | [UI plan §3](ui-ux-plan.md#3-nativecmpkit-component-mapping) |
| G-13 | ui-test-actions has no LICENSE file and a release cadence of days (v4.0.0 on 2026-11-28) | CI supply-chain and legal clarity | [CI §4](ci-and-testing.md#4-ui-qualification-with-ui-test-actions) |
| G-14 | Background limits: the phone cannot monitor T3 continuously | Notification timeliness | [Architecture §12](phase-1-architecture.md#12-background-execution-and-offline-behavior) |
| G-15 | SQLCipher plus FTS5 plus vector search on iOS, Android and JVM are three different builds | Data layer | Spike T-R1-DATA-01 |

## 5. Reuse opportunities

| Need | Mature component (checked 2026-11-28) | Use |
| --- | --- | --- |
| Adaptive native-feeling controls, pickers, share, permissions, webview | NativeCmpKit `0.1.0-preview.1` (Apache-2.0, user-maintained, Calf-derived): `kira-ui`, `kira-file-picker`, `kira-io`, `kira-camera-picker`, `kira-share`, `kira-permissions-*`, `kira-webview` | Primary component toolkit |
| MCP client protocol and transports | `io.modelcontextprotocol:kotlin-sdk-client` 0.16.0 (KMP including iOS; negotiates `2025-11-25`, `2025-06-18`, `2025-03-26`, `2024-11-05`) | MCP sessions and tools. Kira adds OAuth and the events extension. |
| HTTP, WebSocket, SSE | Ktor 3.6.2 | All networking behind the egress broker |
| Encrypted SQLite | SQLCipher 4.20.0 (Android, iOS); SQLite3MultipleCiphers 2.7.1 via `sqlite-jdbc-crypt` (desktop JVM) in SQLCipher-compatible mode | Store |
| Typed SQL and migrations | SQLDelight 2.4.1 | Store access, migration verification |
| Vector search | Kotlin brute-force over int8 vectors. `sqlite-vec` 0.1.9 (pre-1.0) is the switch trigger option. | Memory retrieval |
| VAD (local, optional) | Silero VAD v6.3 (MIT) via ONNX Runtime | Local barge-in fallback, R2 cascaded voice |
| On-device STT (optional) | Apple `SpeechAnalyzer` (iOS/macOS 26), Android `SpeechRecognizer` offline packs, whisper.cpp 1.9.6 (desktop) | Offline voice messages |
| Markdown rendering | `multiplatform-markdown-renderer` (Apache-2.0) | Chat bubbles |
| Image loading | Coil 3 (KMP) | Attachments |
| DI and logging | Koin 4.2.2, Kermit | Composition and redacted logs |
| T3 contracts | `@t3tools/contracts` Effect schemas (MIT, private package) | Reference for Kotlin DTOs and fixtures. Never import. |
| T3 test agent | T3's generic ACP provider support | A deterministic fake ACP agent lets a real T3 server run in CI with no paid credentials |
| UI automation in CI | ui-test-actions v4.0.0 (commit `1c0d90de`): semantic selectors on Android, iOS, macOS, Windows and Linux; kill/restart; network profiles; locale; permissions; YAML replay | UI qualification |
| Provider SDKs | `openai-java` 4.114.0, `anthropic-sdk-java` 3.14.0, `java-genai` 2.6.0 are JVM-only | **Not used**: they exclude iOS. Kira keeps Ktor adapters in `commonMain` and uses these SDKs' published wire formats as fixture references. |

## 6. Missing production requirements

The [missing-features assessment](missing-features-and-risks.md) classifies each one. The most consequential are: first-run onboarding with provider validation; encrypted backup and restore (a phone is a single point of loss in R1); schema migration with downgrade protection; memory inspection and correction; conversation export; a diagnostics screen; app lock; Arabic UI with RTL; desktop update notification; store compliance (privacy labels, AI content reporting, encryption export record); a usage and cost view; offline behavior; and a support and limitations page.

## 7. Recommended architectural changes (summary)

1. Replace P0–P4 with production releases R1–R4 ([ADR-010](../decisions/production-phasing.md#adr-010-production-first-releases-replace-p0p4-as-delivery-units)).
2. R1 topology: standalone devices, with direct authenticated connections to the user's T3 machines, providers and MCP servers. No host ([ADR-011](../decisions/production-phasing.md#adr-011-r1-topology-standalone-devices-with-direct-t3-connections)).
3. Move in-process local inference to R4 ([ADR-012](../decisions/production-phasing.md#adr-012-in-process-local-inference-moves-to-r4)).
4. Add a tiered orchestrator: deterministic, then small model, then main model with tools, then delegate ([ADR-013](../decisions/production-phasing.md#adr-013-kira-orchestrator-with-tiered-routing)).
5. One encrypted store per device with scoped rows, keeping `lineage_id`/`epoch` columns for R2 ([ADR-014](../decisions/production-phasing.md#adr-014-one-encrypted-store-per-device-with-scoped-rows)).
6. Automatic, provenance-first memory with hybrid retrieval ([ADR-015](../decisions/production-phasing.md#adr-015-automatic-provenance-first-personal-memory-with-hybrid-retrieval)).
7. R1 voice: voice messages plus live native speech-to-speech over WebSocket with platform echo cancellation ([ADR-016](../decisions/production-phasing.md#adr-016-r1-voice-voice-messages-and-live-native-speech-to-speech)).
8. T3 Code read and control in R1 ([ADR-017](../decisions/production-phasing.md#adr-017-t3-code-is-the-r1-external-agent-integration-read-and-control)).
9. MCP client in R1 ([ADR-018](../decisions/production-phasing.md#adr-018-mcp-client-in-r1-official-kotlin-sdk-kira-owned-oauth-and-policy)).
10. The R1 provider set, with subscription sign-in only where the issuer permits it ([ADR-019](../decisions/production-phasing.md#adr-019-r1-provider-set-and-authentication-methods)).
11. NativeCmpKit-first UI with a Kira design system ([ADR-020](../decisions/production-phasing.md#adr-020-ui-nativecmpkit-first-with-a-kira-design-system)).
12. GitHub Actions-only build, test and release, with ui-test-actions qualification ([ADR-021](../decisions/production-phasing.md#adr-021-github-actions-only-build-qualification-and-release)).

## 8. Phase 1 scope recommendations (summary)

**In R1:**

- Persistent multi-conversation chat with spaces, search, archive, export and attachments (image, PDF, text).
- Streaming with cancel and retry.
- Voice messages and live voice.
- OpenAI, Anthropic, Gemini, OpenRouter (key or official PKCE key provisioning) and OpenAI-compatible local servers.
- A capability- and cost-aware router.
- Automatic personal memory with contradiction handling and a memory screen.
- Native tools: memory, notes, reminders, tasks, calculator, date/time, URL reader and provider web search.
- Read-only device calendar.
- An MCP client.
- T3 Code machines, threads, reading, delta summaries, launch, send, interrupt and monitoring.
- Local notifications and an activity inbox.
- Encrypted backup and restore, diagnostics, app lock, English and Arabic with RTL.
- Android, iOS and macOS distribution through GitHub Actions.

Full detail: [Phase 1 product specification](phase-1-product-spec.md).

## 9. Deferred features and infrastructure, with migration implications

| Deferred to | Item | Migration and compatibility implication |
| --- | --- | --- |
| R2 | `kirad` "Kira Home" host, multi-device clients, project transfer, presence signatures, background T3 monitoring with push, Windows/Linux distribution, cascaded voice, local embeddings, Google Calendar/Gmail connectors, recurrence | R1 rows carry `space_id`, `lineage_id`, `epoch`, an event log with sequence numbers and an outbox. R2 adds the authority-move protocol over the same event log, and no table is rewritten. Approval rows already carry a nullable `signature`. |
| R3 | Desktop companion, direct ACP coding agents, browser bridge, multi-agent workflows, more connectors, UnifiedPush | The tool registry and effect classes are shared. ACP is another `ExternalAgentAdapter` beside T3. |
| R4 | In-process local LLM, A2A federation, template discovery, opt-in proactive briefings, optional publisher push relay | `InferencePort` already has a `LocalEngine` adapter slot. Model routes carry a `locality` field. |

Nothing in the [feature catalog](../product/feature-catalog.md) is dropped. The [roadmap](phased-roadmap.md#6-catalog-coverage) maps every R-* row to a release.

## 10. Explicit decisions backed by evidence

| Decision | Evidence (2026-11-28) |
| --- | --- |
| T3 integration through `/mcp` outside-agent API, with events polling | T3 `v0.1.13` (2026-11-26, commit `bc0f04da`): `docs/user/outside-agents.md` lists `t3_thread_launch`, `t3_thread_wait`, `t3_thread_read` and MCP Events ("poll, stream, or subscribe via HTTPS webhooks", latest 1,000 milestones buffered). `packages/contracts/src/milestones.ts` defines `thread.run_settled`, `thread.needs_input` and `thread.input_resolved`. `apps/server/src/milestones/MilestoneEvents.ts` implements `events/poll` and `events/stream` with `cursor` and `truncated`. |
| T3 protocol compatibility with the Kotlin MCP SDK | `McpHttpServer.ts` offers `v2025_06_18` (fallback) and `v2026_07_28`. Kotlin SDK 0.16.0 `SUPPORTED_PROTOCOL_VERSIONS` includes `2025-06-18`. |
| T3 grant breadth | `contracts/src/auth.ts` `mcpClientScopes`: read-only maps to `orchestration:read`; every other level adds `orchestration:operate`; Full access adds `settings:write` and `source-control:write`. No project-scoped grant exists. |
| Mobile T3 OAuth needs an `https` claimed link | `McpOAuth.ts` `parseRedirect` accepts `https:` or loopback `http:` only, with exact match for `https`. Only the `authorization_code` grant exists (no refresh); MCP client sessions last 30 days (`EnvironmentAuth.ts`). |
| Delta reads for "what changed" | `orchestratorMcp.ts`: `t3_thread_read` takes `afterPosition`/`beforePosition` and returns `nextPosition`/`earlierPosition`. `t3_thread_list` returns `updatedAt` and `status` per thread. |
| No Claude or Gemini consumer subscription auth in Kira | Anthropic Claude Code legal-and-compliance page: third-party developers may not offer Claude.ai sign-in or route requests through Free/Pro/Max credentials, and products should use API keys ([page](https://code.claude.com/docs/en/legal-and-compliance)). Google: consumer AI Pro/Ultra OAuth via Gemini CLI ended for third parties in 2026, and API keys are the supported route (secondary sources: [Developers Digest](https://www.developersdigest.tech/blog/google-ai-pro-vs-gemini-api-for-developers-2026), [Google AI forum](https://discuss.ai.google.dev/t/gemini-subscription-access-for-third-party-apps-is-a-sanctioned-program-planned/175577); re-verify at T-R1-PROV-06). |
| OpenRouter sign-in | OpenRouter documents a PKCE flow that returns a user-controlled API key, with `https` or localhost callbacks ([OAuth PKCE](https://openrouter.ai/docs/use-cases/oauth-pkce)). |
| Sign in with ChatGPT stays gated | [Terms](https://openai.com/policies/sign-in-with-chatgpt-terms/) require local, user-controlled token storage and the developer's own app identity. Secondary reports place the plan-usage launch on 2026-09-29, with open-source integrations listed (T3 among them). Registration and eligibility for Kira are unverified, so it is a release-independent feature flag. |
| Live voice providers | OpenAI docs (fetched 2026-11-28): `gpt-realtime-2.1` and `gpt-realtime-2.1-mini` (audio $32/$64 and $10/$20 per 1M tokens), WebSocket and WebRTC (WebRTC recommended for mobile clients), `server_vad` and `semantic_vad`, `conversation.item.truncate`, 60-minute session cap, ephemeral `POST /v1/realtime/client_secrets`. GPT-Live `gpt-live-1.1` (full duplex, a backend agent does the reasoning, $0.05/min). Gemini Live: 15-minute audio session cap, extended by context-window compression and session resumption; 99 languages listed ([capabilities guide](https://ai.google.dev/gemini-api/docs/live-api/capabilities)). |
| OpenAI TTS deprecation | OpenAI TTS guide: `tts-1`, `tts-1-hd` and `gpt-4o-mini-tts` shut down on 2027-01-06. **R1 does not depend on them.** It uses OS TTS by default and Realtime-mini or Gemini speech output as provider options. |
| Library versions | GitHub releases API on 2026-11-28: Kotlin 2.4.21, Compose MP 1.12.2, Ktor 3.6.2, SQLDelight 2.4.1, SQLCipher 4.20.0, SQLite3MultipleCiphers 2.7.1, MCP Kotlin SDK 0.16.0, Koog 1.3.0, Koin 4.2.2, kotlinx.serialization 1.13.0, whisper.cpp 1.9.6, Silero VAD 6.3, sqlite-vec 0.1.9 |
| UI toolkit maturity | NativeCmpKit `docs/platforms/README.md` feature matrix at `v0.1.0-preview.1` (commit `6fac2815`): adaptive controls, pickers, share, permissions and WebView implemented; geo incomplete; maps, media player and notification scheduling absent; navigation limited |
| UI test action | ui-test-actions `v4.0.0` release notes (commit `1c0d90debd7319c7580279bcbe2fb5ab19d6feea`): 83 commands, semantic tree on Android ADB, iOS AXe, Linux AT-SPI, macOS AX and Windows UIA; `transport: local`; `POST /v1/session/close`; YAML workflow replay (`workflow.py run`); hosted runners `ubuntu-24.04`, `macos-15`, `macos-26`, `windows-2025`; no LICENSE file in the repository |
