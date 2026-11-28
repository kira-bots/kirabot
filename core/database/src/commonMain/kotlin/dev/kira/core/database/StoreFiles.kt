package dev.kira.core.database

/** Minimal file operations for snapshots. Paths are absolute. */
internal expect object StoreFiles {
    fun exists(path: String): Boolean

    /** Copies [from] to [to], replacing [to]. */
    fun copy(from: String, to: String)

    fun delete(path: String)

    /** File names (not paths) in [directory]; empty when it does not exist. */
    fun list(directory: String): List<String>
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

    /** Replaces the store (which must be closed) with snapshot [label]. */
    fun restore(label: String) {
        val source = "$directory$separator$prefix$label"
        check(StoreFiles.exists(source)) { "snapshot $label is missing" }
        listOf("", "-wal", "-shm", "-journal").forEach { StoreFiles.delete(storePath + it) }
        StoreFiles.copy(source, storePath)
        if (StoreFiles.exists("$source-wal")) StoreFiles.copy("$source-wal", "$storePath-wal")
    }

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
