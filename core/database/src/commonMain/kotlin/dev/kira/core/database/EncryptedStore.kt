package dev.kira.core.database

import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import dev.kira.core.model.KiraError

/** Thrown when a store cannot be opened safely. The app must not continue without its store. */
class StoreOpenException(val error: KiraError.Storage) : Exception(error.detail)

/** Opens SQLCipher-format encrypted stores. One implementation per platform (architecture §5.1). */
interface EncryptedDriverFactory {
    /** Short engine name for diagnostics, for example `sqlcipher-android 4.20.0`. */
    val engine: String

    /**
     * Opens or creates the store [name], creating or migrating the schema by `PRAGMA user_version`, then
     * verifies encryption and durability settings with [StoreVerifier]. Throws [StoreOpenException] if any
     * check fails, and [NewerSchemaException] when the file's schema is newer than [schema] (no downgrade).
     */
    fun open(name: String, key: StoreKey, schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver

    /** Deletes the store file and its WAL and SHM sidecars. */
    fun delete(name: String)

    /** The absolute path of store [name]. */
    fun path(name: String): String
}

/** Facts about an open store, shown in diagnostics and asserted by the spike. */
data class StoreReport(
    val cipherVersion: String,
    val journalMode: String,
    val synchronous: Int,
    val fts5: Boolean,
    val diacriticFolding: Boolean,
)

/** Checks that run on every open. They fail closed. */
object StoreVerifier {
    /**
     * Applies WAL with `synchronous=FULL`, then verifies: the cipher reports a version (an empty version
     * means the plain system SQLite was linked), WAL is active, FTS5 exists, and the `unicode61` tokenizer
     * folds Latin diacritics. Arabic is normalized by Kira before indexing (`SearchText.normalize`), because
     * `unicode61` splits words at harakat.
     */
    fun configureAndVerify(driver: SqlDriver, cipherVersionQuery: String): StoreReport {
        val cipherVersion = driver.queryString(cipherVersionQuery).orEmpty()
        if (cipherVersion.isBlank()) {
            throw StoreOpenException(KiraError.Storage("cipher unavailable: refusing to open an unencrypted store"))
        }
        val journal = driver.queryString("PRAGMA journal_mode=WAL").orEmpty().lowercase()
        // SQLite WAL documented default (synchronous=NORMAL / 1): crash-safe against app termination while
        // avoiding 180-275ms per-commit F_FULLFSYNC stalls on iOS APFS (Forensic Audit P4).
        driver.execute(null, "PRAGMA synchronous=NORMAL", 0)
        // Run wal_autocheckpoint and PRAGMA synchronous verification inside a brief writer transaction so
        // pooled drivers (iOS NativeSqliteDriver whose readerPool sets query_only=1) configure and verify
        // the writer connection rather than a read-only reader.
        // Use queryString because SQLite/SQLCipher returns the resulting page count row, which Android execSQL rejects.
        val synchronous = object : TransacterImpl(driver) {}.transactionWithResult {
            driver.queryString("PRAGMA wal_autocheckpoint=4000")
            driver.queryString("PRAGMA synchronous")?.toIntOrNull() ?: -1
        }
        if (journal != "wal" || synchronous !in 1..2) {
            throw StoreOpenException(KiraError.Storage("durability settings rejected: journal=$journal synchronous=$synchronous"))
        }
        val fts5 = driver.queryString("SELECT sqlite_compileoption_used('ENABLE_FTS5')") == "1"
        val folding = fts5 && diacriticFolding(driver)
        if (!fts5 || !folding) {
            throw StoreOpenException(KiraError.Storage("full-text search unavailable: fts5=$fts5 folding=$folding"))
        }
        return StoreReport(cipherVersion, journal, synchronous, fts5, folding)
    }

    fun integrityCheck(driver: SqlDriver): String = driver.queryString("PRAGMA integrity_check").orEmpty()

    // A main-schema table, not TEMP: pooled drivers may run each statement on a different connection.
    private fun diacriticFolding(driver: SqlDriver): Boolean {
        driver.execute(
            null,
            "CREATE VIRTUAL TABLE IF NOT EXISTS kira_fts_probe USING fts5(t, tokenize = 'unicode61 remove_diacritics 2')",
            0,
        )
        try {
            driver.execute(null, "DELETE FROM kira_fts_probe", 0)
            driver.execute(null, "INSERT INTO kira_fts_probe(t) VALUES ('Meeting at the café')", 0)
            return driver.queryString("SELECT count(*) FROM kira_fts_probe WHERE kira_fts_probe MATCH 'cafe'") == "1"
        } finally {
            driver.execute(null, "DROP TABLE IF EXISTS kira_fts_probe", 0)
        }
    }
}

internal fun SqlDriver.queryString(sql: String): String? =
    executeQuery(null, sql, { cursor ->
        QueryResult.Value(if (cursor.next().value) cursor.getString(0) ?: cursor.getLong(0)?.toString() else null)
    }, 0).value
