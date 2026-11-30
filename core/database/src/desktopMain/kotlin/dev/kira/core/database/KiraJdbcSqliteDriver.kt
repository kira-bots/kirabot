package dev.kira.core.database

import app.cash.sqldelight.Query
import app.cash.sqldelight.driver.jdbc.ConnectionManager
import app.cash.sqldelight.driver.jdbc.JdbcDriver
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties

/**
 * The desktop store driver. Like SQLDelight's `JdbcSqliteDriver` for a file database, each thread gets its own
 * connection for one statement or one transaction, and the connection is closed afterwards. Three things
 * differ, and each one fixed a problem the stock driver had:
 *
 * - A write transaction ([asWriter]) begins with `BEGIN IMMEDIATE`. The stock driver begins every transaction
 *   deferred. A deferred transaction that has already read cannot wait for the write lock: SQLite does not
 *   call the busy handler then and reports `SQLITE_BUSY` at once if another connection holds the lock. This
 *   failed a seeding write on CI. `BEGIN IMMEDIATE` takes the lock first, so it waits up to the busy timeout.
 * - Every connection gets the store's settings from [properties] (the cipher key, `synchronous=FULL` and the
 *   busy timeout). Before, `synchronous=FULL` was a pragma run on the first connection only.
 * - [close] closes. The stock driver's close did nothing, so a store kept working after it was closed, for
 *   example after the app locked. Now a closed driver refuses new connections and forgets the key.
 *   Transactions already running finish on the connection they hold.
 */
internal class KiraJdbcSqliteDriver(
    private val url: String,
    private val properties: Properties,
) : JdbcDriver(), WriteTransactions {
    private val transactions = ThreadLocal<ConnectionManager.Transaction>()
    private val connections = ThreadLocal<Connection>()
    private val writing = ThreadLocal<Boolean>()
    private val listeners = linkedMapOf<String, MutableSet<Query.Listener>>()

    @Volatile private var closed = false

    override var transaction: ConnectionManager.Transaction?
        get() = transactions.get()
        set(value) {
            val current = transactions.get()
            transactions.set(value)
            if (value == null && current != null) closeConnection(current.connection)
        }

    override fun getConnection(): Connection {
        connections.get()?.let { return it }
        if (closed) throw IllegalStateException(CLOSED)
        return DriverManager.getConnection(url, properties).also { connections.set(it) }
    }

    override fun closeConnection(connection: Connection) {
        check(connections.get() === connection) { "Connections must be closed on the thread that opened them" }
        if (transaction == null) {
            connections.remove()
            connection.close()
        }
    }

    override fun Connection.beginTransaction() {
        val sql = if (writing.get() == true) "BEGIN IMMEDIATE" else "BEGIN DEFERRED"
        prepareStatement(sql).use { it.execute() }
    }

    override fun Connection.endTransaction() {
        prepareStatement("COMMIT").use { it.execute() }
    }

    override fun Connection.rollbackTransaction() {
        prepareStatement("ROLLBACK").use { it.execute() }
    }

    override fun <T> asWriter(block: () -> T): T {
        val outer = writing.get()
        writing.set(true)
        try {
            return block()
        } finally {
            if (outer == null) writing.remove() else writing.set(outer)
        }
    }

    override fun close() {
        closed = true
        properties.clear()
    }

    override fun addListener(vararg queryKeys: String, listener: Query.Listener) {
        synchronized(listeners) { queryKeys.forEach { listeners.getOrPut(it) { linkedSetOf() }.add(listener) } }
    }

    override fun removeListener(vararg queryKeys: String, listener: Query.Listener) {
        synchronized(listeners) { queryKeys.forEach { listeners[it]?.remove(listener) } }
    }

    override fun notifyListeners(vararg queryKeys: String) {
        val notify = linkedSetOf<Query.Listener>()
        synchronized(listeners) { queryKeys.forEach { listeners[it]?.let(notify::addAll) } }
        notify.forEach(Query.Listener::queryResultsChanged)
    }

    companion object {
        const val CLOSED = "the store is closed"
    }
}
