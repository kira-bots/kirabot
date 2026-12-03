# Kira

<img src="app/desktop/src/main/resources/dev/kira/desktop/kira.png" alt="Kira" width="72" height="72">

Kira is a personal assistant for Android, iOS and macOS, with Windows and Linux desktop builds. It runs on your own devices, uses your own provider accounts, and keeps your data on the device.

**Status: early implementation of Release 1 (R1).** The project skeleton exists. No user-facing feature is finished yet, and nothing here has been verified on a physical device. The plan for R1 is in [docs/production-plan/](docs/production-plan/README.md), and progress is tracked in [docs/production-plan/implementation-status.md](docs/production-plan/implementation-status.md).

## Requirements

| Tool | Version |
| --- | --- |
| JDK | 21 (builds target JVM 17 bytecode) |
| Android SDK | Platform 37 (compile) and build tools 36 |
| Xcode | 26 or later, for the iOS targets (macOS hosts only) |
| Gradle | Use `./gradlew`; the wrapper pins Gradle 9.9.3 and verifies its checksum |

Create `local.properties` with `sdk.dir=/path/to/Android/sdk`, or set `ANDROID_HOME`. The file is gitignored.

## Build and check

```bash
./gradlew build
```

```bash
./gradlew checkAll
```

`checkAll` runs the build-logic unit tests and every module's `check`, which includes the module dependency rules and the egress choke-point rule described in [CONTRIBUTING.md](CONTRIBUTING.md). On Linux, iOS targets are skipped.

Run the desktop app:

```bash
./gradlew :app:desktop:run
```

Install the Android debug build on a connected device or emulator:

```bash
./gradlew :app:android:installDebug
```

## Repository layout

| Path | Contents |
| --- | --- |
| `build-logic/` | Convention plugins (`kira.kmp.library`, `kira.kmp.compose`, `kira.android.app`, `kira.jvm.app`, `kira.quality`) and the rule checkers |
| `core/` | Store, crypto, secrets, the egress broker (`core/net`), logging, shared value types |
| `domain/` | Use cases and services in pure Kotlin |
| `providers/`, `integrations/`, `platform/` | Adapters that implement domain interfaces |
| `ui/` | The design system and feature screens (Compose Multiplatform) |
| `app/` | Platform shells and the composition root (`app/shared`) |
| `testing/` | Test fixtures and tools. Never shipped in release builds |
| `docs/` | Planning documents; user documentation will live in `docs/user/` |

## License

Apache License 2.0; see [LICENSE](LICENSE) and [NOTICE](NOTICE). The Kira name and icon are not covered by the license.
