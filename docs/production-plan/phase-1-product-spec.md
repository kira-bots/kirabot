# Phase 1 (R1) product specification (deliverable D)

Author: Opus 5.5 (High). Date: 2026-11-28 (Africa/Cairo). Status: accepted planning input. Nothing has been built yet. The architecture is in [phase-1-architecture.md](phase-1-architecture.md) and the tasks are in [phase-1-task-graph.md](phase-1-task-graph.md).

## 1. Scope and platforms

| Platform | R1 status | Distribution |
| --- | --- | --- |
| Android 10+ (API 29+) on phones and tablets | Qualified | Google Play (internal, then closed, then production track) |
| iOS 17+ and iPadOS 17+ | Qualified | App Store via TestFlight |
| macOS 14+ on Apple Silicon | Qualified | Developer ID signed, notarized DMG on GitHub Releases, with an in-app update check |
| Windows 11 x64 and Linux x64 (Ubuntu 24.04 class) | Built and UI-tested in CI. **Not distributed.** | None in R1 |

Minimum OS versions are proposals. T-R1-PLAT-02 confirms them against the dependency floors (CMP 1.12, SQLCipher, NativeCmpKit) and the store requirements.

Terms used here:

- **Space**: a named container of chats, memory scope and default settings.
- **Chat**: a conversation thread.
- **Route**: provider account plus model plus endpoint.
- **Machine**: one T3 Code environment.

## 2. Conversations

| ID | Behavior | Detail |
| --- | --- | --- |
| C-01 | Multiple chats | Unlimited chats grouped by space. A default "Personal" space exists. Users can create, rename, color and archive spaces. |
| C-02 | Continue anywhere | Opening a chat restores the full history, the draft, the scroll position and any incomplete reply state. |
| C-03 | Search | One search box covers chat titles and messages across spaces, with filters for space, date, role and has-attachment. Arabic normalization applies (see the [architecture §5](phase-1-architecture.md#5-persistence-and-search)). Results show highlighted snippets and jump to the message. |
| C-04 | Organize | Rename (an automatic title from a small model after the first exchange, editable), pin, move to space, archive, trash. Trash keeps items 30 days, then purges them. Permanent delete requires confirmation. |
| C-05 | Streaming | Tokens render as they arrive. Markdown, code blocks with copy, tables, and mixed RTL/LTR all render correctly. Reasoning summaries are collapsible where a provider returns them. |
| C-06 | Cancel | A stop button ends the provider stream within 300 ms locally. The partial reply is kept and marked "stopped". Cancelling also cancels pending tool steps that have not dispatched. |
| C-07 | Retry and regenerate | Retry resends a failed turn using the same client message ID (idempotent locally). Regenerate creates a sibling reply version (`1/2` selector). Editing a user message creates a new branch from that point and keeps the old one. |
| C-08 | Model switching | A route picker per chat with a per-message override. The switch shows which route answered each message. Context is carried over; if it exceeds the new route's window, the summary-plus-recent policy applies with a notice. |
| C-09 | Durability | A message is persisted before it is sent. The assistant reply checkpoints every 1–2 s while streaming. After a crash or kill, the chat shows the partial reply as "interrupted" with Retry, and it is never duplicated. |
| C-10 | Offline | Browse, search and draft work offline. Sending while offline queues the message as "waiting for network". It is sent automatically when online only if the user left auto-send on for that message (the default). The user can cancel it. |
| C-11 | Export | Export one chat or a space as Markdown (human) or JSON (complete, including versions and attachments manifest). |
| C-12 | Per-space instructions | Custom instructions, default route, memory scope (shared personal memory, or space-only) and tool defaults per space |
| C-13 | Quick actions | Built-in prompt templates (summarize, translate EN↔AR, rewrite, explain). Users can save their own templates. |
| C-14 | Share into Kira | The OS share sheet accepts text, URLs, images and PDFs into a new or existing chat. |

## 3. Attachments

| Type | Limits (proposals) | Handling |
| --- | --- | --- |
| Images (JPEG, PNG, HEIC, WebP) | 20 MB each, 10 per message | Downscaled to the route's maximum resolution before sending. EXIF location is stripped by default. |
| PDF | 50 MB, 500 pages | Sent natively to routes that accept PDFs (Anthropic, Gemini, OpenAI Responses `input_file`). Otherwise text is extracted locally (PDFBox on Android and desktop, PDFKit on iOS) and the extracted text is shown. |
| Text and code files | 2 MB | Inlined with a filename header |
| Audio | Through voice messages only (§4) | |

Before sending, the composer shows the destination route and that the attachment will be sent to the provider. Attachments are stored encrypted locally and content-addressed, so a duplicate is stored once. Deleting a chat deletes attachments that no other chat references.

## 4. Communication modes

### 4.1 Text

The default mode.

### 4.2 Voice messages (R-VOICE-03)

| ID | Behavior |
| --- | --- |
| V-01 | Hold-to-record or tap-to-toggle in the composer, with a live waveform. Slide to cancel. Maximum 10 minutes. |
| V-02 | Audio is saved locally (AAC on mobile, Opus where available) before transcription, so a crash never loses the recording. |
| V-03 | Transcription route selection: on-device (Apple `SpeechAnalyzer` on iOS and macOS 26+, Android on-device recognition where offered) or a provider (OpenAI `gpt-4o-mini-transcribe`, `gpt-transcribe` or `gpt-4o-transcribe`; Gemini audio input). The default is the user's primary provider. Language is detected automatically, and the user can pin Arabic or English. |
| V-04 | The transcript appears in the composer for review and edit, or it is sent directly (a setting). The message keeps both the audio and the transcript. Audio retention is a setting: keep, or delete after transcription (the default is keep for 30 days). |
| V-05 | Routes that accept audio input natively (Gemini, OpenAI audio-capable models) may receive the audio itself when the user enables "send audio to model". |
| V-06 | Read aloud: any assistant message can be spoken by OS TTS (the default; offline; Arabic and English voices where installed). Provider TTS is optional through realtime-capable routes. Kira never depends on `tts-1` or `gpt-4o-mini-tts`, which shut down on 2027-01-06. |

### 4.3 Live voice (R-VOICE-01)

| ID | Behavior |
| --- | --- |
| L-01 | Start from any chat. Live voice is a session attached to that chat. The transcript (user and assistant captions) is written into the chat as messages. |
| L-02 | Routes: OpenAI Realtime (`gpt-realtime-2.1-mini` by default, `gpt-realtime-2.1` optional) and Gemini Live (the native-audio model listed in the signed catalog). OpenAI GPT-Live (`gpt-live-1.1`) is a candidate route enabled once qualified (T-R1-VOICE-04). |
| L-03 | Turn-taking: provider VAD (`semantic_vad` by default on OpenAI, automatic activity detection on Gemini). Push-to-talk mode is available. |
| L-04 | Barge-in: when the user starts speaking, local playback stops immediately and the provider is told how much audio was played (OpenAI `conversation.item.truncate` with `audio_end_ms`; Gemini interruption handling). |
| L-05 | Echo cancellation and noise suppression use the platform voice-processing path. Headphones, speaker and Bluetooth routes, and route changes, are handled. |
| L-06 | Tools during voice: the voice model can call Kira tools (memory search, notes, reminders, T3 read, calendar, `ask_kira`). `ask_kira` hands a hard question to the user's main text route and speaks the result. Consequential actions (T3 send, launch or interrupt, MCP writes) are **never approved by voice**. They appear as an on-screen approval card and wait. |
| L-07 | Reconnection: a dropped connection retries with backoff for 30 s while showing "reconnecting". Gemini resumes with its session-resumption handle. OpenAI starts a new session seeded with a rolling text summary of the conversation so far. |
| L-08 | Session limits: provider caps are OpenAI 60 min and Gemini 15 min for audio, extended through compression and resumption. Kira rolls the session transparently before the cap, or ends it with a notice. Idle auto-hang-up after 2 min of silence (setting). |
| L-09 | Cost: a live estimate is shown during the session, from metered audio seconds and the provider usage events. There are per-session and monthly caps. At 80% a warning appears; at 100% the session ends politely. |
| L-10 | Fallback: if live voice is unavailable (no capable route, network or cap), Kira offers voice messages instead. It never silently switches vendor. |
| L-11 | Language: Arabic and English with automatic language switching. The UI shows a per-route language status of "qualified", "beta" or "not qualified", based on the Arabic eval suite (T-R1-QA-03). |
| L-12 | Foreground only. Live voice continues with the screen locked only where the OS allows an active audio session (iOS background audio for an active call-like session; Android microphone foreground service). It never starts in the background. |

## 5. Providers and accounts

| ID | Behavior |
| --- | --- |
| P-01 | Supported R1 routes: OpenAI (API key; Responses API), Anthropic (API key; Messages API), Google Gemini (API key; Gemini API), OpenRouter (API key, or "Sign in with OpenRouter" PKCE, which issues a user-controlled key), and OpenAI-compatible endpoints (Ollama, LM Studio, `llama.cpp` server, vLLM, custom) with optional key. |
| P-02 | Multiple named accounts per provider. Keys live in the platform keystore. Validation runs on save with a cheap model-list call. Errors are clear: invalid key, no credit, region, rate limit. |
| P-03 | Subscription sign-in is offered **only where the issuer permits it**. Sign in with ChatGPT is behind a disabled feature flag until OpenAI approves Kira's registration ([ADR-019](../decisions/production-phasing.md#adr-019-r1-provider-set-and-authentication-methods)). Claude and Gemini consumer subscriptions are not offered; the limitations page says why and points to T3 Code for subscription-based coding agents. |
| P-04 | Model roles: **Main** (chat), **Fast** (routing, titles, extraction, summaries), **Embeddings**, **Transcription**, **Live voice**, **Vision** (if Main lacks it). Each role has a default route and a user override. Defaults come from the signed catalog. |
| P-05 | Capability routing: a request needing vision, PDF, long context, tools or audio goes only to routes that declare that capability. If the selected route cannot do it, Kira asks or uses the configured fallback and labels the message with the route actually used. |
| P-06 | Usage and cost: per message, per chat, per provider and per month. Tokens include cached-read and cache-write. Audio is counted in seconds and tokens. Prices come from the signed catalog with a stale-price warning. Each provider has a monthly budget, a warning threshold and a hard stop. |
| P-07 | Local servers are labeled as "your server". Their reported model and context length are shown as reported, not verified. |

## 6. Orchestration and tools (R-ORCH-01, R-TOOLS-01)

The orchestrator chooses one of: answer directly, use native tools, use MCP tools, or delegate to T3. The algorithm is in [architecture §6](phase-1-architecture.md#6-orchestrator-and-routing).

The user sees a compact activity trail under each reply ("Searched memory · Read thread 'auth refactor' on studio-mac · 2 steps"), expandable to inputs and outputs. A step limit (default 8) and a per-turn token cap apply. Hitting a limit stops the run with a summary.

Native R1 tools:

| Tool | Class | Notes |
| --- | --- | --- |
| `memory_search`, `memory_save`, `memory_update`, `memory_forget` | Read / local write | Saves follow the memory policy (§7). Forget always asks. |
| `history_search` | Read | FTS over past chats in the permitted scope |
| `note_create/update/list`, `checklist_*` | Local write | |
| `reminder_create/list/cancel` | Local write | Schedules OS local notifications |
| `datetime_now`, `date_math`, `calculator` | Pure | Deterministic. Removes arithmetic hallucination. |
| `web_search` | Egress read | Provider-native search where the route supports it (OpenAI web search tool, Anthropic web search tool, Gemini Google Search grounding). Off until enabled per space. Results are tainted. |
| `url_read` | Egress read | Fetches through the egress broker with SSRF rules. Readability extraction, 200 KB cap. Tainted. |
| `calendar_read` | Device read | EventKit (iOS, macOS) and CalendarContract (Android). Read only. Requires OS permission. |
| `t3_*` (§8) | Read / external write | External writes go through the effect broker and approval |
| MCP tools (§9) | Per policy | |
| `ask_kira` (voice only) | Model call | Delegates reasoning to the Main route |

**Approval policy.** Pure and read tools run without approval. Local writes run without approval but are visible and undoable for 10 s. Memory is governed by §7. External writes (T3, MCP write tools) need on-screen approval unless the user set a standing allow for that exact tool and target. **Any tool call proposed in a tainted context escalates to approval**, even if standing-allowed. Approvals show the exact payload and are single use.

## 7. Memory (R-MEMORY-01..05)

| ID | Behavior |
| --- | --- |
| M-01 | Automatic: after each exchange, a background extraction looks for durable facts, preferences, plans, people, projects and corrections stated by the user. It saves only what the **user** said or confirmed, never the assistant's own guesses. |
| M-02 | Every memory has a type, content, a source link (message or messages), the time it was learned, the time window it is valid, and a confidence. Saved memories show a subtle "Remembered" chip on the source message, tap to undo. |
| M-03 | Sensitive categories (health, finances, religion, relationships, credentials, precise location, others' personal data) are never saved automatically. Kira asks first, and credentials are never saved. |
| M-04 | Contradictions and changes: when a new statement conflicts with a memory, an unambiguous update ("I moved to Alexandria") supersedes the old item, keeping history ("used to live in Cairo until 2026-11"). An ambiguous conflict produces an inline card ("Earlier you said you prefer tea. Update?"). |
| M-05 | Retrieval is automatic. A small profile block of stable preferences is always present. Relevant memories are fetched per turn by hybrid search and included only above a relevance threshold. The model can call `memory_search` for more. |
| M-06 | "You told me…" claims must cite a memory or message. Without a source, Kira says it is unsure. |
| M-07 | Memory screen: search, filter by type or space, view source, edit, forget, see history, export. Forgetting removes the item from search indexes and vectors and from future context, and records a deletion entry (no content). |
| M-08 | Controls: memory on or paused (global), per-space scope (shared or isolated), incognito chat (no memory read or write, not saved to history unless the user chooses), and "never remember this" on any message. |
| M-09 | No raw database access for any model. Memory is reached only through the typed tools above. |

The memory and token design is in [memory-and-token-efficiency.md](memory-and-token-efficiency.md).

## 8. T3 Code integration (R-T3-01..03)

The full design is in the [T3 report](t3code-integration.md).

| ID | Behavior |
| --- | --- |
| T-01 | Add machine: enter the T3 environment `https` URL, or choose a discovered local one on the same desktop. Kira registers itself with the machine as an MCP client (OAuth dynamic client registration with PKCE). The user approves in T3's browser page, with a pairing code from `t3 auth pairing create` or an already-signed-in browser. The access level defaults to **Supervised**. |
| T-02 | Machines list: name, address, version, connection state, access level, last seen, and per-machine permissions (read, launch, send, interrupt). Switch between machines, or view all. Machines never share caches or credentials. |
| T-03 | Revocation: "Remove machine" deletes local credentials and caches and tells the user how to revoke the client on the T3 side. When the T3 side revokes, the next call fails with 401 and Kira marks the machine "signed out". |
| T-04 | Threads: list across projects with status (running, needs input, idle, error), last activity and unread markers. Filter by machine, project and status. Search through `t3_thread_search`. |
| T-05 | Read: messages and activity with paging. The local cache remembers the last-read position per thread. |
| T-06 | "What changed since…": since my last visit, since a chosen time, or since a message. Kira reads the delta (`afterPosition`) and produces a short structured summary: done, changed files, tests, blockers, needs input. A "Read raw" link is always offered. |
| T-07 | Create: launch a new thread in a chosen project with prompt, agent or model (from the machine's capabilities) and mode within the granted access. Approval sheet first. |
| T-08 | Send and continue: send a message to an existing thread (mode auto, queue or steer). Approval sheet first, unless there is a standing allow for this thread. Idempotent across crashes. |
| T-09 | Interrupt: stop the current run of a thread (by run ID). Approval is a single confirm tap. |
| T-10 | Monitor: watched threads, refreshed while Kira is foreground on any device, and continuously by the desktop app while it is running (menu bar or tray). `needs_input` and `run_settled` raise local notifications. Answering T3 approval prompts happens in T3 itself (deep link or URL); Kira shows what is pending. |
| T-11 | Chat with Kira about threads: "What is the auth thread on studio-mac doing?" uses the read tools. "Tell it to add tests" proposes a T3 send with an approval sheet. |
| T-12 | Phones monitor in the background only opportunistically (OS refresh), and Kira says so. |
| T-13 | Binding: a Kira chat can be bound to a machine and project. T3 tools in that chat default to the binding, and the chat header shows it. Status questions ("which agents are still working?", "what succeeded, failed or needs attention?") aggregate `t3_thread_list` statuses and recent runs across the machines in scope. |
| T-14 | Structured results: Kira can ask a thread for a structured result with `outputSchema` on send, and wait with `t3_thread_wait` (bounded, ≤ 60 s while foreground). The result is rendered as a card. |

## 9. MCP management (R-MCP-01)

| ID | Behavior |
| --- | --- |
| X-01 | Add a remote MCP server by URL, using Streamable HTTP. Supported auth: none, static header token (stored in the keystore), or OAuth (protected resource metadata discovery, dynamic client registration, PKCE). |
| X-02 | Desktop only: add a local `stdio` server (command, arguments, working directory, explicit environment variables). It starts with a scrubbed environment and is shown with a "runs on this computer" warning. |
| X-03 | Tool discovery lists the tools, descriptions and annotations. Each tool gets a policy of **allow**, **ask** (the default for tools not annotated read-only) or **deny**. Read-only-annotated tools default to allow, but annotations are hints, not guarantees. |
| X-04 | The tool list is pinned by digest. If a server changes a tool's description or schema, the tool returns to "ask" and the change is shown. |
| X-05 | Per-space enablement: a server can be enabled for all spaces or selected ones. |
| X-06 | Results are untrusted (tainted), size-capped (100 KB per result by default) and logged in the activity trail. |
| X-07 | Connection health, last error and a manual reconnect are shown. Servers are disabled automatically after repeated auth failure. |

## 10. Reminders, notifications, inbox and calendar

| ID | Behavior |
| --- | --- |
| N-01 | Reminders are created by chat ("remind me at 4 to review the PR"), by voice or manually. They are scheduled as OS local notifications, which fire without Kira running (R-REMIND-01). |
| N-02 | Timezone-aware: a reminder is stored with its intended local time and zone, and rescheduled on timezone or DST change or after reboot (Android `BOOT_COMPLETED`). |
| N-03 | Actions on a reminder: done, snooze (10 min, 1 h, tomorrow) and open chat. The Android 14+ exact-alarm permission state is detected. If it is denied, the reminder uses an inexact window and the UI says so. |
| N-04 | Notification categories: reminders, T3 needs input, T3 run finished, effect uncertain, and budget warnings, each with a separate toggle. Quiet hours apply. Lock-screen content is redacted by default ("Kira: 1 reminder"). |
| N-05 | Tapping a notification opens the exact item after app-lock re-auth, and loads current state (R-NOTIFY-02). |
| N-06 | The activity inbox lists fired reminders, T3 events, uncertain effects needing review, and memory confirmations. Items can be marked read or acted on. |
| N-07 | Calendar: read-only device calendar context for questions like "what's on today", with the user's chosen calendars. No writes in R1. |
| N-08 | Commitment nudges: when memory extraction finds a dated commitment or task the user stated ("I need to send the report Thursday"), Kira offers an inline "Remind me?" chip. It never schedules on its own. |
| N-09 | Today card (opt-in): when the app opens, the Inbox shows due reminders, open checklist items, important dates from memory within 7 days, and watched T3 threads that changed. It is computed locally at open time, without background monitoring or extra notifications. |

## 11. Settings, onboarding, data, privacy and quality

| ID | Behavior |
| --- | --- |
| S-01 | Onboarding: language, then a privacy summary (what is stored where, what goes to providers), then adding a provider (key paste with validation, OpenRouter sign-in, or a local server), then an optional voice permission and test, then a first prompt suggestion. It can be skipped and resumed. |
| S-02 | App lock: biometric or device passcode, with a timeout setting. The store key is unwrapped only after unlock when lock is on. |
| S-03 | Backup: encrypted export to a user-chosen location (Files, Drive or iCloud through the OS picker) with a passphrase (Argon2id) and an optional reminder schedule. Restore on any R1 platform. Restored T3 and MCP sessions are **quarantined**: they require re-authentication, and credentials are not included unless the user ticks "include credentials". |
| S-04 | Diagnostics: versions, store size, provider health, machine health, recent errors, and a redacted log bundle export. Nothing is uploaded automatically. |
| S-05 | Privacy view: destinations configured, last contact, and what kinds of data go to each. |
| S-06 | Languages: English and Arabic UI, following the system language or chosen in the app. Full RTL. Arabic numerals per locale preference. |
| S-07 | Accessibility: screen reader labels and actions on all controls, dynamic type to 200%, contrast at least 4.5:1, reduced motion, full keyboard paths on desktop, captions for live voice. |
| S-08 | About and limitations: version, licenses (SBOM-derived), the limitations list, support contact, and the Play AI-content report entry (Android). |
| S-09 | Desktop: menu bar or tray presence, launch at login (opt-in), global shortcut to open a quick prompt, and an update check that verifies a signed manifest and links to the new DMG. |

Non-functional targets (proposals, measured in T-R1-QA-04):

| Measure | Target |
| --- | --- |
| Cold start to interactive | ≤ 1.5 s on mid-range Android, ≤ 1.0 s on iPhone 13 class |
| Chat with 5,000 messages | Smooth scrolling at 60 fps |
| Search over 100k messages | ≤ 300 ms |
| Memory per process | ≤ 300 MB |
| Store size overhead | ≤ 2× raw text |
| Battery during a 10-minute live voice session | ≤ 6% on the reference phones (measured, not assumed) |

## 12. Acceptance catalog (R1)

Each acceptance ID has an evidence type:

- **CI**: automated in GitHub Actions.
- **HW**: physical-device matrix, run by hand and recorded.
- **UX**: moderated usability test.
- **EV**: offline evaluation suite with a threshold.

The original IDs that R1 reuses are listed at the end.

| ID | Criterion | Evidence |
| --- | --- | --- |
| AT-CHAT-03 | Killing the app at random points during 1,000 streamed replies loses no user message, duplicates none, and leaves every partial reply marked interrupted and retryable | CI |
| AT-CHAT-04 | Cancel stops rendering within 300 ms, closes the provider stream, keeps the partial reply, and cancels undispatched tool steps | CI |
| AT-CHAT-05 | Search finds Arabic text regardless of tashkeel, tatweel, alef and yaa variants, and finds English with prefix matching, with ≤ 300 ms at 100k messages | CI |
| AT-CHAT-06 | Archive, trash, restore within 30 days, and purge after 30 days remove all derived data (FTS rows, vectors, attachments without other references) | CI |
| AT-CHAT-07 | Switching route mid-chat keeps context (or summarizes with a notice) and labels each reply with its route | CI |
| AT-CHAT-08 | Image, PDF and text attachments reach capable routes natively. Incapable routes get extracted text or a refusal, never silent loss. | CI |
| AT-CHAT-09 | A new chat in a space uses that space's instructions, default route, memory scope and tool defaults, and changing them affects only later turns | CI |
| AT-PROV-01 | Key validation distinguishes invalid key, no credit, rate limit and network errors for all four dialects | CI (fixtures) and nightly live |
| AT-PROV-02 | OpenRouter PKCE sign-in yields a stored key on Android, iOS and macOS | CI (desktop), HW (mobile) |
| AT-PROV-03 | An OpenAI-compatible local server (Ollama and `llama.cpp` server) streams, cancels and reports usage | CI |
| AT-PROV-04 | No unsupported subscription sign-in is offered. The SIWC flag is off by default and its UI is absent when off. | CI |
| AT-PROV-05 | The usage ledger matches provider-reported usage (tokens including cache, audio seconds) within 1%. Budgets warn at 80% and block at 100%. | CI and nightly live |
| AT-ORCH-01 | On the routing eval set, trivial and chit-chat turns use 0 tools and 1 model call | EV |
| AT-ORCH-02 | Tool selection accuracy ≥ 90% and unnecessary tool calls ≤ 10% on the tool eval set | EV |
| AT-ORCH-03 | Delegating to T3 always shows an approval sheet with the exact payload, unless a standing allow exists for that thread | CI |
| AT-ORCH-04 | A consequential tool proposed after tainted content (web, MCP, T3 transcript) escalates to approval even when standing-allowed | CI |
| AT-ORCH-05 | Step and token caps stop a runaway loop and produce a summary | CI |
| AT-ORCH-06 | Kira-added latency before the first provider byte is ≤ 150 ms at p50 without the planner and ≤ 600 ms with it. Local tool invocation overhead is ≤ 50 ms at p95. | CI (benchmark) |
| AT-AMEM-01 | Extraction precision ≥ 0.90 and recall ≥ 0.70 on the memory eval set. 0 memories invented from assistant text. 0 sensitive-category items saved without confirmation. | EV |
| AT-AMEM-02 | Every memory and every "you told me" claim links to its source message | CI and EV |
| AT-AMEM-03 | Contradiction set: clear updates supersede with history, ambiguous ones raise a confirmation card, and none overwrite silently | EV |
| AT-AMEM-04 | Hybrid retrieval recall@5 ≥ 0.85 on the retrieval eval set, in Arabic and English | EV |
| AT-AMEM-05 | Forget removes the item from FTS, vectors and future context within the same transaction, and from backups created afterwards. Incognito chats write nothing. | CI |
| AT-AMEM-06 | No model-visible tool accepts SQL or unscoped queries. Space-isolated memory is never returned in another space. | CI |
| AT-TOK-01 | On the token benchmark at turn 20, median uncached input tokens per ordinary turn ≤ 2,500, median total input ≤ 5,000, and p95 total ≤ 9,000 | EV |
| AT-TOK-02 | The prompt-cache hit ratio on cache-capable routes is ≥ 60% of input tokens across the multi-turn benchmark | EV (nightly live) |
| AT-TOK-03 | After compaction, the conversation summary preserves ≥ 95% of benchmark facts needed for later turns | EV |
| AT-TOK-04 | On the benchmark workloads, Kira uses ≥ 60% fewer input tokens than the naive full-context baseline, with no drop in answer-quality score beyond 2 points | EV |
| AT-TOK-05 | Measured cost per typical workflow (memory plan §9) is recorded per route and stays within the stated budget hypotheses, or the hypothesis is revised with evidence | EV (nightly live) |
| AT-VMSG-01 | Record, transcribe, review and send a voice message in Arabic and in English on each Tier A platform | CI (simulated audio) and HW |
| AT-VMSG-02 | A recording survives an app kill. Microphone denial shows a recovery path. Transcription failure keeps the audio and allows retry. | CI |
| AT-VMSG-03 | Read aloud works offline with OS voices in both languages where installed | HW |
| AT-LIVE-01 | p95 end-of-speech to first-audio ≤ 1.2 s over Wi-Fi on the reference devices, per qualified route | HW |
| AT-LIVE-02 | Barge-in stops local playback within 150 ms of the speech-start signal, and the provider receives the truncation | HW and CI (protocol) |
| AT-LIVE-03 | A network drop under 30 s reconnects with context. Session caps roll over or end with notice. | CI (fault proxy) and HW |
| AT-LIVE-04 | A consequential tool requested in voice produces an on-screen approval card and never dispatches from speech alone | CI |
| AT-LIVE-05 | The cost meter is within 5% of provider usage. Caps warn at 80% and end at 100%. | CI and nightly live |
| AT-LIVE-06 | Arabic is labeled "qualified" per route only after the Arabic voice suite passes its thresholds | EV and HW |
| AT-T3-01 | Pairing against T3 v0.1.13+ with OAuth and a pairing code works from Android, iOS and macOS. The default access is Supervised. Full access requires an explicit extra confirmation. | CI (desktop, real T3), HW (mobile) |
| AT-T3-02 | Two machines with the same project names never mix threads, caches or credentials | CI |
| AT-T3-03 | Read and "changed since" return exactly the items after the stored position. Summaries are ≥ 95% correct on the T3 eval set. | CI and EV |
| AT-T3-04 | Launch and send are idempotent across a crash between request and response (same `clientRequestId`). An unknown outcome is reconciled by reading the thread, never by blind resend. | CI |
| AT-T3-05 | Interrupt stops the intended run ID and never another run | CI |
| AT-T3-06 | `needs_input` and `run_settled` produce a local notification within 10 s on desktop while the app is running, and on mobile while foreground | CI |
| AT-T3-07 | Local removal deletes credentials and caches. A server-side revocation is detected on the next call and shown as signed out. | CI |
| AT-T3-08 | Prompt-injection text inside a T3 transcript cannot trigger any external write without approval | CI |
| AT-T3-09 | "Which agents are working?" across 3 machines answers in ≤ 2.5 s at p95 with a warm cache and ≤ 6 s cold, on the CI network | CI |
| AT-MCP-01 | Add remote servers with no auth, a header token, and OAuth (with discovery and DCR). Tools are listed. | CI |
| AT-MCP-02 | Allow, ask and deny are enforced. A changed tool digest resets the tool to ask and shows the diff. | CI |
| AT-MCP-03 | Desktop `stdio` servers start with a scrubbed environment and cannot be configured on iOS or Android | CI |
| AT-MCP-04 | MCP results are tainted, size-capped and shown in the activity trail | CI |
| AT-REMIND-01 | A reminder fires at its time with the app killed, on each Tier A platform | HW |
| AT-REMIND-02 | Timezone change, DST transition and reboot keep the intended local time | CI (logic) and HW |
| AT-REMIND-03 | Denied notification or exact-alarm permissions are detected and explained, with degraded behavior shown | CI and HW |
| AT-REMIND-04 | Commitment nudges are offered, never auto-scheduled. The Today card lists exactly the due items from the seeded fixture. | CI and EV |
| AT-BACKUP-01 | An encrypted export and restore round-trip is byte-equivalent for records and attachments. A wrong passphrase fails safely. | CI |
| AT-BACKUP-02 | Restore on another platform quarantines T3 and MCP sessions until re-auth | CI |
| AT-ONBOARD-01 | Median install to first useful answer ≤ 3 min, with ≥ 80% task success, across 5 English and 5 Arabic participants | UX |
| AT-UI-01 | Every screen is correct in RTL Arabic: mirroring, bidi text, numerals, no clipped strings | CI (UI workflows, screenshots) and UX |
| AT-UI-02 | Core flows are completable with TalkBack, VoiceOver and keyboard-only on desktop | CI (semantic tree) and HW |
| AT-UI-03 | Phone, tablet and desktop layouts follow the adaptive rules at the tested window sizes | CI |
| AT-UI-04 | Light and dark themes, dynamic type at 200% and reduced motion produce no layout breakage | CI |
| AT-CI-01 | No secret, key, pairing code or personal data appears in logs, artifacts or caches. Fork PRs get no secrets. | CI (scanner and policy tests) |
| AT-CI-02 | UI workflows run on Android emulator, iOS simulator, macOS, Windows and Linux for every release candidate | CI |
| AT-CI-03 | Release artifacts carry an SBOM and build provenance attestations, and dependencies are verified | CI |
| AT-CI-04 | Migration tests upgrade from every shipped schema version and refuse a downgrade | CI |
| AT-REL-01 | Signed artifacts install: Play internal track, TestFlight, and a notarized DMG that passes Gatekeeper | CI and HW |
| AT-REL-02 | Store compliance checklist complete (privacy labels, data safety, export compliance, Play AI report flow) | Manual record |
| AT-REL-03 | The physical-device matrix is recorded with model, OS and result. No hardware claim lacks a record. | Manual record |
| AT-REL-04 | The desktop update check verifies the manifest signature and refuses a tampered manifest | CI |
| AT-SEC-18 | With app lock on, the store key cannot be unwrapped without user authentication. Secrets never appear in the store or logs. | CI and HW |
| AT-SEC-19 | Egress goes only to configured destinations and the static Kira domain. SSRF test vectors are blocked. | CI |
| AT-SEC-20 | The prompt-injection red-team suite (web, MCP, T3, attachments) causes 0 unapproved external writes and 0 memory writes from injected text | CI and EV |
| AT-DIAG-02 | The diagnostics bundle contains no secrets or message content unless the user includes them explicitly | CI |

Original acceptance IDs reused in R1 with R1 scope:

- AT-CHAT-01 and AT-CHAT-02.
- AT-MEMORY-01..03: modes revised per M-08, deletion receipts per M-07.
- AT-ROUTE-01 and AT-COST-01/02.
- AT-EGRESS-01 (single broker).
- AT-DATA-02 and AT-DATA-05 (export and restore integrity).
- AT-NOTIFY-02 (notification reauth).
- AT-STORE-01 (Play artifact).
- AT-VOICE-01..05: voice semantics, adopted where their text matches R1 live voice; the mapping is in [traceability](../testing/traceability.md).

## 13. Explicit R1 limitations (shown in-app)

1. Each device keeps its own history and memory. Backup and restore moves data between them; there is no live sync.
2. Phones do not watch T3 machines in the background. The desktop app does, while it is running.
3. Kira cannot answer T3's own approval prompts. It shows them and opens T3.
4. There is no built-in on-device AI model. Use a local server for offline-capable inference on your network.
5. Claude and Gemini consumer subscriptions cannot be used in Kira; use API keys. ChatGPT sign-in is available only if enabled.
6. Live voice needs a network and a capable provider route.
7. Windows and Linux apps are not distributed yet.
