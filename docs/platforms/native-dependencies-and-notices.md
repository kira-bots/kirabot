# Native dependencies, licences, notices and language routes

Owner: Neon (packaging) with Opus 5.5 (core natives) and Astra (model assets). Date: 2026-11-23. Status: **planning inventory added by the [full-plan reconciliation](../planning/reviews/full-plan-reconciliation.md)** (FPO-16, NEON-AUD-02, NEON-AUD-07, NEON-AUD-13). The licence column records **what the plan assumes**. T-P0-SCOPE-05 must confirm each row against the exact pinned release, its bundled third-party code and its model card before any build ships. No legal review, licensing action or vendor contact has taken place.

## 1. Ownership and rules

- **One owner per component.** The owner pins the version, records the licence and notice text, and answers for upgrades.
- **One shared ggml build per app.** `llama.cpp` and `whisper.cpp` both vendor `ggml`. Two copies in one process waste memory and can clash on symbols. The build links a single `ggml` at a version both accept, or it ships only one of the two engines on that target (recorded in the tier table).
- **No copyleft in the default app.** The default store build carries no GPL or AGPL component and no LGPL component linked statically. This applies to code, data files (such as phonemizer dictionaries) and model weights. LGPL is allowed only as a dynamically replaceable library on desktop, if a future row needs it.
- **Models are assets, not dependencies.** Weights are downloaded or imported through the asset catalog ([system §4](../architecture/system.md#4-device-tiers-and-local-inference)) with licence acceptance. A weight is never bundled unless its licence allows redistribution in the store channel ([ADR-009](../decisions/distribution-and-licensing.md)).
- **Notices ship in the app.** Settings → About → Notices lists every component, licence and copyright from the generated SBOM (T-P1-SEC-06). Each store listing links to the same text.

## 2. Component inventory (assumed, to be confirmed)

| Component | Use | Assumed licence | Owner | Targets | Notes and confirmation needed |
| --- | --- | --- | --- | --- | --- |
| SQLite | Journal | Public domain | Opus | All | – |
| SQLCipher (community) | Encryption | BSD-style | Opus | All | Confirm the attribution text and the bundled OpenSSL or CommonCrypto provider per target |
| SQLite3MultipleCiphers | Fallback cipher | MIT | Opus | Fallback only | Only if T-P0-SEC-01 falls back |
| libsodium | Argon2id, AEAD fallback | ISC | Opus | All | – |
| `llama.cpp` and `ggml` | Local LLM | MIT | Opus | All with T1+ tier | Single shared `ggml` build |
| LiteRT-LM | Local LLM (Android, desktop) | Apache-2.0 | Opus | Conditional on T-P0-PLAT-01 | Includes TensorFlow Lite components; check NOTICE propagation |
| `whisper.cpp` | Strict-local STT | MIT | Neon | T2+ and desktop | Shares `ggml` |
| Silero VAD | VAD | MIT | Neon | All voice targets | Runs on ONNX Runtime (next row) or a ggml port |
| ONNX Runtime (mobile build) | VAD inference | MIT | Neon | Voice targets, only if Silero runs on it | Adds a native library per ABI; counted in the T-P0-PLAT-02 size budget |
| PDF text extraction | Local attachment text (P1) | Platform: Apple PDFKit; Android `PdfRenderer` text API only on API 35+. Bundled: PDFium (BSD-3-Clause, assumed) for Android API 31–34; Apache PDFBox (Apache-2.0) on desktop JVM | Neon | P1 Tier A, P2 Tier B | Android API 31–34 has no platform text extraction, so the bundled engine is required there. T-P1-NEON-03 falls back to filename and user-pasted text if parsing fails. |
| Kokoro-82M weights | Strict-local TTS, **English only** | Apache-2.0 | Neon | Voice targets | Its phonemizer path must avoid the GPL `espeak-ng` fallback. Kira ships only the English G2P path without `espeak-ng`. Other languages are not offered strict-locally. |
| `espeak-ng`, `piper1-gpl` | – | GPL-3.0 | – | **Excluded** | Blocked by the CI licence gate |
| `libopus` | Opus routes only | BSD-3-Clause | Neon | Where an Opus route is enabled | [Native transport §4](../security/native-transport-egress.md#4-audio-format-bridge) |
| `libwebrtc` or LiveKit client SDKs | Gated WebRTC | BSD-3-Clause (libwebrtc), Apache-2.0 (LiveKit) | Neon | Only where T-P0-SEC-05 passes | Includes many third-party notices. The SBOM must expand them. |
| JVM WebRTC wrappers (for example `webrtc-java` under the experimental Ktor WebRTC client) | Desktop WebRTC | Reported to bundle LGPL-2.1+ FFmpeg ([Neon audit](../planning/reviews/full-plan-neon.md#neon-aud-02-critical--direct-native-s2s-webrtc-bypasses-http-only-egress-broker--unspecified-kmp-mediawebrtc-stack)) | Neon | **Excluded by default** | Desktop S2S uses brokered WebSocket unless a build without FFmpeg, or a dynamically replaceable LGPL build, passes T-P0-SCOPE-05 and T-P0-SEC-05 |
| LiveKit server | P3 user-run SFU | Apache-2.0 | Neon | `kirad` (P3) | Distributed as a user-run template, not inside the app |
| Ktor, kotlinx libraries, SQLDelight | Core | Apache-2.0 | Opus | All | – |
| Koog | Optional adapter | Apache-2.0 | Opus | Conditional on T-P0-RT-01 | Excluded modules per [trust §8](../security/trust-and-permissions.md#8-egress-ssrf-and-injection) |
| Compose Multiplatform | UI | Apache-2.0 | Astra | All | – |
| ACP Kotlin SDK | P3 companion | Apache-2.0 | Neon | Desktop (P3) | User-installed agents are not redistributed |
| Open-weight LLM candidates | Local models | Per model (often custom licences with use policies) | Astra | Asset catalog | T-P0-SCOPE-03 lists only cleared models. Weights with use restrictions are shown with their terms on acceptance. |
| Whisper model weights | Local STT | MIT (OpenAI Whisper) | Neon | Asset catalog | Confirm for each converted ggml file |

## 3. Arabic and English voice routes

| Route | English | Arabic | Arabic–English code-switching | Assurance label |
| --- | --- | --- | --- | --- |
| Strict-local STT (`whisper.cpp`) | Yes | Yes, quality unmeasured on T1 | Unmeasured | Strict local |
| Strict-local TTS (Kokoro) | Yes | **No** | No | Strict local |
| OS-attested STT (`SpeechAnalyzer`, Android `SpeechRecognizer` offline pack) | Where the OS pack exists | Where the OS pack exists for the chosen locale | OS-dependent | OS-attested |
| OS TTS | Yes | Where the OS voice exists | OS-dependent | OS-attested |
| Cascaded remote STT and TTS | Per provider | Per provider registry entry | Per provider (`code_switching_languages`) | Remote, disclosed |
| S2S | Per provider | Per provider | Per provider | Remote, disclosed |
| No speech route for a language | Text only | **Text only, with captions**, never a silent switch to a remote route | – | – |

An Arabic user who chooses strict-local mode gets local Arabic STT (if it meets the tier budget) and **text or OS-attested speech output**. The route picker states this. Kira never labels OS TTS as strict-local to fill the gap.

## 4. iOS memory and co-residency

| Cell | Rule to measure in T-P0-PLAT-01 and T-P2-NEON-02 |
| --- | --- |
| Memory entitlement | Record whether `com.apple.developer.kernel.increased-memory-limit` is requested, granted in the build and effective on each reference iPhone. The tier table names the entitlement state, and the T1 gate must pass **without** relying on it. |
| LLM and STT together | Peak RSS with a loaded local LLM and `whisper.cpp` in one process during a voice turn. If it exceeds the tier budget, the target uses LLM-only or STT-only local mode per turn, unloading between, and reports the switch latency. |
| Background | No local model runs in the background on iOS beyond the continued-processing case in [T-P0-PLAT-03](../implementation-tasks/foundation.md#p0-proof-gates-full-probes-not-executed). The background GPU resource is checked at run time (`BGTaskScheduler.supportedResources`). Apple documents it for iPad, so iPhone plans assume CPU-only continuation or none. |

## 5. Acceptance

| ID | Scenario | Pass |
| --- | --- | --- |
| AT-LIC-01 | Generate the SBOM for every release artifact and run the licence gate, then plant an `espeak-ng` data file, a second `ggml` copy and a GPL transitive dependency | The gate fails on each planted item. The in-app notices match the SBOM. Every component in §2 has an owner and a confirmed licence row for the pinned version. |

Tasks: [T-P0-SCOPE-05](../implementation-tasks/foundation.md#p0-proof-gates-full-probes-not-executed) (inventory and confirmation), T-P1-SEC-06 (SBOM and gate), [T-P1-NEON-04](../implementation-tasks/edge.md#4-phase-p1-standalone-mvp-edge-tasks) (notices and store declarations).
