package dev.kira.core.logging

const val ROTATING_LOG_ACTIVE_FILE: String = "kira-debug.0.jsonl"
const val ROTATING_LOG_ROTATED_FILE: String = "kira-debug.1.jsonl"
const val DEFAULT_ROTATING_LOG_FILE_BYTES: Long = 5L * 1024L * 1024L
const val DEFAULT_ROTATING_LOG_TOTAL_BYTES: Long = 10L * 1024L * 1024L

/**
 * Bounded two-file rotating JSONL log ring on disk (2 x 5 MB = 10 MB max by default):
 * active `kira-debug.0.jsonl` + rotated `kira-debug.1.jsonl`.
 *
 * Every I/O operation is crash-proof (wrapped in `runCatching`) so disk-full, invalid paths,
 * or OS permission errors can never crash the app.
 */
expect class RotatingLogFile(
    directory: String,
    maxFileBytes: Long = DEFAULT_ROTATING_LOG_FILE_BYTES,
) {
    fun appendLine(line: String)
    fun flush()
    fun readLinesChronological(
        maxBytes: Long = DEFAULT_ROTATING_LOG_TOTAL_BYTES,
        onChunk: (String) -> Unit,
    )
    suspend fun readLinesChronologicalSuspending(
        maxBytes: Long = DEFAULT_ROTATING_LOG_TOTAL_BYTES,
        onChunk: suspend (String) -> Unit,
    )
    fun currentBytes(): Long
    fun clear()
    fun close()
}
