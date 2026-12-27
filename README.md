# Kira Bot (`kira-bots/kirabot`)

**Kira** is a local-first, encrypted, privacy-first personal AI assistant for **iOS, Android, and Linux/macOS/Windows Desktop**, built with Kotlin Multiplatform + Compose Multiplatform + NativeCmpKit (native UIKit bars/menus/sheets on iOS; Material 3 on Android & Desktop) and backed by an optional 24/7 companion server (`kira-daemon`).

---

## 1. 9-Repository Ecosystem Map

Kira is split into 9 focused repositories so each subsystem builds, tests, and versions independently while `kirabot` assembles the product shell and UI:

| Repository | Language / Stack | Responsibility | Version Pin |
| :--- | :--- | :--- | :--- |
| **[`kira-bots/kirabot`](https://github.com/kira-bots/kirabot)** (this repo) | Kotlin Multiplatform, Compose, Swift (iOS host/NSE) | App shell, `KiraAppController`, feature UIs (`chat`, `memory`, `machines`, `mcp`, `inbox`, `settings`, `voice`), SQLDelight encrypted store, iOS/Android/Desktop shells, UI tours | `main` |
| **[`kira-bots/kira-daemon`](https://github.com/kira-bots/kira-daemon)** | Rust + TypeScript (Cloudflare Workers) | 24/7 companion server (`kira-daemon`), `kira-ssh-bridge` JNI/FFI crate, `daemon-relay` & stateless E2EE `push-worker` | `v0.1.1` (crate `0.2.3`) |
| **[`kira-bots/kira-cdp`](https://github.com/kira-bots/kira-cdp)** | Rust | Tier 2 headless Chrome DevTools Protocol engine, SSRF proxy, HITL guard, encrypted profile vault, ack-paced screencast | `v0.1.0` |
| **[`kira-bots/kira-browser-kit`](https://github.com/kira-bots/kira-browser-kit)** | Kotlin Multiplatform | `browser-core`, `browser-local` (WKWebView/WebView), `browser-remote` (`DaemonBrowserAdapter`), `browser-ui` (`RemoteBrowserCanvas`, `LiveBrowserBar`) | `0.1.1` |
| **[`kira-bots/kira-llm-kit`](https://github.com/kira-bots/kira-llm-kit)** | Kotlin Multiplatform | Provider-agnostic `llm-core` + 4 wire dialects (`llm-openai`, `llm-openai-compatible`, `llm-anthropic`, `llm-gemini`) with SSE streaming, prompt caching, OpenCode Go headers | `0.1.1` |
| **[`kira-bots/kira-security-kit`](https://github.com/kira-bots/kira-security-kit)** | Kotlin Multiplatform | `security-secrets`, `security-crypto` (Argon2id/XChaCha20-Poly1305/Ed25519), `security-net` (SSRF-pinned `EgressBroker`), `security-keystore`, `security-oauth-redirect` | `0.1.0` |
| **[`kira-bots/kira-mcp-kit`](https://github.com/kira-bots/kira-mcp-kit)** | Kotlin Multiplatform | `mcp-core` & `mcp-client` (Model Context Protocol stdio/Streamable HTTP/SSE + tool-digest pinning) | `0.1.0` |
| **[`kira-bots/kira-agent-core`](https://github.com/kira-bots/kira-agent-core)** | Kotlin Multiplatform | `agent-tools`, `agent-memory`, `agent-conversations`, `agent-orchestrator` (planner, multi-step loop, taint tracking, HITL effects) | `0.1.0` |
| **[`kira-bots/kira-ui-kit`](https://github.com/kira-bots/kira-ui-kit)** | Kotlin Multiplatform / Compose | `kira-ui-kit` (design tokens, `KiraTheme`, `KiraSheetSizing`, `kiraDismissKeyboardOnEmptyTap`, `TextFieldSync`) + `kira-markdown` (BiDi RTL-safe parser & syntax highlighter) | `0.1.1` |

---

## 2. Module & Directory Map

```text
kirabot/
├── app/
│   ├── shared/              # KiraApp, KiraAppController, DI (KiraModules), ScriptsAutomationsSheet, ScheduleHistorySheet, iOS MainViewController & IosNotificationHandling
│   ├── ios/Kira/            # Pure SwiftUI host (KiraIOSApp.swift, KiraLiveBrowserBridge.swift, kira_chime.caf)
│   ├── ios/Extensions/      # Pure-Swift Notification Service Extension (<2 MB RSS, ChaCha20-Poly1305 E2EE decrypt)
│   ├── android/             # Android MainActivity, biometric FragmentActivity, share intake
│   └── desktop/             # JVM Desktop Compose shell
├── core/
│   ├── common/              # Clocks, SimpleLock, primitives
│   ├── model/               # Outcome, KiraError, IDs
│   ├── logging/             # Ring-buffered KiraLog + remote debug sink
│   └── database/            # SQLDelight encrypted KiraStore, EgressLogRepository (batched writes, 2,000-row cap)
├── domain/
│   ├── providers/           # Thin bridge over kira-llm-kit
│   ├── notifications/       # QuietHoursPolicy, NotificationPriority (HIGH/MEDIUM/LOW), PushEventDedupe, E2EE envelope
│   ├── conversations/       # Bridge over kira-agent-core conversations
│   ├── memory/              # Bridge over kira-agent-core memory
│   └── orchestrator/        # Kira-specific tools (daemon_schedule_create, browser, reminders, scripts)
├── integrations/
│   ├── daemon-client/       # KiraDaemonClient (SPKI-pinned TLS + Ed25519 + Kira Link Relay)
│   ├── mcp/                 # Bridge over kira-mcp-kit
│   └── t3-workspace/        # T3 workspace coordinator
├── platform/
│   ├── notifications/       # IosLocalNotifier (UNUserNotificationCenter), AndroidLocalNotifier (ringtone/standard/quiet channels)
│   ├── audio/               # iOS/Android/Desktop audio capture & playback
│   ├── background/          # BGAppRefreshTask / WorkManager
│   └── calendar/, sharein/  # Native calendar & share extension bridges
├── ui/
│   ├── designsystem/        # KiraControls (KiraSheet, KiraDialog), KiraDomainComponents (KiraMessageBubble, single updatable schedule card), KiraMobileScaffold, ComponentGallery, EN+AR strings.xml
│   └── feature-{chat,inbox,machines,mcp,memory,onboarding,search,settings,voice}/
├── testing/
│   ├── ci/                  # Linux-only iOS cross-build (darwinkit) & Tailscale signing/install scripts
│   ├── fixtures/            # Mock provider & daemon E2E fixtures
│   └── ui-workflows/        # Cross-platform ui-test-actions YAML flows (Android, iOS x86sim, Linux)
└── gradle/libs.versions.toml # Single source of truth for all kit versions
```

---

## 3. Core Architecture Contracts & Invariants

1. **Encryption & Privacy-First Storage:**
   - All local chats, memories, reminders, and settings live in an encrypted SQLite database (`SQLCipher` on Android, `sqlite3mc` on Desktop/iOS) keyed by OS Keystore/Keychain.
   - Untrusted URL fetches and provider requests route through `EgressBroker` (SSRF IP classification + DNS pinning) with batched metadata-only `egress_log` auditing (zero request bodies/headers persisted).
2. **iOS Scene Lifecycle & Skia Metal Safety (`KiraIOSApp.swift`, `MainViewController.kt`, `IosNotificationHandling.kt`):**
   - Notification-tap deep links arriving while `UIApplication.shared.applicationState != .active` are queued until `UIApplicationDidBecomeActiveNotification` + one post-activation main-runloop tick.
   - On EVERY return from `.background` (no duration threshold), `ComposeRoot` cleanly rebuilds its `GrDirectContext` after `.active` while `KiraAppController` and `KiraShellNavigationMemory` preserve exact chat, route, scroll position, and draft text.
3. **Thermal & Battery Discipline:**
   - Compose idles at **0 FPS** (no continuous `withFrameNanos` polling; infinite animations run only when visibly active).
   - Streaming Markdown re-parsing is throttled (~80ms) while active and flushed immediately on completion.
   - `watchDaemonEvents` suspends completely while backgrounded and backs off exponentially (`15s → 30s → 60s → 120s`) when idle, skipping redundant `sync.chat_delta` POSTs on empty ticks.
   - Parked iOS `WKWebView` instances disable auto-play media (`mediaTypesRequiringUserActionForPlayback = .all`) and hibernate after 30s idle (or immediately on `willResignActive`).
4. **Remote Daemon Browser Takeover (`RemoteBrowserCanvas`):**
   - Mounted as a full-screen overlay (`zIndex(20f)`) *above* `KiraMobileScaffold` (with native bars hidden while active) so UIKit's `UITabBarController` / `UINavigationController` is never torn down or wedged when handing control back.
   - All remote takeover RPCs execute on `Dispatchers.Default`, and `stopTakeover` immediately releases local `userHasControl` and stops `kira-cdp` screencasting (0 KB/s idle).
5. **Single Updatable Schedule Card, Paginated History & Priority:**
   - Recurring daemon schedules maintain **one canonical message card per `(chatId, daemonId, scheduleId)`** (`clientMsgId = "daemon-schedule:<chatId>:<daemonId>:<scheduleId>"`), updated in-place on every fire with latest summary, status, timestamp, priority badge (`High` / `Medium` / `Low`), and run count.
   - Tapping the card opens `ScheduleHistorySheet` backed by `routines.occurrences` (`limit = 20`, offset pagination on scroll) with inline Priority and per-schedule SQLite retention cap (`10 / 25 / 50 / 100 / 250`, default `50`) controls.
6. **Non-Intrusive Sheet/Dialog Keyboard Dismiss:**
   - `KiraSheet` applies `Modifier.kiraDismissKeyboardOnEmptyTap()` over the full presentation height (including empty space below short forms on iOS page sheets) using `PointerEventPass.Final`, dismissing software keyboards cleanly without breaking buttons, text fields, scrolling, or drag-to-dismiss.

---

## 4. Zero-macOS Linux CI & Deployment Workflow

**All builds, tests, visual tours, and physical iPhone deployments run strictly on `ubuntu-24.04` GitHub Actions runners — ZERO `macos-*` runners anywhere.**

- **`pr.yml`:** Fast compile + architecture rules + full JVM/Android/Desktop unit tests + `gitleaks` secret scan.
- **`ui.yml`:** Live 3-platform UI tests & Visual Tour PNG captures:
  - **Android** emulator + `ui-test-actions@v5.9.1`
  - **iOS `x86sim`** on Linux via `ios-linux/darwinkit@v1.2.6` + `ui-test-actions@v5.9.1`
  - **Linux Desktop** via AT-SPI + `ui-test-actions@v5.9.1`
- **`ios-device-tailscale.yml`:** Cross-compiles the signed `arm64` `.ipa` (including `KiraNotificationService.appex`) on Linux with `darwinkit` and installs directly onto the paired physical iPhone over Tailscale.
- **Consuming Kit Updates:** Bump the relevant version in `gradle/libs.versions.toml` (`kira-*-kit`) after the upstream repo's `vX.Y.Z` tag workflow publishes packages to GitHub Packages (`maven.pkg.github.com/kira-bots/<repo>`).

### Extending Kira (For Agents & Contributors)
- **New LLM provider/header logic:** Edit `kira-bots/kira-llm-kit`, tag `vX.Y.Z`, wait for green Maven publish, bump `kira-llm-kit` in `gradle/libs.versions.toml`.
- **New daemon RPC / scheduler feature:** Edit `kira-bots/kira-daemon`, update `Cargo.lock` if bumping crate version, tag `vX.Y.Z`, then wire the RPC in `KiraDaemonClient.kt` / `KiraAppController.kt`.
- **New UI component:** Add shared tokens/primitives to `kira-bots/kira-ui-kit` or product wrappers to `ui/designsystem`, register a showcase entry in `ComponentGallery.kt`, add EN + AR strings in `values/strings.xml` and `values-ar/strings.xml`, and verify in `ComponentGalleryTest.kt` + `testing/ui-workflows/ios/gallery.yaml`.
