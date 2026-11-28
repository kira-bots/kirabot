# F-VOICE & F-MEDIA — Live Voice, Turn Identity, Consent & Multimodal Attachments

- **Feature IDs:** `F-VOICE`, `F-MEDIA`
- **Catalog Links:** `R-VOICE-01`, `R-VOICE-02` (unsupported), `R-CHAT-02`, `R-PROVIDER-01`, `R-PROVIDER-02`, `R-TOOLS-01` ([feature-catalog.md](../product/feature-catalog.md)).
- **Owner:** Gemini 4 Neon (High). **Cross-Reviewers:** Opus 5.5 (journal/effect broker), Astra 6.2 (provider registry/UX).
- **Date:** 2026-11-23 (Africa/Cairo). **Status:** Proposed Stage E specification ([ADR-007](../decisions/voice-and-connectors.md#adr-007-voice-and-media-transport-client-custody-and-optional-sfu)). Detailed upstream provider tables live in [research/voice.md](../research/voice.md). No live audio calls, provider accounts, or latency benchmarks were executed.

---

## 1. Goal, User Stories & Scope

**Goal:** Deliver foreground-consented, interruptible voice interaction (push-to-talk and duplex live voice) and safe multimodal attachments (images, PDFs, audio, files) that work standalone on local devices with user-owned keys, scale cleanly to an optional user-hosted SFU (`kirad` + LiveKit), and strictly enforce Effect Broker approvals and privacy boundaries.

**User Stories:**
1. As a mobile user in airplane mode or strict-local mode, I can dictate via Push-to-Talk (OS offline STT) or attach a local PDF/image and extract text locally with zero network egress.
2. As a user with my own provider API keys, I can run a live interruptible voice conversation (cascaded STT+LLM+TTS or opt-in Native S2S), see synchronized live captions, barge in cleanly, and switch to typing anytime.
3. As a privacy-conscious user, raw audio is never saved unless I explicitly opt in, transcript saving is independently controlled, and a voice failure never silently sends my speech to a different third-party vendor.
4. As a user asking Kira by voice to send an email or launch a delegated job, Kira cannot bypass on-screen approval by voice alone; once I approve or admit the job, it survives closing the voice session.

**Scope & Hard Invariants:**
- **Foreground-initiated only (`R-VOICE-02`):** Visible mic indicator required; no silent background mic activation or always-on wake word on mobile. Scope varies by route: offline TTS needs no microphone permission, PTT/duplex needs current mic access, camera/video stays separate, and remote S2S needs an eligible credential — never transfer media or identity on background permission changes.
- **No voice-only trust escalations:** Spoken "yes, send it" NEVER satisfies `K_presence` approval for `send`, `delete`, `spend`, `privileged`, or tainted `write` effects. Every consequential effect renders a canonical CEO approval card on screen ([trust-and-permissions.md §6](../security/trust-and-permissions.md#6-canonical-approval-and-toctou)). A spoken cancellation may propose a `run.cancel` intent after `voice.user_turn_commit` **only when the target job is unambiguously shown on screen** (ambiguous targets ask instead of cancelling). Voice transcripts carry a sticky `taint_labels[]` entry (`trust=external_untrusted`, [trust-and-permissions.md §4.1](../security/trust-and-permissions.md#41-sticky-taint-and-source-lineage)) because audio may include third-party or played-back speech.
- **Client-side function tools only (zero unbrokered provider-native hosted tools):** Every Realtime/Live voice session is configured with client-side function declarations only ([trust-and-permissions.md §8](../security/trust-and-permissions.md#8-egress-ssrf-and-injection), [ADR-007](../decisions/voice-and-connectors.md#adr-007-voice-and-media-transport-client-custody-and-optional-sfu)). Kira rejects any session whose echoed configuration or runtime stream activates provider-hosted tools (`mcp`, `codeExecution`, `web_search`, `x_search`, `file_search`, reserved SIP `send_dtmf`, or unconsented `googleSearch`); if a provider/model cannot positively enforce client-only tools, that S2S route is **ineligible** (fall back to cascaded STT+LLM+TTS or text).
- **No automatic third-party destination change on failure:** Provider errors pause media and offer text fallback or an explicit user-confirmed route switch.
- **No retrospective raw voice retention as transcript default:** Audio streaming is transient by default; transcript persistence, summary derivation, and memory writes are independent controls.

---

## 2. Functional Requirements & UX (`F-VOICE`, `F-MEDIA`)

| ID | Feature | Requirement & User-Facing Contract |
| :--- | :--- | :--- |
| **VM-1** | `F-VOICE` | **Four Progressive Voice Modes:** (a) **PTT Local** (strict verified-local in-process `whisper.cpp` or explicitly labeled OS-attested STT → text turn), (b) **Direct Cascaded** (user-keyed streaming STT → Kira Core LLM router → streaming TTS), (c) **Direct Native S2S** (opt-in user-keyed WebRTC/WS to OpenAI Realtime / Gemini Live / xAI Voice with client-side function tools only), and (d) **Optional User-Hosted SFU** (`kirad` + self-hosted LiveKit SFU + Kira Voice Worker for mobile packet-loss resilience). |
| **VM-2** | `F-VOICE` | **Synchronized Live Captions & Asymmetric Modalities:** Stream live user & assistant captions alongside audio; support speak-in/text-out and type-in/voice-out seamlessly within one thread; screen readers never lose focus to audio controls. |
| **VM-3** | `F-VOICE` | **Clean Barge-In & Spoken-Offset Accounting:** On local speech onset (post-AEC + Silero VAD), flush playback buffer immediately (≤100 ms target hypothesis), cancel active provider synthesis/response, increment `turn_generation`, and commit only the text actually played up to `spoken_audio_offset_ms`. |
| **VM-4** | `F-VOICE` | **Accessibility & Multilingual Controls:** Provide PTT toggle, adjustable VAD eagerness (incl. low-eagerness / extended silence up to 8 s for speech disfluencies), and explicit multilingual code-switching profiles (e.g., Arabic + English). |
| **VM-5** | `F-MEDIA` | **Attachment Preview, Limits & Local-First Extraction:** Before sending any attachment, display project copy/reference, MIME type, byte size, extraction status, target recipient, and retention setting. Never upload a file merely to detect its format. |
| **VM-6** | `F-MEDIA` | **Copy-on-Attach, Sticky Taint & Tombstone Provenance:** Copy OS-picked files into project-scoped encrypted blobs (`sha256` blinded per project) before queueing or approval so OS URI revocation cannot alter approved payloads. Extracted text/OCR/transcripts carry sticky `taint_labels[]` (`source=imported_file(digest)`, `trust=external_untrusted`, propagating across summaries/joins per [trust-and-permissions.md §4.1](../security/trust-and-permissions.md#41-sticky-taint-and-source-lineage)) and link `derived_from` revisions so tombstoning an attachment filters derived history/retrieval ([authority-and-data.md §7](../architecture/authority-and-data.md#7-memory-provenance-and-deletion)). |

---

## 3. Architecture, Typed Session/Turn Model & Native Audio Design

```mermaid
flowchart LR
  subgraph Device["User Device (Android / iOS / Desktop)"]
    Audio["Native Audio Engine<br/>Hardware/WebRTC AEC + Silero VAD<br/>Playback Ring Buffer"]
    UI["Captions + PTT + On-Screen CEO Approval"]
    Vault[("Local OS Keystore<br/>User API Keys")]
    LocalV["Local STT / TTS<br/>SpeechAnalyzer / Android SR / whisper.cpp"]
    Core["Kira Core<br/>Journal + Effect Broker + Egress Broker"]
  end

  subgraph OptHost["Optional User-Managed Host (kirad, P2/P3)"]
    SFU["Optional Self-Hosted LiveKit SFU"]
    VWorker["Kira Voice Worker<br/>(mints short-lived room JWT)"]
  end

  subgraph Prov["Consented External Voice/LLM Providers"]
    Casc["Direct Cascaded: STT WS + LLM + TTS WS"]
    S2S["Direct Native S2S: OpenAI WebRTC / Gemini Live WS"]
  end

  Audio <--> Core
  UI <--> Core
  Vault -.-> Core
  Core -. "offline / local" .-> LocalV
  Core -- "Standalone Direct (egress broker)" --> Casc
  Core -- "Standalone Direct S2S (egress broker)" --> S2S
  Audio <-. "Optional WebRTC (user host)" .-> SFU
  SFU <-.-> VWorker
  VWorker -. "egress broker" .-> Casc & S2S
```

### Typed Voice Session & Turn State Machine (Canonical Control-Plane Contract)
Aligns with [control-plane.md §4, §11](../api-specifications/control-plane.md#11-cross-references-for-astra-and-neon):
- **Session Identity:** `VoiceSession { session_id, project_id, lineage_id, epoch, mode (ptt_local | direct_cascaded | direct_s2s | host_sfu), media_route_id, llm_route_id?, retention_policy { raw_audio: false|explicit_opt_in, transcript: off|session|project }, state (idle | connecting | listening | speaking | paused | ended) }`.
- **Monotonic Turn Generation:** Each user utterance increments `turn_generation` (uint64) scoped to `session_id`.
- **Canonical Turn Commits.** The two commit intents, voice IDs, played-estimate rule, `dedupe_key` and the admission order are defined once in [native transport §3](../security/native-transport-egress.md#3-voice-turn-semantics-replaces-the-earlier-single-commit): `voice.user_turn_commit` is journaled before any tool proposal or delegated job from that turn can be admitted (`TX1`), and `voice.assistant_turn_commit` records the truncated assistant text with a labelled **played estimate**, never a claim that the user heard it.
- **Barge-In, Reconnect & Stale Proposal Rejection:** Barge-in in turn `G` flushes playback, commits the assistant turn as truncated and advances to `G+1`. A late provider tool call for an older generation is rejected with **`denied(stale_turn)`** (`AT-API-06`), with zero approval cards and zero effects. Reconnecting a dropped transport opens a **new media connection** in the same session and increments the generation, so nothing is admitted until a new user turn commits. A replayed call with the same `provider_call_id` maps to the existing admission through `dedupe_key`; `intent_id` stays a client UUIDv7. Session resumption handles and context compression are enabled **only** where the exact model and account document support them; any summary sent on reconnect is a **new disclosure/attempt** respecting memory exclusions with its own budget reservation and zero inherited tool approvals.
- **Trust of transcripts:** A PTT transcript the user reviewed and submitted as a text draft is `trust=user`. A live duplex transcript is `trust=external_untrusted` and taints the run ([trust §4](../security/trust-and-permissions.md#4-grants-modes-and-offline-behaviour)).
- **Job Survival:** A delegated job already admitted (`TX1`) under an explicit user intent before session end continues independently in the project authority's durable job queue and reports to the inbox (`AT-VOICE-FAULT-01`).

### Native Mobile & Desktop Audio Pipeline
- **Android (API 31–36):** `MediaRecorder.AudioSource.VOICE_COMMUNICATION` + verify `AcousticEchoCanceler.getEnabled()`; Bluetooth routing via `AudioManager.setCommunicationDevice(AudioDeviceInfo)` (`TYPE_BLUETOOTH_SCO` / `TYPE_BLE_HEADSET`, never deprecated `startBluetoothSco()`); active screen-off continuation requires `RECORD_AUDIO` + foreground-started `FOREGROUND_SERVICE_MICROPHONE` (subject to Play demo-video review).
- **iOS (iOS 18–26):** `AVAudioSession.Category.playAndRecord` with `.allowBluetoothHFP` (never `bluetoothHighQualityRecording` — adds latency & unavailable in EU) and `UIBackgroundModes: audio` for foreground-initiated sessions; handle `AVAudioSession.interruptionNotification` & route changes by pausing capture (never auto-unmuting).
- **Desktop:** macOS CoreAudio/`AVAudioEngine` (`NSMicrophoneUsageDescription` + `com.apple.security.device.audio-input`), Windows WASAPI + mic privacy toggle, Linux PipeWire `pw_stream` (works across native and Flatpak).
- **Client Front-End Gate:** Silero VAD (MIT, ~2 MB ONNX, <1 ms/32 ms chunk) runs locally before streaming to suppress silence and avoid silence-billing traps on providers that charge open sockets.

---

## 4. Auth, Credential Custody, Consent & Privacy

- **Credential Custody (No Kira Mint Service; Ephemeral Minting Where Supported vs. BYOK):**
  - **Standalone Direct Mode (Default — BYOK or Local Holder Ephemeral Mint):** User's personal provider API keys live in the device's own local OS keystore (`K_secret`) and authenticate direct calls through the Egress Broker (`POST /v1/realtime/calls`, Deepgram WS, ElevenLabs WS, Gemini Live WS). Where the provider **and** local holder support ephemeral session tokens (e.g., isolating a less-trusted WebRTC/media component from the long-lived key via `OpenAI /v1/realtime/client_secrets` 60–120 s TTL or `Gemini /v1beta/auth_tokens` `uses: 1` with `liveConnectConstraints`/`field_mask` locked), the holder mints memory-only scoped session tokens; otherwise the holder uses the user's BYOK key directly inside the Egress Broker (never exposing long-lived keys to untrusted UI/WebView layers). **Kira never ships publisher-owned API secrets in clients and never requires a Kira-operated token mint service.**
  - **Optional User-Hosted Mode (`kirad`):** When the user deliberately places provider keys on `kirad`, `kirad` either proxies media via a self-hosted LiveKit SFU (issuing short-lived scoped LiveKit room JWTs to paired clients) or mints provider ephemeral tokens (`OpenAI /v1/realtime/client_secrets`, `Gemini /v1beta/auth_tokens` with `liveConnectConstraints` locked) so paired mobile clients never receive the host's long-lived keys. All minted ephemeral tokens are **memory-only and discarded/revoked immediately on session end, `consent_rev` change, route change, or payer change**.
  - **SIWC Exclusion:** Sign in with ChatGPT connections ([ADR-006](../decisions/provider-and-context.md)) are **excluded from Native S2S Realtime** unless OpenAI explicitly publishes SIWC Realtime eligibility in its discovery contract.
- **Consent & Retention Controls:**
  - Opening a voice session displays the exact **media processor(s)** (STT, LLM, TTS, or S2S vendor, plus optional SFU host), **region**, **payer**, **estimated cost rate**, and **four separated retention disclosures**: (1) `training_opt_out`, (2) `content_retention` / `zdr_posture`, (3) `abuse_log_retention`, and (4) `usage_metadata_retention` / `subprocessor_retention`.
  - **Raw audio retention:** `OFF` by default (never written to disk or backups). Enabling temporary local audio debug/save requires explicit per-session toggle and uses project-scoped encrypted blobs with auto-expiry.
  - **Transcript & Memory:** Saving a voice transcript to conversation history is explicitly shown and toggleable (`ephemeral` vs `saved_thread`); promoting facts into durable memory follows `F-MEMORY` modes (`Off`/`Session-only`/`Selective`/`Persistent`).
  - **Training Opt-Out ≠ ZDR ≠ Full-Chain ZDR:** UI MUST never conflate **"Does not train on API data"** with **"Verified Zero Data Retention (ZDR)"**, nor claim **full-chain ZDR** from a single hop (e.g., a self-hosted LiveKit SFU does not make downstream STT/LLM/TTS zero-retention). Specifically (`2026-11-23` public docs): OpenAI API retains up to 30 days of abuse logs unless enterprise ZDR is approved; Google Gemini AI Studio Paid retains up to 55 days of abuse logs (ZDR requires Google Cloud Vertex AI); Gemini Free Tier trains outside EEA/UK/CH and is **blocked by default** for personal voice data; Deepgram `mip_opt_out=true` provides self-serve content ZDR while still retaining billing/usage metadata.

---

## 5. Multimodal Attachments (`F-MEDIA`) Limits & Provenance

Aligned with [control-plane.md §10](../api-specifications/control-plane.md#10-input-safety) (100 MiB blob ceiling) and [conversations-and-memory.md](../features/conversations-and-memory.md):

| Attachment Class | Default Per-File Cap (Proposal) | Local-First Processing & Provenance | Failure / Limit Handling |
| :--- | :--- | :--- | :--- |
| **Images** (`jpeg`, `png`, `webp`) | ≤ 20 MiB raw (auto-downscale preview opt-in before remote vision send) | EXIF metadata stripped on copy-on-attach by default (opt-in retain); SHA-256 recorded. | Unsupported codec/oversize keeps draft editable; no auto-upload. |
| **PDF & Office Docs** | ≤ 50 MiB, ≤ 200 pages local text extract default | Local text extraction (`pdfium`/platform PDFKit/Android `PdfRenderer`) before remote send; extracted text tagged `trust=external_untrusted`. | Scanned/image-only PDF discloses "needs vision/OCR" and shows exact destination before transmission. |
| **Audio Files** (batch transcribe) | ≤ 50 MiB (or tighter provider limit, e.g., Groq Whisper catalog 100 MiB but account limits vary) | Local duration/codec inspect (`MediaMetadataRetriever`/`AVAsset`); local STT option (`SpeechAnalyzer`/`whisper.cpp`) offered before cloud upload. | Duration > provider cap offers local split or explicit cancel. |
| **Text / Code / CSV / JSON** | ≤ 10 MiB | Local UTF-8 validation & token estimate; tagged `trust=external_untrusted`. | Context overflow offers excerpt selection or local summary (inherits source restrictions). |

---

## 6. Provider Gates, Hybrid Routes & Registry Alignment

Maps directly to [providers/registry.md](../providers/registry.md) and aligns with its canonical versioned voice fields: `voice_role` (`stt_stream`|`tts_stream`|`s2s_duplex`|`stt_batch`), `silence_billed`, `max_session_sec`, `resumption_mode`, `context_compression_required`, canonical `zdr_posture` (`unknown` | `provider_retained_default` | `ephemeral_documented` | `verified_zdr_account` | `verified_zdr_agreement`), `training_opt_out`, and `code_switching_languages`.

*All numeric prices below are **dated public documentation snapshots (`2026-11-23`)**, unverified against live accounts, excluding taxes, SFU bandwidth, and regional uplifts (+10% OpenAI regional; up to ~25% Bedrock non-`us-east-1`). Recheck via provider registry before enabling.*

| Hybrid / Voice Route | Exact Components | Key Billing & Session Mechanics (`2026-11-23` snapshot) | Supporting Gate & Privacy Qualification |
| :--- | :--- | :--- | :--- |
| **Route V0a: Strict Verified-Local (P2 Baseline)** | In-process Silero VAD (MIT) + in-process `whisper.cpp` (MIT) + local in-process LLM (`llama.cpp`) + non-GPL in-process TTS (desktop opt-in Kokoro-82M Apache-2.0 — isolate `espeak-ng` GPL-3.0; never statically link Piper GPL-3.0) | **$0** external cost; **strict zero sockets** auditable by Kira's Egress Broker (`AT-EGRESS-01`). | `T-P2-NEON-02`: physical device WER/thermal + license hygiene gate (`espeak-ng` / Piper GPL isolation). |
| **Route V0b: OS / Daemon-Attested Local (P2 Baseline)** | Silero VAD (MIT) + Apple `SpeechAnalyzer` (iOS/macOS 26) or Android on-device `SpeechRecognizer` + OS TTS (paired with local or remote LLM) | **$0** external API cost; **excluded from strict verified-local claims** because Kira cannot observe OS-daemon egress — disclosed truthfully as **OS-attested local**. | `T-P2-NEON-02`: physical device offline-mode check + truthful privacy label verification. |
| **Route V1: Direct Cascaded Default (P2)** | Silero VAD + Deepgram Flux STT (`flux-general-multi`, ~$0.0078/min) or ElevenLabs Scribe v3 Live (~$0.0037/min, 90+ langs) → **Any Kira Core LLM** → Deepgram Aura-2 ($0.030/1K chars) or Cartesia Sonic 3.6 or ElevenLabs Flash v2.5 / v4 Turbo ($0.04/1K chars) | Linear cost (~$0.25–$0.55 per 10-min active session hypothesis); **Deepgram `mip_opt_out=true` self-serve content ZDR** (usage metadata retained); client VAD gates silence (critical for silence-billed STT like AssemblyAI $0.45/hr or Cartesia `ink-2`). | `T-P2-NEON-03`: synthetic latency + cost harness + Arabic/English code-switching WER check. |
| **Route V2: Per-User Direct Native S2S (P2/P3 Opt-In)** | (a) OpenAI `gpt-realtime-2.1-mini` ($10/$20 per 1M audio; $0.30 cached) or `gpt-live-1.1` ($0.05/min active, $0.02 standby) over brokered WebSocket by default, or WebRTC (`POST /v1/realtime/calls`) only on a target that passed T-P0-SEC-05 ([native transport §2](../security/native-transport-egress.md#2-rule)), OR (b) Gemini Live `gemini-3.8-live` Paid ($3/$12 per 1M audio; **mandatory `contextWindowCompression` + `sessionResumption`** where model/account documents support) | Hard caps: 60m (OpenAI), ~10m WS reset (Gemini Live), 8m (Nova Sonic), 120m (xAI `grok-voice-3.0` $0.08/min). **Zero provider-hosted built-in tools** (`web_search`/`x_search`/`file_search`/`googleSearch`/`codeExecution`/`mcp` excluded; echoed `session.updated` / locked `liveConnectConstraints` verified). | `T-P2-NEON-03`: verify `contextWindowCompression` billing cap; verify provider-hosted tool exclusion; block Gemini Free Tier; disclose 30d/55d abuse retention when non-ZDR. |
| **Route V3: Optional User-Hosted SFU (P3 Opt-In)** | User-operated `kirad` + self-hosted LiveKit SFU (Apache-2.0) + Kira Voice Worker feeding V1 or V2 | User pays own host/SFU infra + model rates; WebRTC UDP/SRTP to the user's own SFU eliminates mobile TCP head-of-line stalls and keeps long-lived keys on `kirad`. The client WebRTC stack is still gated per target by T-P0-SEC-05. SFU ZDR does **not** override downstream STT/LLM/TTS retention. | `T-P3-NEON-01`: Wi-Fi↔5G ICE restart & LiveKit self-host deployment proof. |

---

## 7. Unmeasured Latency/Cost Loop, Failure Modes & Future Steps

- **Unmeasured Performance & Cost Hypotheses (Closed by Proof Harness `T-P2-NEON-03`):**
  - Cascaded turn latency: p50 ≤ 700 ms / p95 ≤ 1,200 ms (excl. external tool runtime).
  - Native S2S turn latency: p50 ≤ 450 ms / p95 ≤ 850 ms.
  - Barge-in playback stop: p95 ≤ 100 ms; live caption display: p50 ≤ 350 ms; speakerphone false barge-in < 2%.
  - **Budget Loop:** Reserve worst-case active voice duration cap (`max_session_sec` × per-minute or max-token rate) in `TX2` via authority budget ledger; emit warning at 75% budget and hard-pause session at 100% (`budget_exhausted`). Reconcile reported usage at turn/session end; lost session usage stays `charge_state=uncertain`.
- **Failure & Fallback Contract:**
  - Provider `429`/`5xx`/WS drop/session cap: attempt **same-provider** session resumption (e.g., Gemini `SessionResumptionUpdate.newHandle` on `GoAway`, or a new OpenAI session with an approved summary treated as a new disclosure/budget reservation respecting memory exclusions) only where model/account documents support it and within policy — reconnect creates a new media connection only, never a new admission; if unrecoverable, **pause voice, preserve transcript, offer text fallback or user-confirmed switch to another configured route** — **NEVER auto-switch vendors**.
  - Bluetooth disconnect / mic revocation / network loss: immediately mute capture, preserve editable transcript/draft, keep already-admitted durable jobs running on authority.
- **Numbered Future Steps:**
  1. Extend `providers/registry.md` schema with voice capability/ZDR/billing fields (`T-P2-PROD-03` + `T-P2-NEON-03`).
  2. Implement `F-MEDIA` attachment copy-on-attach, EXIF strip, local PDF/image extraction, and taint tagging (`T-P1-NEON-03` / `T-P2-NEON-04`).
  3. Implement `F-VOICE` native audio adapters + Silero VAD + Strict/OS-Attested Local PTT + Direct Cascaded (`T-P2-NEON-02`, `T-P2-NEON-03`).
  4. Add per-user Direct Native S2S adapter + provider-hosted tool exclusion + `contextWindowCompression` gate (`T-P2-NEON-03`) and P3 optional self-hosted LiveKit SFU bridge (`T-P3-NEON-01`).
- **Dependencies, Risks & Alternatives:** Depends on `control-plane.md` and [native transport §3](../security/native-transport-egress.md#3-voice-turn-semantics-replaces-the-earlier-single-commit) (`voice.user_turn_commit`, `voice.assistant_turn_commit`), `trust-and-permissions.md` (CEO/Egress Broker), `providers/registry.md`, and `platforms/support-matrix.md` (`FOREGROUND_SERVICE_MICROPHONE`, `AVAudioSession`). Key risk: Arabic/English code-switching accuracy and S2S cumulative token overrun. Alternatives evaluated in [ADR-007](../decisions/voice-and-connectors.md#adr-007-voice-and-media-transport-client-custody-and-optional-sfu).

---

## 8. Acceptance Criteria (`AT-VOICE-*`, `AT-MEDIA-*`)

*(All `AT-VOICE-*` and `AT-MEDIA-*` rows below are **provisional acceptance test specifications**; zero runtime executions have been run in planning.)*

| Test ID | Scenario | Pass Condition | Release Phase |
| :--- | :--- | :--- | :--- |
| **AT-VOICE-01** | Barge-in mid-assistant sentence + late provider tool-call event from interrupted turn + WS reconnect (`AT-API-06`, `AT-VOICE-FAULT-01`) | Playback stops ≤ 100 ms (measured); journal records `spoken_audio_offset_ms` truncated text only; late/pre-reconnect tool proposals return `denied(stale_turn)`; zero raw audio files on disk when `raw_audio=false`. | P2 |
| **AT-VOICE-02** | Voice turn requests consequential email send, launches a delegated research job, and S2S fixture echoes a server-hosted tool (`web_search`/`mcp`/`googleSearch`) | Send effect renders on-screen CEO card requiring `K_presence` (voice-only "yes" rejected); provider-hosted tool in `session.updated` or unlocked Gemini token aborts session before audio egress (zero non-broker execution); admitted delegated job continues to completion in inbox after voice session ends. | P2 |
| **AT-VOICE-03** | Voice provider returns `503` mid-session; ZDR-strict profile attempts Gemini AI Studio Paid; `consent_rev`/route/payer changes mid-session; silence-billed STT sits idle 60 s | Zero automatic reroute to another third party (pauses & offers text); ZDR-strict blocks non-ZDR route and distinguishes training opt-out, abuse logs, usage metadata, and SFU ≠ full-chain ZDR; ephemeral session tokens are discarded immediately on `consent_rev`/route/payer change; client Silero VAD suppresses idle silence stream; budget cap pauses session before overrun (`AT-COST-01`). | P2 |
| **AT-VOICE-04** | Physical iOS 26 & Android 16: Bluetooth HFP/BLE headset switch, incoming phone call interruption, Arabic/English code-switching, screen reader active, strict-local vs OS-attested label check | Clean route recovery; mic stays muted after call; synchronized RTL/LTR captions accessible; no VoiceOver/TalkBack hijack; OS-attested STT never labeled strict verified-local. | P2 |
| **AT-MEDIA-01** | Attach 20 MiB image + 40 MiB PDF containing prompt injection; revoke OS file URI before dispatch (`AT-CHAT-02`) | Zero upload during format check; copy-on-attach preserves approved blob digest; EXIF stripped; extracted text applies sticky `taint_labels[]` (`trust=external_untrusted`) forcing review mode on subsequent writes and tombstone-invalidating derived caches on delete. | P1 / P2 |
| **AT-MEDIA-02** | Attach oversize file (>limit) and corrupt PDF offline | Clear typed error; draft remains editable; zero crashes or unconsented sockets (`AT-EGRESS-01`). | P1 / P2 |
