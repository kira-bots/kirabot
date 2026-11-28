# Missing V1 features and Phase 1 risk register (deliverable K)

Author: Opus 5.5 (High). Date: 2026-11-28 (Africa/Cairo). Status: accepted planning input. Every item here is unbuilt. The probabilities and impacts are planning judgments; none of them has been measured.

## 1. How items were found

I compared the [Phase 1 brief](README.md#source-directive), the [feature catalog](../product/feature-catalog.md) and the assistant products surveyed in [product-ecosystem research](../research/product-ecosystem.md) against the screens and flows that a daily user meets during the first month. The questions were: what does someone do on day 1, day 7 and day 30? What happens when they lose a phone, switch language, run out of budget or are offline? What does a store reviewer check?

## 2. Missing V1 features, classified

Classes:

- **Essential**: R1 cannot ship without it.
- **Strongly recommended**: planned for R1, and it may slip to R1.x only with a recorded waiver.
- **Safe to defer**: R2 or later, with a documented migration path.
- **Advanced**: R3 or R4.

| # | Feature | Why it matters | Class | Release and task |
| --- | --- | --- | --- | --- |
| MF-01 | Guided first run: language, privacy summary, provider choice, key validation, first answer | Without it, the first session fails for non-experts. | Essential | R1, T-R1-UI-11, T-R1-PROV-06 |
| MF-02 | Conversation lifecycle: rename, pin, archive, trash with 30-day restore, permanent delete | Requested. Deleting without undo destroys trust. | Essential | R1, T-R1-CORE-04 |
| MF-03 | Full-text search across chats in Arabic and English, with normalization | Requested. Arabic without normalization misses most matches. | Essential | R1, T-R1-DATA-03 |
| MF-04 | Encrypted backup export and restore | In R1 the phone is the only copy of the user's history. | Essential | R1, T-R1-DATA-04 |
| MF-05 | Schema migrations with downgrade refusal and pre-migration snapshot | An upgrade must never brick the store. | Essential | R1, T-R1-DATA-02 |
| MF-06 | Memory screen: list, search, edit, forget, see source, pause memory, incognito chat | Automatic memory without visible control is a privacy failure. | Essential | R1, T-R1-UI-06 |
| MF-07 | Usage and cost view, with per-provider monthly budget and hard stop | Requested. Live voice can cost dollars per hour. | Essential | R1, T-R1-PROV-07 |
| MF-08 | App lock (biometric or OS passcode) and lock-screen notification redaction | Personal memory on a shared device | Essential | R1, T-R1-SEC-02 |
| MF-09 | Diagnostics screen and a redacted log bundle the user exports by hand | Support without telemetry | Essential | R1, T-R1-CORE-06 |
| MF-10 | Offline behavior: browse, search and draft. Queued sends need explicit confirmation. | Mobile reality | Essential | R1, T-R1-CORE-03 |
| MF-11 | English and Arabic UI with full RTL, Arabic fonts and bidi-safe Markdown | Requested bilingual product | Essential | R1, T-R1-UI-02, T-R1-UI-12 |
| MF-12 | Accessibility: screen reader labels, dynamic type, keyboard navigation on desktop, captions in live voice | Store review and a real audience | Essential | R1, T-R1-UI-12 |
| MF-13 | Store compliance: privacy labels, data safety form, encryption export answer, Play AI-content report flow | Distribution blocker | Essential | R1, T-R1-REL-01 |
| MF-14 | "Limitations" page that states each R1 limit (no sync, no background T3 on phones, no in-process local model) | Honest positioning | Essential | R1, T-R1-REL-01 |
| MF-15 | Approval sheet showing the exact payload of T3 and MCP writes | Safety for delegated work | Essential | R1, T-R1-SEC-04, T-R1-UI-06 |
| MF-16 | Activity inbox: reminders fired, T3 runs settled, inputs needed, uncertain effects | One place to catch up | Essential | R1, T-R1-NOTIF-02 |
| MF-17 | Conversation export as Markdown and JSON | Ownership and portability | Strongly recommended | R1, T-R1-CORE-04 |
| MF-18 | Read-only device calendar context ("what's on today") | High value, low risk, and it needs no OAuth | Strongly recommended | R1, T-R1-TOOL-03 |
| MF-19 | Web research: provider-native search tool plus URL reader | A frequent assistant need | Strongly recommended | R1, T-R1-TOOL-02 |
| MF-20 | Per-space custom instructions and default model | Lightweight profiles (R-AGENT-01 lite) | Strongly recommended | R1, T-R1-CORE-04 |
| MF-21 | Desktop update check against signed static release metadata | macOS builds outside the App Store need an update path | Strongly recommended | R1, T-R1-CI-04 |
| MF-22 | Prompt templates and quick actions (summarize, translate, rewrite) | Token-efficient shortcuts | Strongly recommended | R1, T-R1-UI-04 |
| MF-23 | Share sheet into Kira (text, URL, image, PDF) | Daily capture path | Strongly recommended | R1, T-R1-UI-04 using `kira-share` |
| MF-24 | Notes and checklists as native tool targets | Memory alone is not a task list | Strongly recommended | R1, T-R1-TOOL-01 |
| MF-25 | Multi-device sync and Kira Home host | Users expect continuity | Safe to defer | R2 |
| MF-26 | Background T3 monitoring with push to phones | Needs a host or a relay | Safe to defer | R2 (Kira Home) |
| MF-27 | Gmail and Google Calendar write connectors | Restricted-scope review and CASA cost | Safe to defer | R2 |
| MF-28 | Recurring reminders with missed-run policy | Single reminders cover R1 | Safe to defer | R2 |
| MF-29 | Cascaded voice (STT, then any LLM, then TTS) for live mode | Native speech-to-speech covers R1 | Safe to defer | R2 |
| MF-30 | On-device embeddings | Provider embeddings cover R1 | Safe to defer | R2 |
| MF-31 | Windows and Linux distribution | Built in CI from R1, distributed in R2 | Safe to defer | R2 |
| MF-32 | Home-screen widgets and watch apps | Nice glanceable surface | Safe to defer | R2 |
| MF-33 | Direct ACP coding agents and the desktop companion | T3 covers coding in R1 | Advanced | R3 |
| MF-34 | Multi-step workflows and multi-agent delegation | R-AGENT-02 | Advanced | R3 |
| MF-35 | In-process local LLM | R-RUNTIME-01 full form | Advanced | R4 |
| MF-36 | A2A federation, template discovery, proactive briefings | R-AGENT-03, R-DISCOVERY-01 | Advanced | R4 |

## 3. Risk register (Phase 1)

Probability (P) and impact (I) are rated L, M or H. Each risk names an owner task and a falsifier or trigger.

| ID | Risk | P | I | Mitigation | Trigger and owner |
| --- | --- | --- | --- | --- | --- |
| K-R01 | The T3 outside-agent API changes before R1 ships. T3 is at v0.1.x, with nightly builds daily. | H | H | Pin a minimum (v0.1.13) and a tested range. Contract tests run against a pinned T3 in CI. `orchestrator_capabilities` and `serverInfo.version` are checked on connect. Kira degrades to read-only on an unknown major change. | A CI contract test fails against a new T3 stable. T-R1-QA-02 |
| K-R02 | Mobile OAuth to T3 fails because custom schemes are refused | M | H | `https` App Link or Universal Link on a Kira static domain. An in-app loopback listener is the spike alternative. | Spike T-R1-T3-01 cannot complete pairing on both phones. If both routes fail, R1 offers T3 on desktop only and mobile gets read through a desktop Kira export (documented). |
| K-R03 | A phone cannot reach the desktop T3 over `https` (LAN `http` cannot complete OAuth) | H | M | Supported routes: Tailscale HTTPS (`tailscale serve`), T3 Connect (disclosed third-party relay), or an `https` reverse proxy the user runs. The setup wizard detects each and explains it. | Usability test shows median setup above 10 minutes. T-R1-UI-07 |
| K-R04 | Live voice latency or echo cancellation is poor on some devices | M | H | Platform voice processing (VPIO and `VOICE_COMMUNICATION`). Measure in spike T-R1-VOICE-01. A WebRTC transport stays ready behind the `VoiceTransport` interface. Push-to-talk fallback. | p95 voice-to-first-audio above 1.2 s, or self-interruption on the device matrix |
| K-R05 | Arabic speech quality is not documented for OpenAI Realtime, and Gemini Live's Arabic listing is unconfirmed | H | M | Arabic support is claimed per route only after the Arabic eval suite passes (T-R1-QA-03). The UI shows the language support state per route. | Arabic WER or intent accuracy below target |
| K-R06 | Automatic memory stores wrong or sensitive facts | M | H | Precision-first extractor with a confidence threshold. Sensitive categories need confirmation. Provenance on every item. Memory screen and pause control. Eval gate AT-AMEM-01. | Eval precision below 0.90, or any invented memory in red-team set |
| K-R07 | The Play in-app AI report needs a publisher intake ([ADR-009](../decisions/distribution-and-licensing.md)) | H | M | Smallest compliant intake: a static form endpoint that stores the report (content hash, category, optional user text) with 90-day retention. This is the only publisher endpoint, as ADR-009 proposes. iOS and macOS are not blocked. | ADR-009 is not accepted by M7. Play listing waits; Android ships via direct APK only if the user approves that. T-R1-REL-01 |
| K-R08 | NativeCmpKit preview APIs change, or a component is missing | M | M | The user controls the library. Kira wraps every component in `ui/designsystem`, so call sites never touch NativeCmpKit directly. Gaps go upstream or become Kira-local components. | A breaking change in a NativeCmpKit release. T-R1-UI-01 |
| K-R09 | ui-test-actions has no LICENSE, and its fast releases could break CI | M | M | Pin by commit SHA. The user adds a LICENSE (owner action). The action is vendored in a private fork only if a license allows. Workflows are YAML replay, so a runner change is contained. | Unpinned change or a missing license at M7. T-R1-CI-02 |
| K-R10 | SQLCipher, FTS5 and the vector path differ by platform build | M | H | Spike T-R1-DATA-01 proves all three platforms, including FTS5, `PRAGMA cipher_version` and crash durability, before schema work starts. | Any platform fails. That platform falls back to SQLite3MultipleCiphers. |
| K-R11 | Provider subscription sign-in is expected but not permitted | H | M | Offer only issuer-sanctioned routes. The limitations page explains that Claude and Gemini subscriptions cannot be used and that T3 lets subscription coding agents run under their own official clients. | Issuer policy changes. Re-verified at T-R1-PROV-06 and each release. |
| K-R12 | Sign in with ChatGPT eligibility or registration is not granted | M | L | The feature flag ships disabled. An API key is the OpenAI route. | No approval by M7. SIWC moves to R1.x or R2. |
| K-R13 | Phone OS kills or delays background refresh | H | M | Never promise background T3 monitoring on phones. Reminders use OS-scheduled local notifications. The desktop tray or menu-bar app is the R1 monitor. | User reports missed T3 alerts on a phone. This is expected and documented. R2 Kira Home fixes it. |
| K-R14 | Token costs exceed targets | M | M | Token benchmark gate (AT-TOK-01). Prompt-cache-friendly prompt layout. A small model for routing and extraction. Summaries. | Benchmark median above target at M3 |
| K-R15 | Prompt injection from T3 transcripts, web pages or MCP results triggers writes | M | H | Taint propagation. Consequential tools always need approval on screen. Approval binds the exact payload. Injection red-team suite (AT-SEC-20). | Any red-team case dispatches without approval |
| K-R16 | App Store review rejects the MCP `stdio` mechanism or downloadable tools | L | M | `stdio` is desktop only. iOS uses remote MCP only. MCP tools are remote services, not executable code downloaded into the app. | Review feedback |
| K-R17 | Losing the phone loses all data | M | H | Backup reminders and an encrypted export to a user-chosen location. The R1 limitation is stated plainly. | Backup older than 14 days triggers a nudge. T-R1-DATA-04 |
| K-R18 | Real-time voice cost surprises the user | M | M | Live cost meter, per-session and monthly caps, mini model by default, idle auto-hang-up | Cap reached in usability test without warning |
| K-R19 | Single owner bandwidth: one person reviewing a 71-task plan | H | M | Milestones are thin vertical slices. Each milestone ends in a usable build. Parallel lanes are documented. | Milestone slips over 30% |
| K-R20 | Hardware evidence gaps: CI has no physical devices | H | M | Physical-device matrix runs by hand. Evidence is recorded in the qualification record with device model and OS. Nothing is labeled verified without it. | Missing record at M8. T-R1-REL-02 |

## 4. Risks deliberately accepted for R1

- No multi-device sync (K-R17 plus MF-25).
- No push notifications to phones.
- Phone-side T3 monitoring only while the app is open or the OS grants refresh time.
- No in-process local LLM, so the offline floor is browse, search and draft only.
- Provider-side retention of prompts follows each provider's own policy, which Kira discloses but cannot change.
