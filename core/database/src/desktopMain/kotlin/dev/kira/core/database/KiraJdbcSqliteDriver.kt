package dev.kira.core.database

import app.cash.sqldelight.Query
import app.cash.sqldelight.driver.jdbc.ConnectionManager
import app.cash.sqldelight.driver.jdbc.JdbcDriver
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicInteger

/**
 * The desktop store driver. Like SQLDelight's `JdbcSqliteDriver` for a file database, a thread holds one
 * connection for one statement or one transaction. Four things differ, and each one fixed a problem the stock
 * driver had:
 *
 * - A write transaction ([asWriter]) begins with `BEGIN IMMEDIATE`. The stock driver begins every transaction
 *   deferred. A deferred transaction that has already read cannot wait for the write lock: SQLite does not
 *   call the busy handler then and reports `SQLITE_BUSY` at once if another connection holds the lock. This
 *   failed a seeding write on CI. `BEGIN IMMEDIATE` takes the lock first, so it waits up to the busy timeout.
 * - Every connection gets the store's settings from [properties] (the cipher key, `synchronous=FULL` and the
 *   busy timeout). Before, `synchronous=FULL` was a pragma run on the first connection only.
 * - A finished connection goes back to a small pool instead of being closed. Opening one keys it and parses
 *   the whole schema, and closing the last one checkpoints the WAL with an fsync. With a connection per
 *   statement, one tool step (two journal writes, each followed by the app re-reading its state) spent about
 *   45 ms on CI opening and closing connections (AT-ORCH-06). A connection whose COMMIT or ROLLBACK failed may
 *   still be inside its transaction, so it is closed, never pooled.
 * - [close] closes. The stock driver's close did nothing, so a store kept working after it was closed, for
 *   example after the app locked. Now a closed driver closes its pooled connections, refuses new ones and
 *   forgets the key. Transactions already running finish on the connection they hold, which is then closed.
 *   Closing the last connection checkpoints the WAL, so a closed store's files are complete for a snapshot.
 */
internal class KiraJdbcSqliteDriver(
    private val url: String,
    private val properties: Properties,
) : JdbcDriver(), WriteTransactions, ConcurrentReadSnapshot {
    private val transactions = ThreadLocal<ConnectionManager.Transaction>()
    private val connections = ThreadLocal<Connection>()
    private val writing = ThreadLocal<Boolean>()
    private val listeners = linkedMapOf<String, MutableSet<Query.Listener>>()
    private val idle = ConcurrentLinkedDeque<Connection>()
    private val opened = AtomicInteger()
    private val stateLock = Any()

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
        val propsCopy: Properties? = synchronized(stateLock) {
            if (closed) throw IllegalStateException(CLOSED)
            val pooled = idle.pollFirst()
            if (pooled != null) {
                connections.set(pooled)
                return pooled
            }
            Properties().apply { putAll(properties) }
        }
        val connection = DriverManager.getConnection(url, propsCopy).also { conn ->
            opened.incrementAndGet()
            runCatching { conn.createStatement().use { it.execute("PRAGMA wal_autocheckpoint=4000") } }
        }
        if (closed) {
            runCatching { connection.close() }
            throw IllegalStateException(CLOSED)
        }
        connections.set(connection)
        return connection
    }

    override fun closeConnection(connection: Connection) {
        check(connections.get() === connection) { "Connections must be closed on the thread that opened them" }
        if (transaction == null) {
            connections.remove()
            release(connection)
        }
    }

    private fun release(connection: Connection) {
        if (closed || idle.size >= MAX_IDLE) {
            connection.close()
            return
        }
        idle.offerFirst(connection)
        // close() may have drained the pool between the check above and the offer.
        if (closed) drainIdle()
    }

    private fun drainIdle() {
        while (true) {
            val connection = idle.pollFirst() ?: return
            runCatching { connection.close() }
        }
    }

    override fun Connection.beginTransaction() {
        val sql = if (writing.get() == true) "BEGIN IMMEDIATE" else "BEGIN DEFERRED"
        prepareStatement(sql).use { it.execute() }
    }

    override fun Connection.endTransaction() = finish("COMMIT")

    override fun Connection.rollbackTransaction() = finish("ROLLBACK")

    /**
     * Ends the thread's transaction. If that fails the connection may still be inside it, and SQLDelight does
     * not clear the thread's transaction when ending it throws, so both are dropped here and the connection is
     * closed rather than reused.
     */
    private fun Connection.finish(sql: String) {
        try {
            prepareStatement(sql).use { it.execute() }
        } catch (t: Throwable) {
            if (sql == "COMMIT") runCatching { prepareStatement("ROLLBACK").use { it.execute() } }
            transactions.remove()
            if (connections.get() === this) connections.remove()
            runCatching { this@finish.close() }
            throw t
        }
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
        synchronized(stateLock) {
            closed = true
            properties.clear()
        }
        drainIdle()
    }

    /** Connections opened so far, for tests. */
    internal val openedConnections: Int get() = opened.get()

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

        /** Idle connections kept open; more are closed when they finish. */
        const val MAX_IDLE = 4
    }
}
