package dev.kira.domain.memory

import dev.kira.agent.memory.Int8Quantizer
import dev.kira.agent.memory.VectorSearchBackend

import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.common.MultilingualTerms
import dev.kira.core.database.KiraStore
import dev.kira.core.model.SpaceId
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class KnowledgeDocumentChunk(
    val id: String,
    val docId: String,
    val title: String,
    val page: Int,
    val chunkIndex: Int,
    val text: String,
)

@Serializable
data class KnowledgeDocumentSummary(
    val docId: String,
    val title: String,
    val pageCount: Int,
    val chunkCount: Int,
)

data class KnowledgeHit(
    val chunk: KnowledgeDocumentChunk,
    val score: Double,
) {
    val citationTag: String get() = "[doc:${chunk.title}#p${chunk.page}]"
}

/** Space-scoped document RAG search SPI for cross-domain consumers (architecture §2). */
interface KnowledgeSearcher {
    fun hasDocuments(spaceId: SpaceId): Boolean
    fun search(
        spaceId: SpaceId,
        query: String,
        queryEmbedding: Pair<String, FloatArray>? = null,
        maxResults: Int = KnowledgeIndex.DEFAULT_MAX_RESULTS,
    ): List<KnowledgeHit>
}

/**
 * Space-scoped Document & PDF Knowledge RAG index (Phase 3B).
 *
 * Splits uploaded/attached documents into overlapping semantic chunks stored inside the encrypted store
 * per [SpaceId] (strict space isolation, automatically included in encrypted backups), and retrieves the
 * best matching chunks using multilingual normalized term-coverage scoring fused with optional [VectorIndex]
 * int8 cosine similarity via Reciprocal Rank Fusion (RRF).
 */
class KnowledgeIndex(
    private val store: KiraStore,
    private val vectorIndex: VectorSearchBackend? = null,
) : KnowledgeSearcher {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    suspend fun indexDocument(
        spaceId: SpaceId,
        docId: String,
        title: String,
        pages: List<Pair<Int, String>>,
        embedder: (suspend (String) -> Pair<String, FloatArray>?)? = null,
    ): KnowledgeDocumentSummary {
        val cleanTitle = title.trim().ifEmpty { docId }
        val newChunks = mutableListOf<KnowledgeDocumentChunk>()
        for ((pageNum, rawText) in pages) {
            val cleaned = rawText.trim()
            if (cleaned.isEmpty()) continue
            val pieces = chunkText(cleaned, CHUNK_SIZE_CHARS, CHUNK_OVERLAP_CHARS)
            pieces.forEachIndexed { idx, piece ->
                val chunkId = "${spaceId.value}:$docId:p$pageNum:c$idx"
                newChunks += KnowledgeDocumentChunk(
                    id = chunkId,
                    docId = docId,
                    title = cleanTitle,
                    page = pageNum.coerceAtLeast(1),
                    chunkIndex = idx,
                    text = piece,
                )
            }
        }
        val cappedNew = newChunks.take(MAX_CHUNKS_PER_DOC)
        val existing = loadChunks(spaceId).filterNot { it.docId == docId }
        val merged = (existing + cappedNew).takeLast(MAX_CHUNKS_PER_SPACE)
        saveChunks(spaceId, merged)

        if (embedder != null && vectorIndex != null) {
            for (chunk in cappedNew) {
                val vec = runCatching { embedder(chunk.text) }
                    .onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it }
                    .getOrNull() ?: continue
                val quantized = Int8Quantizer.quantize(vec.second)
                store.memories.upsertEmbedding(
                    ownerKind = OWNER_KIND,
                    ownerId = chunk.id,
                    modelId = vec.first,
                    dims = vec.second.size,
                    scale = quantized.scale,
                    vec = quantized.bytes,
                )
            }
        }
        return KnowledgeDocumentSummary(
            docId = docId,
            title = cleanTitle,
            pageCount = pages.size.coerceAtLeast(1),
            chunkCount = cappedNew.size,
        )
    }

    fun listDocuments(spaceId: SpaceId): List<KnowledgeDocumentSummary> =
        loadChunks(spaceId)
            .groupBy { it.docId }
            .values
            .map { chunks ->
                val first = chunks.first()
                KnowledgeDocumentSummary(
                    docId = first.docId,
                    title = first.title,
                    pageCount = chunks.maxOf { it.page },
                    chunkCount = chunks.size,
                )
            }

    fun removeDocument(spaceId: SpaceId, docId: String): Boolean {
        val existing = loadChunks(spaceId)
        val (removed, kept) = existing.partition { it.docId == docId }
        if (removed.isEmpty()) return false
        saveChunks(spaceId, kept)
        removed.forEach { chunk ->
            runCatching { store.memories.deleteEmbeddingsForOwner(OWNER_KIND, chunk.id) }
        }
        return true
    }

    /** Returns an excerpt from the matching document (and optional 1-based [page]) for citation previews. */
    fun pageExcerpt(spaceId: SpaceId, titleOrDocId: String, page: Int? = null, maxChars: Int = 500): String? {
        val clean = titleOrDocId.trim()
        if (clean.isEmpty()) return null
        val chunks = loadChunks(spaceId).filter {
            it.title.equals(clean, ignoreCase = true) || it.docId.equals(clean, ignoreCase = true)
        }
        if (chunks.isEmpty()) return null
        val scoped = if (page != null) chunks.filter { it.page == page }.ifEmpty { chunks } else chunks
        val combined = scoped.sortedWith(compareBy({ it.page }, { it.chunkIndex }))
            .joinToString("\n\n") { it.text.trim() }
            .trim()
        if (combined.isEmpty()) return null
        return if (combined.length <= maxChars) combined else combined.take(maxChars - 1).trimEnd() + "…"
    }

    override fun hasDocuments(spaceId: SpaceId): Boolean = !store.settings.get(storageKey(spaceId)).isNullOrBlank()

    override fun search(
        spaceId: SpaceId,
        query: String,
        queryEmbedding: Pair<String, FloatArray>?,
        maxResults: Int,
    ): List<KnowledgeHit> {
        val chunks = loadChunks(spaceId)
        if (chunks.isEmpty() || query.isBlank()) return emptyList()
        val queryTokens = tokenize(query)
        if (queryTokens.isEmpty() && queryEmbedding == null) return emptyList()

        val lexicalRanked = if (queryTokens.isEmpty()) {
            emptyList()
        } else {
            chunks.mapNotNull { chunk ->
                val chunkTokens = tokenize(chunk.text + " " + chunk.title)
                if (chunkTokens.isEmpty()) return@mapNotNull null
                val matches = queryTokens.count { qt ->
                    chunkTokens.any { ct -> ct == qt || (qt.length >= 4 && ct.startsWith(qt)) }
                }
                val coverage = matches.toDouble() / queryTokens.size.toDouble()
                if (coverage < MIN_LEXICAL_COVERAGE) return@mapNotNull null
                chunk to coverage
            }.sortedByDescending { it.second }
        }
        val lexicalRankById = lexicalRanked.mapIndexed { idx, pair -> pair.first.id to (idx + 1) }.toMap()

        val vecHits = if (queryEmbedding != null && vectorIndex != null) {
            val allowed = chunks.mapTo(mutableSetOf()) { it.id }
            vectorIndex.search(OWNER_KIND, queryEmbedding.first, queryEmbedding.second, allowedIds = allowed, limit = 20)
                .filter { it.score >= MIN_VECTOR_COSINE }
        } else {
            emptyList()
        }
        val vecRankById = vecHits.mapIndexed { idx, hit -> hit.ownerId to (idx + 1) }.toMap()

        val byId = chunks.associateBy { it.id }
        val candidateIds = (lexicalRankById.keys + vecRankById.keys)
        return candidateIds.mapNotNull { id ->
            val chunk = byId[id] ?: return@mapNotNull null
            var rrf = 0.0
            lexicalRankById[id]?.let { rrf += 1.0 / (RRF_K + it) }
            vecRankById[id]?.let { rrf += 1.0 / (RRF_K + it) }
            KnowledgeHit(chunk = chunk, score = rrf)
        }.sortedByDescending { it.score }.take(maxResults)
    }

    private fun loadChunks(spaceId: SpaceId): List<KnowledgeDocumentChunk> {
        val raw = store.settings.get(storageKey(spaceId))?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching { json.decodeFromString<List<KnowledgeDocumentChunk>>(raw) }.getOrDefault(emptyList())
    }

    private fun saveChunks(spaceId: SpaceId, chunks: List<KnowledgeDocumentChunk>) {
        if (chunks.isEmpty()) {
            store.settings.delete(storageKey(spaceId))
        } else {
            store.settings.put(storageKey(spaceId), json.encodeToString(chunks))
        }
    }

    private fun storageKey(spaceId: SpaceId): String = "knowledge.space.${spaceId.value}"

    private fun tokenize(text: String): Set<String> {
        val terms = MultilingualTerms.queryTerms(text)
        if (terms.isNotEmpty()) return terms.toSet()
        val normalized = ArabicNormalizer.normalizeText(text).lowercase()
        return normalized.split(TOKEN_SPLIT).filter { it.length >= 2 }.toSet()
    }

    companion object {
        const val OWNER_KIND = "doc_chunk"
        const val DEFAULT_MAX_RESULTS = 5
        private const val CHUNK_SIZE_CHARS = 800
        private const val CHUNK_OVERLAP_CHARS = 120
        private const val MAX_CHUNKS_PER_DOC = 60
        private const val MAX_CHUNKS_PER_SPACE = 200
        private const val MIN_LEXICAL_COVERAGE = 0.34
        private const val MIN_VECTOR_COSINE = 0.35f
        private const val RRF_K = 60.0
        private val TOKEN_SPLIT = Regex("""[^\p{L}\p{N}]+""")

        internal fun chunkText(text: String, chunkSize: Int, overlap: Int): List<String> {
            val clean = text.trim()
            if (clean.length <= chunkSize) return listOf(clean)
            val step = (chunkSize - overlap).coerceAtLeast(100)
            val result = mutableListOf<String>()
            var start = 0
            while (start < clean.length) {
                val end = (start + chunkSize).coerceAtMost(clean.length)
                val slice = clean.substring(start, end).trim()
                if (slice.isNotEmpty()) result += slice
                if (end >= clean.length) break
                start += step
            }
            return result
        }
    }
}
