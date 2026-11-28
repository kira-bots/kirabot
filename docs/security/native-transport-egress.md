# Native media transports, egress enforcement and voice turn semantics

Owner: Neon (edge), with Opus 5.5 for the broker contract. Date: 2026-11-23. Status: **planning contract added by the [full-plan reconciliation](../planning/reviews/full-plan-reconciliation.md)** (FPO-04, NEON-AUD-02, NEON-AUD-07). No probe has run. It narrows [ADR-007](../decisions/voice-and-connectors.md#adr-007-voice-and-media-transport-client-custody-and-optional-sfu) and [trust §8](trust-and-permissions.md#8-egress-ssrf-and-injection) without changing the selected architecture.

## 1. Problem

[Trust §8](trust-and-permissions.md#8-egress-ssrf-and-injection) makes the egress broker the only HTTP client. Realtime media can open sockets outside any HTTP client:

- native WebRTC stacks run ICE and send STUN, TURN and media packets over UDP or TCP from inside the library;
- platform speech and media frameworks can resolve and connect on their own;
- third-party realtime SDKs (LiveKit and provider SDKs) carry their own transport and DNS.

Checking the destination *after* the library has sent its first packet is not enforcement. **Kira never accepts validate-after-open for any route.**

## 2. Rule

| Transport | Status | Enforcement before the first transmitted byte |
| --- | --- | --- |
| **Brokered WSS** (TLS over TCP from the broker's own socket factory) | **Baseline for every remote voice route** (cascaded STT and TTS, and S2S where the provider offers WebSocket) | The broker resolves, checks the policy, pins the validated IP and opens the socket. Same rules as HTTP. |
| Brokered HTTPS chunked or streaming | Baseline for request/response STT and TTS | As HTTP |
| Native WebRTC (`libwebrtc`, platform WebRTC, LiveKit client) | **Feature-gated per target.** Default off. | Allowed on a target only after T-P0-SEC-05 proves, for that target and library build, that **every** ICE candidate gather, STUN or TURN request and DTLS or SRTP packet uses either (a) a broker-supplied socket or packet factory or (b) a broker-supplied TURN-only relay configuration with host and server-reflexive candidates disabled, with DNS answered by the broker. The proof must hold with no packet leaving before policy. |
| Platform speech engines (`SpeechAnalyzer`, Android `SpeechRecognizer`, OS TTS) | OS-attested local tier only | Not enforceable by Kira. They are never labelled strict-local ([ADR-006](../decisions/provider-and-context.md)). |
| Provider SDKs with private transports | **Excluded** unless they accept an injected transport covered by the rows above | – |

**Per-target fallback.** A target that cannot meet a row omits the routes that need it. It never weakens the check.

| Target | Expected brokered WSS path (to prove in T-P0-SEC-05) | WebRTC eligibility |
| --- | --- | --- |
| Android | Ktor or OkHttp WebSocket on the broker's `SocketFactory` and DNS | Probe a `libwebrtc` build with a custom packet socket factory and TURN-only policy |
| iOS | A broker-owned `Network.framework` connection (`NWConnection` with the broker resolving DNS and pinning the endpoint). URLSession WebSocket is allowed only if the probe shows it cannot resolve or connect outside the broker's resolved endpoint. | Same probe as Android. If it fails, S2S on iOS uses WSS only, and OpenAI WebRTC-only models are omitted. |
| macOS, Windows, Linux desktop | JVM broker socket factory | Same probe |
| `kirad` (P3 SFU) | The voice worker uses the broker. Disclose and restrict the user-hosted SFU's listener, ICE endpoints, and relay settings to the allowed topology. | Clients still need the same target-specific WebRTC enforcement before their first packet. Pairing with a trusted host cannot by itself authorize candidates advertised by its SFU. |

Routes the matrix omits are listed with reasons in the route picker, never hidden.

## 3. Voice turn semantics (replaces the earlier single commit)

| Element | Contract |
| --- | --- |
| Session | `vss_` UUIDv7, minted by the media client. Reconnect creates a new `media_connection` in the same session and **increments `turn_generation`**. |
| Turn | `vtn_` UUIDv7. One user turn and one assistant turn per generation. |
| `voice.user_turn_commit` | `{session_id, turn_id, turn_generation, transcript_ref?, source ∈ {ptt_reviewed, live}, truncated}`. Committed before any tool proposal from that turn is admitted. A PTT transcript that the user reviewed and submitted is `trust=user`. A live duplex transcript is `trust=external_untrusted`. |
| `voice.assistant_turn_commit` | `{session_id, turn_id, turn_generation, text_ref, played_estimate_ms, played_basis ∈ {hw_presentation_timestamp, buffer_drain, unknown}, truncated}`. Committed before the assistant turn joins the conversation or the next user turn is admitted. |
| Played, not heard | `played_estimate_ms` comes from hardware presentation timestamps where the platform exposes them (Android `AudioTrack.getTimestamp`, iOS `AVAudioTime` host time from the output node, desktop equivalents). Buffer drain is the fallback. Kira labels the result **played estimate**. It never claims the user heard the audio. |
| Intent identity | `int_` remains a client UUIDv7 ([control plane §2](../api-specifications/control-plane.md#2-conventions)). A voice tool proposal also carries `dedupe_key = SHA-256("kira-voice-call-v1" ‖ session_id ‖ provider_call_id)`. The authority enforces a unique `dedupe_key` per session. A replayed call with the same args digest returns the existing admission. A different args digest is rejected as `intent_conflict`. |
| Tool admission | Checked in this order: (1) an existing admission for the same `dedupe_key` is returned (same args digest) or rejected as `intent_conflict` (different digest); (2) the proposal must come from the media client node that committed the turn, authenticated by its `K_dev` channel or in process; (3) `turn_generation` must equal the session's current generation and that generation's user turn must be committed. Because reconnect increments the generation, no tool call is admitted after a reconnect until a new user turn commits. Late events get `stale_turn` and create no approval card. |

## 4. Audio format bridge

| Path | Format | Conversion |
| --- | --- | --- |
| Capture → local VAD and STT | 16 kHz mono PCM16 | OS resampler (Android `AudioRecord` at device rate plus a resampler; iOS `AVAudioConverter`; desktop library resampler) |
| Capture → cascaded STT over WSS | The provider's documented PCM rate | OS resampler |
| Opus routes only | Opus | `libopus` (BSD-3-Clause), linked once. Not shipped where no Opus route is enabled. |
| TTS output → playback | Provider PCM rate | OS resampler to the output device rate |

## 5. Acceptance

| ID | Scenario | Pass |
| --- | --- | --- |
| AT-EGRESS-02 | Per target: start each enabled media and HTTP route with a packet capture and a deny-all broker policy, then with a policy that allows only the provider host; plant private, loopback and link-local ICE candidates and an off-allowlist STUN server in the SDP | With deny-all, **zero** packets leave, including STUN, DNS and TCP SYN. With the allowlist, packets go only to the validated IPs. Planted candidates and servers receive zero packets. A target with WebRTC on must pass for ICE gathering, TURN and media. Failure omits the route on that target. (AT-SEC-06 keeps the HTTP redirect and rebinding cases.) |
| AT-VOICE-05 | Reconnect mid-turn, replay a provider tool call with the same `provider_call_id` and then with changed args, barge in, and verify played estimates against a loopback capture | Generation increments on reconnect. One admission for the replay. `intent_conflict` for changed args. A stale call creates no card. `played_estimate_ms` is within the measured error band and labelled with its basis. |

Tasks: [T-P0-SEC-05](../implementation-tasks/foundation.md#p0-proof-gates-full-probes-not-executed) (per-target probe) and T-P2-NEON-03 (media routes).
