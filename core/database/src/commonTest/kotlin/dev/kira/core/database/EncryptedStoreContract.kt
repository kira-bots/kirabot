package dev.kira.core.database

import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import dev.kira.core.common.SearchText
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/** Spike schema for T-R1-DATA-01: a table plus an FTS index over normalized text. */
object SpikeSchema : SqlSchema<QueryResult.Value<Unit>> {
    override val version: Long = 1

    override fun create(driver: SqlDriver): QueryResult.Value<Unit> {
        driver.execute(null, "CREATE TABLE note(id INTEGER PRIMARY KEY, body TEXT NOT NULL)", 0)
        driver.execute(
            null,
            "CREATE VIRTUAL TABLE note_fts USING fts5(body, tokenize='unicode61 remove_diacritics 2')",
            0,
        )
        return QueryResult.Unit
    }

    override fun migrate(
        driver: SqlDriver,
        oldVersion: Long,
        newVersion: Long,
        vararg callbacks: AfterVersion,
    ): QueryResult.Value<Unit> = QueryResult.Unit
}

/** Runs [block] in one SQLDelight transaction, which pins a single connection for its duration. */
fun SqlDriver.inTransaction(block: () -> Unit) {
    object : TransacterImpl(this) {}.transaction { block() }
}

fun SqlDriver.insertNote(id: Long, body: String) {
    execute(null, "INSERT INTO note(id, body) VALUES (?, ?)", 2) {
        bindLong(0, id)
        bindString(1, body)
    }
    execute(null, "INSERT INTO note_fts(rowid, body) VALUES (?, ?)", 2) {
        bindLong(0, id)
        bindString(1, SearchText.normalize(body))
    }
}

/**
 * The encrypted-store contract. Each platform runs it with its own factory: JVM desktop tests, Android
 * device tests on an emulator, and iOS simulator tests.
 */
abstract class EncryptedStoreContract {
    abstract val factory: EncryptedDriverFactory

    /** The first bytes of the store file on disk. */
    abstract fun fileHeader(name: String): ByteArray

    private fun newKey() = StoreKey(Random.Default.nextBytes(StoreKey.SIZE))

    private fun uniqueName() = "spike-${Random.Default.nextLong().toULong()}.db"

    @Test fun opensWithCipherWalAndArabicFullTextSearch() {
        val name = uniqueName()
        val driver = factory.open(name, newKey(), SpikeSchema)
        try {
            val report = StoreVerifier.configureAndVerify(driver, cipherQuery())
            println("[spike] ${factory.engine}: $report")
            assertTrue(report.cipherVersion.isNotBlank())
            assertEquals("wal", report.journalMode)
            assertEquals(2, report.synchronous)
            assertTrue(report.diacriticFolding)
        } finally {
            driver.close()
            factory.delete(name)
        }
    }

    @Test fun storeFileIsNotPlaintextAndWrongKeyIsRejected() {
        val name = uniqueName()
        val key = newKey()
        factory.open(name, key, SpikeSchema).apply {
            insertNote(1, "secret note")
            close()
        }
        try {
            val header = fileHeader(name)
            assertFalse(header.decodeToString(0, 15).startsWith("SQLite format 3"), "store file has a plaintext header")
            assertFails { factory.open(name, newKey(), SpikeSchema).close() }
        } finally {
            factory.delete(name)
        }
    }

    @Test fun dataSurvivesReopenAndIsSearchable() {
        val name = uniqueName()
        val key = StoreKey(Random.Default.nextBytes(StoreKey.SIZE))
        val keyCopy = StoreKey(key.bytes())
        factory.open(name, key, SpikeSchema).apply {
            insertNote(1, "اجتماع مع مُحَمَّد يوم الأحد")
            insertNote(2, "Meeting at the café")
            close()
        }
        val driver = factory.open(name, keyCopy, SpikeSchema)
        try {
            // The query is normalized the same way as the indexed text.
            val arabic = SearchText.normalize("مُحمد")
            assertEquals("1", driver.queryString("SELECT rowid FROM note_fts WHERE note_fts MATCH '$arabic'"))
            assertEquals("2", driver.queryString("SELECT rowid FROM note_fts WHERE note_fts MATCH 'cafe'"))
            assertEquals("ok", StoreVerifier.integrityCheck(driver))
        } finally {
            driver.close()
            factory.delete(name)
        }
    }

    /** Records open time and 1,000-insert throughput. The plan's targets are hypotheses, so this only reports. */
    @Test fun measuresOpenAndBulkInsert() {
        val name = uniqueName()
        val key = newKey()
        factory.open(name, key, SpikeSchema).close()
        val reopenKey = StoreKey(key.bytes())
        val openMark = TimeSource.Monotonic.markNow()
        val driver = factory.open(name, reopenKey, SpikeSchema)
        val openTime = openMark.elapsedNow()
        try {
            val insertMark = TimeSource.Monotonic.markNow()
            driver.inTransaction { for (i in 1..1_000L) driver.insertNote(i, "note number $i with some text") }
            val insertTime = insertMark.elapsedNow()
            println("[spike] ${factory.engine}: open+verify=$openTime, 1000 inserts (with FTS) in one transaction=$insertTime")
            assertEquals("1000", driver.queryString("SELECT count(*) FROM note"))
        } finally {
            driver.close()
            factory.delete(name)
        }
    }

    open fun cipherQuery(): String = "PRAGMA cipher_version"
}
