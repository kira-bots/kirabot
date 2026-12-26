package dev.kira.domain.memory

import dev.kira.core.common.SimpleLock
import dev.kira.security.crypto.Sha256
import dev.kira.core.database.KiraStore
import dev.kira.core.database.db.Memory_item
import dev.kira.core.model.ChatId
import dev.kira.core.model.MessageId
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.domain.providers.BackgroundCall
import dev.kira.domain.providers.BackgroundUsageSink
import dev.kira.domain.providers.CapabilityRequirements
import dev.kira.domain.providers.DialectPortResolver
import dev.kira.domain.providers.EmbedRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.RouteResolver
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class QuantizedVector(
    val scale: Double,
    val bytes: ByteArray,
)

/**
 * Per-vector symmetric int8 quantization (`-127..127`) for compact storage and fast brute-force cosine scans
 * (T-R1-MEM-04, memory plan §2: 50k x 512-dim ≈ 25 MB, target ≤ 40 ms).
 */
object Int8Quantizer {
    fun quantize(vector: FloatArray): QuantizedVector {
        var maxAbs = 0f
        for (v in vector) {
            val a = abs(v)
            if (a > maxAbs) maxAbs = a
        }
        if (maxAbs == 0f) {
            return QuantizedVector(scale = 1.0, bytes = ByteArray(vector.size))
        }
        val scale = maxAbs / 127.0
        val inv = (127.0 / maxAbs).toFloat()
        val out = ByteArray(vector.size) { i ->
            (vector[i] * inv).roundToInt().coerceIn(-127, 127).toByte()
        }
        return QuantizedVector(scale = scale, bytes = out)
    }

    fun dequantize(q: QuantizedVector): FloatArray =
        FloatArray(q.bytes.size) { i -> (q.bytes[i].toInt() * q.scale).toFloat() }

    /** Exact cosine similarity between a float query vector and a quantized int8 vector (scale cancels out). */
    fun cosine(query: FloatArray, queryNorm: Float, targetBytes: ByteArray, targetIntNorm: Float): Float {
        if (queryNorm == 0f || targetIntNorm == 0f || query.size != targetBytes.size) return 0f
        var dot = 0f
        for (i in query.indices) {
            dot += query[i] * targetBytes[i].toInt()
        }
        return dot / (queryNorm * targetIntNorm)
    }

    fun normFloat(v: FloatArray): Float {
        var sum = 0.0
        for (x in v) sum += x * x
        return sqrt(sum).toFloat()
    }

    fun normInt8(v: ByteArray): Float {
        var sum = 0L
        for (b in v) {
            val i = b.toLong()
            sum += i * i
        }
        return sqrt(sum.toDouble()).toFloat()
    }
}

data class VectorHit(
    val ownerId: String,
    val score: Float,
)

/**
 * Lazy-loaded in-memory int8 vector matrix backed by `embedding` table (T-R1-MEM-04).
 * Switch criterion to `sqlite-vec`: > 200k vectors or p95 scan > 100 ms.
 */
class VectorIndex(private val store: KiraStore) : VectorSearchBackend {
    override val backendName: String = "int8-memory"

    private data class Entry(val ownerId: String, val vec: ByteArray, val intNorm: Float)

    private val lock = SimpleLock()
    private var loadedModelId: String? = null
    private var loadedGeneration: Long = -1L
    private var reloadCounter: Long = 0L
    private var entries: List<Entry> = emptyList()

    /** Number of times the in-memory matrix was reloaded from SQLite (for diagnostics and perf verification). */
    val matrixReloadCount: Long
        get() = lock.withLock { reloadCounter }

    override fun search(
        ownerKind: String,
        modelId: String,
        query: FloatArray,
        allowedIds: Set<String>?,
        limit: Int,
    ): List<VectorHit> {
        val matrix = ensureLoaded(ownerKind, modelId)
        if (matrix.isEmpty() || query.isEmpty()) return emptyList()
        val qNorm = Int8Quantizer.normFloat(query)
        if (qNorm == 0f) return emptyList()

        val scored = ArrayList<VectorHit>(minOf(matrix.size, 64))
        for (entry in matrix) {
            if (allowedIds != null && entry.ownerId !in allowedIds) continue
            if (entry.vec.size != query.size) continue
            val sim = Int8Quantizer.cosine(query, qNorm, entry.vec, entry.intNorm)
            scored += VectorHit(entry.ownerId, sim)
        }
        scored.sortByDescending { it.score }
        return if (scored.size <= limit) scored else scored.subList(0, limit)
    }

    private fun ensureLoaded(ownerKind: String, modelId: String): List<Entry> {
        val key = "$ownerKind:$modelId"
        val currentGeneration = store.embeddingGeneration.value
        val hit = lock.withLock {
            if (loadedModelId == key && loadedGeneration == currentGeneration) entries else null
        }
        if (hit != null) return hit
        val fresh = store.memories.listEmbeddings(ownerKind, modelId).map { row ->
            Entry(row.owner_id, row.vec, Int8Quantizer.normInt8(row.vec))
        }
        return lock.withLock {
            if (loadedModelId == key && loadedGeneration >= currentGeneration) {
                entries
            } else {
                loadedModelId = key
                loadedGeneration = currentGeneration
                reloadCounter++
                entries = fresh
                fresh
            }
        }
    }
}

/** Provider-backed embedding service with content-hash caching and 512-dim target (T-R1-MEM-04). */
class EmbeddingService(
    private val store: KiraStore,
    private val routeSelector: RouteResolver,
    private val dialects: DialectPortResolver,
    private val targetDimensions: Int = DEFAULT_DIMENSIONS,
    /** Records each embedding call's tokens, so embedding is counted against usage and budgets like any call. */
    private val usageSink: BackgroundUsageSink? = null,
    /** Optional hook to recycle stale keep-alive connections for [baseUrl] before a single transient retry. */
    private val onTransientOriginReset: ((baseUrl: String) -> Unit)? = null,
) {
    /**
     * Embeds and persists a batch of `(ownerId, text)` items; skips items whose content hash matches existing row.
     * With [currentText], each memory's vector is stored only if that memory still exists and its current text is the
     * text that was embedded (Issue #115): the provider call can outlast a Forget or an edit.
     */
    suspend fun embedAndStore(
        ownerKind: String,
        items: List<Pair<String, String>>,
        spaceId: SpaceId? = null,
        currentText: ((Memory_item) -> String)? = null,
    ): Outcome<String?> {
        if (items.isEmpty()) return Outcome.Success(null)
        val resolved = when (
            val r = routeSelector.select(ModelRole.EMBEDDINGS, CapabilityRequirements(embeddings = true))
        ) {
            is Outcome.Failure -> return Outcome.Success(null) // Graceful fallback to FTS-only when no embedding route exists
            is Outcome.Success -> r.value
        }
        val port = when (val p = dialects.requirePort(resolved.account.dialect)) {
            is Outcome.Failure -> return p
            is Outcome.Success -> p.value
        }
        val modelId = resolved.route.modelId
        val existingByHash = store.memories.listEmbeddings(ownerKind, modelId).associateBy { it.owner_id }
        val toEmbed = items.map { (id, text) -> Triple(id, text, Sha256.hex(text)) }
            .filter { (id, _, hash) -> existingByHash[id]?.content_hash != hash }
        if (toEmbed.isEmpty()) return Outcome.Success(modelId)

        val result = port.embed(
            EmbedRequest(
                route = resolved.route,
                account = resolved.account,
                texts = toEmbed.map { it.second },
                dimensions = targetDimensions,
            ),
        )
        return when (result) {
            is Outcome.Failure -> result
            is Outcome.Success -> {
                usageSink?.record(BackgroundCall("memory_embedding", resolved, result.value.usage, spaceId = spaceId))
                result.value.vectors.forEachIndexed { idx, vec ->
                    val (ownerId, _, hash) = toEmbed[idx]
                    val q = Int8Quantizer.quantize(vec)
                    if (currentText != null) {
                        store.memories.upsertMemoryEmbeddingIfCurrent(ownerId, modelId, vec.size, q.scale, q.bytes, hash) { Sha256.hex(currentText(it)) }
                    } else {
                        store.memories.upsertEmbedding(ownerKind, ownerId, modelId, vec.size, q.scale, q.bytes, hash)
                    }
                }
                Outcome.Success(modelId)
            }
        }
    }

    /** Embeds one query string; returns null when no embedding route is configured. */
    suspend fun embedQuery(
        text: String,
        spaceId: SpaceId? = null,
        chatId: ChatId? = null,
        triggerMessageId: MessageId? = null,
    ): Pair<String, FloatArray>? {
        val batch = embedQueries(listOf(text), spaceId, chatId, triggerMessageId) ?: return null
        val vec = batch.second.firstOrNull() ?: return null
        return batch.first to vec
    }

    /**
     * Embeds multiple query strings in a single provider HTTP request, preserving input order
     * and deduplicating identical texts; returns null when no embedding route is configured.
     */
    suspend fun embedQueries(
        texts: List<String>,
        spaceId: SpaceId? = null,
        chatId: ChatId? = null,
        triggerMessageId: MessageId? = null,
    ): Pair<String, List<FloatArray?>>? {
        if (texts.isEmpty()) return null
        val distinct = texts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (distinct.isEmpty()) return null
        val resolved = (routeSelector.select(ModelRole.EMBEDDINGS, CapabilityRequirements(embeddings = true)) as? Outcome.Success)?.value
            ?: return null
        val port = (dialects.requirePort(resolved.account.dialect) as? Outcome.Success)?.value ?: return null
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        val first = port.embed(EmbedRequest(resolved.route, resolved.account, distinct, targetDimensions))
        val outcome = if (first is Outcome.Failure && first.error is dev.kira.core.model.KiraError.Network) {
            onTransientOriginReset?.invoke(resolved.account.baseUrl)
            port.embed(EmbedRequest(resolved.route, resolved.account, distinct, targetDimensions))
        } else {
            first
        }
        val res = (outcome as? Outcome.Success)?.value ?: return null
        val latencyMs = started.elapsedNow().inWholeMilliseconds
        usageSink?.record(
            BackgroundCall(
                purpose = "memory_query_embedding",
                route = resolved,
                usage = res.usage,
                chatId = chatId,
                spaceId = spaceId,
                triggerMessageId = triggerMessageId,
                latencyMs = latencyMs,
            ),
        )
        val byText = buildMap<String, FloatArray> {
            distinct.forEachIndexed { idx, q ->
                res.vectors.getOrNull(idx)?.let { put(q, it) }
            }
        }
        val mapped = texts.map { byText[it.trim()] }
        if (mapped.all { it == null }) return null
        return resolved.route.modelId to mapped
    }

    companion object {
        const val DEFAULT_DIMENSIONS: Int = 512
    }
}
