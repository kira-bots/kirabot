package dev.kira.core.database

import app.cash.sqldelight.db.QueryResult
import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.common.MultilingualTerms
import dev.kira.core.database.db.Deletion_log
import dev.kira.core.database.db.Embedding
import dev.kira.core.database.db.Memory_history
import dev.kira.core.database.db.Memory_item
import dev.kira.core.database.db.Memory_source
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class MemoryFtsHit(
    val memoryId: String,
    val rank: Double,
    /** The share of the question's content words this memory answers (MultilingualTerms.coverage); 1 for exact search. */
    val coverage: Double = 1.0,
)

/**
 * Encrypted store repository for memory items, provenance sources, bitemporal history,
 * `memory_fts` full-text index, int8 embeddings, and content-free `deletion_log` (T-R1-MEM-01, T-R1-MEM-04).
 */
class MemoryRepository internal constructor(private val store: KiraStore) {
    fun create(
        spaceId: String,
        scope: String,
        type: String,
        subject: String,
        predicate: String,
        valueText: String,
        valueJson: String? = null,
        displayText: String,
        language: String = "en",
        confidence: Double = 1.0,
        sensitivity: String = "normal",
        status: String = "active",
        validFrom: Long? = null,
        validTo: Long? = null,
        origin: String = "auto",
        pinned: Boolean = false,
        sourceMessageId: String? = null,
        quoteText: String = "",
        quoteStart: Long = 0L,
        quoteEnd: Long = 0L,
        sourceRole: String = "user",
        extractedByRoute: String? = null,
        reason: String? = null,
        replacesId: String? = null,
        /** The extractor's multilingual search terms (option 2): indexed with the memory, never shown as its text. */
        searchTerms: List<String> = emptyList(),
    ): Memory_item = store.write {
        val id = newId()
        db.memoryQueries.insertMemoryItem(
            id = id,
            space_id = spaceId,
            scope = scope,
            type = type,
            subject = subject,
            predicate = predicate,
            value_text = valueText,
            value_json = valueJson,
            display_text = displayText,
            language = language,
            confidence = confidence,
            sensitivity = sensitivity,
            status = status,
            valid_from = validFrom,
            valid_to = validTo,
            now = now,
            origin = origin,
            pinned = if (pinned) 1L else 0L,
            lineage_id = identity.lineageId,
            epoch = identity.epoch,
        )
        if (sourceMessageId != null) {
            db.memoryQueries.insertMemorySource(
                memory_id = id,
                message_id = sourceMessageId,
                quote_span_start = quoteStart,
                quote_span_end = quoteEnd,
                quote_text = quoteText,
                role = sourceRole,
                extracted_by_route = extractedByRoute,
                now = now,
            )
        }
        val afterJson = buildJsonObject {
            put("subject", subject); put("predicate", predicate); put("value", valueText); put("status", status)
            // A memory waiting for confirmation records the active memory it would replace, so confirming it can retire
            // that one (#96).
            if (replacesId != null) put("replaces", replacesId)
        }.toString()
        db.memoryQueries.insertMemoryHistory(
            id = newId(),
            memory_id = id,
            change = "created",
            before_json = null,
            after_json = afterJson,
            reason = reason,
            now = now,
            by_actor = if (origin == "auto") "auto" else "user",
        )
        val terms = cleanSearchTerms(searchTerms)
        if (terms.isNotEmpty()) db.memoryQueries.setMemorySearchTerms(terms, id)
        indexSearch(this, id, spaceId, scope, status, subject, predicate, valueText, displayText)
        event(spaceId, "memory_item", id, "create", buildJsonObject {
            put("scope", scope); put("type", type); put("subject", subject); put("predicate", predicate); put("status", status)
        })
        db.memoryQueries.getMemoryItem(id).executeAsOne()
    }

    fun get(id: String): Memory_item? = store.db.memoryQueries.getMemoryItem(id).executeAsOneOrNull()

    fun getActive(id: String): Memory_item? = get(id)?.takeIf { it.deleted_at == null }

    fun listVisible(spaceId: String, isolatedSpace: Boolean, status: String = "active"): List<Memory_item> =
        if (isolatedSpace) {
            store.db.memoryQueries.listMemoriesInIsolatedSpace(spaceId, status).executeAsList()
        } else {
            store.db.memoryQueries.listMemoriesVisibleInSharedSpace(spaceId, status).executeAsList()
        }

    fun listTrashed(spaceId: String, isolatedSpace: Boolean): List<Memory_item> =
        if (isolatedSpace) {
            store.db.memoryQueries.listTrashedMemoriesInIsolatedSpace(spaceId).executeAsList()
        } else {
            store.db.memoryQueries.listTrashedMemoriesInSharedSpace(spaceId).executeAsList()
        }

    fun findActive(spaceId: String, subject: String, predicate: String): List<Memory_item> =
        store.db.memoryQueries.findActiveBySubjectPredicate(subject, predicate, spaceId).executeAsList()

    fun findBySubject(spaceId: String, subject: String): List<Memory_item> =
        store.db.memoryQueries.findBySubject(subject, spaceId).executeAsList()

    fun updateValue(
        id: String,
        valueText: String,
        displayText: String,
        confidence: Double,
        byActor: String = "user",
        reason: String? = null,
    ): Memory_item = store.write {
        val old = requireNotNull(db.memoryQueries.getMemoryItem(id).executeAsOneOrNull()) { "no memory $id" }
        val beforeJson = buildJsonObject { put("value", old.value_text); put("display", old.display_text) }.toString()
        db.memoryQueries.updateMemoryValue(valueText, old.value_json, displayText, confidence, now, id)
        // Clear stale multilingual search terms from the old value so FTS reflects only the edited memory.
        db.memoryQueries.setMemorySearchTerms("", id)
        val afterJson = buildJsonObject { put("value", valueText); put("display", displayText) }.toString()
        db.memoryQueries.insertMemoryHistory(
            id = newId(),
            memory_id = id,
            change = if (byActor == "user") "edited" else "updated",
            before_json = beforeJson,
            after_json = afterJson,
            reason = reason,
            now = now,
            by_actor = byActor,
        )
        indexSearch(this, id, old.space_id, old.scope, old.status, old.subject, old.predicate, valueText, displayText)
        event(old.space_id, "memory_item", id, "update", buildJsonObject { put("by", byActor) })
        db.memoryQueries.getMemoryItem(id).executeAsOne()
    }

    /** Atomically marks [oldId] superseded (`valid_to = now`) and links it to a newly created active replacement. */
    fun supersede(
        oldId: String,
        newValueText: String,
        newDisplayText: String,
        confidence: Double,
        sourceMessageId: String? = null,
        quoteText: String = "",
        extractedByRoute: String? = null,
        reason: String? = null,
        byActor: String = "auto",
        /** The replacement's search terms; null keeps the old memory's, which name the same attribute. */
        searchTerms: List<String>? = null,
    ): Memory_item = store.write {
        val old = requireNotNull(db.memoryQueries.getMemoryItem(oldId).executeAsOneOrNull()) { "no memory $oldId" }
        val replacement = create(
            spaceId = old.space_id,
            scope = old.scope,
            type = old.type,
            subject = old.subject,
            predicate = old.predicate,
            valueText = newValueText,
            displayText = newDisplayText,
            language = old.language,
            confidence = confidence,
            sensitivity = old.sensitivity,
            status = "active",
            validFrom = now,
            origin = if (byActor == "auto") "auto" else "edited",
            pinned = old.pinned != 0L,
            sourceMessageId = sourceMessageId,
            quoteText = quoteText,
            extractedByRoute = extractedByRoute,
            reason = reason,
            searchTerms = searchTerms ?: old.search_terms.split('\n'),
        )
        db.memoryQueries.updateMemoryStatus("superseded", valid_to = now, superseded_by = replacement.id, now = now, id = oldId)
        db.memoryQueries.insertMemoryHistory(
            id = newId(),
            memory_id = oldId,
            change = "superseded",
            before_json = buildJsonObject { put("value", old.value_text) }.toString(),
            after_json = buildJsonObject { put("superseded_by", replacement.id) }.toString(),
            reason = reason,
            now = now,
            by_actor = byActor,
        )
        indexSearch(this, oldId, old.space_id, old.scope, "superseded", old.subject, old.predicate, old.value_text, old.display_text)
        event(old.space_id, "memory_item", oldId, "supersede", buildJsonObject { put("superseded_by", replacement.id) })
        replacement
    }

    /**
     * Non-destructively marks an active near-duplicate memory superseded by [byId] (`valid_to = now`),
     * preserving full audit history while removing stacked duplicate cards from active memory.
     */
    fun retireActiveDuplicate(id: String, byId: String, reason: String = "merged_near_duplicate"): Boolean = store.write {
        val old = db.memoryQueries.getMemoryItem(id).executeAsOneOrNull() ?: return@write false
        if (old.status != "active" || old.id == byId) return@write false
        db.memoryQueries.updateMemoryStatus("superseded", valid_to = now, superseded_by = byId, now = now, id = id)
        db.memoryQueries.insertMemoryHistory(
            id = newId(),
            memory_id = id,
            change = "superseded",
            before_json = buildJsonObject { put("value", old.value_text); put("confidence", old.confidence) }.toString(),
            after_json = buildJsonObject { put("superseded_by", byId) }.toString(),
            reason = reason,
            now = now,
            by_actor = "auto",
        )
        indexSearch(this, id, old.space_id, old.scope, "superseded", old.subject, old.predicate, old.value_text, old.display_text)
        event(old.space_id, "memory_item", id, "supersede", buildJsonObject { put("superseded_by", byId); put("reason", reason) })
        true
    }

    /**
     * Marks a memory still waiting for confirmation superseded by the active memory [byId], which settles what it
     * claimed. It never became a fact, so nothing else changes. Returns false if it is gone or no longer pending.
     */
    fun retirePending(id: String, byId: String, reason: String): Boolean = store.write {
        val old = db.memoryQueries.getMemoryItem(id).executeAsOneOrNull() ?: return@write false
        if (old.status != "pending_confirmation") return@write false
        db.memoryQueries.updateMemoryStatus("superseded", valid_to = now, superseded_by = byId, now = now, id = id)
        db.memoryQueries.insertMemoryHistory(
            id = newId(),
            memory_id = id,
            change = "superseded",
            before_json = buildJsonObject { put("status", old.status) }.toString(),
            after_json = buildJsonObject { put("superseded_by", byId) }.toString(),
            reason = reason,
            now = now,
            by_actor = "auto",
        )
        indexSearch(this, id, old.space_id, old.scope, "superseded", old.subject, old.predicate, old.value_text, old.display_text)
        event(old.space_id, "memory_item", id, "supersede", buildJsonObject { put("superseded_by", byId) })
        true
    }

    /**
     * Confirms a memory waiting for confirmation and, in the same transaction, supersedes the active memory it was
     * recorded to replace (#96). Confirming an active memory changes nothing. A memory that is no longer waiting
     * (superseded, retracted) is never reactivated. If the memory it would replace has meanwhile been replaced by
     * another, the confirmation is stale: the waiting memory is retired in favor of that newer one and returned
     * unconfirmed, so the caller can tell the user it changed.
     */
    fun confirm(id: String): Memory_item = store.write {
        val old = requireNotNull(db.memoryQueries.getMemoryItem(id).executeAsOneOrNull()) { "no memory $id" }
        if (old.status == "active") return@write old
        require(old.status == "pending_confirmation") { "memory $id is ${old.status} and cannot be confirmed" }
        val target = replacedBy(id)?.let { db.memoryQueries.getMemoryItem(it).executeAsOneOrNull() }
        if (target != null && target.status == "superseded" && target.superseded_by != null) {
            retirePending(id, target.superseded_by, reason = "replaced_memory_changed")
            return@write db.memoryQueries.getMemoryItem(id).executeAsOne()
        }
        db.memoryQueries.updateMemoryStatus("active", old.valid_to, old.superseded_by, now, id)
        db.memoryQueries.insertMemoryHistory(newId(), id, "confirmed", null, """{"status":"active"}""", null, now, "user")
        indexSearch(this, id, old.space_id, old.scope, "active", old.subject, old.predicate, old.value_text, old.display_text)
        event(old.space_id, "memory_item", id, "confirm")
        if (target != null && target.status == "active") {
            db.memoryQueries.updateMemoryStatus("superseded", valid_to = now, superseded_by = id, now = now, id = target.id)
            db.memoryQueries.insertMemoryHistory(
                id = newId(),
                memory_id = target.id,
                change = "superseded",
                before_json = buildJsonObject { put("value", target.value_text) }.toString(),
                after_json = buildJsonObject { put("superseded_by", id) }.toString(),
                reason = "user_confirmed_replacement",
                now = now,
                by_actor = "user",
            )
            indexSearch(this, target.id, target.space_id, target.scope, "superseded", target.subject, target.predicate, target.value_text, target.display_text)
            event(target.space_id, "memory_item", target.id, "supersede", buildJsonObject { put("superseded_by", id) })
        }
        db.memoryQueries.getMemoryItem(id).executeAsOne()
    }

    /** The memory [id] was recorded to replace when it was created, if any. */
    private fun replacedBy(id: String): String? =
        store.db.memoryQueries.historyForMemory(id).executeAsList()
            .firstOrNull { it.change == "created" }?.after_json
            ?.let { runCatching { Json.parseToJsonElement(it).jsonObject["replaces"]?.jsonPrimitive?.contentOrNull }.getOrNull() }

    fun setPinned(id: String, pinned: Boolean) = store.write {
        val old = requireNotNull(db.memoryQueries.getMemoryItem(id).executeAsOneOrNull()) { "no memory $id" }
        db.memoryQueries.setMemoryPinned(if (pinned) 1L else 0L, now, id)
        event(old.space_id, "memory_item", id, if (pinned) "pin" else "unpin")
    }

    fun touchUsed(id: String) = store.write {
        db.memoryQueries.touchMemoryUsed(now, id)
    }

    /**
     * Soft-deletes a memory into the 7-day Recently Deleted trash: sets `deleted_at = now` and immediately
     * removes its FTS5 shadow row and vector embeddings so it has zero effect on prompt injection, memory_search,
     * or retrieval while in Trash.
     */
    fun trash(id: String): Boolean = store.write {
        val existing = db.memoryQueries.getMemoryItem(id).executeAsOneOrNull() ?: return@write false
        if (existing.deleted_at != null) return@write false
        db.memoryQueries.trashMemoryItem(now, id)
        db.memoryQueries.deleteMemorySearch(id)
        db.memoryQueries.deleteEmbeddingsForOwner("memory", id)
        markEmbeddingsMutated()
        db.memoryQueries.insertMemoryHistory(
            id = newId(),
            memory_id = id,
            change = "retracted",
            before_json = buildJsonObject { put("status", existing.status) }.toString(),
            after_json = buildJsonObject { put("trashed_at", now) }.toString(),
            reason = "moved_to_trash",
            now = now,
            by_actor = "user",
        )
        event(existing.space_id, "memory_item", id, "trash")
        true
    }

    /** Restores a trashed memory back to active state and re-indexes its FTS5 search row immediately. */
    fun restore(id: String): Memory_item? = store.write {
        val existing = db.memoryQueries.getMemoryItem(id).executeAsOneOrNull() ?: return@write null
        if (existing.deleted_at == null) return@write existing
        db.memoryQueries.restoreMemoryItem(now, id)
        indexSearch(
            this,
            id,
            existing.space_id,
            existing.scope,
            existing.status,
            existing.subject,
            existing.predicate,
            existing.value_text,
            existing.display_text,
        )
        db.memoryQueries.insertMemoryHistory(
            id = newId(),
            memory_id = id,
            change = "confirmed",
            before_json = buildJsonObject { put("trashed_at", existing.deleted_at) }.toString(),
            after_json = buildJsonObject { put("status", existing.status) }.toString(),
            reason = "restored_from_trash",
            now = now,
            by_actor = "user",
        )
        event(existing.space_id, "memory_item", id, "restore")
        db.memoryQueries.getMemoryItem(id).executeAsOneOrNull()
    }

    /** Permanently deletes all trashed memories whose `deleted_at <= cutoffMillis` (writing deletion_log entries). */
    fun purgeExpiredTrash(cutoffMillis: Long): Int = store.write {
        val expired = db.memoryQueries.listExpiredTrashedMemories(cutoffMillis).executeAsList()
        expired.count { forget(it.id) }
    }

    /**
     * Transactional forget (T-R1-MEM-01, AT-AMEM-05): permanently removes the memory item, its FTS row,
     * its embedding rows, its sources and history, and writes a content-free `deletion_log` entry.
     */
    fun forget(id: String): Boolean = store.write {
        val existing = db.memoryQueries.getMemoryItem(id).executeAsOneOrNull() ?: return@write false
        db.memoryQueries.deleteMemorySearch(id)
        db.memoryQueries.deleteEmbeddingsForOwner("memory", id)
        markEmbeddingsMutated()
        db.memoryQueries.deleteSourcesForMemory(id)
        db.memoryQueries.deleteHistoryForMemory(id)
        db.memoryQueries.deleteMemoryItem(id)
        db.memoryQueries.insertDeletionLog(newId(), "memory", id, now)
        event(existing.space_id, "memory_item", id, "forget")
        true
    }

    fun forgetBySubject(spaceId: String, subject: String): Int = store.write {
        val items = db.memoryQueries.findBySubject(subject, spaceId).executeAsList()
        items.count { forget(it.id) }
    }

    fun sources(memoryId: String): List<Memory_source> = store.db.memoryQueries.sourcesForMemory(memoryId).executeAsList()

    fun history(memoryId: String): List<Memory_history> = store.db.memoryQueries.historyForMemory(memoryId).executeAsList()

    fun deletionRecords(memoryId: String): List<Deletion_log> = store.db.memoryQueries.listDeletionsForOwner("memory", memoryId).executeAsList()

    fun hasDeletion(ownerKind: String, ownerId: String): Boolean =
        store.db.memoryQueries.hasDeletionForOwner(ownerKind, ownerId).executeAsOne() > 0L

    fun listAllDeletions(): List<Deletion_log> =
        store.db.memoryQueries.listAllDeletions().executeAsList()

    fun recordDeletion(ownerKind: String, ownerId: String, deletedAt: Long? = null): Boolean = store.write {
        recordDeletionTombstone(ownerKind, ownerId, deletedAt ?: now)
    }

    fun searchIndexedCount(): Long = store.db.memoryQueries.countMemorySearch().executeAsOne()

    /** Full-text search over `memory_fts` with Arabic normalization and strict space isolation. */
    fun searchFts(
        spaceId: String,
        isolatedSpace: Boolean,
        query: String,
        includeSuperseded: Boolean = false,
        limit: Int = 30,
        matchAnyTerm: Boolean = false,
    ): List<MemoryFtsHit> {
        val match = if (matchAnyTerm) {
            // Conversation retrieval (Issue #35): a natural-language message rarely contains every word of a memory,
            // so any meaningful term may match and bm25 ranks the hits. Very short words are dropped as noise.
            // Option 2: question words dropped, stems and the words of the concepts the question names added, so
            // "شنو خدمتي؟" or "ana bashta8al eh?" finds "I work as a pharmacist" (MultilingualTerms).
            val terms = MultilingualTerms.queryTerms(query).filter { it.length >= MIN_ANY_TERM_LENGTH }.distinct()
            if (terms.isEmpty()) return emptyList()
            // FTS keeps whole words with no stemming, so a longer term also matches its longer forms ("diet" finds
            // "dietary"); the live bench missed an active diet memory without this.
            // A consonant skeleton matches only itself: as a prefix, "مع" would reach every skeleton that starts with it.
            terms.joinToString(" OR ") {
                if (it.length >= MIN_PREFIX_TERM_LENGTH && !MultilingualTerms.isSkeleton(it)) "\"$it\"*" else "\"$it\""
            }
        } else {
            val tokens = SearchService.tokens(query)
            if (tokens.isEmpty()) return emptyList()
            tokens.mapIndexed { i, t -> "\"$t\"" + if (i == tokens.lastIndex) "*" else "" }.joinToString(" ")
        }
        val clauses = if (matchAnyTerm) MultilingualTerms.queryClauses(query) else null
        val sql = if (isolatedSpace) SEARCH_ISOLATED_SQL else SEARCH_SHARED_SQL
        return store.read {
            store.rawDriver().executeQuery(
                identifier = null,
                sql = sql,
                mapper = { cursor ->
                    val out = mutableListOf<MemoryFtsHit>()
                    while (cursor.next().value) {
                        val body = cursor.getString(2).orEmpty()
                        val coverage = clauses?.let { MultilingualTerms.maxClauseCoverage(it, body) } ?: 1.0
                        out += MemoryFtsHit(cursor.getString(0)!!, cursor.getDouble(1)!!, coverage)
                    }
                    // A memory that answers more of the question ranks first; bm25 orders memories that answer as much.
                    QueryResult.Value(if (clauses == null) out else out.sortedWith(compareByDescending<MemoryFtsHit> { it.coverage }.thenBy { it.rank }))
                },
                parameters = 4,
            ) {
                bindString(0, match)
                bindString(1, spaceId)
                bindLong(2, if (includeSuperseded) 1L else 0L)
                bindLong(3, limit.toLong())
            }.value
        }
    }

    fun upsertEmbedding(
        ownerKind: String,
        ownerId: String,
        modelId: String,
        dims: Int,
        scale: Double,
        vec: ByteArray,
        contentHash: String = "",
    ) = store.write {
        db.memoryQueries.upsertEmbedding(ownerKind, ownerId, modelId, dims.toLong(), scale, vec, contentHash, now)
        markEmbeddingsMutated()
    }

    /**
     * Stores a memory's vector only if the memory still exists and its current text still hashes to [contentHash],
     * checked in the same transaction as the write (Issue #115). An embedding reply that arrives after Forget, or after
     * the memory was edited, is dropped instead of restoring a deleted vector or overwriting the current one. Returns
     * whether the vector was stored.
     */
    fun upsertMemoryEmbeddingIfCurrent(
        memoryId: String,
        modelId: String,
        dims: Int,
        scale: Double,
        vec: ByteArray,
        contentHash: String,
        currentHash: (Memory_item) -> String,
    ): Boolean = store.write {
        val memory = db.memoryQueries.getMemoryItem(memoryId).executeAsOneOrNull() ?: return@write false
        if (currentHash(memory) != contentHash) return@write false
        db.memoryQueries.upsertEmbedding("memory", memoryId, modelId, dims.toLong(), scale, vec, contentHash, now)
        markEmbeddingsMutated()
        true
    }

    fun listEmbeddings(ownerKind: String, modelId: String): List<Embedding> =
        store.db.memoryQueries.listEmbeddingsByKindAndModel(ownerKind, modelId).executeAsList()

    fun deleteEmbeddingsForOwner(ownerKind: String, ownerId: String) = store.write {
        db.memoryQueries.deleteEmbeddingsForOwner(ownerKind, ownerId)
        markEmbeddingsMutated()
    }

    fun deleteEmbeddingsForModel(modelId: String) = store.write {
        db.memoryQueries.deleteEmbeddingsForModel(modelId)
        markEmbeddingsMutated()
    }

    private fun indexSearch(
        scope: WriteScope,
        memoryId: String,
        spaceId: String,
        memScope: String,
        status: String,
        subject: String,
        predicate: String,
        valueText: String,
        displayText: String,
    ) {
        // The user's own words that support the memory are searchable too: an extracted value can drop a detail
        // the user stated ("four days" from "a four-day trip to Lisbon in March"), and the live bench missed it.
        // Once the user has rewritten the memory, their words replace the extracted ones: the quote stays as the
        // record of where it came from, but its words no longer find the memory (an edit from "Alexandria" to
        // "Cairo" must stop matching "Alexandria").
        val editedByUser = scope.db.memoryQueries.historyForMemory(memoryId).executeAsList()
            .any { it.change == "edited" }
        val quotes = if (editedByUser) "" else scope.db.memoryQueries.sourcesForMemory(memoryId).executeAsList()
            .joinToString(" ") { it.quote_text }
        val combined = "$displayText $subject $predicate $valueText $quotes"
        // Option 2: the stems, the extractor's multilingual terms and the words of every concept the memory mentions,
        // so a question in another language or dialect shares terms with it (MultilingualTerms).
        val terms = scope.db.memoryQueries.getMemoryItem(memoryId).executeAsOneOrNull()?.search_terms.orEmpty()
            .split('\n').filter { it.isNotBlank() }
        scope.db.memoryQueries.upsertMemorySearch(
            memory_id = memoryId,
            space_id = spaceId,
            scope = memScope,
            status = status,
            body_norm = ArabicNormalizer.normalizeText(combined) + " " + MultilingualTerms.indexText(combined, terms),
        )
    }

    /** The search terms of [memoryId], one per entry, as the extractor gave them. */
    fun searchTerms(memoryId: String): List<String> =
        get(memoryId)?.search_terms.orEmpty().split('\n').filter { it.isNotBlank() }

    /**
     * Rewrites every memory's search entry with the current indexing rules. The app runs it once after a store is
     * migrated to schema v2 or after the rules change, so memories saved before then become findable the same way.
     */
    fun reindexAll(): Int = store.write {
        val rows = db.memoryQueries.listAllMemoryItems().executeAsList()
        rows.forEach { m ->
            indexSearch(this, m.id, m.space_id, m.scope, m.status, m.subject, m.predicate, m.value_text, m.display_text)
        }
        rows.size
    }

    companion object {
        private const val MAX_SEARCH_TERMS = 48
        private const val MAX_SEARCH_TERM_LENGTH = 48

        /** Trimmed, distinct, bounded terms, one per line; a term never spans lines. */
        internal fun cleanSearchTerms(terms: List<String>): String =
            terms.map { it.replace('\n', ' ').trim() }
                .filter { it.isNotEmpty() && it.length <= MAX_SEARCH_TERM_LENGTH }
                .distinct()
                .take(MAX_SEARCH_TERMS)
                .joinToString("\n")

        private const val MIN_ANY_TERM_LENGTH = 3
        private const val MIN_PREFIX_TERM_LENGTH = 4

        private val SEARCH_SHARED_SQL = """
            SELECT s.memory_id, bm25(memory_fts) AS score, s.body_norm
            FROM memory_fts
            JOIN memory_search s ON s.doc_id = memory_fts.rowid
            WHERE memory_fts MATCH ?
              AND (s.scope = 'personal' OR s.space_id = ?)
              AND (s.status = 'active' OR (? = 1 AND s.status = 'superseded'))
            ORDER BY score ASC
            LIMIT ?
        """.trimIndent()

        private val SEARCH_ISOLATED_SQL = """
            SELECT s.memory_id, bm25(memory_fts) AS score, s.body_norm
            FROM memory_fts
            JOIN memory_search s ON s.doc_id = memory_fts.rowid
            WHERE memory_fts MATCH ?
              AND s.scope = 'space' AND s.space_id = ?
              AND (s.status = 'active' OR (? = 1 AND s.status = 'superseded'))
            ORDER BY score ASC
            LIMIT ?
        """.trimIndent()
    }
}
