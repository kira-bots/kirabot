package dev.kira.core.logging

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi

internal expect fun platformConsoleLog(level: LogLevel, tag: String, message: String)

private sealed interface LogSignal {
    data class Entry(
        val ts: Long,
        val seq: Long,
        val level: LogLevel,
        val category: LogCategory,
        val tag: String,
        val message: String,
        val traceId: String?,
        val durationMs: Long?,
        val kv: Map<String, String>,
        val error: String?,
    ) : LogSignal

    data class Flush(val ack: CompletableDeferred<Unit>) : LogSignal
}

/**
 * Lock-free asynchronous structured diagnostic logger (AT-ORCH-06 safe).
 *
 * Callers never block on regex redaction, disk I/O, or console output: log entries flow through
 * a bounded [Channel] (`capacity = 512`, `DROP_OLDEST`) to a single background writer coroutine on
 * `Dispatchers.IO.limitedParallelism(1)` that redacts ONCE, formats JSONL, appends to the 1 MB
 * in-memory [LogRingBuffer], optional 10 MB [RotatingLogFile], native console, and optional live sink.
 */
@OptIn(ExperimentalAtomicApi::class, ExperimentalCoroutinesApi::class)
object KiraLog {
    private const val CHANNEL_CAPACITY = 512
    private const val DISK_FLUSH_INTERVAL_MS = 500L

    /** Fast gate for high-volume `trace(...)` and `d(...)` spans; `i`/`w`/`e` always flow. */
    @Volatile
    var deepDebugEnabled: Boolean = false

    @Volatile
    private var ringBuffer: LogRingBuffer? = null

    @Volatile
    private var diskRing: RotatingLogFile? = null

    @Volatile
    private var sinkListener: ((String, Boolean) -> Unit)? = null

    @Volatile
    private var writerStarted: Boolean = false

    private val lifecycleLock = SimpleLock()
    private val clock: KiraClock = KiraClock.System
    private val seqCounter = AtomicLong(0L)
    private val droppedCounter = AtomicLong(0L)

    private val overflowFlushes = Channel<CompletableDeferred<Unit>>(Channel.UNLIMITED)
    private val channel = Channel<LogSignal>(
        capacity = CHANNEL_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = { dropped ->
            when (dropped) {
                is LogSignal.Entry -> droppedCounter.addAndFetch(1L)
                is LogSignal.Flush -> overflowFlushes.trySend(dropped.ack)
            }
        },
    )

    private val writerScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    }

    /** Total number of log entries dropped due to channel backpressure. */
    val droppedCount: Long
        get() = droppedCounter.load()

    fun attach(buffer: LogRingBuffer) {
        ringBuffer = buffer
    }

    fun configureDiskRing(
        directory: String,
        maxFileBytes: Long = DEFAULT_ROTATING_LOG_FILE_BYTES,
    ) {
        val next = RotatingLogFile(directory, maxFileBytes)
        val previous = lifecycleLock.withLock {
            val prev = diskRing
            diskRing = next
            prev
        }
        runCatching { previous?.close() }
    }

    fun detachDiskRing() {
        val previous = lifecycleLock.withLock {
            val prev = diskRing
            diskRing = null
            prev
        }
        runCatching { previous?.close() }
    }

    fun setSinkListener(listener: ((redactedJsonlLine: String, isError: Boolean) -> Unit)?) {
        sinkListener = listener
    }

    fun exportDiskLogsChunked(
        maxBytes: Long = DEFAULT_ROTATING_LOG_TOTAL_BYTES,
        onChunk: (String) -> Unit,
    ) {
        runCatching {
            diskRing?.readLinesChronological(maxBytes = maxBytes, onChunk = onChunk)
        }
    }

    suspend fun exportDiskLogsChunkedSuspending(
        maxBytes: Long = DEFAULT_ROTATING_LOG_TOTAL_BYTES,
        onChunk: suspend (String) -> Unit,
    ) {
        diskRing?.readLinesChronologicalSuspending(maxBytes = maxBytes, onChunk = onChunk)
    }

    fun diskLogBytes(): Long = runCatching {
        diskRing?.currentBytes() ?: 0L
    }.getOrDefault(0L)

    fun clearDiskLogs() {
        runCatching {
            diskRing?.clear()
        }
    }

    /**
     * High-volume structured trace span. Checks [deepDebugEnabled] BEFORE evaluating [kv] so disabled
     * traces perform zero map or string-builder allocations.
     */
    inline fun trace(
        category: LogCategory,
        tag: String,
        message: String,
        traceId: String? = null,
        durationMs: Long? = null,
        kv: () -> Map<String, String> = { emptyMap() },
    ) {
        if (!deepDebugEnabled) return
        enqueueTrace(category, tag, message, traceId, durationMs, kv())
    }

    @PublishedApi
    internal fun enqueueTrace(
        category: LogCategory,
        tag: String,
        message: String,
        traceId: String?,
        durationMs: Long?,
        kv: Map<String, String>,
    ) {
        enqueue(LogLevel.DEBUG, category, tag, message, traceId, durationMs, kv, error = null)
    }

    // Source-compatible shorthand signatures
    fun d(tag: String, message: String) {
        if (!deepDebugEnabled) return
        enqueue(LogLevel.DEBUG, LogCategory.SYS, tag, message, null, null, emptyMap(), null)
    }

    fun i(tag: String, message: String) {
        enqueue(LogLevel.INFO, LogCategory.SYS, tag, message, null, null, emptyMap(), null)
    }

    fun w(tag: String, message: String) {
        enqueue(LogLevel.WARN, LogCategory.SYS, tag, message, null, null, emptyMap(), null)
    }

    fun e(tag: String, message: String, error: Throwable? = null) {
        enqueue(LogLevel.ERROR, LogCategory.SYS, tag, message, null, null, emptyMap(), formatError(error))
    }

    // Structured category-aware overloads
    fun i(
        category: LogCategory,
        tag: String,
        message: String,
        traceId: String? = null,
        durationMs: Long? = null,
        kv: Map<String, String> = emptyMap(),
    ) {
        enqueue(LogLevel.INFO, category, tag, message, traceId, durationMs, kv, null)
    }

    fun w(
        category: LogCategory,
        tag: String,
        message: String,
        traceId: String? = null,
        durationMs: Long? = null,
        kv: Map<String, String> = emptyMap(),
    ) {
        enqueue(LogLevel.WARN, category, tag, message, traceId, durationMs, kv, null)
    }

    fun e(
        category: LogCategory,
        tag: String,
        message: String,
        error: Throwable? = null,
        traceId: String? = null,
        durationMs: Long? = null,
        kv: Map<String, String> = emptyMap(),
    ) {
        enqueue(LogLevel.ERROR, category, tag, message, traceId, durationMs, kv, formatError(error))
    }

    /**
     * Drains all previously enqueued log entries through the background writer and flushes the
     * disk ring. Safe to call both in production and inside `kotlinx.coroutines.test.runTest`.
     */
    suspend fun flush(timeoutMs: Long = 2_000L) {
        if (!writerStarted) {
            withContext(Dispatchers.IO) {
                runCatching { diskRing?.flush() }
            }
            return
        }
        val ack = CompletableDeferred<Unit>()
        if (!channel.trySend(LogSignal.Flush(ack)).isSuccess) {
            return
        }
        // Switch off any TestDispatcher virtual clock so real IO writer completes cleanly in runTest.
        withContext(Dispatchers.Default) {
            withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
                ack.await()
            }
        }
    }

    private fun enqueue(
        level: LogLevel,
        category: LogCategory,
        tag: String,
        message: String,
        traceId: String?,
        durationMs: Long?,
        kv: Map<String, String>,
        error: String?,
    ) {
        if (!writerStarted) {
            ensureWriterStarted()
        }
        val seq = seqCounter.addAndFetch(1L)
        val entry = LogSignal.Entry(
            ts = clock.nowMillis(),
            seq = seq,
            level = level,
            category = category,
            tag = tag,
            message = message,
            traceId = traceId,
            durationMs = durationMs,
            kv = kv,
            error = error,
        )
        val result = channel.trySend(entry)
        if (!result.isSuccess) {
            droppedCounter.addAndFetch(1L)
        }
    }

    private fun ensureWriterStarted() {
        lifecycleLock.withLock {
            if (writerStarted) return@withLock
            writerStarted = true
            writerScope.launch { writerLoop() }
        }
    }

    private suspend fun writerLoop() {
        var dirtyDisk = false
        var lastFlushMs = clock.nowMillis()
        try {
            while (true) {
                val signal: LogSignal? = if (dirtyDisk) {
                    val elapsed = clock.nowMillis() - lastFlushMs
                    val remaining = (DISK_FLUSH_INTERVAL_MS - elapsed).coerceAtLeast(1L)
                    withTimeoutOrNull(remaining) { channel.receive() }
                } else {
                    channel.receive()
                }

                if (signal == null) {
                    runCatching { diskRing?.flush() }
                    dirtyDisk = false
                    lastFlushMs = clock.nowMillis()
                    drainOverflowFlushes()
                    continue
                }

                when (signal) {
                    is LogSignal.Entry -> {
                        processEntry(signal)
                        val disk = diskRing
                        if (disk != null) {
                            val now = clock.nowMillis()
                            if (
                                signal.level == LogLevel.WARN ||
                                signal.level == LogLevel.ERROR ||
                                (now - lastFlushMs) >= DISK_FLUSH_INTERVAL_MS
                            ) {
                                runCatching { disk.flush() }
                                dirtyDisk = false
                                lastFlushMs = now
                            } else {
                                dirtyDisk = true
                            }
                        }
                    }
                    is LogSignal.Flush -> {
                        runCatching { diskRing?.flush() }
                        dirtyDisk = false
                        lastFlushMs = clock.nowMillis()
                        signal.ack.complete(Unit)
                        drainOverflowFlushes()
                    }
                }

                if (channel.isEmpty) {
                    drainOverflowFlushes()
                }
            }
        } finally {
            lifecycleLock.withLock {
                writerStarted = false
            }
        }
    }

    private fun drainOverflowFlushes() {
        var flushed = false
        while (true) {
            val ack = overflowFlushes.tryReceive().getOrNull() ?: break
            if (!flushed) {
                runCatching { diskRing?.flush() }
                flushed = true
            }
            ack.complete(Unit)
        }
    }

    private fun processEntry(entry: LogSignal.Entry) {
        runCatching {
            // Single redaction pass across tag, msg, tid, err, and kv values.
            val safeTag = LogRedactor.redact(entry.tag).take(JsonlLogFormatter.MAX_TAG_CHARS)
            val safeMsg = LogRedactor.redact(entry.message)
            val safeTid = entry.traceId?.let { LogRedactor.redact(it) }
            val safeErr = entry.error?.let { LogRedactor.redact(it) }
            val safeKv = redactKv(entry.kv)

            val jsonl = JsonlLogFormatter.formatLine(
                ts = entry.ts,
                seq = entry.seq,
                level = entry.level,
                category = entry.category,
                tag = safeTag,
                message = safeMsg,
                traceId = safeTid,
                durationMs = entry.durationMs,
                kv = safeKv,
                error = safeErr,
            )

            val displayMsg = buildDisplayMessage(safeMsg, safeTid, entry.durationMs, safeKv, safeErr)

            runCatching {
                ringBuffer?.appendPreRedacted(entry.ts, entry.level, safeTag, displayMsg)
            }
            runCatching {
                diskRing?.appendLine(jsonl)
            }
            runCatching {
                platformConsoleLog(entry.level, safeTag, displayMsg)
            }
            runCatching {
                sinkListener?.invoke(jsonl, entry.level == LogLevel.ERROR)
            }
        }
    }

    private fun redactKv(kv: Map<String, String>): Map<String, String> {
        if (kv.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>(minOf(kv.size, JsonlLogFormatter.MAX_KV_PAIRS))
        for ((k, v) in kv) {
            if (out.size >= JsonlLogFormatter.MAX_KV_PAIRS) break
            val safeKey = LogRedactor.redact(k).take(JsonlLogFormatter.MAX_KV_KEY_CHARS)
            if (safeKey.isEmpty()) continue
            val safeVal = if (LogRedactor.isSensitiveKey(safeKey)) {
                "[REDACTED]"
            } else {
                LogRedactor.redact(v)
            }
            out[safeKey] = safeVal
        }
        return out
    }

    private fun buildDisplayMessage(
        safeMsg: String,
        safeTid: String?,
        durationMs: Long?,
        safeKv: Map<String, String>,
        safeErr: String?,
    ): String {
        if (safeTid == null && durationMs == null && safeKv.isEmpty()) {
            return if (safeErr != null) "$safeMsg ($safeErr)" else safeMsg
        }
        return buildString(safeMsg.length + 64) {
            append(safeMsg)
            if (safeTid != null) {
                append(" tid=")
                append(safeTid)
            }
            if (durationMs != null) {
                append(" durMs=")
                append(durationMs)
            }
            if (safeKv.isNotEmpty()) {
                for ((k, v) in safeKv) {
                    append(' ')
                    append(k)
                    append('=')
                    append(v.take(64))
                }
            }
            if (safeErr != null) {
                append(" (")
                append(safeErr)
                append(')')
            }
        }
    }

    private fun formatError(error: Throwable?): String? = error?.let {
        val name = it::class.simpleName ?: "Throwable"
        val msg = it.message.orEmpty()
        if (msg.isEmpty()) name else "$name: $msg"
    }
}
