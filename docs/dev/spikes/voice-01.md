# Spike T-R1-VOICE-01 — Live Voice Transport & Echo-Cancellation Decision

- **Decision (CI Baseline):** Keep **Ktor WebSockets** (`OpenAiRealtimeTransport` with ephemeral `ek_*` secrets + `semantic_vad` + `conversation.item.truncate`, and `GeminiLiveTransport` with `BidiGenerateContent`) routed through `EgressBroker(EgressPurpose.VOICE)`.
- **Validated in automated CI:**
  - Ephemeral-secret policy rejection of long-lived `sk-*` keys (`VoiceServicesTest`).
  - Barge-in local playback stop + generation bump + `conversation.item.truncate` (`VoiceServicesTest`).
  - Compile-time split capability (`VoiceToolBridge` receives `EffectProposer` only, never `ApprovalSheet`).
  - Soft/hard session cost cap enforcement (`VoiceCostMeter`).
  - Deterministic WAV codec, 48k->24k PCM16 resampler, and `FileAudioSource` (`AudioPlatformTest`).
- **Pending physical hardware validation:** Speakerphone/Bluetooth AEC latency (`p95 <= 1.2s` to first audio, `stopPlaybackNow <= 50ms`) on physical iPhone, Android, and macOS devices (tracked in `docs/qualification/r1-device-matrix.md`).
