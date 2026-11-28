# Mobile & Desktop Platform Constraints Research (Phase A/B)

- **Owner:** Gemini 4 Neon (High)
- **Planning Date / Source Access Date:** 2026-11-23 (Africa/Cairo)
- **Status:** Phase A/B Discovery & Feasibility (no full specifications or ADRs yet; no device testing or store submissions performed)
- **Scope:** Independent constraint evaluation of **Android**, **iOS**, **Windows**, **macOS**, and **Linux** across app/background lifecycle, durable jobs, files, apps/browsers/terminals, permissions/consent/revocation, notifications, real-time/background microphone, and sandbox/packaging/store review; practical deployment topologies and phased OS reach.

> **Upstream Feasibility vs. Kira Readiness:** All OS constraints below reflect official platform documentation checked on `2026-11-23`. Real-device OEM battery behavior (Samsung/Xiaomi/Huawei aggressive killers on Android), iOS Low Power Mode throttling, and actual App Store / Play Store / Microsoft Store review approvals are **pre-implementation proof gates**.

---

## 1. Cross-Platform Executive Summary Matrix

| Dimension | Android (API 35–36 / Play 2026) | iOS (iOS 26 / App Store 2026) | Windows (Win 11 24H2+ / WASDK 1.7+) | macOS (macOS 13–26) | Linux (Wayland / X11) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Always-on background execution** | **No** (Doze, App Standby, FGS 6h cap on `dataSync`/`mediaProcessing`, API 36 FGS job quotas) | **No** (suspended seconds after backgrounding; no persistent user daemon) | **Yes** (Full Trust / Unpackaged: Worker Service, Task Scheduler, WASDK COM tasks) | **Yes** (`SMAppService` LaunchAgent; sandboxed if main app is sandboxed) | **Yes** (`systemd --user` services; socket activation; user linger optional) |
| **Durable background jobs** | `WorkManager` / `JobScheduler` (subject to Doze & API 36 quotas) or UIDT jobs | `BGAppRefreshTask` (short) & `BGProcessingTask` (opportunistic, power/network) — **no SLA** | Full-trust `BackgroundTaskBuilder` (MSIX) or Task Scheduler / Worker Service (Unpackaged) | `SMAppService` LaunchAgent / `NSBackgroundActivityScheduler` | `systemd --user` timers & services |
| **Arbitrary local files** | **No** (Scoped Storage: SAF picker / MediaStore; `MANAGE_EXTERNAL_STORAGE` heavily Play-restricted) | **No** (Strict container sandbox; user picker / security-scoped bookmarks only) | **Yes** (MSIX Full Trust / Unpackaged); **No** (AppContainer sandbox) | **Yes** (Developer ID + TCC prompts for Desktop/Docs/Downloads/FDA); **No** (MAS Sandbox needs user picker/bookmarks) | **Yes** (AppImage / native pkg / Snap `classic`); **Mediated** (Flatpak / Snap `strict` via FileChooser portal) |
| **Apps / browsers / terminals** | **Blocked/Restricted** (no local terminal/IDE control; Accessibility restricted by Play) | **Blocked** (no subprocesses, no terminal, no UI control of other apps; App Intents / Shortcuts only) | **Full** (Unpackaged / MSIX Full Trust: child processes, UIA, pipes; Store bans `uiAccess`) | **Full on Developer ID** (subprocesses, Accessibility, AppleEvents); **Severely limited on MAS** (Sandbox forbids Accessibility & arbitrary AppleEvents) | **Full on X11/native**; **Portal-mediated on Wayland** (`RemoteDesktop` + `libei`, `GlobalShortcuts`); Flatpak isolates host processes |
| **Real-time / background mic** | `RECORD_AUDIO` + `FOREGROUND_SERVICE_MICROPHONE` (while-in-use start only; Play demo video review) | `AVAudioSession` (`.playAndRecord` + `audio` background mode) — must start foreground or via CallKit/VoIP; **no silent background wake to listen** | Runtime mic privacy toggle + manifest `microphone` capability (recommended on MSIX Full Trust) | `NSMicrophoneUsageDescription` + TCC + `com.apple.security.device.audio-input` | PipeWire `pw_stream` (works in Flatpak/Wayland without static `audio` group) |
| **Push / critical alerts** | FCM high-priority wakes Doze; `POST_NOTIFICATIONS` runtime (API 33+); FGS notifications dismissible | APNs visible push; silent background push **Apple-recommended low frequency (guidance: ≤ 2–3/hr, not a hard global rate; delivery unguaranteed)**; **Critical Alerts restricted to health/public safety**; PushKit VoIP **strictly CallKit-enforced (iOS 26)** | `AppNotificationManager` local toasts (packaged & unpackaged); **WNS background push requires MSIX package identity** | `UNUserNotificationCenter` + APNs; Critical Alerts entitlement similarly restricted | `org.freedesktop.portal.Notification` / `org.freedesktop.Notifications` D-Bus (local daemon needed for cloud push) |
| **Recommended Kira Role** | Mobile Thin Client + Voice Client + HITL Approver | Mobile Thin Client + Voice Client + HITL Approver | **Primary Desktop Companion & Local Execution Host** (MSIX Full Trust or signed installer) | **Primary Desktop Companion & Local Execution Host** (**Developer ID notarized**, *not* MAS for full automation) | **Desktop Companion & Self-Hosted Worker** (native pkg / AppImage / Flatpak with portals) |

---

## 2. Detailed Per-OS Constraint Evaluation

### 2.1 Android (Android 14 / 15 / 16 — API Levels 34–36)

- **Primary Sources (accessed 2026-11-23):**
  - [Changes to Foreground Services (Android 14–16)](https://developer.android.com/develop/background-work/services/fgs/changes) (directly fetched `2026-11-23`)
  - [Android Foreground Service Types & Timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout)
  - [WorkManager & Expedited Work](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started)
  - [Android Scoped Storage & SAF](https://developer.android.com/training/data-storage)
  - [Android `POST_NOTIFICATIONS` Permission](https://developer.android.com/develop/ui/views/notifications/notification-permission)
  - [Google Play Foreground Service Policy & Target API Requirements](https://support.google.com/googleplay/android-developer/answer/13392821)
- **App & Background Lifecycle:**
  - **Target API Mandate:** As of **August 31, 2026**, Google Play requires new apps and updates to target **Android 16 (API 36)** (existing apps must target at least API 35 to stay available to new users on newer OS versions).
  - **FGS Type Declarations (API 34+):** Every foreground service must declare `android:foregroundServiceType` and matching `FOREGROUND_SERVICE_*` permission (`MissingForegroundServiceTypeException` otherwise).
  - **Android 15 (API 35) Hard Timeouts:** `dataSync` and `mediaProcessing` FGS are capped at **6 hours per 24-hour window** while backgrounded (reset when app enters foreground). Exhaustion triggers `Service.onTimeout(int, int)`; failing to call `stopSelf()` within seconds crashes the app with `RemoteServiceException`, and restarting throws `ForegroundServiceStartNotAllowedException`. `shortService` runs for **~3 minutes** max.
  - **`BOOT_COMPLETED` & Overlay Restrictions (API 35+):** `BOOT_COMPLETED` receivers cannot start `microphone`, `camera`, `dataSync`, or `phoneCall` FGS. Holding `SYSTEM_ALERT_WINDOW` only permits background FGS start if a **visible overlay** is currently displayed.
  - **Android 16 (API 36) Quota Tightening (applies to ALL apps regardless of `targetSdkVersion`):** `JobScheduler`, `WorkManager`, and `DownloadManager` jobs running concurrently with an active FGS now strictly consume standard job runtime quotas (and jobs in the `Active` App Standby bucket also face runtime quotas).
- **Durable Jobs:**
  - `WorkManager` (`setExpedited()` for short user-visible tasks) and **User-Initiated Data Transfer (UIDT)** jobs (exempt from standard quotas for user-triggered transfers) are the supported paths.
  - Doze Mode defers standard jobs/alarms until maintenance windows; App Standby Buckets (`active`, `working_set`, `frequent`, `rare` = 10 min/24h, `restricted`) aggressively throttle infrequent apps. `SCHEDULE_EXACT_ALARM` is denied by default on Android 14+.
  - **Architectural conclusion:** Android **cannot** host Kira's durable scheduler, webhook receivers, or long-running autonomous agent loops.
- **Files:** Scoped Storage (API 30+) isolates private app files; shared media uses Android Photo Picker / `MediaStore` (`READ_MEDIA_IMAGES`/`VIDEO` restricted by Play policy); documents/folders require user-granted **Storage Access Framework (SAF)** URIs (`ACTION_OPEN_DOCUMENT_TREE`).
- **Apps / Browsers / Terminals:** No general inter-app automation, terminal hosting, or coding-agent execution. AccessibilityService usage for non-accessibility automation violates Google Play policy. Intents/Deep Links and Share Sheet are the supported cross-app boundaries.
- **Permissions, Notifications & Revocation:**
  - `POST_NOTIFICATIONS` is a runtime permission (API 33+). FGS can start even if `POST_NOTIFICATIONS` is denied, but the FGS notification is hidden from the drawer; FGS notifications are **dismissible** and stoppable via Android's notification **Task Manager**.
  - FCM high-priority messages temporarily wake Doze with brief network access — suitable for notifying the user of HITL approval requests or completed hosted jobs, *not* for running multi-minute agent loops.
- **Real-Time & Background Microphone:**
  - Requires runtime `RECORD_AUDIO` + `FOREGROUND_SERVICE_MICROPHONE` started while the app is **in-use (foreground)** (or meeting narrow call/connected-device exemptions). Blocked from `BOOT_COMPLETED` or silent background wakeup.
  - Audio routing must use `AudioManager.setCommunicationDevice(AudioDeviceInfo)` (`TYPE_BLUETOOTH_SCO` / `TYPE_BLE_HEADSET`) because `startBluetoothSco()` is deprecated (and `ACTION_SCO_AUDIO_STATE_UPDATED` is deprecated in API 37).
- **Store Review Constraints (Google Play):**
  - Every declared `FOREGROUND_SERVICE_*` type (except `shortService`, `systemExempted`, and Play Asset Delivery `dataSync`) requires a **Play Console FGS declaration** with exact use-case justification, user deferral/interruption impact, and a **demonstration video** proving user-initiated, perceptible, user-stoppable behavior. Unused SDK-merged `FOREGROUND_SERVICE_*` permissions cause immediate rejection.

---

### 2.2 iOS (iOS 26 / iOS 26.4 — App Store 2026)

- **Primary Sources (accessed 2026-11-23):**
  - [Background Tasks (`BGTaskScheduler`)](https://developer.apple.com/documentation/backgroundtasks/bgtaskscheduler)
  - [Pushing Background Updates to Your App (APNs)](https://developer.apple.com/documentation/usernotifications/pushing-background-updates-to-your-app)
  - [PushKit VoIP Notifications & iOS 26 Changes](https://developer.apple.com/documentation/pushkit)
  - [Critical Alerts & UserNotifications](https://developer.apple.com/documentation/usernotifications/unnotificationsound/criticalsoundnamed(_:withaudiovolume:))
  - [AVAudioSession Background Audio & CategoryOptions](https://developer.apple.com/documentation/avfaudio/avaudiosession)
  - [App Store Review Guidelines (Sections 2.5.4 & 4.5.4)](https://developer.apple.com/app-store/review/guidelines/)
- **App & Background Lifecycle:**
  - Apps are suspended shortly after entering background. App Store Review Guideline **2.5.4** strictly restricts `UIBackgroundModes` to intended purposes (VoIP, active audio playback/recording, location, finite task completion, local notifications). Abuse of silent audio loops to keep an agent alive triggers App Store rejection.
- **Durable Jobs:**
  - `BGAppRefreshTask` (short refresh, ~30s budget) and `BGProcessingTask` (longer maintenance with `requiresNetworkConnectivity` / `requiresExternalPower` constraints) are **strictly opportunistic** — scheduled at OS discretion based on battery, thermal state, and user habits, with **zero timing guarantee**. Must register `BGTaskSchedulerPermittedIdentifiers` and handle `expirationHandler` cleanly.
  - **Architectural conclusion:** All durable agent jobs, cron automations, and connector syncs MUST execute on Kira's Hosted Service or user's Desktop Companion, never on iOS.
- **Files:** Strict per-app sandbox container. External file access requires user interaction via `UIDocumentPickerViewController` / File Provider and security-scoped URL bookmarks.
- **Apps / Browsers / Terminals:** No arbitrary subprocess spawning, no local coding-agent execution, no inspecting/controlling other apps or Safari tabs outside user-invoked **App Intents / Siri Shortcuts**, Share Extensions, or explicit Safari Web Extensions.
- **Notifications (APNs, Silent Push, PushKit, Critical Alerts):**
  - **Standard APNs:** Primary channel for delivering HITL approval requests and agent updates. Guideline **4.5.4** prohibits requiring push for basic app functionality and prohibits sending sensitive/confidential personal data in plaintext push payloads (use Notification Service Extension with end-to-end encryption or fetch details after tap).
  - **APNs Background (Silent) Push:** `apns-push-type: background`, `apns-priority: 5`, `content-available: 1` only. Low priority, throttled, **unreliable**, and Apple recommends **no more than 2–3 per hour**.
  - **PushKit VoIP (iOS 26 / 26.4 Tightening):** Every VoIP push MUST report an incoming call to **CallKit** or **LiveCommunicationKit**; failing to report terminates the app and suppresses future VoIP pushes. The legacy `com.apple.developer.pushkit.unrestricted-voip.ptt` entitlement is **disabled in the iOS 26 SDK**. In **iOS 26.4**, `PKVoIPPushMetadata.mustReport` relaxes reporting *only* when the app is already foregrounded, on an active call, or delivery was heavily delayed. **Do not abuse PushKit for non-call agent wakeups.**
  - **Critical Alerts Entitlement:** Bypasses Ring/Silent switch and Do Not Disturb, but requires special **Apple entitlement approval restricted to urgent personal health or public safety apps** — **not** granted to general personal assistants or reminder/alarm apps. Kira must NOT depend on Critical Alerts; use Time Sensitive notifications (`interruption-level: time-sensitive`) instead.
- **Real-Time & Background Microphone:**
  - Requires `NSMicrophoneUsageDescription`, user runtime consent, and `UIBackgroundModes: audio` with `AVAudioSession.Category.playAndRecord` (or `.record`).
  - A live voice session started in the **foreground** (or via an explicit CallKit call) can continue when the screen locks or the user switches apps (with the orange OS mic indicator). Apps cannot silently activate the microphone from a suspended background state, and must handle `AVAudioSession.interruptionNotification` without silently unmuting on resume.
  - Bluetooth: Use `allowBluetoothHFP` (replaces deprecated `allowBluetooth`). `bluetoothHighQualityRecording` adds latency (unsuitable for real-time voice) and is **unsupported in the EU**.

---

### 2.3 Windows (Windows 11 24H2+ & Windows App SDK 1.7+)

- **Primary Sources (accessed 2026-11-23):**
  - [Windows Package Identity & AppContainer vs Full Trust](https://learn.microsoft.com/en-us/windows/apps/desktop/modernize/package-identity-overview)
  - [Windows App SDK `BackgroundTaskBuilder` (1.7+)](https://learn.microsoft.com/en-us/windows/apps/develop/background-tasks)
  - [Windows `AppNotificationManager` (Packaged & Unpackaged)](https://learn.microsoft.com/en-us/windows/apps/develop/notifications/app-notifications/app-notifications-overview)
  - [Windows UI Automation & `uiAccess` Policy](https://learn.microsoft.com/en-us/windows/win32/winauto/uiauto-securityoverview)
  - [Windows Privacy Controls for Desktop Apps](https://learn.microsoft.com/en-us/windows/privacy/manage-windows-11-app-privacy)
- **Packaging & Trust Models (Three Distinct Options):**
  1. **MSIX AppContainer (`TrustLevel="appContainer"`):** Strict Low IL sandbox with filesystem/registry virtualization. Blocks spawning arbitrary local coding agents/CLIs, blocks broad workspace access, requires `uiAutomation` capability for UIA, and breaks MSAA. **Too restrictive for Kira Desktop Companion.**
  2. **MSIX Full Trust (`TrustLevel="mediumIL"` + `rescap:Capability Name="runFullTrust"`):** Gives **package identity** (enabling WNS push notifications, clean uninstall, OS `BackgroundTaskBuilder` full-trust COM tasks in WASDK 1.7+, and immediate Windows Settings per-app microphone privacy toggles + Intune PFN management) while retaining Medium IL user permissions for local workspaces, MCP `stdio`, and ACP subprocesses. *Caveat:* Microsoft Store reviews `runFullTrust` declarations and **prohibits `uiAccess="true"` / admin elevation**.
  3. **Unpackaged Win32 (signed MSI/EXE installer):** Unrestricted Medium IL access, supports Task Scheduler / .NET Worker Services / standard background threads, and supports local interactive toasts via `AppNotificationManager` (requires WASDK Bootstrapper + Singleton package; fails if running elevated). **Limitation:** Cannot use OS `BackgroundTaskBuilder` or WNS background push without package identity (or sparse packaging with external location).
- **Background Lifecycle & Durable Jobs:** Full Trust MSIX and Unpackaged Win32 apps can run long-lived background threads, Windows Services / .NET Worker Services, Task Scheduler jobs, or WASDK 1.7 full-trust COM `BackgroundTaskBuilder` tasks without mobile suspension.
- **Files, Apps, Browsers & Terminals:** Full standard-user access to user-authorized workspaces, PowerShell/WSL/terminals, named pipes (`pipe://`), VS Code, and ACP subprocesses (subject to Windows Defender SmartScreen reputation for signed binaries — EV/trusted code signing is essential). UI Automation (UIA) works at Medium IL for non-elevated windows; elevated windows cannot be driven without `uiAccess` (which is disallowed in Microsoft Store).
- **Microphone & Privacy:** Windows enforces desktop app microphone privacy toggles and runtime consent; declaring `<DeviceCapability Name="microphone" />` in MSIX Full Trust ensures clean per-app privacy visibility and revocation handling.

---

### 2.4 macOS (macOS 13–26)

- **Primary Sources (accessed 2026-11-23):**
  - [Protecting User Data with App Sandbox](https://developer.apple.com/documentation/security/protecting-user-data-with-app-sandbox)
  - [Hardened Runtime & Notarizing macOS Software](https://developer.apple.com/documentation/security/notarizing-macos-software-before-distribution)
  - [Service Management (`SMAppService`)](https://developer.apple.com/documentation/servicemanagement/smappservice)
  - [Apple Events Entitlement](https://developer.apple.com/documentation/bundleresources/entitlements/com.apple.security.automation.apple-events) & [ScreenCaptureKit](https://developer.apple.com/documentation/screencapturekit/capturing-screen-content-in-macos)
  - [Requesting Media Capture Authorization on macOS](https://developer.apple.com/documentation/avfoundation/capture_setup/requesting_authorization_for_media_capture_on_macos)
- **Distribution Split — Mac App Store (MAS) vs. Developer ID + Notarization:**
  - **Mac App Store (App Sandbox mandatory):** **Forbids Accessibility APIs (`AXUIElement`)**, **forbids arbitrary AppleEvents**, requires `temporary-exception.apple-events` (frequently rejected for Finder/Terminal), restricts arbitrary filesystem/subprocess execution, and forces any `SMAppService` LaunchAgent to also be sandboxed. **Incompatible with a full Kira Desktop Companion** (viable only for a sandboxed thin chat/voice client).
  - **Developer ID + Hardened Runtime + Apple Notarization (Required for Kira Desktop Companion):** Unsandboxed standard-user execution with Apple malware scanning/signing. Enables local workspaces, terminals, `stdio` MCP, ACP coding agents, Accessibility (user TCC opt-in), Automation/AppleEvents (`com.apple.security.automation.apple-events` + `NSAppleEventsUsageDescription`), and Screen Recording (`ScreenCaptureKit`).
- **Background Lifecycle & Durable Jobs:**
  - `SMAppService.agent(plistName:)` bundles a `launchd` LaunchAgent inside `Contents/Library/LaunchAgents`. Users see and can toggle it cleanly in **System Settings > Login Items & Extensions**.
  - Background companion survives window closure and stays running while the Mac is awake (suspends on Mac sleep/lid close).
- **Permissions, TCC & Revocation:**
  - macOS Transparency, Consent, and Control (TCC) gates Microphone (`NSMicrophoneUsageDescription` + `com.apple.security.device.audio-input`; missing plist key **terminates the app immediately**), Desktop/Documents/Downloads, Full Disk Access, Accessibility (no entitlement; pure user toggle), Automation (per-target-app prompt), and Screen Recording.
  - Users can revoke any TCC grant at any time in System Settings (some revocations like Accessibility/Screen Recording require app restart to take effect). Stable Developer ID code signing is critical — ad-hoc rebuilds invalidate TCC identity.

---

### 2.5 Linux (Desktop Wayland / X11 & Headless Server)

- **Primary Sources (accessed 2026-11-23):**
  - [Wayland Architecture](https://wayland.freedesktop.org/) & [XDG Desktop Portal Specs (`GlobalShortcuts`, `RemoteDesktop`, `InputCapture`)](https://flatpak.github.io/xdg-desktop-portal/docs/)
  - [`libei` / `liboeffis` Documentation](https://libinput.pages.freedesktop.org/libei/api/)
  - [Flatpak Sandbox Permissions](https://docs.flatpak.org/en/latest/sandbox-permissions.html), [Snap Confinement](https://snapcraft.io/docs/snap-confinement), [AppImage Docs](https://docs.appimage.org/)
  - [`systemd` User Services (`user@.service(5)`)](https://www.freedesktop.org/software/systemd/man/latest/user@.service.html)
  - [PipeWire Audio Capture & `pw_stream`](https://docs.pipewire.org/)
- **Background Lifecycle & Durable Jobs:**
  - `systemd --user` (`~/.config/systemd/user/*.service`, `systemctl --user enable --now`) is the clean, standard per-user daemon and timer mechanism across modern distros. With `loginctl enable-linger`, user services can even persist after logout (useful for self-hosted Linux companions).
- **Wayland vs. X11 Fragmentation (Critical Constraint):**
  - **X11:** Open client–server model allows global hotkeys, window inspection, and `XTEST` (`xdotool`), but is being phased out by major distros (Fedora, Ubuntu, GNOME/KDE defaults).
  - **Wayland:** Enforces strict client isolation — apps cannot read other windows, sniff global keys, or inject input directly.
    - **Global Shortcuts:** Require `org.freedesktop.portal.GlobalShortcuts` (backend support varies across GNOME, KDE, Hyprland, and wlroots compositors).
    - **Input Injection:** Standardized via `org.freedesktop.portal.RemoteDesktop` + `libei` / EIS (with explicit user authorization dialog and `restore_token`). Kernel `/dev/uinput` tools (`ydotool`) require root/`udev` rules, bypass compositor security, and lack window focus awareness — **Kira should NOT require root/`/dev/uinput`**.
- **Packaging & Sandboxing Tradeoffs:**
  - **Flatpak (Bubblewrap):** Strong isolation + XDG Desktop Portals, **but** isolates host processes/terminals/git/coding CLIs (`flatpak-spawn --host` requires `--talk-name=org.freedesktop.Flatpak`, which weakens the sandbox and faces Flathub review scrutiny). Best for a thin client, awkward for a coding-agent companion.
  - **Snap (`strict` vs. `classic`):** Strict confinement blocks arbitrary dev-tool spawning; `classic` requires manual Snap Store review.
  - **Native packages (`.deb` / `.rpm`) & AppImage:** Unsandboxed standard-user execution — cleanest fit for Kira Desktop Companion spawning local MCP `stdio` and ACP coding agents, while still using XDG Desktop Portals for notifications, file picking, and Wayland shortcuts where available.
- **Audio & Microphone:** **PipeWire** + **WirePlumber** (standard on modern Ubuntu/Fedora/Arch) provides low-latency `pw_stream` capture and PulseAudio compatibility (`pipewire-pulse`), working cleanly with both native and sandboxed apps without legacy `audio` group membership.

---

## 3. External Messaging Fallback (Telegram) as Cross-OS Notification & Approval Channel

> **Superseded for approvals.** Telegram may carry only redacted notifications; approvals happen in the app with `K_presence` ([trust §7](../security/trust-and-permissions.md#7-audit-telemetry-and-notifications), [ADR-005](../decisions/foundations.md#adr-005-trust-permissions-and-policy)). This research section is kept as evidence only.

Because mobile silent pushes are unreliable (Apple recommends low frequency, e.g. ≤ 2–3/hr as guidance — not a hard global rate — and does not guarantee delivery; Android faces Doze/OEM killers) and Linux lacks a universal OS push daemon, external messaging channels such as **Telegram** can serve as an optional cross-OS notification and HITL approval surface:
- **Verified Cloud Bot API Limits (`core.telegram.org`, accessed 2026-11-23):** `1 msg/sec` per private chat, `20 msg/min` per group, `~30 msg/sec` global free broadcast (Paid Broadcasts up to `1,000/sec` require `100k Stars` + `100k MAU` at `0.1 Stars/msg`); `4,096` char text limit; `50 MB` upload / `20 MB` download (Local Bot API Server raises to `2 GB` upload / unlimited download); unreceived updates expire after **24 hours**.
- **Trust Boundary Caution:** Telegram Bot API messages are **not** end-to-end encrypted (cloud-stored on Telegram servers). Kira must treat Telegram as a **low-sensitivity / explicit-opt-in** notification & approval surface (never sending raw secrets, full email bodies, or sensitive tokens by default).

---

## 4. Practical Deployment Topologies & Phased OS Reach

### Trust & Execution Topology Diagram

```mermaid
flowchart TB
    subgraph Cloud["Kira Hosted Service (24/7 Durable Control Plane)"]
        Orch["Agent Runtime & Durable Job Scheduler"]
        ConnHub["Cloud Connector Webhooks & Sync"]
        Push["APNs / FCM / WNS / Telegram Dispatcher"]
    end

    subgraph Desktop["Desktop Companion (macOS Dev ID / Win MSIX Full Trust / Linux Native)"]
        Daemon["SMAppService / Worker Service / systemd --user"]
        LocalTools["Local Files, Terminals, MCP stdio, ACP Agents"]
        MicDesk["Desktop Voice Client (WebRTC/WS)"]
    end

    subgraph Mobile["Mobile App (Android API 36 / iOS 26 Thin Client)"]
        MobUI["Chat, Approvals, Status UI"]
        MobVoice["Foreground / Active-Call Voice Client"]
        MobPush["Visible Push Receiver (FCM / APNs)"]
    end

    Orch <-->|Persistent WSS / mTLS| Daemon
    Orch --> Push
    Push --> MobPush
    MobUI <-->|HTTPS / WSS| Orch
    MobVoice <-->|WebRTC / Ephemeral Token| Cloud
    Daemon --> LocalTools
```

### Candidate Deployment & OS Reach Comparison

| Criterion | Candidate A (Primary): **Hosted Control Plane + Unsandboxed Desktop Companion + Thin Mobile Clients** | Candidate B (Scored Second Choice): **Store-Only Sandboxed Apps Everywhere (MAS + MSIX AppContainer + Play + App Store, No Unsandboxed Companion)** |
| :--- | :--- | :--- |
| **OS Coverage & Reach** | Full reach: macOS (Developer ID), Windows (MSIX Full Trust or signed installer), Linux (`.deb`/`.rpm`/AppImage), Android (Play), iOS (App Store). | Store-native everywhere, one-click enterprise/consumer install via MAS, MS Store, Play, App Store. |
| **Durable Jobs & Connectors** | 24/7 cloud execution on Hosted Service; mobile never fights Doze/BGTaskScheduler. | Cloud handles webhooks, **but** local workspace/IDE/coding-agent actions are blocked or crippled by MAS/AppContainer sandboxes. |
| **Desktop Automation & Coding Agents** | Full support for `stdio` MCP, ACP coding agents, git/terminal, and opt-in browser bridge. | **Blocked** on MAS (no Accessibility, no arbitrary AppleEvents, sandboxed LaunchAgents) and MSIX AppContainer (no arbitrary subprocess/workspace access). |
| **Distribution & Review Overhead** | Manage Apple Notarization + Windows EV signing + Play FGS video review + App Store review. | Avoids outside-store installers, **but** faces high rejection risk on MAS and Microsoft Store for agentic capabilities. |
| **Fit Score (1–5)** | **4.7 / 5** (Matches all Kira requirements without fighting OS security models) | **2.5 / 5** (Viable only as a **pure cloud-SaaS thin client** with zero local coding/desktop companion features) |

- **Disconfirming Result (for Candidate A):** If target users are strictly locked-down corporate laptops that block Developer ID / unsigned installers and allow only Mac App Store + Microsoft Store AppContainer apps, or if Kira drops local desktop/coding-agent execution from scope.
- **Reversal / Fallback Path:** Ship a **two-tier desktop strategy** sharing the same UI/cloud codebase: (1) a **Store-compliant Thin Client** (MAS / MS Store / Flatpak) for chat, voice, cloud connectors, and approvals, plus (2) an **optional signed CLI/Companion binary** (Homebrew / winget / `.deb`/`.rpm` / Developer ID DMG) for users who opt into local files, terminals, `stdio` MCP, and ACP coding agents.

### Phased OS Reach Proposal (Bounded Hypothesis)

| Phase | Target Platforms | Capabilities Unlocked | Explicit Platform Proof Gates |
| :--- | :--- | :--- | :--- |
| **Phase 1** | **Hosted Control Plane + macOS (Developer ID) + Windows (MSIX Full Trust / signed installer)** | Core chat, durable jobs, cloud connectors, local workspace/MCP/ACP coding agents, desktop voice, Telegram optional alerts. | Apple Notarization + TCC recovery UX; Windows SmartScreen signing + WASDK `AppNotificationManager` test. |
| **Phase 2** | **Android (API 36) + iOS (iOS 26) Thin Clients** | Mobile chat, live foreground/lock-screen voice, HITL approval push notifications, remote dispatch to Hosted Service & online Desktop Companion. | Google Play FGS `microphone` demo-video approval; App Store 2.5.4/4.5.4 review + E2E encrypted Notification Service Extension; OEM battery-killer push latency test. |
| **Phase 3** | **Linux Desktop Companion (`.deb`/`.rpm`/AppImage + Flatpak thin client) & Optional MAS Thin Client** | `systemd --user` companion, PipeWire voice, XDG Desktop Portals (`GlobalShortcuts`, `FileChooser`, opt-in `RemoteDesktop`/`libei`). | GNOME/KDE Wayland portal backend parity verification; PipeWire Bluetooth HFP switching test. |

---

## 5. Open Gaps & Verification Experiments

1. **Android OEM Background Push & Voice Survivability:** Official Android docs cover AOSP Doze/Standby, but Samsung OneUI, Xiaomi HyperOS, and Oppo/Vivo apply non-standard background killers. *Experiment:* Measure FCM high-priority delivery latency and `FOREGROUND_SERVICE_MICROPHONE` lock-screen continuity across Pixel, Samsung, and Xiaomi physical devices (API 35 & 36).
2. **iOS 26.4 PushKit & Background Audio Review Posture:** Confirm via TestFlight / App Review pre-submission that Kira's live voice mode uses standard foreground-initiated `AVAudioSession` (`.playAndRecord` + `audio` mode) rather than PushKit VoIP, avoiding CallKit enforcement rejections unless Kira explicitly ships incoming voice-call alerts.
3. **Windows MSIX Full Trust vs. Unpackaged WNS Push:** Validate whether Windows Push Notification Services (WNS) via sparse MSIX / MSIX Full Trust passes Microsoft Store certification with `runFullTrust`, or whether desktop Windows should use a persistent WebSocket to the Hosted Service + local `AppNotificationManager` toasts (avoiding Store review friction).
4. **macOS TCC Revocation & Sleep Recovery:** Verify `SMAppService` LaunchAgent reconnection behavior after Mac lid-close sleep and graceful UX recovery when a user revokes Microphone, Automation, or Accessibility in System Settings mid-session.
5. **Linux Wayland Portal Support Matrix:** Test `org.freedesktop.portal.GlobalShortcuts` and `RemoteDesktop` (`libei`) availability across Ubuntu LTS (GNOME), Fedora KDE, and wlroots compositors before promising cross-distro desktop shortcuts.
