# T-R1-DATA-01 spike: encrypted store on Android, iOS and JVM

Owner: Opus 5.5. Date: 2026-11-28 (Africa/Cairo). Status: **JVM and Android pass; iOS fails closed, cipher not yet linked.**

Code: [`core/database`](../../../core/database). The same contract test ([`EncryptedStoreContract`](../../../core/database/src/commonTest/kotlin/dev/kira/core/database/EncryptedStoreContract.kt)) runs on every platform that has a cipher.

## Results

| Check | JVM desktop (macOS host) | Android 16 emulator (arm64, `Play_API36_1`) | iOS simulator |
| --- | --- | --- | --- |
| Engine | `io.github.willena:sqlite-jdbc` 3.53.4.0, reports **SQLite3 Multiple Ciphers 2.4.0**, `cipher=sqlcipher legacy=4` | `net.zetetic:sqlcipher-android` 4.20.0, reports `4.20.0 community` | SQLiter 1.3.3 over the system SQLite |
| Cipher version non-empty | Pass | Pass | Empty, so the store **refuses to open** (pass for the fail-closed test) |
| File header not plaintext | Pass | Pass | n/a |
| Wrong key rejected | Pass | Pass | n/a |
| WAL and `synchronous=FULL` | Pass | Pass | n/a |
| FTS5 present, Latin diacritics fold (`unicode61 remove_diacritics 2`) | Pass | Pass | n/a |
| Arabic search with Kira normalization | Pass | Pass | n/a |
| Reopen and `integrity_check` | Pass | Pass | n/a |
| Open and verify, one run | 6.8 ms | 11.6 ms | n/a |
| 1,000 inserts with FTS in one transaction, one run | 18.3 ms | 32.3 ms | n/a |
| `SIGKILL` kill-loop | **Pass**: 1,000 iterations, 19,490 rows, every acknowledged row present, `integrity_check` ok every time (8 min 20 s) | Not run (needs a device-side harness) | n/a |

Timings are single local runs on an Apple Silicon Mac and an emulator, not device measurements. The plan's targets (open ≤ 50 ms, 1,000 inserts ≤ 100 ms) remain hypotheses until measured on the reference devices (T-R1-QA-*).

## Findings

1. **`unicode61` does not fold Arabic.** It treats harakat as separators, so `مُحَمَّد` is indexed as separate letters and never matches `محمد`. This was confirmed on SQLite 3.53.4. Kira now normalizes both indexed text and queries with [`SearchText.normalize`](../../../core/common/src/commonMain/kotlin/dev/kira/core/common/SearchText.kt): it strips harakat and tatweel, and unifies alef, alef maqsura and taa marbuta. **T-R1-DATA-03 must index normalized text and normalize queries the same way.** The store's open-time probe now checks only Latin folding, which is the engine's job.
2. **Version drift from the plan.** The plan named SQLite3MC 2.7.1 and SQLiter 1.4.0. The resolved artifacts are SQLite3MC 2.4.0 (bundled in sqlite-jdbc 3.53.4.0) and SQLiter 1.3.3 (pulled in by SQLDelight 2.4.1). Both work for R1. Architecture §5.1 is amended to match.
3. **Pooled JDBC connections.** SQLDelight's JDBC driver may run consecutive statements on different connections. Raw `BEGIN`/`COMMIT` fails and `TEMP` tables disappear. All writes go through SQLDelight transactions, and the verifier's probe uses a main-schema table that it drops afterwards.
4. **The SIGKILL test covers process death only.** It does not simulate a kernel crash or power loss, so it proves Kira's commit protocol (WAL plus `synchronous=FULL`), not the storage stack of any device.

## iOS: decision and follow-up

The iOS build links the system SQLite, which has no cipher, so the store fails closed, as intended. The follow-up inside DATA-01 is to build a static cipher library and link it in place of `-lsqlite3` (see `core/database/build.gradle.kts`), then run the full contract on the simulator. Two candidates:

- **SQLite3MC amalgamation** in SQLCipher-4 mode: a single C file and the same engine as the JVM, so behavior matches across desktop and iOS. This is the plan's named fallback.
- **SQLCipher 4.20.0 amalgamation** with CommonCrypto: the plan's first choice, and the same format and engine family as Android.

The choice is made by which one passes the contract with FTS5 on the simulator first. Either way, the store refuses to run unencrypted.

## How to rerun

```bash
./gradlew :core:database:desktopTest
```

```bash
./gradlew :core:database:desktopTest --tests '*DurabilityTest' -Pkira.durability.iterations=1000
```

```bash
./gradlew :core:database:connectedAndroidDeviceTest
```

```bash
./gradlew :core:database:iosSimulatorArm64Test
```
