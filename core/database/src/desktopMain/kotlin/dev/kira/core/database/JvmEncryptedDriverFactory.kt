package dev.kira.core.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import java.io.File
import java.util.Properties

/**
 * SQLite3MultipleCiphers in SQLCipher 4 mode through `io.github.willena:sqlite-jdbc` (architecture §5.1).
 * The cipher key, `synchronous=FULL` and the busy timeout are connection properties, so every connection the
 * driver opens (one per thread, see [KiraJdbcSqliteDriver]) is keyed and configured before first use.
 */
class JvmEncryptedDriverFactory(private val directory: File) : EncryptedDriverFactory {
    override val engine: String = "sqlite-jdbc-crypt (SQLite3MultipleCiphers, sqlcipher legacy=4)"

    override fun open(name: String, key: StoreKey, schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver {
        directory.mkdirs()
        val properties = Properties().apply {
            setProperty("cipher", "sqlcipher")
            setProperty("legacy", "4")
            setProperty("key", key.rawKeyLiteral())
            setProperty("synchronous", "NORMAL")
            setProperty("busy_timeout", BUSY_TIMEOUT_MILLIS.toString())
        }
        // No schema here: SchemaVersioning creates or migrates inside one transaction with the version bump,
        // and refuses a newer schema.
        val driver = KiraJdbcSqliteDriver("jdbc:sqlite:${File(directory, name).absolutePath}", properties)
        try {
            StoreVerifier.configureAndVerify(driver, CIPHER_VERSION_QUERY)
            SchemaVersioning.apply(driver, schema)
        } catch (t: Throwable) {
            driver.close()
            throw t
        }
        return driver
    }

    override fun path(name: String): String = File(directory, name).absolutePath

    override fun delete(name: String) {
        listOf("", "-wal", "-shm", "-journal").forEach { File(directory, name + it).delete() }
    }

    internal companion object {
        private const val CIPHER_VERSION_QUERY = "SELECT sqlite3mc_version()"

        /** How long a connection waits for a lock another connection holds before reporting `SQLITE_BUSY`. */
        const val BUSY_TIMEOUT_MILLIS = 10_000
    }
}
