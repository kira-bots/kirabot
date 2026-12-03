package dev.kira.core.database

/** Minimal file operations for snapshots. Paths are absolute. */
internal expect object StoreFiles {
    fun exists(path: String): Boolean

    /** Copies [from] to [to], replacing [to]. */
    fun copy(from: String, to: String)

    fun delete(path: String)

    /** File names (not paths) in [directory]; empty when it does not exist. */
    fun list(directory: String): List<String>

    /** Writes [text] to [path] atomically: a reader sees the old file or the whole new one, never part of it. */
    fun writeText(path: String, text: String)

    /** The text in [path], or null when it does not exist. */
    fun readText(path: String): String?
}

/**
 * Pre-migration snapshots (architecture §5.5). A snapshot is a copy of the closed store file and its WAL,
 * kept until the next successful start, and restored when a migration fails.
 */
internal class SnapshotManager(private val storePath: String) {
    private val cut = maxOf(storePath.lastIndexOf('/'), storePath.lastIndexOf('\\'))
    private val directory = storePath.substring(0, cut)
    private val separator = storePath[cut]
    private val baseName = storePath.substring(cut + 1)
    private val prefix = "$baseName.snapshot-"

    /** Copies the store (which must be closed) and returns the snapshot label. */
    fun take(label: String): String {
        val target = "$directory$separator$prefix$label"
        StoreFiles.copy(storePath, target)
        val wal = "$storePath-wal"
        if (StoreFiles.exists(wal)) StoreFiles.copy(wal, "$target-wal") else StoreFiles.delete("$target-wal")
        return label
    }

    /**
     * Names the snapshot a restore is about to put back. It is written before the live store is touched, so a
     * process that dies mid-restore leaves a record that the next start uses to finish it (#98).
     */
    private val pendingRestore = "$storePath.restore-pending"

    /** Replaces the store (which must be closed) with snapshot [label]. */
    fun restore(label: String) {
        beginRestore(label)
        completeRestore(label)
    }

    /** Records that the store is about to be replaced with snapshot [label]. */
    internal fun beginRestore(label: String) {
        check(StoreFiles.exists(snapshotPath(label))) { "snapshot $label is missing" }
        StoreFiles.writeText(pendingRestore, label)
    }

    /**
     * Finishes a restore an earlier process began but did not complete, before anything opens the store. Without
     * it, a store deleted mid-restore would be opened as a new, empty one and the snapshot then deleted (#98).
     * Returns the snapshot's label, or null when no restore was pending.
     */
    fun finishInterruptedRestore(): String? {
        val label = StoreFiles.readText(pendingRestore)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        completeRestore(label)
        return label
    }

    private fun completeRestore(label: String) {
        val source = snapshotPath(label)
        // Never continue without the snapshot: opening would create an empty store in place of the user's data.
        check(StoreFiles.exists(source)) { "an interrupted restore's snapshot $label is missing" }
        listOf("", "-wal", "-shm", "-journal").forEach { StoreFiles.delete(storePath + it) }
        StoreFiles.copy(source, storePath)
        if (StoreFiles.exists("$source-wal")) StoreFiles.copy("$source-wal", "$storePath-wal")
        StoreFiles.delete(pendingRestore)
    }

    private fun snapshotPath(label: String) = "$directory$separator$prefix$label"

    fun labels(): List<String> = StoreFiles.list(directory)
        .filter { it.startsWith(prefix) && !it.endsWith("-wal") }
        .map { it.removePrefix(prefix) }
        .sorted()

    /** Deletes every snapshot except [keep]. */
    fun deleteAllExcept(keep: String?) {
        labels().filter { it != keep }.forEach { label ->
            StoreFiles.delete("$directory$separator$prefix$label")
            StoreFiles.delete("$directory$separator$prefix$label-wal")
        }
    }
}
