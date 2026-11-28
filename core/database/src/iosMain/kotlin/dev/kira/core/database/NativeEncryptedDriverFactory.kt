package dev.kira.core.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import app.cash.sqldelight.driver.native.wrapConnection
import co.touchlab.sqliter.DatabaseConfiguration

/**
 * SQLDelight's native driver over SQLiter. Encryption needs SQLCipher (or SQLite3MC) linked in place of
 * the system SQLite. Until that link exists the cipher check fails and the store refuses to open, which
 * is the intended fail-closed behavior (T-R1-DATA-01 spike, architecture §5.1).
 */
class NativeEncryptedDriverFactory(private val basePath: String? = null) : EncryptedDriverFactory {
    override val engine: String = "SQLiter"

    override fun open(name: String, key: StoreKey, schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver {
        val configuration = DatabaseConfiguration(
            name = name,
            version = schema.version.toInt(),
            create = { connection -> wrapConnection(connection) { schema.create(it) } },
            upgrade = { connection, old, new ->
                wrapConnection(connection) { schema.migrate(it, old.toLong(), new.toLong()) }
            },
            extendedConfig = DatabaseConfiguration.Extended(basePath = basePath),
            encryptionConfig = DatabaseConfiguration.Encryption(key = key.rawKeyLiteral()),
        )
        val driver = NativeSqliteDriver(configuration)
        try {
            StoreVerifier.configureAndVerify(driver, "PRAGMA cipher_version")
        } catch (t: Throwable) {
            driver.close()
            throw t
        }
        return driver
    }

    override fun delete(name: String) {
        co.touchlab.sqliter.DatabaseFileContext.deleteDatabase(name, basePath)
    }
}
