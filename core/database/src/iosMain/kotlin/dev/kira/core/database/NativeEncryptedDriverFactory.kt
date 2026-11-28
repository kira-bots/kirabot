package dev.kira.core.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import app.cash.sqldelight.driver.native.wrapConnection
import co.touchlab.sqliter.DatabaseConfiguration
import co.touchlab.sqliter.stringForQuery

/**
 * SQLDelight's native driver over SQLiter, linked against SQLite3MultipleCiphers (embedded by the
 * `sqlite3mc` cinterop) in SQLCipher 4 mode, the same configuration as the JVM driver. If the cipher were
 * ever missing from the link, `sqlite3mc_version()` would fail and the store would refuse to open.
 */
class NativeEncryptedDriverFactory(private val basePath: String? = null) : EncryptedDriverFactory {
    override val engine: String = "SQLiter + SQLite3MultipleCiphers (sqlcipher legacy=4)"

    override fun open(name: String, key: StoreKey, schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver {
        val configuration = DatabaseConfiguration(
            name = name,
            version = schema.version.toInt(),
            create = { connection -> wrapConnection(connection) { schema.create(it) } },
            // SQLiter calls upgrade for any version difference, including a newer file: refuse that.
            upgrade = { connection, old, new ->
                if (old > new) throw NewerSchemaException(old.toLong(), new.toLong())
                wrapConnection(connection) { schema.migrate(it, old.toLong(), new.toLong()) }
            },
            extendedConfig = DatabaseConfiguration.Extended(basePath = basePath),
            encryptionConfig = DatabaseConfiguration.Encryption(key = key.rawKeyLiteral()),
            // Runs before SQLiter sends the key, so the cipher scheme is fixed first on every connection.
            lifecycleConfig = DatabaseConfiguration.Lifecycle(
                onCreateConnection = { connection ->
                    connection.stringForQuery("PRAGMA cipher = 'sqlcipher'")
                    connection.stringForQuery("PRAGMA legacy = 4")
                },
            ),
        )
        val driver = NativeSqliteDriver(configuration)
        try {
            StoreVerifier.configureAndVerify(driver, CIPHER_VERSION_QUERY)
        } catch (t: Throwable) {
            driver.close()
            throw t
        }
        return driver
    }

    override fun path(name: String): String = co.touchlab.sqliter.DatabaseFileContext.databasePath(name, basePath)

    override fun delete(name: String) {
        co.touchlab.sqliter.DatabaseFileContext.deleteDatabase(name, basePath)
    }

    private companion object {
        const val CIPHER_VERSION_QUERY = "SELECT sqlite3mc_version()"
    }
}
