package dev.kira.core.database

import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema

/** The store was written by a newer app version. Kira refuses to open it, which blocks downgrades (§5.5). */
class NewerSchemaException(val found: Long, val supported: Long) :
    Exception("store schema v$found is newer than this app supports (v$supported)")

/** Thrown by [ProbeSchema] when the store needs a migration; the opener snapshots the file first. */
internal class UpgradeNeededException(val from: Long, val to: Long) : Exception("store needs migration v$from -> v$to")

/** Thrown by [ProbeSchema] when the store file has no schema yet. */
internal class SchemaMissingException : Exception("store has no schema")

/**
 * A schema with the real version that refuses to change anything. Opening with it tells the opener, before
 * any write, whether the store is current (open succeeds), empty, older (needs a snapshot and a migration)
 * or newer (refused by the driver factory).
 */
internal class ProbeSchema(override val version: Long) : SqlSchema<QueryResult.Value<Unit>> {
    override fun create(driver: SqlDriver): QueryResult.Value<Unit> = throw SchemaMissingException()

    override fun migrate(
        driver: SqlDriver,
        oldVersion: Long,
        newVersion: Long,
        vararg callbacks: AfterVersion,
    ): QueryResult.Value<Unit> = throw UpgradeNeededException(oldVersion, newVersion)
}

/**
 * Applies [schema] to a driver that does not version itself (the JVM JDBC driver), using `PRAGMA user_version`
 * like the Android and native drivers. Create and migrate run in one transaction with the version bump, so a
 * crash leaves either the old schema or the new one.
 */
internal object SchemaVersioning {
    fun apply(driver: SqlDriver, schema: SqlSchema<QueryResult.Value<Unit>>) {
        object : TransacterImpl(driver) {}.transaction {
            val current = driver.queryString("PRAGMA user_version")?.toLongOrNull() ?: 0L
            when {
                current == 0L -> {
                    schema.create(driver)
                    driver.execute(null, "PRAGMA user_version = ${schema.version}", 0)
                }
                current < schema.version -> {
                    schema.migrate(driver, current, schema.version)
                    driver.execute(null, "PRAGMA user_version = ${schema.version}", 0)
                }
                current > schema.version -> throw NewerSchemaException(current, schema.version)
            }
        }
    }
}

/** Finds [T] in the cause chain; drivers sometimes wrap exceptions thrown from schema callbacks. */
internal inline fun <reified T : Throwable> Throwable.findCause(): T? {
    var t: Throwable? = this
    var depth = 0
    while (t != null && depth < 16) {
        if (t is T) return t
        t = t.cause
        depth++
    }
    return null
}
