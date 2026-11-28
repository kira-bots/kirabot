# T-R1-DATA-01 spike: encrypted store on Android, iOS and JVM

Owner: Opus 5.5. Date: 2026-11-28 (Africa/Cairo). Status: **pass on all three platforms (JVM desktop, Android emulator, iOS simulator).** Not yet run on physical devices.

Code: [`core/database`](../../../core/database). The same contract test ([`EncryptedStoreContract`](../../../core/database/src/commonTest/kotlin/dev/kira/core/database/EncryptedStoreContract.kt)) runs on every platform that has a cipher.

## Results

| Check | JVM desktop (macOS host) | Android 16 emulator (arm64, `Play_API36_1`) | iOS simulator |
| --- | --- | --- | --- |
| Engine | `io.github.willena:sqlite-jdbc` 3.53.4.0, reports **SQLite3 Multiple Ciphers 2.4.0**, `cipher=sqlcipher legacy=4` | `net.zetetic:sqlcipher-android` 4.20.0, reports `4.20.0 community` | SQLiter 1.3.3 over **SQLite3 Multiple Ciphers 2.7.1** (SQLite 3.54.1), built from the pinned amalgamation, `cipher=sqlcipher legacy=4` |
| Cipher version non-empty | Pass | Pass | Pass. Before the cipher was linked, the store refused to open, as designed. |
| File header not plaintext | Pass | Pass | Pass |
| Wrong key rejected | Pass | Pass | Pass |
| WAL and `synchronous=FULL` | Pass | Pass | Pass |
| FTS5 present, Latin diacritics fold (`unicode61 remove_diacritics 2`) | Pass | Pass | Pass |
| Arabic search with Kira normalization | Pass | Pass | Pass |
| Reopen and `integrity_check` | Pass | Pass | Pass |
| Open and verify, one run | 6.8 ms | 11.6 ms | 2.2 ms |
| 1,000 inserts with FTS in one transaction, one run | 18.3 ms | 32.3 ms | 30.7 ms |
| `SIGKILL` kill-loop | **Pass**: 1,000 iterations, 19,490 rows, every acknowledged row present, `integrity_check` ok every time (8 min 20 s) | Not run (needs a device-side harness) | Not run (needs a device-side harness) |

Timings are single local runs on an Apple Silicon Mac and an emulator, not device measurements. The plan's targets (open ≤ 50 ms, 1,000 inserts ≤ 100 ms) remain hypotheses until measured on the reference devices (T-R1-QA-*).

## Findings

1. **`unicode61` does not fold Arabic.** It treats harakat as separators, so `مُحَمَّد` is indexed as separate letters and never matches `محمد`. This was confirmed on SQLite 3.53.4. Kira now normalizes both indexed text and queries with [`SearchText.normalize`](../../../core/common/src/commonMain/kotlin/dev/kira/core/common/SearchText.kt): it strips harakat and tatweel, and unifies alef, alef maqsura and taa marbuta. **T-R1-DATA-03 must index normalized text and normalize queries the same way.** The store's open-time probe now checks only Latin folding, which is the engine's job.
2. **Version drift from the plan.** The plan named SQLite3MC 2.7.1 and SQLiter 1.4.0. The resolved artifacts are SQLite3MC 2.4.0 (bundled in sqlite-jdbc 3.53.4.0) and SQLiter 1.3.3 (pulled in by SQLDelight 2.4.1). Both work for R1. Architecture §5.1 is amended to match.
3. **Pooled JDBC connections.** SQLDelight's JDBC driver may run consecutive statements on different connections. Raw `BEGIN`/`COMMIT` fails and `TEMP` tables disappear. All writes go through SQLDelight transactions, and the verifier's probe uses a main-schema table that it drops afterwards.
4. **The SIGKILL test covers process death only.** It does not simulate a kernel crash or power loss, so it proves Kira's commit protocol (WAL plus `synchronous=FULL`), not the storage stack of any device.

## iOS: decision

**SQLite3MultipleCiphers in SQLCipher-4 mode**, the plan's named fallback, is chosen over a self-built SQLCipher amalgamation:

- It is the same engine and configuration as the JVM driver, so desktop and iOS behave the same way.
- Its source ships as a single amalgamation file, which [`native/build-sqlite3mc.sh`](../../../core/database/native/build-sqlite3mc.sh) downloads (pinned by SHA-256), compiles with `xcrun clang` for `iosArm64` and `iosSimulatorArm64`, and archives. No Tcl or OpenSSL build is needed.
- The static library is embedded in the `core:database` klib through the `sqlite3mc` cinterop, so every iOS binary that uses the store (tests now, the `KiraShared` framework later) links the cipher instead of the system SQLite.
- Compile options: SQLCipher scheme by default, FTS5, `SQLITE_TEMP_STORE=3` (temp data stays in memory, so no plaintext temp files), secure delete, no extension loading.
- Each connection sets `cipher='sqlcipher'` and `legacy=4` in SQLiter's `onCreateConnection` hook, before SQLiter sends the raw key.

If the library were missing from a link, `sqlite3mc_version()` would fail and the store would refuse to open, as the pre-link run showed.

Not covered yet: cross-opening a file created on one platform on another. It is informational only, because backups use the logical export, not raw files.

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

The iOS run builds the cipher library on first use (about a minute) and caches it in `core/database/build/sqlite3mc`.
