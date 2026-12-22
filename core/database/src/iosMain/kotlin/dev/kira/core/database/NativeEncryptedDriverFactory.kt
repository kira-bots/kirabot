package dev.kira.core.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import app.cash.sqldelight.driver.native.wrapConnection
import co.touchlab.sqliter.DatabaseConfiguration
import co.touchlab.sqliter.JournalMode
import co.touchlab.sqliter.stringForQuery
import dev.kira.core.database.sqlite3mc.kira_register_sqlite_vec
import kotlinx.cinterop.ExperimentalForeignApi

/**
 * SQLDelight's native driver over SQLiter, linked against SQLite3MultipleCiphers (embedded by the
 * `sqlite3mc` cinterop) in SQLCipher 4 mode, the same configuration as the JVM driver. If the cipher were
 * ever missing from the link, `sqlite3mc_version()` would fail and the store would refuse to open.
 */
@OptIn(ExperimentalForeignApi::class)
class NativeEncryptedDriverFactory(private val basePath: String? = null) : EncryptedDriverFactory {
    override val engine: String = "SQLiter + SQLite3MultipleCiphers (sqlcipher legacy=4)"

    override fun open(name: String, key: StoreKey, schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver {
        registerSqliteVecOnce
        val configuration = DatabaseConfiguration(
            name = name,
            version = schema.version.toInt(),
            create = { connection -> wrapConnection(connection) { schema.create(it) } },
            // SQLiter calls upgrade for any version difference, including a newer file: refuse that.
            upgrade = { connection, old, new ->
                if (old > new) throw NewerSchemaException(old.toLong(), new.toLong())
                wrapConnection(connection) { schema.migrate(it, old.toLong(), new.toLong()) }
            },
            journalMode = JournalMode.WAL,
            // Do NOT set synchronousFlag here: SQLiter 1.3.3 runs updateSynchronousFlag() BEFORE
            // setCipherKey() in NativeDatabaseManager.createConnection(), which breaks SQLCipher 4 keying.
            // StoreVerifier.configureAndVerify applies PRAGMA synchronous=NORMAL on the keyed writer connection.
            extendedConfig = DatabaseConfiguration.Extended(
                basePath = basePath,
                busyTimeout = BUSY_TIMEOUT_MILLIS,
            ),
            encryptionConfig = DatabaseConfiguration.Encryption(key = key.rawKeyLiteral()),
            // Runs before SQLiter sends PRAGMA key on EVERY pooled reader and writer connection, so
            // SQLCipher 4 mode and busy_timeout apply uniformly to all 4 readers + writer.
            lifecycleConfig = DatabaseConfiguration.Lifecycle(
                onCreateConnection = { connection ->
                    connection.stringForQuery("PRAGMA cipher = 'sqlcipher'")
                    connection.stringForQuery("PRAGMA legacy = 4")
                },
            ),
        )
        val driver = try {
            NativeSqliteDriver(configuration = configuration, maxReaderConnections = MAX_READER_CONNECTIONS)
        } catch (t: Throwable) {
            throw newerSchemaOrNull(t) ?: t
        }
        try {
            StoreVerifier.configureAndVerify(driver, CIPHER_VERSION_QUERY)
        } catch (t: Throwable) {
            driver.close()
            throw newerSchemaOrNull(t) ?: t
        }
        return driver
    }

    /**
     * SQLiter checks the version itself before calling [DatabaseConfiguration.upgrade], and refuses a newer file
     * with `IllegalStateException("Database version X newer than config version Y")`. Map it to Kira's type.
     */
    private fun newerSchemaOrNull(error: Throwable): NewerSchemaException? {
        var current: Throwable? = error
        while (current != null) {
            if (current is NewerSchemaException) return current
            NEWER.find(current.message.orEmpty())?.let { match ->
                return NewerSchemaException(match.groupValues[1].toLong(), match.groupValues[2].toLong())
            }
            current = current.cause
        }
        return null
    }

    override fun path(name: String): String = co.touchlab.sqliter.DatabaseFileContext.databasePath(name, basePath)

    override fun delete(name: String) {
        co.touchlab.sqliter.DatabaseFileContext.deleteDatabase(name, basePath)
    }

    private companion object {
        const val CIPHER_VERSION_QUERY = "SELECT sqlite3mc_version()"
        const val MAX_READER_CONNECTIONS = 4
        const val BUSY_TIMEOUT_MILLIS = 5_000
        val NEWER = Regex("""Database version (\d+) newer than config version (\d+)""")
        val registerSqliteVecOnce: Int by lazy { kira_register_sqlite_vec() }
    }
}
