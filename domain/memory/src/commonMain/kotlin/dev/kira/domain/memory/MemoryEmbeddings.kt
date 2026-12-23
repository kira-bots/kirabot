package dev.kira.domain.memory

import dev.kira.core.database.KiraStore
import dev.kira.core.database.db.Memory_item
import dev.kira.core.model.ChatId
import dev.kira.core.model.MessageId
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId

/**
 * The embedding job (T-R1-MEM-04): keeps a space's active memories embedded on the user's chosen embedding route, and
 * embeds the queries that search them. With no embedding route, both do nothing and memory search stays FTS only.
 *
 * Until 2026-12-01 [EmbeddingService] existed but nothing in the app called it, so no memory was ever embedded and
 * [HybridRetriever] never received a query vector: memory search was keyword-only (found by the R1 memory eval).
 */
class MemoryEmbeddings(
    private val store: KiraStore,
    private val service: EmbeddingService,
    private val memoryService: MemoryService,
) {
    /**
     * Embeds the space's active memories whose text has no vector for the route's model yet. The content-hash cache
     * skips the rest, so calling this after every change is cheap. A failure leaves the memories FTS-searchable, and
     * the next call tries again. Returns the embedding model id, or null when no embedding route is configured.
     */
    suspend fun sync(spaceId: SpaceId): Outcome<String?> {
        val items = store.memories.listVisible(spaceId.value, memoryService.isIsolated(spaceId), MemoryStatus.ACTIVE.wire)
            .map { it.id to textOf(it) }
            .filter { it.second.isNotBlank() }
        var model: String? = null
        for (batch in items.chunked(BATCH)) {
            when (val r = service.embedAndStore(OWNER_KIND, batch, spaceId, currentText = ::textOf)) {
                is Outcome.Failure -> return r
                is Outcome.Success -> model = r.value ?: return r
            }
        }
        return Outcome.Success(model)
    }

    /** The query's vector and its model id, or null when no embedding route is configured or the call failed. */
    suspend fun query(
        text: String,
        spaceId: SpaceId,
        chatId: ChatId? = null,
        triggerMessageId: MessageId? = null,
    ): Pair<String, FloatArray>? =
        text.takeIf { it.isNotBlank() }?.let { service.embedQuery(it, spaceId, chatId, triggerMessageId) }

    /** Embeds multiple query strings in a single batched embedding HTTP request. */
    suspend fun queryBatch(
        texts: List<String>,
        spaceId: SpaceId,
        chatId: ChatId? = null,
        triggerMessageId: MessageId? = null,
    ): Pair<String, List<FloatArray?>>? =
        texts.takeIf { it.any(String::isNotBlank) }?.let { service.embedQueries(it, spaceId, chatId, triggerMessageId) }

    companion object {
        const val OWNER_KIND = "memory"
        private const val BATCH = 64

        /**
         * The display sentence is self-contained ("User's manager is Karim."); the value alone is a fallback. The
         * extractor's multilingual terms follow it, so a question in another language or dialect lands near it too.
         */
        /** The text embedded for [memory]; also what a late vector is checked against before it is stored. */
        internal fun textOf(memory: Memory_item): String =
            textOf(memory.display_text, memory.value_text, memory.search_terms.split('\n').filter(String::isNotBlank))

        internal fun textOf(display: String, value: String, terms: List<String> = emptyList()): String {
            val text = display.trim().ifEmpty { value.trim() }
            return if (terms.isEmpty()) text else "$text (${terms.joinToString(", ")})"
        }
    }
}
