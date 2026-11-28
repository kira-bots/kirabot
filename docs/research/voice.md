# Multimodal & Live Voice Research (Phase A/B)

- **Owner:** Gemini 4 Neon (High)
- **Planning Date / Source Access Date:** 2026-11-23 (Africa/Cairo)
- **Status:** Phase A/B Discovery & Feasibility (no full specifications or ADRs yet; no live provider calls, latency measurements, or device audio tests performed)
- **Scope:** Verified provider capabilities, realtime WebRTC/WebSocket/HTTP/2 limits, native speech-to-speech vs. cascaded STT+LLM+TTS vs. local/on-device voice stacks, VAD/barge-in, session resumption and failovers, noise/Bluetooth/language/accessibility constraints, ephemeral credentials, pricing paths, privacy/ZDR, QoS hypotheses, and failure-scope integration boundaries.

> **Upstream Feasibility vs. Kira Readiness:** All latencies, rates, limits, and privacy policies below come from official vendor documentation accessed `2026-11-23`. Published latency benchmarks are **vendor-claimed server medians (p50)** excluding mobile radio RTT, jitter buffers, and tool-execution delays. All Kira QoS targets in Section 8 are **hypotheses** requiring physical-device benchmark gates before Phase E sign-off.

---

## 1. Voice Architecture Modalities & Provider Matrix

### 1.1 Native Speech-to-Speech (S2S) Realtime Providers

| Provider & Flagship Models | Native Transport & Client Auth | Audio Formats | Max Session / Conn Duration | Concurrency & Regions | Official 2026 Pricing |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **OpenAI Realtime API**<br>`gpt-realtime-2.1`, `gpt-realtime-2.1-mini` *(plus duration-billed `gpt-live-1.1`)* | **WebRTC** (`POST /v1/realtime/calls`, `oai-events` data channel; supports backend WS sideband via `call_id`) & **WebSocket** (`wss://api.openai.com/v1/realtime`).<br>**Ephemeral secret:** `POST /v1/realtime/client_secrets` (`ek_...`, 10s–7,200s, default 600s). | WebRTC auto-negotiated; WS: **24 kHz PCM16** (mono LE), G.711 μ-law/A-law 8 kHz. (`gpt-live` also accepts 16 kHz PCM.) | **60 minutes** per Realtime session; 128K context (`gpt-realtime-2.1`), auto-truncation default. | Global; regional residency endpoints add **+10%** uplift (models released ≥Mar 5, 2026). | `gpt-realtime-2.1`: **$32/1M** audio in ($0.40 cached), **$64/1M** audio out; $4/$24 text.<br>`gpt-realtime-2.1-mini`: **$10/1M** audio in ($0.30 cached), **$20/1M** audio out.<br>`gpt-live-1.1`: **$0.05/min** active / $0.02/min standby (per-second; backend tools billed separately). |
| **Google Gemini Live API**<br>`gemini-3.8-live`, `gemini-3.8-live-extended-thinking`, `gemini-3.1-flash-live-preview` | **WebSocket** (`BidiGenerateContent` / `BidiGenerateContentConstrained`).<br>**Ephemeral token:** `POST /v1beta/auth_tokens` (default **1m** new-session window, **30m** message window, `liveConnectConstraints` lock). | Input: **16 kHz PCM16** (auto-resamples declared rate). Output: **24 kHz PCM16**. Video/image JPEG ≤1 FPS. Audio ≈ **25 tok/s**. | **~10 min** single WS conn (periodic reset + `GoAway`); **~15 min** audio-only / **2 min** audio+video *without* compression. **Unlimited** with `contextWindowCompression` + `sessionResumption` (2h handle). | Gemini Developer API (global) or Google Cloud Vertex AI (regional/ZDR). | Paid tier: **$3.00/1M** audio in (~$0.005/min), **$12.00/1M** audio out (~$0.018/min), $0.75/$4.50 text, $1.00 image/video. **No context caching** (cumulative context billed unless compressed). Free tier exists (trains outside EEA/UK/CH). |
| **xAI Grok Voice Agent API**<br>`grok-voice-3.0` (`grok-voice-latest`, Oct 14, 2026; `2.0` deprecated) | **WebSocket** (`wss://api.x.ai/v1/realtime`, OpenAI-compatible events; client ephemeral token via `xai-client-secret.<token>` subprotocol). WebRTC via developer relay / LiveKit / Twilio SIP. | OpenAI Realtime-compatible PCM / G.711 streams. | **120 minutes** per session. | `us-east-1` cluster. Concurrent sessions (`CST`) by spend tier: **10** (Tier 0) → **200** (Tier 4, $5k spend). | **$0.08/min** ($4.80/hr) audio (entire session billed under `server_vad`; push-to-talk bills spoken audio only) + **$0.004** per text input event. |
| **Amazon Nova Sonic**<br>`Nova 2.5 Sonic` (GA Oct 5, 2026, 256K ctx) & `Nova 2 Sonic` (1M ctx; v1 EOL Sep 2026) | **HTTP/2 Bidirectional Stream** (`InvokeModelWithBidirectionalStream` on Bedrock). WebSocket via Bedrock AgentCore Runtime; WebRTC via Kinesis Video Streams or LiveKit relay. | PCM audio streams over Bedrock bidirectional frames. | **8 minutes** hard cap per stream (requires documented connection-renewal / continuation pattern). | 4 AWS regions (`us-east-1`, `us-west-2`, `eu-north-1`, `ap-northeast-1`). Default **20** concurrent sessions/account/region (adjustable). | `us-east-1`: **$3.00/1M** speech in, **$12.00/1M** speech out; $0.33/$2.75 text. Other regions up to ~25% higher. |
| **ElevenLabs Eleven Realtime**<br>`v1 Mini` / `v1 Max` | Available inside ElevenAgents (WebRTC via LiveKit) or OpenAI-compatible Realtime API (WS PCM16 24 kHz). | WebRTC auto; WS PCM16 24 kHz. | Governed by ElevenAgents session/queue rules; ZRM availability restricted (`v1 Max` US/EU). | `us`, `eu-residency`, `in-residency`, `global`. | Included under ElevenAgents call-minute rates (**$0.08/min** overage; burst 2× at $0.16/min) + LLM costs where applicable. |

### 1.2 Cascaded STT, TTS & Managed Voice Orchestration Providers

| Layer | Provider & Model | Transport & Limits | Claimed Latency (p50) | Turn Detection / Interruption | Official 2026 Pricing |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Streaming STT** | **Deepgram Flux STT** (`/v2/listen`: `flux-general-en`, `flux-general-multi` 10 langs) & **Nova-3** (`/v1/listen`, 60+ langs, `language=multi`) | WebSocket (80ms chunks, 16 kHz PCM/Opus); 150 concurrent (PAYG); 10s inactivity timeout (`KeepAlive` every 3–5s). Regional: US, EU, AU, IN. | Sub-300ms ASR; **~260ms** Flux EOT | **Flux native turn state machine:** `StartOfTurn`, `EagerEndOfTurn` (speculative LLM prefill), `TurnResumed`, `EndOfTurn`, mid-stream `Configure` / `ForceEndTurn`. | PAYG: Nova-3 **$0.0048/min** mono / $0.0058 multi; Flux **$0.0065/min** EN / $0.0078 multi (billed per second). |
| **Streaming STT** | **ElevenLabs Scribe v3 Live** (`scribe_v3_live`, 90+ langs) | WebSocket (`wss://api.elevenlabs.io/v1/speech-to-text/realtime`); PCM 8–48 kHz / μ-law; 6–45 concurrent (Free–Business). | **~150ms** committed transcript | Manual commit (auto ~36s), VAD (0.3–3.0s), or **context-aware Turn Prediction**; 10,000-term keyterm library (+20%). | **$0.22/hr** ($0.0037/min) realtime; $0.20/hr batch (updated Nov 17, 2026). |
| **Streaming STT** | **Cartesia Ink 2** (`ink-2`, EN/ES/FR/HI/JA) & **Ink Whisper** | WebSocket `/stt/turns/websocket` (auto) or `/stt/websocket` (manual); 8–60 concurrent (Free–Scale). | **~100ms** (`ink-2`); ~150ms (`ink-whisper`) | Native semantic turn detection (`turn.start`, `turn.eager_end`, `turn.end`). | Direct: `ink-2` 3 credits/s (~$0.39/hr Scale, **bills silence**); LiveKit Inference **$0.0068–$0.0090/min**. |
| **Streaming STT** | **AssemblyAI STT 3.7 Realtime Agent / Universal-3.6 Pro** *(Legacy `Universal-Streaming` deprecated Nov 17, 2026; retiring ~Feb 1, 2027)* | WebSocket v3 (global, US, EU); 16 kHz `pcm_s16le`; 100 new sessions/min PAYG (auto-scales +10%). Auto-closes at 3h. | **~150ms** post-VAD (<200ms E2E) | Native intelligent turn detection, mid-stream `UpdateConfiguration`, `agent_context`. | **$0.45/hr** ($0.0075/min) Agent / $0.30/hr Realtime (**bills total open WS time incl. silence**). |
| **Streaming TTS** | **ElevenLabs Flash v2.5** (32 langs) & **Eleven v4 Turbo** (90+ langs, Expressive) | Single-stream & **Multi-Context WebSocket** (clean per-context barge-in cancel); 20s default / 180s max idle timeout; 4–30 concurrent (idle socket ≠ slot). | **~100ms** server TTFA (warm voice) | Multi-context close/open cancels interrupted audio cleanly without reconnecting WS. | **$0.04 / 1K chars** (~$0.04/min); standard v4/v3 $0.08/1K chars. |
| **Streaming TTS** | **Deepgram Aura-2** (`/v1/speak`) & **Flux TTS** | WebSocket: max 2,000 chars/req, 2,400 chars/min, 20 Flushes/60s, **60m** max conn; 45 concurrent (PAYG). | **~90ms** Aura-2 TTFB; **~80ms** Flux TTS | Standard stream clear/flush on barge-in. | Aura-2 **$0.030 / 1K chars**; Flux TTS **$0.045 / 1K chars**. |
| **Streaming TTS** | **Cartesia Sonic 3.6** (`sonic-3.6`, 44 langs) | WebSocket `/tts/websocket` with `context_id` prosody continuation; 2–15 concurrent (queues 10× on paid plans). | **<90ms** TTFA | Cancel active `context_id` on barge-in. | ~1 credit/char direct; LiveKit Inference **$37.50–$50.00 / 1M chars**. |
| **Managed Voice Agent** | **LiveKit Agents (v1.8+)** · **ElevenAgents** · **Deepgram Voice Agent API** | LiveKit: WebRTC SFU + Inference (single key, ZDR) or BYOK plugins; Build (5) / Ship (20) / Scale (50–600) concurrent.<br>ElevenAgents: WebRTC (LiveKit, 10m token) / WS (signed URL); 4–40 concurrent + 3× burst (2× price).<br>Deepgram Voice Agent: WS, **2h** max session (warning at 1h55m), 45–60 concurrent. | LiveKit adds minimal SFU hop; Deepgram emits per-turn `LatencyReport`. | All support barge-in + custom/BYO LLM orchestration + server-side tool execution. | LiveKit: Infra plan + pass-through model rates.<br>ElevenAgents: **$0.08/min** + LLM.<br>Deepgram Voice Agent: **$0.075/min** PAYG (lower BYO tiers). |

### 1.3 Local / On-Device Voice Components (Privacy & Offline Fallback)

| Component | Role | License & Caveats | Footprint & Speed | Platform Fit |
| :--- | :--- | :--- | :--- | :--- |
| **Apple `SpeechAnalyzer` / `SpeechTranscriber` / `SpeechDetector`** (iOS 26 / macOS 26) | On-device STT + VAD | Apple OS framework (requires `NSSpeechRecognitionUsageDescription` + `AssetInventory` model download) | Zero app binary bloat; local neural engine acceleration | iOS 26+ & macOS 26+ (offline dictation/fallback) |
| **Android On-Device `SpeechRecognizer`** (API 31+/33+) | On-device STT | Android OS API (`RECORD_AUDIO` + `triggerModelDownload` offline packs) | OS-managed offline packs | Android 12+/13+ (availability varies by OEM/locale) |
| **Silero VAD** (`snakers4/silero-vad`) | Local VAD | **MIT** (code + weights; distinct from non-commercial `silero-models`) | **~2 MB** ONNX, ~15 MB RAM, **<1 ms** per 32ms chunk (~230 µs ONNX) | All desktop & mobile platforms (essential client-side noise/silence gate!) |
| **`whisper.cpp`** (`ggml-org/whisper.cpp`) | Local STT | **MIT** (engine + Whisper weights) | `tiny-q5_1` 31 MiB (~273 MB RAM) to `large-v3-turbo-q5_0` 547 MiB; Metal/CUDA 3×+ speedup; **batch 30s window** (sliding-window pseudo-streaming) | Desktop Companion (strong); mobile limited to `tiny`/`base` |
| **Kokoro-82M** (`hexgrad/kokoro`) | Local Neural TTS | **Apache-2.0** weights/code; **caveat:** `misaki` falls back to **`espeak-ng` (GPL-3.0)** for OOD/non-English | 86–92 MB (INT8 ONNX) to 325 MB (FP32); ~1–2 GB RAM; CPU RTF ~0.21–0.57, GPU RTF 0.02–0.08 | Desktop Companion (good quality, isolate `espeak-ng` for license hygiene) |
| **Piper TTS** (`OHF-Voice/piper1-gpl`) | Ultra-Light Edge TTS | **GPL-3.0-or-later** (embeds `espeak-ng`; legacy MIT `rhasspy/piper` archived Oct 2025); **per-voice dataset licenses vary** (some NC!) | 21–137 MB/voice (~63 MB med); ~185–250 MB RAM; CPU RTF ~0.06–0.10 (10× RT desktop) | Isolated subprocess/HTTP sidecar on Desktop/Linux edge only (never statically link into proprietary app) |

*Canonical docs accessed `2026-11-23`: [OpenAI Realtime Guide](https://developers.openai.com/api/docs/guides/realtime) (fetched), [Gemini Live Session Docs](https://ai.google.dev/gemini-api/docs/live-session) (fetched), [ElevenLabs Docs](https://elevenlabs.io/docs), [Deepgram Docs](https://developers.deepgram.com/), [Cartesia Docs](https://docs.cartesia.ai/), [AssemblyAI Docs](https://www.assemblyai.com/docs), [LiveKit Agents Docs](https://docs.livekit.io/agents/), [xAI Voice Docs](https://docs.x.ai/), [AWS Bedrock Nova Sonic Docs](https://docs.aws.amazon.com/bedrock/), [Apple Speech Framework](https://developer.apple.com/documentation/speech), [Android SpeechRecognizer](https://developer.android.com/reference/android/speech/SpeechRecognizer).*

---

## 2. Transport, Audio Pipeline, VAD & Barge-In Engineering

### 2.1 WebRTC vs. WebSocket vs. HTTP/2

> **Superseded.** Kira has no hosted service and holds no keys for the user. Voice uses brokered WSS by default and WebRTC only per target after T-P0-SEC-05 ([native transport egress](../security/native-transport-egress.md), [ADR-007](../decisions/voice-and-connectors.md)). This section is kept as research evidence only.

- **Client → Edge (Mobile / Browser / Desktop): Prefer WebRTC.**
  - Mobile LTE/5G and public Wi-Fi suffer packet loss and jitter. TCP-based WebSockets suffer head-of-line blocking, causing multi-second audio stalls and broken barge-in. WebRTC uses UDP/SRTP with adaptive Opus bitrate, FEC, jitter buffering, and battle-tested built-in **AEC (Acoustic Echo Cancellation)**, **NS (Noise Suppression)**, and **AGC (Automatic Gain Control)**.
  - Direct client-to-OpenAI WebRTC works natively (`POST /v1/realtime/calls`), while Gemini Live, xAI, Nova Sonic, and cascaded stacks require a **WebRTC media gateway / SFU** (e.g., LiveKit Cloud or self-hosted LiveKit SFU) bridging client WebRTC to backend provider WebSockets/HTTP/2.
- **Backend → Provider (Server-to-Server): WebSocket / HTTP/2.**
  - Stable datacenter networks make WebSocket/HTTP/2 optimal between Kira's Voice Worker and STT/LLM/TTS or S2S providers, keeping long-lived API keys, tool execution, HITL approvals, and memory strictly inside Kira's Hosted Service.

### 2.2 VAD, Turn-Taking & Barge-In

- **Two-Stage Defense Against False Barge-In:**
  1. **Client-Side Acoustic Front-End:** Mandatory hardware/WebRTC AEC + Silero VAD (<1 ms) + optional provider noise reduction (`near_field` for headsets, `far_field` for speakerphone) so speaker playback does not loop back into the mic and trigger phantom interruptions.
  2. **Semantic Turn Detection:** Pure silence timers (e.g., 500–800ms) either cut off users mid-thought or feel sluggish. Modern semantic detectors — OpenAI `semantic_vad` (`eagerness: low|medium|high`), Deepgram Flux (`EagerEndOfTurn` + `TurnResumed`), Cartesia `ink-2` (`turn.eager_end`), and ElevenLabs Scribe v3 Live Turn Prediction — reduce premature cutoffs while enabling speculative LLM prefill.
- **Clean Interruption Contract:** On user barge-in (`speech_started` / `START_OF_ACTIVITY_INTERRUPTS`): (1) immediately flush client playback audio ring-buffer (<50ms perceived stop), (2) send cancel/truncate event to provider (`response.cancel` + `conversation.item.truncate` on OpenAI; close active context on ElevenLabs Multi-Context WS or Cartesia `context_id`), and (3) record the **exact spoken-audio timestamp offset** into Kira's conversation transcript so agent memory only records what the user actually heard!

### 2.3 Device Audio, Bluetooth & Accessibility Constraints

- **Bluetooth Profile Trap (HFP/SCO vs. A2DP vs. BLE Audio):**
  - Opening the mic over classic Bluetooth forces a switch from high-fidelity stereo **A2DP** to narrowband/wideband mono **HFP/SCO**, degrading playback quality and introducing a 200–500ms route-switch hiccup.
  - **Android:** Must use `AudioManager.setCommunicationDevice(AudioDeviceInfo)` (`TYPE_BLUETOOTH_SCO` or `TYPE_BLE_HEADSET` on Android 13+) — `startBluetoothSco()` is deprecated (and `ACTION_SCO_AUDIO_STATE_UPDATED` deprecated in API 37). Always use `MediaRecorder.AudioSource.VOICE_COMMUNICATION` and verify `AcousticEchoCanceler.getEnabled()` so hardware AEC is active.
  - **iOS:** Use `AVAudioSession.Category.playAndRecord` with `allowBluetoothHFP` (replaces deprecated `allowBluetooth`). Do **not** rely on `bluetoothHighQualityRecording` for live conversational voice — Apple explicitly warns it increases input latency and is **unavailable in the EU**.
- **Multilingual & Code-Switching:** Users switching languages mid-sentence (e.g., Arabic + English in Africa/Cairo or technical jargon in non-English speech) require explicit multilingual models: Gemini Live, OpenAI Realtime, Deepgram Nova-3 (`language=multi`) / Flux `flux-general-multi`, ElevenLabs Scribe v3 Live (90+ langs, mid-sentence switching) + v4 Turbo (90+ langs), or Cartesia Sonic 3.6 (44 langs). Note that Cartesia `ink-2` currently supports only 5 languages (EN/ES/FR/HI/JA) — disqualifying it as sole STT for Arabic/broad international users.
- **Accessibility Requirements:**
  - Always stream synchronized **live captions / transcripts** (both user input and assistant output) alongside audio — required for deaf/hard-of-hearing users and noisy environments.
  - Support **asymmetric modalities** (speak-in / text-out and type-in / voice-out) within the same session.
  - Offer **Push-to-Talk (PTT)** and **extended silence / low-eagerness VAD profiles** (e.g., `semantic_vad` `eagerness: "low"` up to 8s or manual PTT) for users with stutters, speech disfluencies, or assistive speech devices.
  - Ensure voice controls do not hijack OS screen readers (VoiceOver / TalkBack / NVDA) or fail silently when `AVAudioSession` is interrupted.

---

## 3. Session Resumption, Failure-Scope Mitigations & Failover Ladder

Every real-time voice provider enforces hard connection or duration ceilings:
- **Amazon Nova Sonic:** **8 min** hard stream cap.
- **Google Gemini Live:** **~10 min** WS reset (`GoAway` + `timeLeft`); **15 min** audio / **2 min** audio+video without compression.
- **OpenAI Realtime:** **60 min** hard session cap.
- **Deepgram Aura-2 / Voice Agent:** **60 min** (TTS) / **2 hours** (Voice Agent, warning at 1h 55m).
- **xAI Grok Voice:** **120 min** hard cap.
- **ElevenLabs TTS WS:** **20s** default / **180s** max inactivity timeout.

### Resumption & Graceful Failover Design
1. **Proactive Rolling Reconnect (Seamless Continuity):**
   - For **Gemini Live:** Enable `contextWindowCompression` (sliding window) + `sessionResumption`; persist every `SessionResumptionUpdate.newHandle` (valid 2 hours); on `GoAway`, pre-open replacement WebSocket using `handle` during silence/turn boundary.
   - For **OpenAI Realtime / Deepgram / Nova Sonic:** Before the 60m / 2h / 8m cap, summarize canonical transcript + active tool state in Kira's Hosted Orchestrator and warm-start a new session seeded with compact context.
2. **Tiered Mid-Session Failover Ladder:**
   - **Tier 0 (Primary):** Native S2S (or LiveKit Cascaded primary) over WebRTC.
   - **Tier 1 (Provider Swap):** If primary provider returns `429` / `5xx` / timeout >2.5s, Kira Voice Worker preserves canonical text transcript and swaps transparently to secondary voice provider (e.g., Gemini Live ↔ OpenAI Realtime ↔ Deepgram Flux + Kira LLM + Cartesia/ElevenLabs TTS) on the next turn **without dropping the client's WebRTC audio track**.
   - **Tier 2 (Degraded Turn-Based Voice):** If streaming audio fails on poor mobile networks, fall back to push-to-talk audio upload (batch STT) + streamed text + TTS playback.
   - **Tier 3 (Offline / Local Fallback):** Fall back to on-device STT (`SpeechAnalyzer` / Android `SpeechRecognizer` / `whisper.cpp`) + local text/voice queue until connectivity returns.

---

## 4. Short-Lived Credentials, Privacy & ZDR Matrix

### 4.1 Short-Lived Credential Patterns (Never Ship Long-Lived Provider Keys to Clients)
- **OpenAI Realtime:** Backend calls `POST /v1/realtime/client_secrets` → returns `ek_...` (set `expires_after.seconds` to **60s–120s** for session bootstrap; bind `OpenAI-Safety-Identifier`; note that active sessions survive token expiry).
- **Gemini Live:** Backend calls `POST /v1beta/auth_tokens` → lock `model`, `responseModalities`, and `sessionResumption` via `liveConnectConstraints`; keep `newSessionExpireTime` at **1 min** and `uses: 1`.
- **ElevenLabs:** Backend calls `/v1/convai/conversation/token` (10 min WebRTC token) or `/get-signed-url` (WS).
- **xAI:** Backend mints ephemeral token passed via `xai-client-secret.<token>` WS subprotocol.
- **LiveKit SFU (Recommended Brokered Pattern):** Backend issues short-lived **LiveKit JWT room grant** scoped to `{roomId, userId, canPublishAudio}` — the client **never holds any AI provider credential** (not even an ephemeral one!), keeping all tool execution, memory, billing caps, and provider failover strictly server-side.

### 4.2 Privacy, Data Retention & Zero Data Retention (ZDR)

| Provider | Trains on API Data by Default? | Default Content Retention | ZDR Available? | Key Qualifier for Kira |
| :--- | :--- | :--- | :--- | :--- |
| **OpenAI API (`/v1/realtime`)** | **No** | Up to **30 days** (abuse monitoring logs); no app-state retention unless `store: true` | **Yes** (eligible; **not self-serve** — requires sales/enterprise org approval) | `store: true` disabled under ZDR; regional endpoints incur +10% uplift. |
| **Google Gemini API (Free)** | **Yes** (except EEA, UK, Switzerland) | Product improvement + human review + abuse logs | **No** | **Never use Gemini Free Tier for Kira user voice data.** |
| **Google Gemini API (Paid)** | **No** | **55 days** (abuse monitoring logs; private project logs configurable/off) | **Not on AI Studio API** — requires **Google Cloud Vertex AI** | Regulated/ZDR enterprise tenants must route Gemini Live via Vertex AI. |
| **ElevenLabs** | No (3rd-party LLMs); own default retention per Privacy Policy | **2 years** default for ElevenAgents audio/transcripts (configurable down to `0` days) | **Enterprise only** (Zero Retention Mode, global or per-agent; post-call webhooks needed) | ZRM restricts Realtime models (`v1 Max` US/EU). |
| **Deepgram** | Only if enrolled in MIP | MIP / delivery window; metadata logs 90 days | **Yes — self-serve!** Pass `mip_opt_out=true` (or account-level enforcement) | Best self-serve ZDR posture for early/startup deployments. |
| **LiveKit Inference** | **No** (gateway pass-through) | **Zero Data Retention (ZDR) by default** on LiveKit Inference | **Yes (default)** | Verify sub-processor ZDR terms per underlying model ID before claiming compliance. |

---

## 5. Pricing Paths & Cost Tradeoffs (Illustrative 2026 Economics)

> **Critical Billing Traps Discovered in Official Docs (`2026-11-23`):**
> 1. **Cumulative Context Inflation (S2S Token Billing):** In Gemini Live (no context caching) and OpenAI Realtime (without aggressive caching/truncation), every new turn re-processes accumulated audio/text history. A 15-minute uncompressed S2S conversation can cost **3×–8×** the naive per-minute raw audio rate unless `contextWindowCompression` / `truncation` is strictly tuned!
> 2. **Silence Billing Traps:** AssemblyAI Streaming ($0.45/hr), Cartesia `ink-2` direct (3 credits/s), and xAI `grok-voice-3.0` under `server_vad` ($0.08/min) **bill idle/silent WebSocket time**. Always gate idle connections or tear down/pause on user silence timeouts (`idle_timeout_ms`).

### Approximate Active Voice Cost Comparison (Order-of-Magnitude Planning Range, Unverified Live)

| Stack Pattern | Component Billing Formula (2026 Published Rates) | Indicative 10-Min Active Session Cost Hypothesis* | Key Cost Driver & Control Lever |
| :--- | :--- | :--- | :--- |
| **Cascaded (Budget/Balanced):** Deepgram Flux STT + Fast LLM (e.g., hosted mini/flash) + Deepgram Aura-2 / Cartesia Sonic | STT ~$0.0065–$0.0078/min + TTS ~$0.03–$0.05/1K chars (~750 chars/min spoken ≈ $0.015–$0.025/min avg) + LLM text tokens | **~$0.25 – $0.55** (excl. LiveKit SFU bandwidth) | Linear cost with time; **cheapest for long sessions & heavy tool calling** because LLM context stays compact text. |
| **Native S2S (Gemini Live Paid):** `gemini-3.8-live` / `3.1-flash-live` | $3/1M audio in (~$0.005/min) + $12/1M audio out (~$0.018/min) **× cumulative context multiplier** | **~$0.25 – $0.90+** (heavily dependent on `contextWindowCompression` threshold!) | Must set aggressive `slidingWindow` compression (`triggerTokens` / `targetTokens`) to prevent quadratic token growth. |
| **Native S2S (Duration-Billed):** OpenAI `gpt-live-1.1` or xAI `grok-voice-3.0` | OpenAI `gpt-live`: **$0.05/min** active ($0.02 standby) + backend tools; xAI: **$0.08/min** | **$0.50 – $0.80** (+ backend reasoning LLM/tools for `gpt-live`) | Predictable linear billing; avoids context-window billing spikes. |
| **Native S2S (Flagship Token):** OpenAI `gpt-realtime-2.1` (`-mini`) | `2.1`: $32/$64 per 1M audio ($0.40 cached); `2.1-mini`: $10/$20 per 1M audio ($0.30 cached) | `2.1-mini`: **~$0.40 – $1.20**; `2.1`: **~$1.50 – $4.50+** | Prompt caching ($0.30–$0.40/1M) dramatically cuts repeat context cost, but uncached audio output is expensive. |
| **Managed Turnkey:** ElevenAgents / Deepgram Voice Agent | $0.075–$0.08/min + LLM usage | **$0.80 – $1.20+** | Fastest time-to-market, least architectural control over Kira's custom memory/HITL graph. |

*\*Hypothetical planning estimates assuming ~50% user / 50% assistant speech over 10 minutes; exact costs depend on turn count, tool-call payloads, caching hit rates, and SFU egress — must be measured via synthetic harness in Phase E.*

---

## 6. Native Realtime S2S vs. Cascaded Voice Architecture

| Dimension | Native Speech-to-Speech (OpenAI Realtime / Gemini Live / Nova Sonic) | Cascaded Pipeline (LiveKit + Flux/Scribe/AssemblyAI STT + Kira LLM + Aura-2/Sonic/ElevenLabs TTS) |
| :--- | :--- | :--- |
| **Conversational Naturalness & Prosody** | **Superior** — perceives user tone, emotion, hesitation, laughter; lowest raw turn latency; multimodal camera/screen frames (Gemini Live). | Good (with expressive TTS like Eleven v4 Turbo / Sonic 3.6), but LLM only sees text transcript (loses vocal tone cues). |
| **Complex Tool Calling, Memory & HITL** | **Harder / Constrained** — S2S models often lag flagship text reasoning models on complex multi-step tool chains; tool outputs bloat audio context; Astra's provider/model routing is locked to the S2S vendor. | **Superior** — decouples voice I/O from **Kira's core agent runtime (Koog/LLM router)**; works identically with Claude, GPT, Gemini, or local LLMs; deterministic HITL approval gates & structured tool execution. |
| **Provider Lock-In & Failover** | High lock-in (each S2S API has unique session/resumption/VAD quirks); mid-call swap is jarring (voice timbre changes). | **Low lock-in** — swap STT, LLM, or TTS independently; keep the **same TTS voice** even if the underlying LLM fails over! |
| **Cost Predictability (Long Sessions)** | Risk of quadratic token bills without strict compression (except flat-rate `gpt-live` / xAI). | **Highly predictable linear cost**; text-only history is cheap to cache and compress. |
| **Privacy / ZDR Control** | Mixed (OpenAI ZDR needs enterprise sales approval; Gemini ZDR requires Vertex AI). | **Strong self-serve ZDR** (e.g., Deepgram `mip_opt_out=true` + LiveKit Inference ZDR + ZDR text LLM). |

---

## 7. Integration Boundaries & Candidate Architecture Comparison

### Trust & Failure Boundary Diagram (Voice)

```mermaid
flowchart LR
    subgraph Device["Local Device (Mobile / Desktop)"]
        Mic["Mic + Hardware/WebRTC AEC + Silero VAD"]
        Spk["Speaker + Barge-in Buffer Flush"]
        CapUI["Live Captions + PTT + HITL UI"]
        LocalVoice["Optional On-Device STT/TTS Fallback"]
    end

    subgraph Hosted["Kira Hosted Service (Voice & Agent Control Plane)"]
        TokenSvc["Auth & LiveKit JWT / Ephemeral Token Broker"]
        SFU["WebRTC Media SFU (LiveKit)"]
        VoiceWorker["Kira Voice Worker (Turn State, Failover, Transcript Sync)"]
        AgentCore["Kira Agent Core (Memory, Connectors, HITL Approvals)"]
    end

    subgraph VoiceProv["External Voice Providers"]
        Cascaded["Cascaded: Flux/Scribe STT + Aura-2/Sonic/ElevenLabs TTS"]
        S2S["Optional Native S2S: Gemini Live / OpenAI Realtime"]
    end

    Mic <-->|UDP/SRTP Opus WebRTC| SFU
    Spk <-->|UDP/SRTP Opus WebRTC| SFU
    CapUI <-->|WSS Data Channel| VoiceWorker
    CapUI --> TokenSvc
    SFU <--> VoiceWorker
    VoiceWorker <--> AgentCore
    VoiceWorker <-->|WSS| Cascaded
    VoiceWorker <-.->|WSS / Sideband| S2S
    Device -.->|Offline Mode| LocalVoice
```

### Candidate Voice Architecture Comparison

| Criterion | Candidate A (Primary): **WebRTC SFU (LiveKit) + Kira-Orchestrated Cascaded Default + Pluggable Native S2S Mode** | Candidate B (Scored Second Choice): **Direct Client-to-Provider Native S2S (OpenAI Realtime WebRTC / Gemini Live WS with Ephemeral Tokens)** |
| :--- | :--- | :--- |
| **Integration with Kira Core** | **Native fit:** Voice is a clean I/O adapter into Kira's single Agent Core (preserving Astra's multi-provider LLM routing, Opus's agent runtime, unified memory, connectors, and HITL approvals). | **Split-brain risk:** Requires duplicating tool definitions, memory injection, and approval logic inside S2S session configs (or running complex OpenAI sideband WS proxies). |
| **Latency & Naturalness** | Very good (~500–900ms E2E hypothesis with Flux `EagerEndOfTurn` + fast LLM + Aura-2/Sonic <90ms TTS); can selectively route "casual chat / multimodal vision" mode to Gemini Live or OpenAI `gpt-live`. | Lowest theoretical turn latency for pure voice chit-chat (~300–500ms hypothesis) and native vocal-emotion understanding. |
| **Reliability, Cost & ZDR** | Transparent server-side failover without dropping WebRTC; linear cost; self-serve ZDR (`mip_opt_out=true` / LiveKit Inference); zero provider keys on client. | Exposed to single-vendor outages, 10m/60m session resets, and quadratic token billing; client directly talks to vendor edge. |
| **Fit Score (1–5)** | **4.6 / 5** (Best balance of multi-provider flexibility, deterministic tool/HITL safety, cost control, and optional S2S upgrade path) | **3.5 / 5** (Strong prototype speed for voice-first chat, weak fit for multi-provider tool-heavy personal assistant) |

- **Disconfirming Result (for Candidate A):** If pre-implementation voice UX benchmarks show that users reject cascaded turn-taking latency (>1,000ms p95) or require live camera-plus-voice multimodal conversation as the flagship v1 feature, OR if operating/paying for a WebRTC SFU layer proves cost-prohibitive at initial scale.
- **Reversal / Fallback Path:** Because Candidate A isolates voice behind a **Kira Voice Worker** contract (audio stream + transcript + turn/tool events), Kira can flip the default voice engine to **OpenAI `gpt-live-1.1` / `gpt-realtime-2.1-mini` (WebRTC + server sideband)** or **Gemini Live (via LiveKit bridge)** per user profile without rewriting mobile/desktop UI, connector contracts, or memory schemas.

---

## 8. QoS Targets (Pre-Implementation Hypotheses — NOT Measured)

All targets below are **unverified engineering hypotheses** to be validated via automated synthetic benchmarks and physical mobile/desktop tests before Gate E / implementation:

| Metric | Target Hypothesis (p50 / p95) | Measurement Scope & Qualification |
| :--- | :--- | :--- |
| **Voice-to-Voice Turn Latency (Cascaded)** | **≤ 700 ms (p50) / ≤ 1,200 ms (p95)** | End-of-user-speech (VAD/EOT) to first audible assistant audio frame on 4G/Wi-Fi, excluding external connector tool execution time. |
| **Voice-to-Voice Turn Latency (Native S2S)** | **≤ 450 ms (p50) / ≤ 850 ms (p95)** | Same definition, for conversational turns without external tool calls. |
| **Barge-In Audio Stop Latency** | **≤ 100 ms (p95)** | Local speech onset (post-AEC) to client playback buffer silence. |
| **Live Caption Display Latency** | **≤ 350 ms (p50)** | Spoken word to partial transcript rendered in UI. |
| **Session Continuity (Reconnect)** | **< 1.5 s audio gap / 0 lost turns** | Seamless rollover across Gemini 10m `GoAway`, OpenAI 60m cap, or Wi-Fi↔5G handoff. |
| **False Barge-In Rate (Speakerphone)** | **< 2% of assistant turns** | Measured with device speaker at 70% volume under active WebRTC/hardware AEC. |

---

## 9. Open Gaps & Verification Experiments

1. **Cascaded vs. Native S2S Latency & Cost Benchmark:** Run a controlled synthetic audio harness comparing (a) LiveKit + Deepgram Flux + fast text LLM + Aura-2/Sonic 3.6 vs. (b) Gemini Live (`gemini-3.8-live` with compression) vs. (c) OpenAI `gpt-realtime-2.1-mini` / `gpt-live-1.1` across 5-min, 15-min, and 45-min tool-calling dialogues to verify real p50/p95 latencies and true billed cost (including context accumulation).
2. **Arabic + English Code-Switching Accuracy:** Evaluate WER and turn-detection accuracy on Egyptian Arabic / MSA + English technical code-switching across Gemini Live, OpenAI Realtime, ElevenLabs Scribe v3 Live + v4 Turbo, and Deepgram Nova-3 (`language=multi`).
3. **Mobile Network Handoff & Bluetooth HFP Testing:** Test WebRTC ICE restart on Wi-Fi → 5G handoff and AirPods/Pixel Buds HFP/BLE Audio switching on physical iOS 26 and Android 16 devices.
4. **Tool-Call Filler & HITL Voice UX:** Validate spoken latency masking ("Let me check your calendar...") and spoken/tap HITL approval confirmation flows when a connector tool takes >2 seconds or requires `EXTERNAL_WRITE` consent.
5. **ZDR Legal Verification:** Confirm contractual ZDR terms for LiveKit Inference sub-processors, OpenAI enterprise ZDR eligibility thresholds, and Google Vertex AI Gemini Live regional availability before making privacy guarantees in product copy.
