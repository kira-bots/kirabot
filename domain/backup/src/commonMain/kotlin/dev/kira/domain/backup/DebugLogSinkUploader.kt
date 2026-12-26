package dev.kira.domain.backup

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock
import dev.kira.core.common.UlidFactory
import dev.kira.core.logging.KiraLog
import dev.kira.core.logging.LogRedactor
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStore
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

data class DebugSinkConfig(
    val enabled: Boolean,
    val url: String,
    val deviceId: String,
    val appVersion: String,
    val platform: String,
)

data class DebugSinkStatus(
    val enabled: Boolean = false,
    val endpointHost: String? = null,
    val sentLines: Long = 0L,
    val droppedLines: Long = 0L,
    val queuedLines: Int = 0,
    val lastFlushAtMs: Long? = null,
    val lastError: String? = null,
    val uploading: Boolean = false,
)

/**
 * Real-time batched NDJSON log uploader for developer-configured VPS debug sinks.
 *
 * - Strictly routes all requests through [EgressBroker.client] under [EgressPurpose.DEBUG_SINK].
 * - Reads bearer token lazily from [SecretStore] under `"debug/sink-token"` and zeroes key bytes after use.
 * - Enforces a fail-closed per-line [LogRedactor.containsSensitivePattern] check before transmission.
 * - NEVER calls [KiraLog] on its own errors (records redacted error into [status] only, preventing recursion).
 */
class DebugLogSinkUploader(
    private val broker: EgressBroker,
    private val secretStore: SecretStore,
    private val scope: CoroutineScope,
    initialConfig: DebugSinkConfig = DebugSinkConfig(
        enabled = false,
        url = "",
        deviceId = "",
        appVersion = "",
        platform = "",
    ),
    private val clock: KiraClock = KiraClock.System,
    private val sessionId: String = UlidFactory(nowMillis = clock::nowMillis).next(),
    private val streamDiskRing: suspend (suspend (String) -> Unit) -> Unit = { onChunk ->
        KiraLog.exportDiskLogsChunkedSuspending(onChunk = onChunk)
    },
    private val flushLogger: suspend () -> Unit = { KiraLog.flush() },
    private val spkiPinProvider: ((Origin) -> String?)? = null,
) {
    private data class QueuedLine(val line: String, val utf8Bytes: Int)

    private sealed interface PostResult {
        data object Success : PostResult
        data class Failure(val error: KiraError, val retryable: Boolean) : PostResult
    }

    private val lock = SimpleLock()
    private val uploadMutex = Mutex()
    private val queue = ArrayDeque<QueuedLine>()
    private var queuedBytes: Int = 0

    private var config: DebugSinkConfig = initialConfig
    private var sentLinesTotal: Long = 0L
    private var droppedLinesTotal: Long = 0L
    private var consecutiveFailures: Int = 0
    private var backoffUntilMs: Long = 0L
    private var workerJob: Job? = null

    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)
    private val immediateFlushSignal = Channel<Unit>(Channel.CONFLATED)

    private val _status = MutableStateFlow(
        DebugSinkStatus(
            enabled = initialConfig.enabled,
            endpointHost = parseHost(initialConfig.url),
        ),
    )
    val status: StateFlow<DebugSinkStatus> = _status.asStateFlow()

    init {
        if (initialConfig.enabled) {
            ensureWorkerStartedLocked()
        }
    }

    fun updateConfig(newConfig: DebugSinkConfig) {
        val host = parseHost(newConfig.url)
        lock.withLock {
            val wasEnabled = config.enabled
            config = newConfig
            consecutiveFailures = 0
            backoffUntilMs = 0L
            if (!newConfig.enabled) {
                queue.clear()
                queuedBytes = 0
                workerJob?.cancel()
                workerJob = null
            } else if (!wasEnabled || workerJob?.isActive != true) {
                ensureWorkerStartedLocked()
            }
            _status.update {
                it.copy(
                    enabled = newConfig.enabled,
                    endpointHost = host,
                    queuedLines = queue.size,
                    lastError = if (!newConfig.enabled) null else it.lastError,
                )
            }
        }
        if (newConfig.enabled) {
            wakeSignal.trySend(Unit)
        }
    }

    /**
     * Enqueues a single redacted JSONL line for batched upload. Compatible directly with
     * `KiraLog.setSinkListener(uploader::enqueue)`.
     */
    fun enqueue(redactedJsonlLine: String, isError: Boolean = false) {
        val clean = redactedJsonlLine.trimEnd('\n', '\r')
        if (clean.isEmpty()) return

        var shouldWake = false
        var shouldFlushNow = false
        lock.withLock {
            if (!config.enabled || config.url.isBlank()) return@withLock
            if (LogRedactor.containsSensitivePattern(clean)) {
                droppedLinesTotal++
                publishCountersLocked()
                return@withLock
            }
            val normalized = if ('\n' in clean || '\r' in clean) {
                clean.replace('\n', ' ').replace('\r', ' ')
            } else {
                clean
            }
            val lineBytes = normalized.encodeToByteArray().size + 1
            if (lineBytes > MAX_QUEUE_BYTES) {
                droppedLinesTotal++
                publishCountersLocked()
                return@withLock
            }

            while (queue.isNotEmpty() && (queue.size >= MAX_QUEUE_LINES || queuedBytes + lineBytes > MAX_QUEUE_BYTES)) {
                val dropped = queue.removeFirst()
                queuedBytes -= dropped.utf8Bytes
                droppedLinesTotal++
            }
            val wasEmpty = queue.isEmpty()
            queue.addLast(QueuedLine(normalized, lineBytes))
            queuedBytes += lineBytes
            shouldWake = wasEmpty
            shouldFlushNow = isError || queue.size >= IMMEDIATE_FLUSH_LINES || queuedBytes >= IMMEDIATE_FLUSH_BYTES
            publishCountersLocked()
        }

        if (shouldWake || shouldFlushNow) {
            wakeSignal.trySend(Unit)
        }
        if (shouldFlushNow) {
            immediateFlushSignal.trySend(Unit)
        }
    }

    /** Drains queued log lines immediately (for example on app backgrounding or manual tap). */
    suspend fun flushNow(): Outcome<Int> {
        runCatching { flushLogger() }.onFailure { if (it is CancellationException) throw it }
        lock.withLock { backoffUntilMs = 0L }
        return drainQueuedBatches(honorBackoff = false)
    }

    /**
     * Streams the full rotated disk ring (`.1` then `.0`) in `<= 256 KB` NDJSON chunks, running the
     * fail-closed redaction gate per line before every POST.
     */
    suspend fun uploadFullRingNow(): Outcome<Long> = uploadMutex.withLock {
        val cfg = lock.withLock { config }
        if (!cfg.enabled) {
            return Outcome.Failure(KiraError.InvalidRequest("debug log sink is disabled"))
        }
        val origin = Origin.parse(cfg.url)
            ?: return recordConfigFailure("invalid debug sink url")

        runCatching { flushLogger() }.onFailure { if (it is CancellationException) throw it }
        _status.update { it.copy(uploading = true) }

        var totalSent = 0L
        var batchLines = ArrayList<String>(128)
        var batchBytes = 0
        var carry = ""
        var failure: KiraError? = null

        suspend fun sendCurrentBatch(): Boolean {
            if (batchLines.isEmpty()) return true
            val toSend = batchLines
            batchLines = ArrayList(128)
            batchBytes = 0
            return when (val result = postNdjsonBatch(cfg, origin, toSend)) {
                is PostResult.Success -> {
                    totalSent += toSend.size.toLong()
                    lock.withLock {
                        sentLinesTotal += toSend.size.toLong()
                        consecutiveFailures = 0
                        backoffUntilMs = 0L
                        _status.update {
                            it.copy(
                                sentLines = sentLinesTotal,
                                droppedLines = droppedLinesTotal,
                                lastFlushAtMs = clock.nowMillis(),
                                lastError = null,
                            )
                        }
                    }
                    true
                }
                is PostResult.Failure -> {
                    recordUploadFailure(result.error)
                    failure = result.error
                    false
                }
            }
        }

        suspend fun processLine(rawLine: String): Boolean {
            val clean = rawLine.trimEnd('\r')
            if (clean.isEmpty()) return true
            if (LogRedactor.containsSensitivePattern(clean)) {
                lock.withLock {
                    droppedLinesTotal++
                    publishCountersLocked()
                }
                return true
            }
            val lineBytes = clean.encodeToByteArray().size + 1
            if (lineBytes > FULL_RING_CHUNK_BYTES) {
                lock.withLock {
                    droppedLinesTotal++
                    publishCountersLocked()
                }
                return true
            }
            if (batchLines.isNotEmpty() && batchBytes + lineBytes > FULL_RING_CHUNK_BYTES) {
                if (!sendCurrentBatch()) return false
            }
            batchLines += clean
            batchBytes += lineBytes
            return true
        }

        try {
            streamDiskRing { chunk ->
                if (failure != null) return@streamDiskRing
                val combined = if (carry.isEmpty()) chunk else carry + chunk
                var start = 0
                while (start < combined.length) {
                    val nl = combined.indexOf('\n', start)
                    if (nl < 0) break
                    val line = combined.substring(start, nl)
                    start = nl + 1
                    if (!processLine(line)) {
                        carry = ""
                        return@streamDiskRing
                    }
                }
                carry = if (start < combined.length) combined.substring(start) else ""
            }
            if (failure == null && carry.isNotEmpty()) {
                processLine(carry)
            }
            if (failure == null) {
                sendCurrentBatch()
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            val err = KiraError.Network(safeErrorMessage(t))
            recordUploadFailure(err)
            failure = err
        } finally {
            _status.update { it.copy(uploading = false) }
        }

        val err = failure
        return if (err != null) Outcome.Failure(err) else Outcome.Success(totalSent)
    }

    fun close() {
        lock.withLock {
            workerJob?.cancel()
            workerJob = null
        }
    }

    private fun ensureWorkerStartedLocked() {
        if (workerJob?.isActive == true) return
        workerJob = scope.launch { workerLoop() }
    }

    private suspend fun workerLoop() {
        while (scope.isActive) {
            val state = lock.withLock {
                Triple(config.enabled, queue.size, queuedBytes)
            }
            if (!state.first) return
            if (state.second == 0) {
                wakeSignal.receive()
                continue
            }

            val backoffWait = lock.withLock { (backoffUntilMs - clock.nowMillis()).coerceAtLeast(0L) }
            if (backoffWait > 0L) {
                delay(backoffWait)
            } else {
                val alreadyThreshold = state.second >= IMMEDIATE_FLUSH_LINES || state.third >= IMMEDIATE_FLUSH_BYTES
                if (!alreadyThreshold && !immediateFlushSignal.tryReceive().isSuccess) {
                    withTimeoutOrNull(FLUSH_INTERVAL_MS) {
                        immediateFlushSignal.receive()
                    }
                }
            }

            drainQueuedBatches(honorBackoff = true)
        }
    }

    private suspend fun drainQueuedBatches(honorBackoff: Boolean): Outcome<Int> = uploadMutex.withLock {
        val cfg = lock.withLock { config }
        if (!cfg.enabled) return Outcome.Success(0)
        val origin = Origin.parse(cfg.url)
            ?: return recordConfigFailure("invalid debug sink url")

        if (honorBackoff) {
            val now = clock.nowMillis()
            val wait = lock.withLock { backoffUntilMs - now }
            if (wait > 0L) return Outcome.Success(0)
        }

        var totalSent = 0
        _status.update { it.copy(uploading = true) }
        try {
            while (true) {
                val rawBatch = popBatchLocked(maxLines = IMMEDIATE_FLUSH_LINES, maxBytes = IMMEDIATE_FLUSH_BYTES)
                if (rawBatch.isEmpty()) break

                val safeLines = ArrayList<String>(rawBatch.size)
                var droppedInBatch = 0L
                for (item in rawBatch) {
                    if (LogRedactor.containsSensitivePattern(item.line)) {
                        droppedInBatch++
                    } else {
                        safeLines += item.line
                    }
                }
                if (droppedInBatch > 0L) {
                    lock.withLock {
                        droppedLinesTotal += droppedInBatch
                        publishCountersLocked()
                    }
                }
                if (safeLines.isEmpty()) continue

                when (val result = postNdjsonBatch(cfg, origin, safeLines)) {
                    is PostResult.Success -> {
                        totalSent += safeLines.size
                        lock.withLock {
                            sentLinesTotal += safeLines.size.toLong()
                            consecutiveFailures = 0
                            backoffUntilMs = 0L
                            _status.update {
                                it.copy(
                                    sentLines = sentLinesTotal,
                                    droppedLines = droppedLinesTotal,
                                    queuedLines = queue.size,
                                    lastFlushAtMs = clock.nowMillis(),
                                    lastError = null,
                                )
                            }
                        }
                    }
                    is PostResult.Failure -> {
                        if (result.retryable) {
                            requeueFrontLocked(rawBatch.filter { !LogRedactor.containsSensitivePattern(it.line) })
                        }
                        recordUploadFailure(result.error)
                        return Outcome.Failure(result.error)
                    }
                }
            }
            return Outcome.Success(totalSent)
        } finally {
            _status.update { it.copy(uploading = false) }
        }
    }

    private fun popBatchLocked(maxLines: Int, maxBytes: Int): List<QueuedLine> = lock.withLock {
        if (queue.isEmpty()) return@withLock emptyList()
        val out = ArrayList<QueuedLine>(minOf(queue.size, maxLines))
        var bytes = 0
        while (queue.isNotEmpty() && out.size < maxLines) {
            val head = queue.first()
            if (out.isNotEmpty() && bytes + head.utf8Bytes > maxBytes) break
            queue.removeFirst()
            queuedBytes -= head.utf8Bytes
            bytes += head.utf8Bytes
            out += head
        }
        publishCountersLocked()
        out
    }

    private fun requeueFrontLocked(lines: List<QueuedLine>) {
        if (lines.isEmpty()) return
        lock.withLock {
            // Re-insert from newest to oldest at the front while keeping queue within strict bounds.
            for (i in lines.lastIndex downTo 0) {
                val item = lines[i]
                if (queue.size >= MAX_QUEUE_LINES || queuedBytes + item.utf8Bytes > MAX_QUEUE_BYTES) {
                    droppedLinesTotal++
                    continue
                }
                queue.addFirst(item)
                queuedBytes += item.utf8Bytes
            }
            publishCountersLocked()
        }
    }

    private suspend fun postNdjsonBatch(
        cfg: DebugSinkConfig,
        origin: Origin,
        lines: List<String>,
    ): PostResult {
        val token: String? = try {
            val raw = secretStore.get(TOKEN_SECRET_REF)
            if (raw != null) {
                try {
                    raw.decodeToString().trim().takeIf { it.isNotEmpty() }
                } finally {
                    raw.fill(0)
                }
            } else {
                null
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            return PostResult.Failure(KiraError.Auth(safeErrorMessage(t)), retryable = true)
        }

        val payload = buildString(lines.size * 128) {
            for (line in lines) {
                append(line)
                append('\n')
            }
        }.encodeToByteArray()

        return try {
            val spkiPin = spkiPinProvider?.invoke(origin)?.trim()?.takeIf { it.length == 64 }
            val client = if (spkiPin != null) {
                broker.spkiPinnedClient(EgressPurpose.DEBUG_SINK, origin, spkiPin)
            } else {
                broker.client(EgressPurpose.DEBUG_SINK, origin)
            }
            val response = client.request(cfg.url) {
                method = HttpMethod.Post
                if (token != null) {
                    header(HttpHeaders.Authorization, "Bearer $token")
                }
                header("X-Kira-Device-Id", cfg.deviceId)
                header("X-Kira-App-Version", cfg.appVersion)
                header("X-Kira-Platform", cfg.platform)
                header("X-Kira-Session-Id", sessionId)
                setBody(ByteArrayContent(payload, NDJSON_CONTENT_TYPE))
            }
            val code = response.status.value
            if (response.status.isSuccess()) {
                PostResult.Success
            } else {
                val retryable = code != 400 && code != 413
                val err = if (code == 401 || code == 403) {
                    KiraError.Auth("HTTP $code")
                } else {
                    KiraError.Network("HTTP $code")
                }
                PostResult.Failure(err, retryable = retryable)
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            PostResult.Failure(KiraError.Network(safeErrorMessage(t)), retryable = true)
        }
    }

    private fun recordUploadFailure(error: KiraError) {
        val msg = LogRedactor.redact(error.detail ?: error.messageKey).take(MAX_ERROR_CHARS)
        lock.withLock {
            val delayMs = BACKOFF_SCHEDULE_MS[minOf(consecutiveFailures, BACKOFF_SCHEDULE_MS.lastIndex)]
            consecutiveFailures++
            backoffUntilMs = clock.nowMillis() + delayMs
            _status.update {
                it.copy(
                    queuedLines = queue.size,
                    droppedLines = droppedLinesTotal,
                    lastError = msg,
                )
            }
        }
    }

    private fun recordConfigFailure(reason: String): Outcome.Failure {
        _status.update { it.copy(lastError = reason) }
        return Outcome.Failure(KiraError.InvalidRequest(reason))
    }

    private fun publishCountersLocked() {
        _status.update {
            it.copy(
                sentLines = sentLinesTotal,
                droppedLines = droppedLinesTotal,
                queuedLines = queue.size,
            )
        }
    }

    private fun safeErrorMessage(t: Throwable): String {
        val raw = "${t::class.simpleName ?: "Error"}: ${t.message.orEmpty()}".trimEnd(':', ' ')
        return LogRedactor.redact(raw).take(MAX_ERROR_CHARS)
    }

    private fun parseHost(url: String): String? = Origin.parse(url)?.host

    companion object {
        val TOKEN_SECRET_REF: SecretRef = SecretRef("debug/sink-token")
        const val MAX_QUEUE_LINES: Int = 500
        const val MAX_QUEUE_BYTES: Int = 256 * 1024
        const val FLUSH_INTERVAL_MS: Long = 2_000L
        const val IMMEDIATE_FLUSH_LINES: Int = 100
        const val IMMEDIATE_FLUSH_BYTES: Int = 128 * 1024
        const val FULL_RING_CHUNK_BYTES: Int = 256 * 1024
        val BACKOFF_SCHEDULE_MS: LongArray = longArrayOf(2_000L, 4_000L, 8_000L, 30_000L)

        private const val MAX_ERROR_CHARS: Int = 200
        private val NDJSON_CONTENT_TYPE = ContentType("application", "x-ndjson")
    }
}
