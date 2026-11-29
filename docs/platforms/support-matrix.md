# F-PLATFORM — Platform Support Matrix, Packaging & Mobile-Only Contract

- **Feature ID:** `F-PLATFORM`
- **Catalog Links:** `R-PLATFORM-01`, `R-VOICE-02` (unsupported), `R-DEVICE-02` (unsupported), `R-JOBS-03` (unsupported), `R-NOTIFY-01`, `R-NOTIFY-02`, plus architecture alignment with `R-RUNTIME-01/02` ([feature-catalog.md](../product/feature-catalog.md)).
- **Owner:** Gemini 4 Neon (High). **Cross-Reviewers:** Opus 5.5 (topology/Core), Astra 6.2 (UX/notifications).
- **Date:** 2026-11-23 (Africa/Cairo). **Status:** Proposed Stage E specification. Detailed upstream OS evidence lives in [research/platforms.md](../research/platforms.md); this document defines the binding product/engineering contract and remaining proof gates. No builds, device runs, or external store submissions have occurred.

---

## 1. Goal, User Stories & Scope

**Goal:** Give every user a truthful, testable contract for what Kira can and cannot do on each operating system, separating **device eligibility to run Kira** from **runtime performance SLOs** and separating **standalone local operation** from **optional always-on self-hosting (`kirad`)**.

**User Stories:**
1. As a consumer on an older Android or iPhone (T0), I can still manage projects, notes, drafts, keyword search, and optional remote providers with full accessibility and clear explanations of why on-device generation is unavailable.
2. As a mobile-only user with no home server, I know upfront that schedules are opportunistic (no exact-time SLA) and webhook-driven SaaS sync degrades safely to foreground pull.
3. As a developer on macOS, Windows, or Linux, I can install a properly signed desktop build and optionally enable a local companion (`kirad` / ACP / `stdio` MCP) without fighting OS sandboxes or exposing global credentials.
4. As an Arabic/English bilingual or screen-reader user, every approval card, recipient, unknown-effect badge, and voice control works via VoiceOver/TalkBack/NVDA, keyboard-only navigation, RTL layout, and text fallback.

**Explicit Non-Goals (Catalog Exclusions):**
- `R-VOICE-02`: Never promise always-listening wake words or silent background microphone restarts on stock mobile OSes.
- `R-DEVICE-02`: Never promise unrestricted control over third-party apps on stock iOS or arbitrary synthetic desktop input across all Linux Wayland compositors.
- `R-JOBS-03`: Never promise exact-time background execution on a suspended consumer phone.
- Unsupported platforms (baseline): watchOS, tvOS, 32-bit Android local inference, web-only client (Compose Web is Beta per `kotlinlang.org`).

---

## 2. Support Tiers, OS Floors & Device Reference Matrix

Aligned with [architecture/system.md §3–4](../architecture/system.md#3-components-and-module-lifetimes), with Neon's packaging and architecture conditions explicitly recorded:

| Platform | Support Tier & Earliest Phase | Minimum Verified OS Floor (Proposal) | Target / Build Architecture | Packaging & Distribution Path | Physical Reference Device Floor (Test Gate) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Android** | **Tier A (P1)** | Android 12 (API 31) min; **target Android 16 (API 36)** (Play mandate effective Aug 31, 2026) | `arm64-v8a` (required for T1/T2 local engine; `armeabi-v7a` T0-only if ever shipped) | Signed AAB (Google Play) + signed APK (direct/user side-load) | Mid-range 6 GB arm64 (API 31–34, non-Pixel OEM e.g. Samsung/Xiaomi) + 12 GB flagship (API 36) |
| **iOS** | **Tier A (P1)** | iOS 18 min (proposal); **iOS 26 SDK** for `SpeechAnalyzer`, Foundation Models, `BGContinuedProcessingTaskRequest` | `arm64` physical iPhone | Signed IPA (App Store / TestFlight) | 6 GB older iPhone (min supported iOS) + 8 GB+ current iPhone (iOS 26) |
| **macOS** | **Tier A (P1)** | macOS 14 (Sonoma) min; macOS 26 for Foundation Models | `arm64` (Apple Silicon primary; `x86_64` best-effort P2 if needed) | **Developer ID + Hardened Runtime + Apple Notarization** (`.dmg`/`.pkg`). *Condition:* Mac App Store (App Sandbox) is **not** primary because it blocks Accessibility, arbitrary AppleEvents, and unsandboxed `SMAppService` LaunchAgents. | Apple Silicon 16 GB Mac (current & min OS) |
| **Windows** | **Tier B (P2)** | Windows 11 24H2+ (Windows App SDK 1.7+) | `x64` primary; **`arm64` conditional on P2 native JNI (`llama.cpp`/`SQLCipher`) proof** (x64 emulation allowed for T0 only) | **Signed MSIX Full Trust (`runFullTrust` / `mediumIL`)** or signed Win32 installer (`.exe`/`.msi`) with EV/trusted code signing. AppContainer sandbox excluded for companion features. | Windows 11 x64 16 GB laptop/desktop (plus arm64 device if arm64 claimed) |
| **Linux Desktop** | **Tier B (P2)** | Ubuntu 24.04 LTS / Fedora current (PipeWire + `systemd --user` + XDG Desktop Portals) | `x64` primary; `arm64` secondary | Native `.deb`/`.rpm` and signed **AppImage** (primary for companion/ACP); **Flatpak** optional thin-client-only package (host process isolation limits coding companion) | Ubuntu LTS (GNOME Wayland) + Fedora (KDE Wayland); X11 tested separately only if claimed |
| **Headless Host (`kirad`)** | **Tier B (P2)** | Linux (Debian/Ubuntu/Fedora `systemd` + JVM 21) and macOS (`launchd`); Windows service optional P2/P3 | Linux `x64` & `arm64`, macOS `arm64` | Signed JVM bundle / OCI container image (`systemd` unit / `launchd` plist) | Linux x64 VPS + ARM64 home server (Raspberry Pi 5 / mini-PC, 8–16 GB RAM) |

### Eligibility vs. Runtime SLO (Strict Separation)
- **Device Eligibility** determines *whether Kira installs and which tier activates* (`T0` non-generative floor, `T1` compact 1–2B local, `T2` standard 3–4B local, `T3` desktop/host 7–9B local, `T-OS` OS-attested system models per [system.md §4](../architecture/system.md#4-device-tiers-and-local-inference)). A T0 device is **fully eligible** to run Kira's non-generative local floor and remote routes.
- **Runtime SLOs** are **measured performance hypotheses per hardware/OS tier**, never blanket promises across all eligible devices:
  - **Mobile devices (Android/iOS):** **Zero unattended background timing SLO.** Opportunistic wake lateness is measured in `T-P0-PLAT-03` purely to display honest UI estimates.
  - **Always-on `kirad` host:** Schedule lateness hypothesis p95 ≤ 60 s while host is up and unlocked; LAN event stream p95 ≤ 1 s (`T-P2-HOST-03`).

---

## 3. Safe Degraded Mobile-Only Contract (No `kirad` Host)

When a user runs Kira solely on Android or iOS in standalone Profile S (no paired `kirad` host and no external relay):

| Capability | Mobile-Only Standalone Behavior | Degraded Boundary & User Disclosure |
| :--- | :--- | :--- |
| Local projects, memory, FTS5 search, drafts, encrypted backup/export | **Full support** (works in airplane mode) | Backups require manual/OS-picker destination; `ThisDeviceOnly` keystore keys do not migrate via iCloud/Android backup. |
| On-device inference | **Full on T1/T2/T-OS** with pre-imported/downloaded approved asset; **T0** shows plain reason | Unloaded on background/memory pressure; iOS `BGContinuedProcessingTaskRequest` (iOS 26) is strictly foreground-user-initiated (never a schedule/cron mechanism) and may use Metal in the background only on devices that report background GPU support and with the entitlement; otherwise inference falls back to CPU or pauses (`T-P0-PLAT-03`, [native dependencies](native-dependencies-and-notices.md)); Android 15+ (API 35+) enforces a 6 h / 24 h timeout specifically on `dataSync`/`mediaProcessing` FGS (distinct from `microphone` FGS, which requires foreground start and Play demo-video review). |
| Remote LLM & direct voice | **Full foreground support** with user's local vault API keys | Network drop pauses stream; no automatic rerouting to another third party. |
| Scheduled / recurring jobs | **Opportunistic local only** (WorkManager / `BGProcessingTask` / next app open) | UI displays "Runs opportunistically on this phone — no exact-time guarantee." Missed runs follow `skip`/`coalesce`/`catch_up` policy on wake. |
| SaaS Connectors (Gmail, Calendar, GitHub, Linear, Binance, etc.) | **Foreground interactive pull/sync only** (polling on open/refresh) | **No 24/7 webhooks, no Pub/Sub watch renewals, no background Slack Events.** UI marks data stale with `last_synced_at`. |
| Local coding agents / ACP / `stdio` MCP / browser bridge | **Unavailable** on mobile OSes | Clearly marked "Requires paired Desktop Companion." |
| Notifications | **In-app inbox + device-local OS notifications** | No remote push while app is closed (no publisher relay in baseline). |

---

## 4. Accessibility, RTL, Keyboard, Interruption & Lifecycle Requirements

- **FR-PLAT-01 (Accessibility & RTL):** Every primary surface (onboarding, thread stream, context preview, CEO approval card, unknown-effect timeline, voice controls) must pass TalkBack (Android), VoiceOver (iOS/macOS), NVDA/Narrator (Windows), Orca (Linux), full keyboard navigation (desktop + external mobile keyboards), Dynamic Type / 200% font scaling, High Contrast, Reduced Motion, and bidirectional **Arabic/English RTL** rendering (specifically preventing RTL spoofing of email addresses/domains on approval cards via Unicode bidi isolation `<bdi>` / LRI-PDI).
  - *R1 amendment (2026-11-29, [issue #36](https://github.com/kira-bots/kirabot/issues/36)):* Kira's desktop UI is Compose Multiplatform. Per JetBrains' [desktop accessibility docs](https://kotlinlang.org/docs/multiplatform/compose-desktop-accessibility.html) (page dated 3 Dec 2024), macOS is fully supported, Windows is supported only through the **Java Access Bridge**, and **Linux is not supported**. Consequences:
    - **Windows:** the packaged runtime includes `jdk.accessibility` (`WindowsAccessBridge-64.dll`). The bridge is off by default in Java, so Kira's Windows build turns it on for its own JVM (`-Djavax.accessibility.assistive_technologies=com.sun.java.accessibility.AccessBridge` in the launcher config). Users don't need a global `jabswitch -enable`. Narrator reads through UI Automation, which doesn't see Compose content. NVDA and JAWS have not been tested.
    - **Linux:** Orca can't read Kira through Compose itself. Don't claim Linux screen-reader support.
      - CI experiment (`ui.yml`): the distro's Java ATK Wrapper (`libatk-wrapper-java`), with an extra `java.management` jlink module and its JNI library linked into the runtime, exposed Kira's Compose tree to AT-SPI on `ubuntu-24.04`.
      - Shipped Linux builds include neither, and Orca hasn't been tested, so this is a possible future path, not support.
    - **CI:** ui-test-actions reads Windows through UI Automation only ([ui-test-actions#31](https://github.com/ui-test-actions/ui-test-actions/issues/31)). `ui.yml` therefore checks the Windows tree with `testing/ci/jab-probe.py` through the Access Bridge, the path NVDA and JAWS use.
- **FR-PLAT-02 (Interruptions):** Phone calls, Siri/Google Assistant invocations, screen lock, Bluetooth headset connect/disconnect, app backgrounding, OS memory kills, and reboot must: (a) pause active mic capture without auto-unmuting on resume, (b) preserve editable drafts, (c) trigger journal recovery on next open ([authority-and-data.md §9](../architecture/authority-and-data.md#9-transaction-boundaries-and-crash-recovery)), and (d) never re-dispatch `dispatch_started` effects.
- **FR-PLAT-03 (File & Executable Rights):**
  - Mobile: strictly OS pickers (Android SAF `ACTION_OPEN_DOCUMENT` / Photo Picker; iOS `UIDocumentPickerViewController` + security-scoped bookmarks). Copy-on-attach into encrypted project blobs before approval/queueing so later URI revocation cannot mutate or break an approved payload. Never request `MANAGE_EXTERNAL_STORAGE` on Play.
  - Desktop: user-selected workspace roots pinned canonically; no root/sudo or `/dev/uinput` privileges required; no silent execution of downloaded binaries.
- **FR-PLAT-04 (User-Bound Secrets & Presence):**
  - Mobile `strict` (`WhenUnlockedThisDeviceOnly` / `setUnlockedDeviceRequired(true)`) vs `background` (`AfterFirstUnlockThisDeviceOnly`) per [trust-and-permissions.md §5.2](../security/trust-and-permissions.md#52-key-hierarchy-and-key-classes).
  - Desktop presence (`K_presence`): macOS `LAContext` (Touch ID / Apple Watch / device password), Windows `UserConsentVerifier` (Windows Hello / PIN), Linux desktop `polkit` / app-lock passphrase.
  - **Headless Linux / minimal WM fallback & locked host:** Because `org.freedesktop.secrets` (GNOME Keyring / KWallet) is not guaranteed on headless SSH/linger servers or wlroots compositors, `kirad` MUST support `systemd-creds` / TPM sealing (option b) and startup passphrase unlock (option c). Under passphrase custody, reboot enters `host_state=locked_after_reboot`: `host.meta` (outside locked project DBs) lets paired devices read only `GET /v1/host` (`{node_id, api_range, host_state, locked_since, server_time}`); all other `/v1/*` paths return `503 host_locked`, the optional webhook listener stays OFF, and unlock is **local console only** (TTY / `systemd-ask-password` — **no remote unlock over the network**, [control-plane.md §5.1](../api-specifications/control-plane.md#51-host-states-and-listeners)).

---

## 5. Architecture, Interfaces & Platform Adapter Contract

Platform capabilities sit behind KMP `expect/actual` native adapters invoked by Kira Core ([system.md §3](../architecture/system.md#3-components-and-module-lifetimes)):

| Native Adapter Interface | Android | iOS | macOS | Windows | Linux |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `KeystoreAdapter` | Android Keystore / StrongBox + BiometricPrompt | Keychain / Secure Enclave + `LAContext` | Keychain / Secure Enclave + `LAContext` | DPAPI / CNG + `UserConsentVerifier` | `org.freedesktop.secrets` → fallback `systemd-creds` / passphrase |
| `WakeSchedulerAdapter` | WorkManager (`setExpedited`, periodic) / UIDT | `BGAppRefreshTask`, `BGProcessingTask`, foreground-only `BGContinuedProcessingTaskRequest` | `SMAppService` LaunchAgent | WASDK 1.7 `BackgroundTaskBuilder` / Worker Service | `systemd --user` service & timer |
| `AudioSessionAdapter` | `AudioManager.setCommunicationDevice` + `VOICE_COMMUNICATION` + `FOREGROUND_SERVICE_MICROPHONE` | `AVAudioSession` (`.playAndRecord`, `allowBluetoothHFP`, `audio` bg mode) | CoreAudio / `AVAudioEngine` + TCC | WASAPI + mic privacy check | PipeWire `pw_stream` / `pipewire-pulse` |
| `FilePickerAdapter` | SAF + Photo Picker | `UIDocumentPicker` + security-scoped URLs | `NSOpenPanel` + TCC | Win32/WinUI FileOpenPicker | `org.freedesktop.portal.FileChooser` |
| `NotificationAdapter` | `NotificationManager` (`POST_NOTIFICATIONS`) + optional UnifiedPush (P3) | `UNUserNotificationCenter` (`.active` / `.timeSensitive` subject to user setting) | `UNUserNotificationCenter` | `AppNotificationManager` | `org.freedesktop.portal.Notification` / D-Bus |
| `LinkCallbackAdapter` | Custom Tabs + Android App Links + PKCE | `ASWebAuthenticationSession` + Universal Links + PKCE | `ASWebAuthenticationSession` / loopback `127.0.0.1` + PKCE | System browser + loopback `127.0.0.1` + PKCE | System browser + loopback `127.0.0.1` + PKCE |

---

## 6. Notifications, Sender Rights & Push Separation

Kira uses four notification priorities in the local inbox and eligible delivery channels. Production push requires its own sender rights. [Notification policy](../features/tasks-and-notifications.md)

| Delivery Path | Sender Rights Required | Availability | Privacy & OS Policy Qualification |
| :--- | :--- | :--- | :--- |
| **In-app durable inbox** | None | **P1 Baseline (all OSes)** | Authoritative for Critical, High, Medium, and Low. The inbox survives notification denial. |
| **Device-local OS notification** | None (app schedules locally) | **P1/P2 Baseline (all OSes)** | Redacted lock-screen copy (`AT-SEC-08`). Critical and High can opt into high-importance Android channels when permitted (`POST_NOTIFICATIONS`, API 33+) or iOS Time Sensitive where available and enabled. Medium and Low use standard or quiet delivery. Time Sensitive respects Ring/Silent and user settings. The product's Critical priority requires no Apple Critical Alerts entitlement. |
| **Host → Client live SSE stream** | Paired mTLS / RFC 9421 (`kirad`) | **P2 (while app open/active)** | Zero third-party relay. |
| **Android UnifiedPush** | User-run distributor (`ntfy`, `Sunup`, `NextPush`) | **P3 Opt-in (Android & Linux `KUnifiedPush` only)** | Requires user distributor app + Android battery-optimization exemption. **Unsupported on iOS** (`unifiedpush.org` FAQ). |
| **User-configured external channel (e.g., Telegram Bot)** | User's own bot token | **P3 Opt-in connector** | Explicitly disclosed as **non-E2EE** (cloud-stored on Telegram); redacted alerts only. |
| **Publisher APNs / FCM opaque wake relay** | Publisher Apple Team ID + APNs key / Firebase service account | **P4 Opt-in only (never required)** | Opaque wake token only; zero plaintext payload (App Store Guideline 4.5.4). Absent by default. |

---

## 7. Launch Associations, Permissions & Store/Distribution Implications

*(Planning analysis only — no store submissions, signing keys, or external publishing performed.)*
- **OAuth & Deep-Link Associations (RFC 8252):** Never rely solely on unverified custom URL schemes for OAuth redirects. Use verified Android App Links (`assetlinks.json`), iOS Universal Links (`apple-app-site-association`) / `ASWebAuthenticationSession`, and desktop ephemeral loopback (`http://127.0.0.1:<port>`) with mandatory PKCE `S256` and `state`. Notification deep links (`kira://approval/<id>`) only open the app and fetch fresh state from the authority after unlock (`R-NOTIFY-02`).
- **Google Play (Android):** Target API 36 (effective Aug 31, 2026); declare `FOREGROUND_SERVICE_MICROPHONE` **only** when P2 voice ships, accompanied by Play Console FGS justification + demonstration video showing user-initiated, perceptible, user-stoppable capture; strip unused SDK-merged `FOREGROUND_SERVICE_*` permissions in Gradle manifest merger; avoid `MANAGE_EXTERNAL_STORAGE` and `AccessibilityService`.
- **Apple App Store (iOS):** Comply with Guideline **2.5.4** (no silent background audio keep-alives; no PushKit VoIP abuse — iOS 26 enforces CallKit reporting and disables `unrestricted-voip.ptt`) and Guideline **4.5.4** (app fully functional without push; zero confidential plaintext in push payloads). Do **not** request Critical Alerts.
- **macOS Distribution:** Primary build signed with Developer ID + Hardened Runtime + Apple Notarization, signing every bundled JRE/native `.dylib` (`llama.cpp`, `SQLCipher`, audio) so TCC identity stays stable across updates. Declare `NSMicrophoneUsageDescription` (missing plist key crashes macOS immediately).
- **Windows Distribution:** Trusted/EV code signing required to avoid SmartScreen blocks. MSIX Full Trust (`runFullTrust`) requires Microsoft Store capability justification (and Store prohibits `uiAccess="true"`); signed Win32 installer + Task Scheduler/Worker Service avoids Store review friction while sacrificing WNS package-identity push (acceptable since baseline has no remote push).
- **Linux Distribution:** `.deb`/`.rpm`/AppImage + `systemd --user` primary for companion compatibility; Flatpak thin client secondary via XDG Desktop Portals (avoiding `flatpak-spawn --host` sandbox escape scrutiny on Flathub).

---

## 8. Performance, Cost & Scalability Hypotheses, Failure/Fallback & Future Steps

- **Hypotheses (Unmeasured — Proof-Gated):** Cold-start overhead of Kira Core ≤ 300 ms (`T-P0-PLAT-02`); desktop packaged installer size ≤ 150 MB excl. model weights (`T-P0-NEON-01`); Compose MP approval/stream/inbox passes 100% of accessibility & RTL checks on Android/iOS/macOS (`T-P0-PLAT-04`). Zero recurring publisher infrastructure cost in P1–P3 baselines (signing certificates / Apple Developer / Play Console accounts are standard publisher overhead).
- **Failure & Fallback Paths:**
  - Compose MP fails screen reader, RTL bidi, IME, or audio-session UX on a surface → adopt native SwiftUI / Android View / AppKit escape hatch for that surface over the same KMP Core ([ADR-002](../decisions/foundations.md#adr-002-client-and-local-engine-split)).
  - Kotlin/Native core fails size/memory/interop gate (`T-P0-PLAT-02`) → evaluate Rust core (UniFFI) spike (`T-P0-PLAT-02b`).
  - Windows `arm64` JNI build fails → ship Windows `x64` native and cap `arm64` at T0 emulated until native toolchain passes.
  - Play Console rejects `FOREGROUND_SERVICE_MICROPHONE` → degrade Android voice to foreground-screen-on-only capture until video/policy revision passes.
- **Numbered Future Steps:**
  1. Execute `T-P0-PLAT-01..04` (Opus) + `T-P0-NEON-01` (desktop packaging/notarization/JNI signing) + `T-P0-NEON-02` (desktop `K_presence` & headless Linux keystore probe).
  2. Build Tier A P1 platform shells (`T-P1-NEON-01`) with accessibility/RTL/interruption tests and offline local floor.
  3. Add P2 Tier B desktop packages, `kirad` OS service wrappers, and mobile foreground voice permissions (`T-P2-NEON-01`).
  4. Add P3 Android UnifiedPush distributor adapter (`T-P3-DELIV-01` / `T-P3-NEON-04`) and Linux Wayland portal polish.
- **Dependencies, Risks & Alternatives:** Depends on Opus ADR-002/005 and Astra UI/notification contracts. Primary risk: Android OEM background killers (Samsung/Xiaomi) and macOS/Windows code-signing friction. Alternative rejected: Store-only AppContainer/MAS sandboxes everywhere (blocks local companion/ACP — scored 2.5/5 in [research/platforms.md §4](../research/platforms.md#4-practical-deployment-topologies--phased-os-reach)).

---

## 9. Acceptance Criteria (`AT-PLAT-*`, `AT-HOST-01`)

*(All `AT-PLAT-*` and `AT-HOST-01` rows below are **provisional acceptance test specifications**; zero runtime executions have been run in planning.)*

| Test ID | Scenario | Pass Condition | Release Phase |
| :--- | :--- | :--- | :--- |
| **AT-PLAT-01** | Fresh T0 and T1/T2 physical Android & iOS devices in airplane mode | T1/T2 completes local inference with zero sockets (`AT-EGRESS-01`); T0 runs full non-generative floor and explains local-engine ineligibility truthfully. | P0 / P1 |
| **AT-PLAT-02** | 7-day background wake soak on physical Android (Pixel + non-Pixel OEM, API 31/36) & iOS (iOS 26) + foreground-started `BGContinuedProcessingTaskRequest` | Actual wake lateness archived; UI makes zero exact-time SLA promise (`AT-JOBS-04`); iOS `BGContinuedProcessingTaskRequest` only runs for foreground user-triggered tasks and handles expiration cleanly. | P0 / P2 |
| **AT-PLAT-03** | Signed & notarized macOS Developer ID `.dmg`, signed Windows MSIX Full Trust / EXE, and Linux `.deb`/AppImage installs + upgrades | Zero Gatekeeper/SmartScreen blocks; TCC identity survives macOS app update; bundled JNI libs (`SQLCipher`, `llama.cpp`) load cleanly; headless Linux `kirad` boots with `systemd-creds` and passphrase fallback. | P0 / P2 |
| **AT-PLAT-04** | Accessibility & RTL matrix on Tier A (P1) and Tier B (P2) release builds | TalkBack, VoiceOver, NVDA/Orca, keyboard-only, 200% font, high contrast, and mixed Arabic/English email recipients render without RTL spoofing or focus traps; every untrusted string in an approval card (recipient, path, filename, tool argument) is wrapped in Unicode bidi isolation (FSI…PDI) and bidi control characters are shown, not applied (`T-P0-PLAT-04`). | P1 / P2 |
| **AT-PLAT-05** | Notification permission denied, iOS Time Sensitive toggled off by user, lock-screen alert tapped after revocation | Inbox remains fully functional across all 4 priorities; zero retry storm; zero plaintext sensitive data on lock screen (`AT-SEC-08`); no Critical Alerts entitlement requested. | P1 / P2 |
| **AT-PLAT-06** | OS permission revocation mid-flow (Android SAF URI revoked, macOS TCC Mic/Folder revoked, iOS mic interrupted by phone call) | Drafts preserved; mic stays muted on resume; affected jobs enter typed `waiting(executor)` / `waiting(credential)` with canonical `wait_detail` (`os_permission_revoked`) and clear recovery guidance; zero crash. | P1 / P2 |
| **AT-HOST-01** | Headless `kirad` rebooted with passphrase-protected vault (paired with `AT-SEC-14`, `AT-API-09`, `AT-CONNECT-05`) | Paired client calling `GET /v1/host` via SPKI allowlist receives signed `locked_after_reboot` state with zero project-DB/secret exposure; unauthenticated callers get `401`; remote unlock endpoint does not exist (local console or SSH TTY unlock only, [control plane §5.1](../api-specifications/control-plane.md#51-host-states-and-listeners)); webhook listener is not running, so zero deliveries are queued; once running it answers `/v1/*` with `404`. | P0 / P2 |
