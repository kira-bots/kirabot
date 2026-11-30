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
