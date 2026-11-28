# Edge Implementation Tasks (P0–P4)

- **Owner:** Gemini 4 Neon (High)
- **Date:** 2026-11-23 (Africa/Cairo)
- **Status:** **Planning only. No task here has been executed or authorized.** Every task requires a later implementation authorization. No installs, builds, store submissions, or authenticated vendor checks have been performed.
- **ID Scheme:** `T-<phase>-NEON-<nn>` (20 edge tasks across P0–P4, complementing the 81 tasks — 65 foundation + 16 product — in [foundation.md](foundation.md) and [product.md](product.md), for 101 total tasks in [dependency-graph.md](dependency-graph.md)). The [full-plan reconciliation](../planning/reviews/full-plan-reconciliation.md) added T-P1-NEON-04 and T-P2-NEON-09 and corrected edges; the dependency-graph table is the canonical edge list.
- **Complexity Scale:** `S` ≤ 3 days, `M` ≤ 2 weeks, `L` ≤ 6 weeks, `XL` > 6 weeks (one engineer, rough unmeasured estimate).
- **Referenced Specs & ADRs:** [support-matrix.md](../platforms/support-matrix.md), [voice-and-media.md](../features/voice-and-media.md), [connector-system.md](../integrations/connector-system.md), [service-profiles.md](../integrations/service-profiles.md), [device-and-proactivity.md](../features/device-and-proactivity.md), [voice-and-connectors.md](../decisions/voice-and-connectors.md) (`ADR-007`, `ADR-008`), [reviews/neon.md](../planning/reviews/neon.md).

---

## 1. Cross-Pack Dependency Graph

All edges are acyclic and reference exact IDs from [foundation.md](foundation.md) (`T-P*-*`) and [product.md](product.md) (`T-P*-PROD-*`). Neon also co-contributes edge evidence to Opus's `T-P0-SCOPE-02` (push scope) and `T-P0-SCOPE-04` (polling budget).

```mermaid
flowchart LR
  subgraph P0["P0 Proof Gates"]
    N01[T-P0-NEON-01<br/>Desktop pkg/sign]
    N02[T-P0-NEON-02<br/>Desktop/Linux keys]
    OP_PL2[T-P0-PLAT-02]
    OP_PL3[T-P0-PLAT-03]
    OP_PL4[T-P0-PLAT-04]
    OP_SC1[T-P0-SCOPE-01]
    OP_SC2[T-P0-SCOPE-02]
    OP_SC3[T-P0-SCOPE-03]
    OP_SC4[T-P0-SCOPE-04]
    OP_SE3[T-P0-SEC-03]
    OP_SC5[T-P0-SCOPE-05]
    OP_RT3[T-P0-RT-03]
  end

  subgraph P1["P1 Standalone MVP"]
    N11[T-P1-NEON-01<br/>Tier A shells+pickers]
    N12[T-P1-NEON-02<br/>OAuth PKCE+CredInj]
    N13[T-P1-NEON-03<br/>F-MEDIA local]
    N14[T-P1-NEON-04<br/>Store compliance+report]
    OP_SE6[T-P1-SEC-06]
    OP_SE1[T-P1-SEC-01]
    OP_SE2[T-P1-SEC-02]
    OP_EF4[T-P1-EFF-04]
    OP_DA1[T-P1-DATA-01]
    AS_PR4[T-P1-PROD-04]
    OP_MVP[T-P1-MVP-01]
  end

  subgraph P2["P2 Core (Voice, Connectors, Tier B)"]
    N21[T-P2-NEON-01<br/>Tier B+kirad OS+FGS]
    N22[T-P2-NEON-02<br/>Native audio+Local PTT]
    N23[T-P2-NEON-03<br/>Direct Cascaded+S2S]
    N24[T-P2-NEON-04<br/>Media P2 audio/STT]
    N25[T-P2-NEON-05<br/>Connector runtime]
    N26[T-P2-NEON-06<br/>P2 connectors]
    N27[T-P2-NEON-07<br/>Dual-ver HTTP MCP]
    N28[T-P2-NEON-08<br/>Isolated kirad webhooks]
    N29[T-P2-NEON-09<br/>kirad OS services]
    OP_E6[T-P2-EFF-06]
    OP_H1[T-P2-HOST-01]
    OP_H3[T-P2-HOST-03]
    AS_PR2[T-P2-PROD-02]
    AS_PR3[T-P2-PROD-03]
  end

  subgraph P3["P3 Advanced (SFU, Companion, ACP, Push)"]
    N31[T-P3-NEON-01<br/>Self-host LiveKit]
    N32[T-P3-NEON-02<br/>P3 connectors+stdio MCP]
    N33[T-P3-NEON-03<br/>Companion+ACP+IDE+Browser]
    N34[T-P3-NEON-04<br/>UnifiedPush+Proactive]
    OP_DL1[T-P3-DELIV-01]
    OP_H4[T-P2-HOST-04]
  end

  subgraph P4["P4 Long-Term (Triggered)"]
    N41[T-P4-NEON-01<br/>Relay client+WebMCP+Gates]
    OP_DL2[T-P4-DELIV-02]
  end

  OP_SE3 --> N02
  N01 --> N11 ; OP_PL2 --> N11 ; OP_PL4 --> N11 ; OP_RT3 --> N11
  OP_SE1 --> N12 ; OP_SE2 --> N12 ; OP_EF4 --> N12 ; N02 --> N12
  OP_DA1 --> N13 ; OP_SE2 --> N13 ; N11 --> N13
  N13 --> AS_PR4
  N11 --> N14 ; OP_SE6 --> N14 ; OP_SC5 --> N14 ; OP_SE2 --> N14 ; AS_PR4 --> N14
  N11 --> OP_MVP ; N13 --> OP_MVP ; N14 --> OP_MVP

  N01 --> N21 ; N11 --> N21 ; OP_PL3 --> N21
  OP_H1 --> N29 ; N01 --> N29 ; N02 --> N29
  N11 --> N22 ; OP_SC3 --> N22 ; OP_SC5 --> N22 ; N21 --> N22
  N22 --> N23 ; OP_SE2 --> N23 ; AS_PR3 --> N23
  N13 --> N24 ; N22 --> N24
  N12 --> N25 ; OP_EF4 --> N25 ; OP_SC4 --> N25
  N25 --> N26
  N25 --> N27 ; OP_SE2 --> N27
  N25 --> N28 ; OP_H3 --> N28 ; N29 --> N28
  N11 --> OP_E6 ; OP_H3 --> OP_E6

  N23 --> N31 ; OP_H3 --> N31
  N26 --> N32 ; N27 --> N32 ; N28 --> N32 ; N33 --> N32
  N21 --> N33 ; N25 --> N33 ; OP_H3 --> N33 ; OP_H4 --> N33 ; OP_E6 --> N33
  N21 --> N34 ; OP_SC2 --> N34 ; OP_DL1 --> N34 ; AS_PR2 --> N34

  OP_DL2 --> N41 ; N33 --> N41 ; N32 --> N41
```

---

## 2. Cross-Pack Contract Reconciliation Status (Gate F)

The planning baseline incorporates the cross-owner edge findings. The [planning status](../planning-status.md) records the review outcomes and future release proofs.

1. **Effect Connector SPI.** The [control plane](../api-specifications/control-plane.md#7-effect-connector-spi-contract-for-neon) defines token preparation, declared resolution reads, watch lifecycle, conservative correlation, and a holder permit tied to an authenticated challenge and monotonic deadline. T-P1-EFF-04 and T-P2-EFF-06 own the core work. T-P2-NEON-06 proves Gmail Sent header preservation before enabling that correlation path.
2. **Host Reboot & Webhook Isolation ([control plane §5.1](../api-specifications/control-plane.md#51-host-states-and-listeners) / `T-P2-HOST-01..03`):** paired-device SPKI allowlist stored outside the locked project DB for read-only `GET /v1/host` (`locked_after_reboot`, unlock only at a local console or SSH TTY, `AT-SEC-14`, `AT-HOST-01`), and an isolated webhook listener (`/webhooks/<connector_id>/<route_id>`) that is not running while locked and answers `/v1/*` with `404` (`AT-API-09`, `AT-CONNECT-05`, `AT-DATA-08`).
3. **Provider Registry Voice Columns (`providers/registry.md` / `T-P1-PROD-01`):** **Adopted by Astra** (voice capability fields, canonical `zdr_posture` enum, RFC 8252 native callbacks, SIWC Realtime exclusion).
4. **Companion-Bound Grants & Leases ([device and proactivity §4](../features/device-and-proactivity.md#4-architecture-data-contracts--interfaces) / `T-P3-NEON-03`):** node-bound `CompanionGrant` (non-transferable across transfer/restore), monotonic `CompanionExecutionLease`, process-tree containment and authenticated IPC (`AT-DEVICE-02`, `AT-DEVICE-05`). Remote-holder dispatch uses the single `DispatchPermit` built in T-P2-EFF-06 (`AT-API-08`).

---

## 3. Phase P0: Edge Proof Gates (Unexecuted Probes)

Common rules follow [foundation.md](foundation.md): release-signed artifacts on physical hardware (no emulator-only verdicts for OS lifecycle/packaging), synthetic fixtures, zero paid accounts or store publications. **All `AT-*` references below are provisional acceptance test specifications; zero runtime tests have been executed.**

| Task | Objective & Method | Metrics & Pass Gate (Hypotheses) | Reversible Default & Fallback | Output | Cx | Links |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **`T-P0-NEON-01`** Desktop JVM+JNI packaging, signing & notarization probe (replaces `EXP-S1`) | Package minimal KMP/Compose Desktop + `llama.cpp` JNI + SQLCipher into: (a) macOS Developer ID `.dmg`/`.pkg` with Hardened Runtime & local notarization-readiness check (`codesign`/`spctl` entitlement audit), (b) Windows MSIX Full Trust (`runFullTrust`/`mediumIL`) & signed Win32 installer, (c) Linux `.deb`/`.rpm`/AppImage. | Cold start `≤ 2.5 s` on 16 GB desktop; installer size `≤ 120 MB` (excl. model weights); zero Hardened Runtime / Gatekeeper / SmartScreen entitlement violations; `SMAppService` / `systemd --user` dry-run start succeeds. | Default: Developer ID (macOS), MSIX Full Trust or signed Win32 (Windows), native `.deb`/`.rpm`/AppImage (Linux). Fallback: thin Store shell + optional CLI/daemon Companion if MSIX/notarization hits unexpected friction. | Desktop packaging & signing blueprint v1 | M | `ADR-002`, `AT-PLAT-03` |
| **`T-P0-NEON-02`** Desktop `K_presence` & headless Linux keystore probe | Probe hardware-backed / OS-backed key storage and presence signing across macOS Keychain + Touch ID/password, Windows DPAPI + Windows Hello (`KeyCredentialManager`), Linux desktop `org.freedesktop.secrets` (GNOME Keyring, KWallet, minimal Sway/Hyprland session), and headless Linux `systemd-creds` / encrypted passphrase keystore. | Deterministic behavior matrix for locked/unlocked/rebooted states; zero plaintext key material on disk (`AT-SEC-02` canary scan); headless Linux `kirad` starts cleanly into `locked_after_reboot` until unlocked via console/SSH (`AT-SEC-14`, `AT-HOST-01`). | Default: OS keychain on desktop; `systemd-creds` / Argon2id passphrase-wrapped keyfile on headless Linux. Fallback: explicit passphrase-wrapped vault when `SecretService` D-Bus daemon is absent. | Desktop/headless key-class matrix v1 (feeds `T-P1-SEC-01`) | S | `ADR-005`, `AT-SEC-10`, `AT-SEC-14`, `AT-HOST-01`, `AT-PLAT-03` |

*Shared P0 Co-Owned Inputs:* Neon contributes verified APNs/FCM/UnifiedPush evidence to Opus's `T-P0-SCOPE-02` and Gmail/Calendar/Slack/Binance polling quota curves to `T-P0-SCOPE-04`.

---

## 4. Phase P1: Standalone MVP Edge Tasks

**P1 Edge Exit:** Tier A shells (Android API 36 / min API 31, iOS 26 / min iOS 18, macOS Developer ID) pass packaging, accessibility/RTL/interruption (`AT-PLAT-01..06` Tier A subset), negative cross-app/silent-mic fixtures (`AT-DEVICE-04`, `AT-VOICE-04`), RFC 8252 OAuth/PKCE + pre-TX5 `auth_prepare` harness (`AT-CONNECT-02`, `AT-API-07`), local `F-MEDIA` image, PDF and text attachment custody (`AT-MEDIA-01..02`; audio is P2), and store compliance with the in-app report path and licence notices (`AT-STORE-01`, `AT-LIC-01`). T-P1-NEON-02 is optional in P1 (it serves conditional SIWC) and is not an MVP prerequisite.

| Task | Prerequisites | Outputs & Interfaces | Cx | Tests | CI / Fixtures & Fallback |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **`T-P1-NEON-01`** Tier A platform shells, native pickers, interruption & accessibility | `T-P0-NEON-01`, `T-P0-PLAT-02`, `T-P0-PLAT-04`, `T-P0-RT-03` | Android (API 36, **min API 31**), iOS (26, **min iOS 18**), and macOS (Apple Silicon Developer ID) app shells; native OS file/photo pickers (`SAF`, `UIDocumentPicker`, `NSOpenPanel`); OS ShareSheet intake; phone-call/audio/memory interruption handlers; Arabic-English RTL with bidi isolation of untrusted strings & VoiceOver/TalkBack/Dynamic Type/keyboard pass; negative manifest/entitlement audit (`R-VOICE-02`, `R-DEVICE-02`). | L | `AT-PLAT-01`, `AT-PLAT-02`, `AT-PLAT-03`, `AT-PLAT-04`, `AT-PLAT-05`, `AT-PLAT-06`, `AT-DEVICE-04` | Physical Tier A device checks + automated manifest/Info.plist lint in CI. Fallback: swap any failing Compose MP surface to native SwiftUI / Android View per `ADR-002`. |
| **`T-P1-NEON-02`** RFC 8252 native OAuth 2.1 PKCE & `auth_prepare` (`CredentialInjector`) SPI bridge | `T-P0-NEON-02`, `T-P1-SEC-01`, `T-P1-SEC-02`, `T-P1-EFF-04` | External-browser OAuth 2.1 PKCE (`S256`) engine (claimed HTTPS App/Universal Links on Android/iOS, loopback `127.0.0.1` on desktop, `state`/registration binding); single-flight pre-TX5 `auth_prepare` (`prepared_auth` + monotonic `auth_generation`) with atomic rotating-refresh-token persistence outside SQLite write TXs; integration hook for Astra's conditional SIWC (`T-P1-PROD-02`). | M | `AT-CONNECT-02`, `AT-API-07`, `AT-SIWC-01` (callback gate) | Local mock OAuth 2.1 issuer enforcing single-use rotating refresh tokens + redirect-interception/replay negative tests. Fallback: withhold any issuer profile whose redirect registration conflicts with RFC 8252. |
| **`T-P1-NEON-03`** `F-MEDIA` local attachment custody, EXIF strip & extraction provenance (image, PDF, text) | `T-P1-DATA-01`, `T-P1-SEC-02`, `T-P1-NEON-01` | Attachment handles consumed by `T-P1-PROD-04`. Copy-on-attach encrypted project blob ingestion; default EXIF/GPS/camera metadata stripper for images; byte/page/resolution caps; local PDF/text/image parser (PDFKit, Android `PdfRenderer` on API 35+ or bundled PDFium on API 31–34, PDFBox on JVM per [native dependencies](../platforms/native-dependencies-and-notices.md)) tagging extraction provenance (`local_parser` vs. `remote_vision_model`) and sticky `taint_labels[]` (`trust=external_untrusted`) with `derived_from` tombstone invalidation; explicit consent gate before external multimodal transmission. | M | `AT-MEDIA-01`, `AT-MEDIA-02`, `AT-CHAT-02` | Synthetic fixture pack (JPEG w/ GPS EXIF, malformed PDF, oversized 100 MB file, canary strings). Fallback: raw local text/filename attachment if PDF parser fails on corrupted input. |
| **`T-P1-NEON-04`** Store compliance, in-app report intake & licence notices | `T-P1-NEON-01`, `T-P1-SEC-06`, `T-P0-SCOPE-05`, `T-P1-SEC-02`, `T-P1-PROD-04` | Play build: in-app report flow to the developer without leaving the app, explicit consent and preview, offline draft, send through the egress broker to its declared intake host, distinguish pre-send failure from an uncertain receipt, and document safeguards for the enabled generation routes. Other builds operate independently of the intake. [ADR-009](../decisions/distribution-and-licensing.md) Apple privacy manifest and nutrition label, Play Data safety form, export-classification note, in-app open-source notices generated from the SBOM. | M | `AT-STORE-01`, `AT-LIC-01` | Payload and canary fixture, notices-vs-SBOM diff in CI. Fallback: hold the Play listing; other builds ship without the intake. |

---

## 5. Phase P2: Core Edge Tasks (Tier B Desktop, Voice, Priority Connectors, Remote MCP, Webhooks)

**P2 Edge Exit:** Tier B desktops (Windows, Linux) pass packaging; `kirad` OS service wrappers pass locked-host checks; Strict-Local/OS-Attested PTT + Direct Cascaded + Direct Native S2S voice pass `AT-VOICE-01..05` and `AT-API-06` over brokered WSS (WebRTC only on targets that pass `AT-EGRESS-02`); audio attachments pass `AT-MEDIA-01..02`; P2 connectors + dual-version HTTP MCP + isolated `kirad` webhook listener pass `AT-CONNECT-01..05` (with `AT-DATA-08`, `AT-API-09`, `AT-HOST-01`); honest proactive scheduling UX passes `AT-PROACT-01..02` (local).

| Task | Prerequisites | Outputs & Interfaces | Cx | Tests | CI / Fixtures & Fallback |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **`T-P2-NEON-01`** Tier B desktop shells & mobile FGS/notification prep | `T-P0-NEON-01`, `T-P0-PLAT-03`, `T-P1-NEON-01` | Windows (MSIX Full Trust / signed Win32; `arm64` conditional on native JNI proof) and Linux (`.deb`/`.rpm`/AppImage + XDG `FileChooser`) desktop app shells; Android `NotificationChannel`s (4 canonical priorities) + Play `FOREGROUND_SERVICE_MICROPHONE` review artifact bundle (respecting Android 15+ 6 h / 24 h `dataSync`/`mediaProcessing` caps & API 36 quotas); iOS foreground-only `BGContinuedProcessingTaskRequest` & opt-in `Time Sensitive` capability (zero Critical Alerts); lock-screen redaction. Needs no host. | L | `AT-PLAT-01..06` (Tier B), `AT-SEC-08`, `AT-PROACT-01`, `AT-PROACT-02` (local) | Desktop VM/physical packaging CI + Play FGS video review checklist. Fallback: desktop Win32/AppImage only if MSIX/Snap review stalls. |
| **`T-P2-NEON-02`** Native audio engines, Silero VAD, Local PTT STT/TTS & license hygiene | `T-P0-SCOPE-03`, `T-P0-SCOPE-05`, `T-P1-NEON-01`, `T-P2-NEON-01` | Platform audio adapters (`AVAudioEngine`, Android `AudioRecord`/Oboe, CoreAudio/WASAPI/PipeWire) with Bluetooth HFP/BLE Audio & interruption handling; `Silero VAD` (`MIT`); strict verified-local offline `whisper.cpp` (`MIT`) + Kokoro-82M (`Apache-2.0`, non-GPL phonemizer) separated cleanly from OS-attested STT/TTS (`SpeechAnalyzer`/`SpeechRecognizer`/OS TTS, never labeled strict zero-socket local); CI license gate blocking GPL-3.0 `piper1-gpl`/`espeak-ng` in default app; strict-local TTS is English-only until a non-GPL Arabic voice passes, Arabic uses OS-attested or text ([native dependencies §3](../platforms/native-dependencies-and-notices.md#3-arabic-and-english-voice-routes)). | L | `AT-VOICE-01`, `AT-VOICE-04`, `AT-VOICE-FAULT-01` | Offline synthetic WAV/PCM barge-in & Bluetooth-disconnect harness + license scanner in CI. Fallback: OS-attested STT/TTS (disclosed truthfully) on T1 hardware if `whisper.cpp`/Kokoro exceeds thermal/RSS budget. |
| **`T-P2-NEON-03`** Direct Cascaded & Direct Native S2S voice adapters + QoS/ZDR harness | `T-P0-SEC-05`, `T-P1-SEC-02`, `T-P2-NEON-02`, `T-P2-PROD-03` | `VoiceSessionPort` implementations for Direct Cascaded (Deepgram Flux / ElevenLabs Scribe v3 + Kira Core LLM + Aura-2 / Cartesia Sonic / ElevenLabs Flash) and Direct Native S2S (OpenAI `gpt-realtime-2.1`/`gpt-live-1.1`, Gemini Live w/ `contextWindowCompression` + `sessionResumption` where model/account supported, xAI `grok-voice-3.0`); brokered WSS media transport by default, WebRTC only per target after `T-P0-SEC-05`; `voice.user_turn_commit` / `voice.assistant_turn_commit` with labelled played estimate, `dedupe_key` and generation increment on reconnect ([native transport §3](../security/native-transport-egress.md#3-voice-turn-semantics-replaces-the-earlier-single-commit)); audio format bridge; Effect Broker CEO gate for live tools; **zero provider-hosted built-in tools** (verify echoed `session.updated` / locked Gemini `liveConnectConstraints`); ephemeral token mint/disposal on `consent_rev`/route/payer change vs BYOK; zero silent cross-vendor failover; 4-field retention/ZDR disclosure; bilingual Arabic-English & latency/cost harness. | XL | `AT-VOICE-01`, `AT-VOICE-02`, `AT-VOICE-03`, `AT-VOICE-04`, `AT-VOICE-05`, `AT-API-06`, `AT-EGRESS-02` (media routes) | Mock WS/WebRTC voice server testing `GoAway` resumption, barge-in mid-sentence, echoed provider-hosted tool rejection, ephemeral token disposal, tool CEO rejection, and mid-session outage pause. Fallback: flip cloud default between Cascaded and Direct S2S behind `VoiceSessionPort` based on P2 harness data (`ADR-007`). |
| **`T-P2-NEON-04`** `F-MEDIA` P2 audio attachment duration & batch STT extraction | `T-P1-NEON-03`, `T-P2-NEON-02` | Bounded audio clip attachment ingestion (duration/size caps, encrypted blob storage), local batch transcription via `whisper.cpp` / OS STT with explicit provenance, and user-confirmed remote STT option. | S | `AT-MEDIA-01`, `AT-MEDIA-02` | Synthetic audio fixtures (short voice note, Arabic-English clip, oversized audio rejected). Fallback: keep audio playable without transcript if local STT unavailable. |
| **`T-P2-NEON-05`** Connector runtime, signed manifest verifier, `watch_ledger` & synthetic harness | `T-P0-SCOPE-04`, `T-P1-EFF-04`, `T-P1-NEON-02` | Connector runtime implementing `control-plane.md §7.1–7.4` Effect SPI (`auth_prepare`, `resolution_reads` read-grant check, `render_request(CEO, prepared_auth)` with Egress retries OFF on consequential methods, `sync` cursor state, `watch_ledger` canonical states (`teardown_pending`/`torn_down`/`orphaned` on transfer, `invalid` on restore), `heuristic_query` negative-stays-`outcome_unknown`; consumes the `T-P2-EFF-06` permit for remote-holder dispatch without reimplementing it); signed connector manifest & digest verification; reusable synthetic connector test harness. | L | `AT-CONNECT-01`, `AT-CONNECT-02`, `AT-CONNECT-03`, `AT-SEC-13`, `AT-CORE-FAULT-01` | Fault-injected mock SaaS server (timeout-after-write, HTTP 429/410, rotating refresh conflict, delayed/partitioned holder permit, restore clone). Blocks all real connectors until green. |
| **`T-P2-NEON-06`** P2 priority connectors (Binance public, Calendar, Drive `drive.file`, gated Gmail) | `T-P2-NEON-05` | Production adapters for: (1) **Binance public market data** (`data-api.binance.vision`, 6k weight/min budgeter, HTTP `418`/`451` backoff, zero trading keys), (2) **Google Calendar** (split read/write scopes, `syncToken` `410 GONE` full resync, client `id` as `natural_key` only with `kira_effect_id` private-property reconcile and zero automatic resend), (3) **Google Drive** (`drive.file` non-restricted scope), (4) **Gmail** (gated testing / BYO-OAuth proof path: May 1 2026 quota budgeter pacing each account at ≤50% of 6,000 units/min; custom `X-Kira-Effect-Id` MIME header Sent metadata lookup under `gmail.readonly`/`gmail.modify` — since Gmail REST overwrites client `Message-ID` and `gmail.metadata` rejects `q` — with live sandbox preservation proof hold and negative-match staying `outcome_unknown`). | L | `AT-CONNECT-01`, `AT-CONNECT-02`, `AT-CONNECT-03` + Binance regional HTTP `451` smoke fixture | Contract mocks per vendor + regional HTTP `451` Binance fixture + Gmail quota-limit & `X-Kira-Effect-Id` Sent metadata proof fixture. Fallback: ship Binance + Calendar + Drive `drive.file` while Gmail stays gated on CASA / restricted-scope verification. |
| **`T-P2-NEON-07`** Dual-version remote Streamable HTTP MCP client (`2025-11-25` + `2026-07-28`) | `T-P1-SEC-02`, `T-P2-NEON-05` | `McpTransportAdapter` routed strictly through Egress Broker (SSRF + DNS-rebinding guards; automatic HTTP retries OFF on consequential methods), supporting MCP `2025-11-25` (session header) and `2026-07-28` (stateless core + per-request capability negotiation); pinned tool-list SHA-256 digest verification with re-consent on schema drift; isolated from Koog 1.3.0's pinned `kotlin-sdk 0.11.1`. | M | `AT-CONNECT-04`, `AT-SEC-06`, `AT-SEC-09` | Mock MCP servers (`2025-11-25` + `2026-07-28`), DNS-rebinding SSRF fixture (`169.254.169.254`, `127.0.0.1`), mid-session tool-mutation fixture. Fallback: `2025-11-25` compatibility mode only if upstream `2026-07-28` server absent. |
| **`T-P2-NEON-08`** Optional isolated `kirad` public webhook listener & watch renewal worker | `T-P2-HOST-03`, `T-P2-NEON-05`, `T-P2-NEON-09` | Opt-in public webhook HTTP listener bound to a separate port/route (`/webhooks/<connector_id>/<route_id>`, opaque secret route ID bound to `(lineage_id, epoch, watch_id)`, never reused) that answers `/v1/*` with `404`, applies `webhook_body_max`, `webhook_rate` and bounded handshake echoes (Slack `url_verification`, Graph `validationToken`) per [control plane §5.1](../api-specifications/control-plane.md#51-host-states-and-listeners), and is not running while `kirad` is `locked_after_reboot`; vendor signature/OIDC/`clientState` verification; dedupe ledger and `trigger_occurrence_id`; wake-hint enqueue to delta poller; `watch_ledger` renewal worker with canonical states (`teardown_pending`/`torn_down`/`orphaned` on transfer, `invalid` + `needs_full_resync` on restore). No path that needs a publisher secret. | M | `AT-CONNECT-05`, `AT-DATA-08`, `AT-API-09`, `AT-HOST-01`, `AT-PROACT-03` (webhook half) | Adversarial proxy test attempting `/v1/*` path traversal, forged HMAC/JWT, locked-host ingestion, replay storms, and restored-clone watch suppression. Fallback: polling-only mode when user configures no public ingress. |
| **`T-P2-NEON-09`** `kirad` OS service wrappers | `T-P2-HOST-01`, `T-P0-NEON-01`, `T-P0-NEON-02` | `systemd` (system and `--user`) units with `systemd-creds`, macOS `SMAppService`/launchd, optional Windows service; observable `locked_after_reboot` status and console/SSH-TTY unlock wiring; separate service user and data-dir permissions | M | `AT-HOST-01`, `AT-SEC-14` | Linux VM and macOS physical reboot matrix. Fallback: documented manual start. |

---

## 6. Phase P3: Advanced Edge Tasks (Self-Hosted SFU, Companion/ACP/IDE/Browser, P3 Connectors, UnifiedPush)

**P3 Edge Exit:** Optional self-hosted LiveKit on `kirad` passes voice handoff; Desktop Companion + ACP coding agents + VS Code + bounded Browser pass `AT-DEVICE-01..03` and `AT-DEVICE-05` (plus `AT-API-08` via `T-P2-EFF-06` for remote-holder consequential dispatch); P3 connectors + local `stdio` MCP pass `AT-CONNECT-01..06` and `AT-PROACT-03`; Android/Linux UnifiedPush passes `AT-PROACT-02`.

| Task | Prerequisites | Outputs & Interfaces | Cx | Tests | CI / Fixtures & Fallback |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **`T-P3-NEON-01`** Optional self-hosted LiveKit SFU & Kira Voice Worker on `kirad` | `T-P2-HOST-03`, `T-P2-NEON-03` | Opt-in `kirad` voice worker bridging user-hosted LiveKit WebRTC rooms to Kira Core's `VoiceSessionPort` (supporting network/cellular switch & multi-device handoff) with identical `turn_generation` + `spoken_audio_offset_ms`, ephemeral token disposal, and Effect Broker CEO invariants; reference self-host Docker/systemd template (planning artifact only). | L | `AT-VOICE-01..03` (SFU mode) | Local LiveKit test container + simulated Wi-Fi→cellular packet-loss & reconnect fixture. Fallback: clients remain on P2 Direct Cascaded / Direct S2S without SFU. |
| **`T-P3-NEON-02`** P3 connectors (GitHub, Linear, Telegram, Notion, MS Graph, Slack; Jira only if its proof passes) + local `stdio` MCP | `T-P2-NEON-06`, `T-P2-NEON-07`, `T-P2-NEON-08`, `T-P3-NEON-03` | Adapters per [service profiles §4–§5](../integrations/service-profiles.md#5-publisher-secret-check), none needing a publisher secret: GitHub (user token or BYO App, ETag polling, optional user-created repo webhook), Linear (client UUID as `natural_key` until duplicate rejection is documented), Telegram Bot API (polling + optional `kirad` webhook + redacted wake hint), Notion (`2026-03-11`), MS Graph (PKCE public client, `ImmutableId`, `clientState`, proof of the `x-kira-effect-id` header), Slack (BYO internal app, Socket Mode, `metadata.message:read`), Jira Cloud (polling only; personal-credential eligibility is a future proof, not promised); local `stdio` MCP host inside Desktop Companion with scrubbed environment and monotonic lease kill (`AT-CONNECT-06`). | XL | `AT-CONNECT-01..05` (per profile), `AT-CONNECT-06` (local `stdio` MCP), `AT-PROACT-03` | Per-vendor contract mock suite (Jira 3-tier `429` + refresh race, Slack `1 req/min` tier limit, Telegram non-idempotent send, `stdio` env-scrub/hang kill). Fallback: release each connector independently as its account/review gate clears. |
| **`T-P3-NEON-03`** Desktop Companion, Companion Grants/Leases, ACP Coding Agents, VS Code & Bounded Browser | `T-P2-NEON-01`, `T-P2-NEON-05`, `T-P2-HOST-03`, `T-P2-HOST-04`, `T-P2-EFF-06` | Disabled-by-default Desktop Companion daemon; `CompanionGrant` + `CompanionExecutionLease` (cgroup v2, Job Object and macOS process group plus descendant sweep on lock/revoke/disconnect/restore; per-boot token plus peer-credential IPC; egress disclosure for user-installed agents; integrates the `T-P2-EFF-06` holder logic for remote-holder consequential external writes); scoped workspace FS guard (symlink/realpath + denylist); **ACP adapter (`agentclientprotocol/kotlin-sdk`, Apache-2.0)** for user-installed OpenCode (`MIT`), Codex (`Apache-2.0`), and Claude Code (`claude-agent-acp`, never bundling proprietary TS SDK) mapping `session/request_permission` from **actual tool parameters** → Kira CEO (`READ_WRITE` `ACP_AGENT` classified `privileged` with OS-sandbox boundary disclosure); VS Code MCP/Agent Plugins bridge; opt-in bounded Chrome MV3 Native Messaging / DevTools MCP `--autoConnect` bridge. | XL | `AT-DEVICE-01`, `AT-DEVICE-02`, `AT-DEVICE-03`, `AT-DEVICE-04` (desktop), `AT-DEVICE-05`, `AT-API-08` (companion integration of the `T-P2-EFF-06` gate) | Synthetic ACP mock agent + path-traversal/symlink escape suite + screen-lock/kill-switch soak + clock-skew/suspend permit fixture + Chrome 136/155 policy-block fixtures. Fallback: `codex app-server` / `opencode serve` if ACP CLI flag drifts; OS ShareSheet if Chrome blocks bridge. |
| **`T-P3-NEON-04`** Android/Linux UnifiedPush adapter, Wayland portals & proactive trigger wiring | `T-P0-SCOPE-02`, `T-P2-NEON-01`, `T-P2-PROD-02`, `T-P3-DELIV-01` | UnifiedPush receiver for Android (`Sunup`, self-hosted `ntfy`, `NextPush`) and Linux (`KUnifiedPush`) delivering encrypted/opaque wake references (`AT-PROACT-02`); Linux Wayland XDG `GlobalShortcuts` (opt-in PTT hotkey); proactive workflow trigger integration (immediate, scheduled, event-driven) with `trigger_occurrence_id` dedupe and expiry/manual-return UX. | M | `AT-PROACT-01`, `AT-PROACT-02`, `AT-PROACT-03` | Self-hosted `ntfy` local distributor fixture + canary leak check on push payloads + Doze/battery-exemption tests. Fallback: foreground SSE/polling sync (zero remote push dependency). |

---

For the `T-P3-NEON-03` ACP fixtures, use small synthetic recordings for cancellation during start, lazy model and config advertisement, the default-model sentinel, usage-limit errors, and a symlinked workspace. The [T3 Code audit](../research/t3code-reuse.md#4-feature-by-feature-reuse-table) identifies the source cases. The optional [T3 monitoring profile](../integrations/service-profiles.md#34-t3-code-coding-work-monitor) has its own proof proposal.

## 7. Phase P4: Long-Term Edge Tasks (Triggered / Optional)

| Task | Prerequisites | Outputs & Interfaces | Cx | Tests | Triggers & Compliance Gates |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **`T-P4-NEON-01`** Optional publisher opaque push-relay client, WebMCP evaluation & commercial compliance pack | `T-P3-NEON-02`, `T-P3-NEON-03`, `T-P4-DELIV-02` | Opt-in client registration for publisher-operated opaque APNs/FCM wake relay (strictly redacted wake hints; zero plaintext/approvals; revocable on unpair); **WebMCP** browser contract evaluation (contingent on graduation past Chrome 149 Origin Trial); commercial compliance evidence bundles for **Google CASA** (Gmail restricted scopes). A Slack Marketplace or Atlassian distributable app would need a publisher-held secret and is outside the standalone architecture; it needs a new ADR, not this task. | L | `AT-NOTIFY-02`, `AT-PROACT-02` (relay), compliance audits | Triggered only if users opt into managed push wake or publisher elects to fund CASA / Marketplace commercial listings. Never blocks local standalone or `kirad`. |

---

## 8. Traceability Bridge (Integrated Into `testing/traceability.md` — Provisional Specs Only)

[traceability.md](../testing/traceability.md) is canonical; this bridge lists the edge share only. **All `AT-*` IDs below are provisional acceptance test specifications — zero tests have been executed.**

| Requirement | Edge Spec | ADR | Neon Edge Tasks | Edge Acceptance Tests (Provisional Specs) |
| :--- | :--- | :--- | :--- | :--- |
| `R-CHAT-02` | [F-MEDIA](../features/voice-and-media.md) | `ADR-007` | `T-P1-NEON-03`, `T-P2-NEON-04` | `AT-MEDIA-01`, `AT-MEDIA-02` (plus `AT-CHAT-02`) |
| `R-VOICE-01` | [F-VOICE](../features/voice-and-media.md) | `ADR-007` | `T-P2-NEON-02`, `T-P2-NEON-03`, `T-P3-NEON-01` | `AT-VOICE-01`, `AT-VOICE-02`, `AT-VOICE-03`, `AT-VOICE-05` (plus `AT-VOICE-FAULT-01`, `AT-API-06`, `AT-EGRESS-02`) |
| `R-VOICE-02` | [F-PLATFORM](../platforms/support-matrix.md), [F-VOICE](../features/voice-and-media.md) | `ADR-002`, `ADR-007` | `T-P1-NEON-01`, `T-P2-NEON-02` | `AT-VOICE-04`, `AT-PLAT-06` (mic interruption/revocation), `AT-DEVICE-04` (negative manifest/no wake-word) |
| `R-CONNECT-01` | [F-CONNECT](../integrations/connector-system.md), [service-profiles.md](../integrations/service-profiles.md) | `ADR-008` | `T-P1-NEON-02`, `T-P2-NEON-05`, `T-P2-NEON-06`, `T-P2-NEON-07`, `T-P2-NEON-08` | `AT-CONNECT-01..05` (plus `AT-API-07`, `AT-API-09`, `AT-DATA-08`, `AT-HOST-01`) |
| `R-CONNECT-02` | [F-CONNECT](../integrations/connector-system.md), [service-profiles.md](../integrations/service-profiles.md) | `ADR-008` | `T-P2-NEON-06`, `T-P3-NEON-02`, `T-P4-NEON-01` | `AT-CONNECT-01..06`, `AT-PROACT-03` + external CASA gate and the publisher-secret check |
| `R-DEVICE-01` | [F-DEVICE](../features/device-and-proactivity.md) | `ADR-008` | `T-P1-NEON-01`, `T-P3-NEON-03` | `AT-DEVICE-01`, `AT-DEVICE-02`, `AT-DEVICE-03`, `AT-DEVICE-05` |
| `R-DEVICE-02` | [F-PLATFORM](../platforms/support-matrix.md), [F-DEVICE](../features/device-and-proactivity.md) | `ADR-002`, `ADR-008` | `T-P1-NEON-01`, `T-P3-NEON-03` | `AT-DEVICE-04` (OS-specific negative cross-app-control & no-shell fixture) |
| `R-JOBS-03` | [F-PLATFORM](../platforms/support-matrix.md), [F-DEVICE](../features/device-and-proactivity.md) | `ADR-001`, `ADR-002` | `T-P2-NEON-01`, `T-P3-NEON-04` | `AT-PROACT-01`, `AT-PLAT-02` (7-day wake soak / no exact-time SLA, plus `AT-JOBS-04`) |
| `R-NOTIFY-01` | [F-DEVICE](../features/device-and-proactivity.md), [F-PLATFORM](../platforms/support-matrix.md) | `ADR-005` | `T-P2-NEON-01`, `T-P3-NEON-04`, `T-P4-NEON-01` | `AT-PROACT-02`, `AT-PLAT-05` (notification denial / iOS Time Sensitive user-disable, plus `AT-NOTIFY-01`, `AT-NOTIFY-FAULT-01`) |
| `R-PLATFORM-01` | [F-PLATFORM](../platforms/support-matrix.md) | `ADR-002`, `ADR-009` | `T-P0-NEON-01`, `T-P0-NEON-02`, `T-P1-NEON-01`, `T-P1-NEON-04`, `T-P2-NEON-01`, `T-P2-NEON-09` | `AT-PLAT-01`, `AT-PLAT-02`, `AT-PLAT-03`, `AT-PLAT-04`, `AT-PLAT-05`, `AT-PLAT-06`, `AT-HOST-01`, `AT-STORE-01`, `AT-LIC-01` |

---

## 9. External Compliance, Store-Review & Account-Eligibility Gates

These gates cannot be satisfied by unit/integration CI alone; each requires external vendor review, regional testing, or publisher enrollment before commercial promotion of the gated feature (never blocking standalone local core):

| Gate | Affected Tasks | Verified Requirement (`2026-11-23`) | Narrow Day-1 Fallback While Gated |
| :--- | :--- | :--- | :--- |
| **Google Play API 36 Target, FGS Video Review & in-app reporting** | `T-P1-NEON-01`, `T-P1-NEON-04`, `T-P2-NEON-01` | Play requires API 36 target (Aug 31, 2026) and video proof for `FOREGROUND_SERVICE_MICROPHONE` / `dataSync`. Apps with AI-generated content must let users report or flag content to the developer without leaving the app ([Play policy answer 13985936](https://support.google.com/googleplay/android-developer/answer/13985936)); an external email or share link alone does not meet this. | Foreground-only voice capture without background FGS until video review clears. No Play listing until AT-STORE-01 passes. |
| **Apple App Store 2.5.4/4.5.4, privacy manifest & macOS Notarization** | `T-P1-NEON-01`, `T-P1-NEON-04`, `T-P2-NEON-01` | iOS forbids background audio/VoIP abuse and Critical Alerts for general assistants; macOS Companion requires Developer ID + Notarization (outside MAS). | Strict foreground `AVAudioSession`, opt-in `Time Sensitive` only, Developer ID distribution for macOS Companion. |
| **Google Restricted-Scope Verification & CASA** | `T-P2-NEON-06`, `T-P4-NEON-01` | Google restricted-scope verification and annual CASA OWASP ASVS security assessment depend on **requested scopes and actual data flow** (including whether restricted Gmail content is transmitted to a remote LLM provider); self-hosting is **not** an automatic exemption, and OAuth internal/testing mode is **not** public launch authorization. | Ship Calendar + Drive `drive.file` + Binance public read-only day-1; keep Gmail gated until scope/data-flow verification and CASA clear. |
| **Slack internal-app limits** | `T-P3-NEON-02` | Kira publishes no Slack app. A user's internal app is not subject to the non-Marketplace commercial limit; Socket Mode is not listable. | BYO single-workspace internal Slack app in P3. |
| **Jira personal-credential eligibility (future proof)** | `T-P3-NEON-02` | Planning sources indicate 3LO needs a client secret and a distributable app, which the standalone architecture cannot hold; whether a user-registered app or a scoped API token is permitted for personal use is unverified. | Jira not offered until the proof passes; ship GitHub & Linear first. |
| **Binance Regional Egress Verification** | `T-P2-NEON-06` | Direct `developers.binance.com` returned WAF `202` and Binance blocks restricted jurisdictions with HTTP `451`. | Public `data-api.binance.vision` read-only smoke test per release region; clean disable with reason on `451`. |
