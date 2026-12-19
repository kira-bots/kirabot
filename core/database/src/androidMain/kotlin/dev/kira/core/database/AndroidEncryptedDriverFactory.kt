package dev.kira.core.database

import android.content.Context
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/** SQLCipher 4 through `net.zetetic:sqlcipher-android` (architecture §5.1). */
class AndroidEncryptedDriverFactory(private val context: Context) : EncryptedDriverFactory {
    override val engine: String = "sqlcipher-android"

    override fun open(name: String, key: StoreKey, schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver {
        loadNativeLibrary
        // sqlite3_key treats a 67-byte "x'<hex>'" value as a raw key, so no KDF runs on open.
        val password = key.rawKeyLiteral().encodeToByteArray()
        val factory = SupportOpenHelperFactory(password, null, true)
        val callback = object : AndroidSqliteDriver.Callback(schema) {
            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                throw NewerSchemaException(oldVersion.toLong(), newVersion.toLong())
            }
        }
        val driver = try {
            AndroidSqliteDriver(schema, context, name, factory, callback)
        } catch (error: Throwable) {
            password.fill(0)
            throw error
        }
        // SQLCipher shares the password array with its WAL connection pool. Readers may open
        // additional keyed connections after verification, including during a concurrent write.
        val keyedDriver = object : SqlDriver by driver {
            override fun close() {
                try {
                    driver.close()
                } finally {
                    password.fill(0)
                }
            }
        }
        try {
            StoreVerifier.configureAndVerify(keyedDriver, CIPHER_VERSION_QUERY)
        } catch (t: Throwable) {
            runCatching(keyedDriver::close).onFailure(t::addSuppressed)
            throw t
        }
        return keyedDriver
    }

    override fun path(name: String): String = context.getDatabasePath(name).absolutePath

    override fun delete(name: String) {
        context.deleteDatabase(name)
    }

    private companion object {
        const val CIPHER_VERSION_QUERY = "PRAGMA cipher_version"
        val loadNativeLibrary: Unit by lazy {
            System.loadLibrary("sqlcipher")
            AndroidSqliteVecLoader.tryRegister()
            Unit
        }
    }
}
