package dev.kira.core.database

/**
 * A driver that must be told which transactions write, because more than one of its connections can write
 * (the desktop driver opens a connection per thread). A transaction started inside [asWriter] takes the write
 * lock when it begins (`BEGIN IMMEDIATE`). A deferred transaction that reads first cannot wait for the lock
 * when it later writes: SQLite reports `SQLITE_BUSY` at once.
 *
 * Android's driver already begins every transaction with `BEGIN IMMEDIATE`, and the iOS driver writes through a
 * single connection, so neither implements this.
 */
internal interface WriteTransactions {
    fun <T> asWriter(block: () -> T): T
}

/**
 * Marker for drivers whose `transactionWithResult` starts a `BEGIN DEFERRED` read-only snapshot without
 * acquiring the exclusive write lock (e.g., the desktop JDBC pool when outside [WriteTransactions.asWriter]).
 * Android and iOS drivers acquire the writer connection/lock for explicit transactions, so [KiraStore.readSnapshot]
 * uses concurrent WAL readers directly on those platforms.
 */
internal interface ConcurrentReadSnapshot
