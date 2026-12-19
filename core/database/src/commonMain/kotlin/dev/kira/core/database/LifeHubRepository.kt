package dev.kira.core.database

import app.cash.sqldelight.db.QueryResult
import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.database.db.Entities
import dev.kira.core.database.db.Life_items
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class LifeItemWithEntity(
    val item: Life_items,
    val entityName: String?,
    val entityKind: String?,
)

sealed interface LifeItemSaveResult {
    data class Saved(val entry: LifeItemWithEntity) : LifeItemSaveResult
    data class IdempotentExisting(val entry: LifeItemWithEntity) : LifeItemSaveResult
    data class DuplicateBlocked(val candidates: List<LifeItemWithEntity>, val reason: String) : LifeItemSaveResult
}

/**
 * Local-first Life Hub repository backed by SQLite + FTS5 (`entities`, `life_items`, `life_items_search`,
 * `life_items_fts`) with Arabic normalization, turn-level idempotency, and pre-insert deduplication.
 */
class LifeHubRepository internal constructor(private val store: KiraStore) {
    fun listEntities(spaceId: String): List<Entities> =
        store.db.lifeHubQueries.listEntitiesInSpace(spaceId).executeAsList()

    fun getEntity(id: String): Entities? = store.db.lifeHubQueries.getEntity(id).executeAsOneOrNull()

    fun findOrCreateEntity(
        spaceId: String,
        name: String,
        kind: String = "person",
        notes: String = "",
    ): Entities {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "entity name cannot be blank" }
        val norm = normalizeText(cleanName)
        val validKind = kind.trim().lowercase().takeIf { it in VALID_ENTITY_KINDS } ?: "person"
        return store.write {
            val existing = db.lifeHubQueries.findEntityByNormalizedName(spaceId, norm).executeAsOneOrNull()
            if (existing != null) return@write existing
            val id = newId()
            db.lifeHubQueries.insertEntity(id, spaceId, cleanName, norm, validKind, notes.trim(), now, identity.lineageId, identity.epoch)
            event(spaceId, "life_entity", id, "create", buildJsonObject { put("kind", validKind) })
            db.lifeHubQueries.getEntity(id).executeAsOne()
        }
    }

    fun listDistinctCategories(spaceId: String): List<String> =
        store.db.lifeHubQueries.listDistinctCategories(spaceId).executeAsList()

    fun getItem(id: String): LifeItemWithEntity? = store.read {
        val row = store.db.lifeHubQueries.getLifeItem(id).executeAsOneOrNull() ?: return@read null
        attachEntity(row)
    }

    fun listItems(
        spaceId: String,
        archetype: String? = null,
        status: String? = null,
        category: String? = null,
        entityName: String? = null,
        contextTag: String? = null,
        limit: Long = 100L,
    ): List<LifeItemWithEntity> = store.read {
        val normEntity = entityName?.trim()?.takeIf { it.isNotEmpty() }?.let(::normalizeText)
        val normCat = category?.trim()?.takeIf { it.isNotEmpty() }?.let(::normalizeText)
        val normCtx = contextTag?.trim()?.takeIf { it.isNotEmpty() }?.let(::normalizeText)
        store.db.lifeHubQueries.listLifeItemsInSpace(spaceId, limit).executeAsList()
            .map(::attachEntity)
            .filter { entry ->
                (archetype.isNullOrBlank() || entry.item.archetype.equals(archetype.trim(), ignoreCase = true)) &&
                    (status.isNullOrBlank() || entry.item.status.equals(status.trim(), ignoreCase = true)) &&
                    (normCat == null || normalizeText(entry.item.category) == normCat) &&
                    (normCtx == null || normalizeText(entry.item.context_tag) == normCtx) &&
                    (normEntity == null || entry.entityName?.let(::normalizeText)?.contains(normEntity) == true)
            }
    }

    fun listStaleOpenItems(spaceId: String, nowMillis: Long): List<LifeItemWithEntity> = store.read {
        store.db.lifeHubQueries.listLifeItemsInSpace(spaceId, 200L).executeAsList()
            .filter { row ->
                val days = row.stale_after_days
                row.status == "open" && days != null && days > 0L && (nowMillis - row.updated_at) >= days * DAY_MILLIS
            }
            .map(::attachEntity)
    }

    /** Full-text search over `life_items_fts` with Arabic normalization. */
    fun searchFts(spaceId: String, query: String, limit: Int = 15): List<LifeItemWithEntity> {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return emptyList()
        val ftsExpr = tokens.joinToString(" OR ") { "\"${it.replace("\"", "")}\"*" }
        val ids = mutableListOf<String>()
        store.rawDriver().executeQuery(
            identifier = null,
            sql = """
                SELECT s.item_id
                FROM life_items_fts f
                JOIN life_items_search s ON s.doc_id = f.rowid
                WHERE life_items_fts MATCH ? AND s.space_id = ?
                ORDER BY bm25(life_items_fts) ASC
                LIMIT ?
            """.trimIndent(),
            mapper = { cursor ->
                while (cursor.next().value) {
                    cursor.getString(0)?.let { ids += it }
                }
                QueryResult.Value(Unit)
            },
            parameters = 3,
            binders = {
                bindString(0, ftsExpr)
                bindString(1, spaceId)
                bindLong(2, limit.toLong())
            },
        )
        if (ids.isEmpty()) return emptyList()
        return store.read {
            ids.mapNotNull { id -> store.db.lifeHubQueries.getLifeItem(id).executeAsOneOrNull()?.let(::attachEntity) }
        }
    }

    /**
     * Saves a Life Hub item through the Local Deduplication Gate:
     * 1. Enforces turn-level idempotency on `(spaceId, sourceTurnId, archetype, normalizedTitle)`.
     * 2. Unless [force] is true, checks open/pinned items by `(entityId, archetype)` and FTS5 title similarity
     *    (using Arabic-normalized text) and soft-blocks with existing candidates if a likely duplicate exists.
     */
    fun saveItem(
        spaceId: String,
        archetype: String,
        title: String,
        category: String = "",
        entityName: String? = null,
        entityKind: String = "person",
        contextTag: String = "",
        attributesJson: String = "{}",
        staleAfterDays: Long? = null,
        sourceTurnId: String? = null,
        force: Boolean = false,
    ): LifeItemSaveResult {
        val cleanArchetype = archetype.trim().lowercase()
        require(cleanArchetype in VALID_ARCHETYPES) { "invalid archetype: $archetype" }
        val cleanTitle = title.trim()
        require(cleanTitle.isNotEmpty()) { "title cannot be blank" }
        val normTitle = normalizeText(cleanTitle)
        val cleanCategory = category.trim()
        val cleanContext = contextTag.trim()
        val cleanAttrs = attributesJson.trim().ifEmpty { "{}" }
        val defaultStatus = if (cleanArchetype == "record") "pinned" else "open"
        val effectiveStale = staleAfterDays ?: when (cleanArchetype) {
            "action" -> 7L
            "exchange" -> 14L
            else -> null
        }

        val entity = entityName?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
            findOrCreateEntity(spaceId, name, entityKind)
        }

        // 1. Turn-level idempotency: identical (source_turn_id, archetype, normalized_title) returns existing item.
        val cleanTurnId = sourceTurnId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanTurnId != null) {
            val sameTurn = store.read {
                store.db.lifeHubQueries.findByTurnIdempotency(spaceId, cleanTurnId, cleanArchetype, normTitle)
                    .executeAsOneOrNull()
                    ?.let(::attachEntity)
            }
            if (sameTurn != null) return LifeItemSaveResult.IdempotentExisting(sameTurn)
        }

        // 2. Local Deduplication Gate (skipped only when caller explicitly passes force = true).
        if (!force) {
            val duplicates = linkedMapOf<String, LifeItemWithEntity>()
            val reasons = mutableListOf<String>()

            // 2a. Exact normalized title match on open/pinned items of the same archetype.
            store.read {
                store.db.lifeHubQueries.findOpenByExactNormalizedTitle(spaceId, cleanArchetype, normTitle).executeAsList()
                    .map(::attachEntity)
            }.forEach { hit ->
                duplicates[hit.item.id] = hit
                reasons += "exact_normalized_title"
            }

            // 2b. Entity + archetype match on open/pinned items.
            if (entity != null) {
                val byEntity = store.read {
                    store.db.lifeHubQueries.listOpenLifeItemsByEntityAndArchetype(spaceId, entity.id, cleanArchetype).executeAsList()
                        .map(::attachEntity)
                }
                val newTokens = tokenize(cleanTitle).toSet()
                val newNormCat = normalizeText(cleanCategory)
                byEntity.forEach { hit ->
                    val existingTokens = tokenize(hit.item.title).toSet()
                    val sim = tokenSimilarity(newTokens, existingTokens)
                    val sameCat = newNormCat.isNotEmpty() && normalizeText(hit.item.category) == newNormCat
                    if (sim >= 0.34 || sameCat || cleanArchetype == "exchange") {
                        duplicates[hit.item.id] = hit
                        reasons += "entity_archetype"
                    }
                }
            }

            // 2c. FTS5 title similarity match on open/pinned items of the same archetype.
            val ftsHits = searchFts(spaceId, cleanTitle, limit = 10)
                .filter { it.item.archetype == cleanArchetype && it.item.status in setOf("open", "pinned") }
            val newTokens = tokenize(cleanTitle).toSet()
            ftsHits.forEach { hit ->
                val existingTokens = tokenize(hit.item.title).toSet()
                if (tokenSimilarity(newTokens, existingTokens) >= 0.50) {
                    duplicates[hit.item.id] = hit
                    reasons += "fts_title_similarity"
                }
            }

            if (duplicates.isNotEmpty()) {
                return LifeItemSaveResult.DuplicateBlocked(
                    candidates = duplicates.values.toList(),
                    reason = reasons.distinct().joinToString(","),
                )
            }
        }

        val inserted = store.write {
            val id = newId()
            db.lifeHubQueries.insertLifeItem(
                id = id,
                space_id = spaceId,
                archetype = cleanArchetype,
                status = defaultStatus,
                title = cleanTitle,
                normalized_title = normTitle,
                category = cleanCategory,
                entity_id = entity?.id,
                context_tag = cleanContext,
                attributes_json = cleanAttrs,
                now = now,
                stale_after_days = effectiveStale,
                source_turn_id = cleanTurnId,
                lineage_id = identity.lineageId,
                epoch = identity.epoch,
            )
            val bodyNorm = buildSearchBody(cleanTitle, cleanCategory, entity?.name, cleanContext, cleanAttrs)
            db.lifeHubQueries.upsertLifeItemSearch(id, spaceId, cleanArchetype, defaultStatus, bodyNorm)
            event(spaceId, "life_item", id, "create", buildJsonObject { put("archetype", cleanArchetype) })
            attachEntity(db.lifeHubQueries.getLifeItem(id).executeAsOne())
        }
        return LifeItemSaveResult.Saved(inserted)
    }

    fun updateItem(
        spaceId: String,
        id: String,
        status: String? = null,
        title: String? = null,
        category: String? = null,
        entityName: String? = null,
        entityKind: String = "person",
        contextTag: String? = null,
        attributesJson: String? = null,
        staleAfterDays: Long? = null,
    ): LifeItemWithEntity? {
        val current = store.db.lifeHubQueries.getLifeItem(id).executeAsOneOrNull() ?: return null
        if (current.space_id != spaceId) return null
        val nextStatus = status?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: current.status
        require(isValidStatusForArchetype(current.archetype, nextStatus)) {
            "status '$nextStatus' is not valid for archetype '${current.archetype}'"
        }
        val nextTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: current.title
        val nextNormTitle = normalizeText(nextTitle)
        val nextCategory = category?.trim() ?: current.category
        val nextContext = contextTag?.trim() ?: current.context_tag
        val nextAttrs = attributesJson?.trim()?.takeIf { it.isNotEmpty() } ?: current.attributes_json
        val nextStale = staleAfterDays ?: current.stale_after_days
        val nextEntity = when {
            entityName == null -> current.entity_id?.let { store.db.lifeHubQueries.getEntity(it).executeAsOneOrNull() }
            entityName.isBlank() -> null
            else -> findOrCreateEntity(spaceId, entityName, entityKind)
        }
        return store.write {
            db.lifeHubQueries.updateLifeItem(
                status = nextStatus,
                title = nextTitle,
                normalized_title = nextNormTitle,
                category = nextCategory,
                entity_id = nextEntity?.id,
                context_tag = nextContext,
                attributes_json = nextAttrs,
                stale_after_days = nextStale,
                now = now,
                id = id,
            )
            val bodyNorm = buildSearchBody(nextTitle, nextCategory, nextEntity?.name, nextContext, nextAttrs)
            db.lifeHubQueries.upsertLifeItemSearch(id, spaceId, current.archetype, nextStatus, bodyNorm)
            event(spaceId, "life_item", id, "update", buildJsonObject { put("status", nextStatus) })
            attachEntity(db.lifeHubQueries.getLifeItem(id).executeAsOne())
        }
    }

    /** Soft-deletes a Life Hub item into 7-day Recently Deleted trash and removes it from FTS5 immediately. */
    fun deleteItem(spaceId: String, id: String): Boolean = store.write {
        val existing = db.lifeHubQueries.getLifeItem(id).executeAsOneOrNull() ?: return@write false
        if (existing.space_id != spaceId) return@write false
        db.lifeHubQueries.trashLifeItem(now, id)
        db.lifeHubQueries.deleteLifeItemSearch(id)
        event(spaceId, "life_item", id, "trash")
        true
    }

    fun listTrashedItems(spaceId: String): List<LifeItemWithEntity> = store.read {
        store.db.lifeHubQueries.listTrashedLifeItemsInSpace(spaceId).executeAsList().map(::attachEntity)
    }

    fun restoreItem(spaceId: String, id: String): LifeItemWithEntity? = store.write {
        val existing = db.lifeHubQueries.getLifeItemIncludingTrashed(id).executeAsOneOrNull() ?: return@write null
        if (existing.space_id != spaceId || existing.deleted_at == null) return@write null
        db.lifeHubQueries.restoreLifeItem(now, id)
        val restored = db.lifeHubQueries.getLifeItem(id).executeAsOneOrNull() ?: return@write null
        val ent = restored.entity_id?.let { db.lifeHubQueries.getEntity(it).executeAsOneOrNull() }
        val bodyNorm = buildSearchBody(restored.title, restored.category, ent?.name, restored.context_tag, restored.attributes_json)
        db.lifeHubQueries.upsertLifeItemSearch(id, spaceId, restored.archetype, restored.status, bodyNorm)
        event(spaceId, "life_item", id, "restore")
        LifeItemWithEntity(item = restored, entityName = ent?.name, entityKind = ent?.kind)
    }

    fun hardDeleteItem(spaceId: String, id: String): Boolean = store.write {
        val existing = db.lifeHubQueries.getLifeItemIncludingTrashed(id).executeAsOneOrNull() ?: return@write false
        if (existing.space_id != spaceId) return@write false
        db.lifeHubQueries.deleteLifeItemSearch(id)
        db.lifeHubQueries.deleteLifeItem(id)
        recordDeletionTombstone("life_item", id)
        event(spaceId, "life_item", id, "delete")
        true
    }

    fun purgeExpiredTrash(cutoffMillis: Long): Int = store.write {
        val expired = db.lifeHubQueries.listExpiredTrashedLifeItems(cutoffMillis).executeAsList()
        expired.count {
            db.lifeHubQueries.deleteLifeItemSearch(it.id)
            db.lifeHubQueries.deleteLifeItem(it.id)
            recordDeletionTombstone("life_item", it.id)
            event(it.space_id, "life_item", it.id, "delete")
            true
        }
    }

    private fun attachEntity(row: Life_items): LifeItemWithEntity {
        val ent = row.entity_id?.let { store.db.lifeHubQueries.getEntity(it).executeAsOneOrNull() }
        return LifeItemWithEntity(item = row, entityName = ent?.name, entityKind = ent?.kind)
    }

    private fun buildSearchBody(
        title: String,
        category: String,
        entityName: String?,
        contextTag: String,
        attributesJson: String,
    ): String {
        val raw = listOfNotNull(
            title,
            category.takeIf { it.isNotBlank() },
            entityName?.takeIf { it.isNotBlank() },
            contextTag.takeIf { it.isNotBlank() },
            attributesJson.takeIf { it != "{}" && it.isNotBlank() },
        ).joinToString(" ")
        return normalizeText(raw)
    }

    companion object {
        private const val DAY_MILLIS: Long = 86_400_000L
        val VALID_ARCHETYPES: Set<String> = setOf("action", "exchange", "record")
        val VALID_ENTITY_KINDS: Set<String> = setOf("person", "place", "object", "organization", "other")
        private val WHITESPACE = Regex("""\s+""")
        private val TOKEN_SPLIT = Regex("""[^\p{L}\p{N}]+""")

        fun isValidStatusForArchetype(archetype: String, status: String): Boolean = when (archetype) {
            "action" -> status in setOf("open", "done")
            "exchange" -> status in setOf("open", "settled", "returned")
            "record" -> status in setOf("pinned", "open")
            else -> false
        }

        /** Normalizes Arabic (`ا/أ/إ/آ`, `ه/ة`, `ي/ى`, strips diacritics/tatweel) and lowercases/trims whitespace. */
        fun normalizeText(text: String): String =
            ArabicNormalizer.normalizeText(text).replace(WHITESPACE, " ").trim()

        fun tokenize(text: String): List<String> =
            normalizeText(text)
                .split(TOKEN_SPLIT)
                .map { it.trim() }
                .filter { it.length >= 2 }
                .distinct()

        internal fun tokenSimilarity(a: Set<String>, b: Set<String>): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            val overlap = a.intersect(b).size.toDouble()
            val minSize = minOf(a.size, b.size).toDouble()
            val unionSize = a.union(b).size.toDouble()
            // Blend containment & Jaccard so short Arabic titles with an extra modifier still catch duplicates.
            return maxOf(overlap / unionSize, (overlap / minSize) * 0.85)
        }
    }
}
