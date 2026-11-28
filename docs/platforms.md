# Platform floors and app shells (R1)

Owner: Gemini 4 Neon (platforms), recorded by Opus 5.5 during T-R1-PLAT-02. Date: 2026-11-28 (Africa/Cairo). Status: floors chosen and checked against library minimums; launch evidence comes from the `ui` workflow on GitHub Actions.

## Minimum OS versions

| Platform | Kira floor | Binding constraint found | Source checked |
| --- | --- | --- | --- |
| Android | API 29 (Android 10) | `sqlcipher-android` 4.20.0 and `activity-compose` 1.13.0 need API 23; Compose UI needs API 21. Kira's own floor (scoped storage, biometric and notification APIs) is the binding one. | AAR manifests of the pinned versions |
| iOS | 17.0 | SQLite3MultipleCiphers is built for iOS 15.0 (`native/build-sqlite3mc.sh`). Kira chose 17 for the SwiftUI and `UILaunchScreen` APIs the host uses and for the speech features in R1. | `app/ios/project.yml`, `core/database/native/build-sqlite3mc.sh` |
| macOS | 14.0 (Apple silicon) | The JVM desktop build bundles its runtime through jpackage. `minimumSystemVersion` is set to 14.0. | `app/desktop/build.gradle.kts` |
| Windows | 10 and 11 (CI builds only in R1) | Tier B. DPAPI and the jpackage MSI. | `platform/keystore`, `app/desktop` |
| Linux | Ubuntu 24.04 (CI builds only in R1) | Tier B. Secret Service through libsecret. | `platform/keystore`, `app/desktop` |

NativeCmpKit's minimums are checked by T-R1-UI-01 when it is integrated. If they are higher than these floors, the floors move up and this table records why.

## Build variants

| Variant | Android | iOS (Xcode configuration) | Desktop | Notes |
| --- | --- | --- | --- | --- |
| Debug | `debug`, id `dev.kira.app` | `Debug`, bundle `dev.kira.app` | `run` | Developer builds |
| UI test | `uiTest`, id `dev.kira.app.uitest` | `UITest`, bundle `dev.kira.app.uitest`, Swift flag `UI_TEST` | Distributable | Driven by ui-test-actions in CI. Test-only entry points live in `src/uiTest` (Android) and behind `UI_TEST` (iOS), never in release. |
| Release | `release`: R8 minify and resource shrinking, not debuggable | `Release` | Signed packages (T-R1-REL-*) | No test entry points |

The bundle identifiers are placeholders until the owner confirms them (production-plan README, decision 7).

## Shells

- **Android** (`app/android`): one `ComponentActivity` that hosts the shared Compose UI. Test tags are exposed as Android resource IDs so UI automation can select elements by ID.
- **iOS** (`app/ios`): a SwiftUI app that hosts the Compose `MainViewController`. The Xcode project is generated from `project.yml` with a pinned XcodeGen (`testing/ci/xcodegen.sh`). The Kotlin framework is integrated directly: a pre-build script runs `:app:shared:embedAndSignAppleFrameworkForXcode`.
- **Desktop** (`app/desktop`): a Compose Desktop window plus a tray or menu-bar entry where the OS has one. Closing the window keeps Kira running in the tray. Packaging is jpackage: DMG, MSI and DEB.

## Launch evidence

The `ui` workflow (`.github/workflows/ui.yml`) builds each shell and launches it on a GitHub-hosted runner: Android on an API 36 emulator, iOS on a simulator, and the desktop app on macOS, Linux and Windows. It holds a ui-test-actions session on runner loopback, and a same-runner observer replays `testing/ui-workflows/<target>/smoke.yaml`. Screenshots and replay reports are uploaded as artifacts. Cold-start time is recorded from `am start -W` on Android. None of this is physical-device evidence.
