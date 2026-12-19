package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.LifeHubRepository
import dev.kira.core.database.LifeItemSaveResult
import dev.kira.core.database.LifeItemWithEntity
import dev.kira.core.model.SpaceId
import dev.kira.domain.tools.effects.EffectRequest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private fun lifeItemJson(entry: LifeItemWithEntity, nowMillis: Long): JsonObject = buildJsonObject {
    val item = entry.item
    put("id", item.id)
    put("archetype", item.archetype)
    put("status", item.status)
    put("title", item.title)
    if (item.category.isNotBlank()) put("category", item.category)
    entry.entityName?.let { put("entity", it) }
    entry.entityKind?.let { put("entity_kind", it) }
    if (item.context_tag.isNotBlank()) put("context_tag", item.context_tag)
    if (item.attributes_json != "{}" && item.attributes_json.isNotBlank()) put("attributes_json", item.attributes_json)
    item.stale_after_days?.let { days ->
        put("stale_after_days", days)
        val ageDays = ((nowMillis - item.updated_at).coerceAtLeast(0L)) / 86_400_000L
        put("age_days", ageDays)
        put("is_stale", item.status == "open" && ageDays >= days)
    }
}

private fun lifeItemSummaryLine(entry: LifeItemWithEntity, nowMillis: Long): String {
    val item = entry.item
    val parts = mutableListOf<String>()
    parts += "[${item.id}] (${item.archetype}/${item.status}) ${item.title}"
    if (item.category.isNotBlank()) parts += "cat:${item.category}"
    entry.entityName?.let { parts += "entity:$it" }
    if (item.context_tag.isNotBlank()) parts += "#${item.context_tag}"
    if (item.attributes_json != "{}" && item.attributes_json.isNotBlank()) parts += item.attributes_json.take(120)
    val days = item.stale_after_days
    if (item.status == "open" && days != null && days > 0L) {
        val ageDays = ((nowMillis - item.updated_at).coerceAtLeast(0L)) / 86_400_000L
        if (ageDays >= days) parts += "STALE(${ageDays}d)"
    }
    return "- " + parts.joinToString(" · ")
}

/**
 * Saves a structured Life Hub entry (`action`, `exchange`, or `record`) with turn-level idempotency and a local
 * Arabic-aware FTS5 deduplication gate.
 */
class SaveLifeItemTool(
    private val store: KiraStore,
    private val clock: KiraClock = KiraClock.System,
) : KiraTool {
    override val name = "save_life_item"
    override val description = "Save a structured item to the local Life Hub: archetype='action' (open->done tasks/follow-ups), 'exchange' (open->settled/returned money or items lent/borrowed), or 'record' (permanent/pinned reference). Reuse an existing category when one fits. If a likely duplicate is found, this tool soft-blocks and returns candidates so you can call update_life_item or retry with force=true."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("archetype", buildJsonObject { put("type", "string"); put("description", "action | exchange | record") })
            put("title", buildJsonObject { put("type", "string"); put("description", "Short clear title in the user's language") })
            put("category", buildJsonObject { put("type", "string"); put("description", "Dynamic category (reuse an existing category from Life Hub context when possible)") })
            put("entity_name", buildJsonObject { put("type", "string"); put("description", "Related person, place, object, or organization") })
            put("entity_kind", buildJsonObject { put("type", "string"); put("description", "person | place | object | organization | other") })
            put("context_tag", buildJsonObject { put("type", "string"); put("description", "Context trigger tag e.g. work, home, errands, finance") })
            put("attributes", buildJsonObject { put("type", "object"); put("description", "Flexible JSON metadata e.g. amount, currency, direction, due, reference") })
            put("stale_after_days", buildJsonObject { put("type", "integer"); put("description", "Optional days until an open item surfaces as stale") })
            put("force", buildJsonObject { put("type", "boolean"); put("description", "Set true only after reviewing duplicate candidates and confirming this should be a separate item") })
        })
        put("required", JsonArray(listOf(JsonPrimitive("archetype"), JsonPrimitive("title"))))
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val archetype = args["archetype"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (archetype !in LifeHubRepository.VALID_ARCHETYPES) {
            return ToolOutcome.Error("invalid_args", "archetype must be action, exchange, or record")
        }
        if (title.isEmpty()) return ToolOutcome.Error("invalid_args", "title is required")
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "local.life_item_save", name, "${ctx.spaceId.value}/$archetype/$title", args),
                displaySummary = "Save Life Hub $archetype: \"$title\"",
            )
        }
        val category = args["category"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val entityName = args["entity_name"]?.jsonPrimitive?.contentOrNull
        val entityKind = args["entity_kind"]?.jsonPrimitive?.contentOrNull ?: "person"
        val contextTag = args["context_tag"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val attrsJson = (args["attributes"] as? JsonObject)?.toString()
            ?: args["attributes_json"]?.jsonPrimitive?.contentOrNull
            ?: "{}"
        val staleAfterDays = args["stale_after_days"]?.jsonPrimitive?.longOrNull
        val force = args["force"]?.jsonPrimitive?.booleanOrNull == true
        val sourceTurnId = ctx.userMessageId ?: ctx.runId.value
        val now = clock.nowMillis()
        val existingCategories = store.lifeHub.listDistinctCategories(ctx.spaceId.value)

        return when (
            val result = store.lifeHub.saveItem(
                spaceId = ctx.spaceId.value,
                archetype = archetype,
                title = title,
                category = category,
                entityName = entityName,
                entityKind = entityKind,
                contextTag = contextTag,
                attributesJson = attrsJson,
                staleAfterDays = staleAfterDays,
                sourceTurnId = sourceTurnId,
                force = force,
            )
        ) {
            is LifeItemSaveResult.Saved -> ToolOutcome.Result(
                data = buildJsonObject {
                    put("status", "saved")
                    put("item", lifeItemJson(result.entry, now))
                    put("existing_categories", buildJsonArray { existingCategories.forEach { add(JsonPrimitive(it)) } })
                },
                displayText = "Saved Life Hub item ${lifeItemSummaryLine(result.entry, now)}",
            )
            is LifeItemSaveResult.IdempotentExisting -> ToolOutcome.Result(
                data = buildJsonObject {
                    put("status", "idempotent_existing")
                    put("item", lifeItemJson(result.entry, now))
                },
                displayText = "Already saved in this turn: ${lifeItemSummaryLine(result.entry, now)}",
            )
            is LifeItemSaveResult.DuplicateBlocked -> ToolOutcome.Result(
                data = buildJsonObject {
                    put("status", "possible_duplicate")
                    put("reason", result.reason)
                    put("candidates", buildJsonArray { result.candidates.forEach { add(lifeItemJson(it, now)) } })
                    put("instruction", "Call update_life_item with a candidate id to update it, or retry save_life_item with force=true to create a separate entry.")
                },
                displayText = "Duplicate gate soft-blocked save (${result.reason}). Existing candidate(s):\n" +
                    result.candidates.joinToString("\n") { lifeItemSummaryLine(it, now) } +
                    "\nCall update_life_item to modify an existing entry, or retry save_life_item with force=true.",
            )
        }
    }
}

/** Updates status, metadata, category, or title of an existing Life Hub item. */
class UpdateLifeItemTool(
    private val store: KiraStore,
    private val clock: KiraClock = KiraClock.System,
) : KiraTool {
    override val name = "update_life_item"
    override val description = "Update an existing Life Hub item (e.g. mark action done, mark exchange settled/returned, edit title/category/attributes)."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("id", buildJsonObject { put("type", "string"); put("description", "Life Hub item ID") })
            put("status", buildJsonObject { put("type", "string"); put("description", "action: open|done; exchange: open|settled|returned; record: pinned") })
            put("title", buildJsonObject { put("type", "string") })
            put("category", buildJsonObject { put("type", "string") })
            put("entity_name", buildJsonObject { put("type", "string") })
            put("context_tag", buildJsonObject { put("type", "string") })
            put("attributes", buildJsonObject { put("type", "object") })
            put("stale_after_days", buildJsonObject { put("type", "integer") })
        })
        put("required", JsonArray(listOf(JsonPrimitive("id"))))
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val id = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (id.isEmpty()) return ToolOutcome.Error("invalid_args", "id is required")
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "local.life_item_update", name, "${ctx.spaceId.value}/$id", args),
                displaySummary = "Update Life Hub item $id",
            )
        }
        val attrsJson = (args["attributes"] as? JsonObject)?.toString()
            ?: args["attributes_json"]?.jsonPrimitive?.contentOrNull
        return runCatching {
            store.lifeHub.updateItem(
                spaceId = ctx.spaceId.value,
                id = id,
                status = args["status"]?.jsonPrimitive?.contentOrNull,
                title = args["title"]?.jsonPrimitive?.contentOrNull,
                category = args["category"]?.jsonPrimitive?.contentOrNull,
                entityName = args["entity_name"]?.jsonPrimitive?.contentOrNull,
                contextTag = args["context_tag"]?.jsonPrimitive?.contentOrNull,
                attributesJson = attrsJson,
                staleAfterDays = args["stale_after_days"]?.jsonPrimitive?.longOrNull,
            )
        }.fold(
            onSuccess = { updated ->
                if (updated == null) {
                    ToolOutcome.Error("not_found", "Life Hub item $id not found in this space.")
                } else {
                    val now = clock.nowMillis()
                    ToolOutcome.Result(
                        data = buildJsonObject { put("item", lifeItemJson(updated, now)) },
                        displayText = "Updated Life Hub item ${lifeItemSummaryLine(updated, now)}",
                    )
                }
            },
            onFailure = { ToolOutcome.Error("invalid_args", it.message ?: "failed to update life item") },
        )
    }
}

/** Queries Life Hub items with FTS5 (Arabic + English), filters, stale surfacing, and existing categories. */
class QueryLifeItemsTool(
    private val store: KiraStore,
    private val clock: KiraClock = KiraClock.System,
) : KiraTool {
    override val name = "query_life_items"
    override val description = "Search or list structured Life Hub items (actions, exchanges, records) by keyword, archetype, status, category, entity, context tag, or stale items."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BASE
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("query", buildJsonObject { put("type", "string"); put("description", "Optional Arabic or English search text") })
            put("archetype", buildJsonObject { put("type", "string"); put("description", "action | exchange | record") })
            put("status", buildJsonObject { put("type", "string"); put("description", "open | done | settled | returned | pinned") })
            put("category", buildJsonObject { put("type", "string") })
            put("entity_name", buildJsonObject { put("type", "string") })
            put("context_tag", buildJsonObject { put("type", "string") })
            put("stale_only", buildJsonObject { put("type", "boolean"); put("description", "Only return stale open items") })
            put("limit", buildJsonObject { put("type", "integer") })
        })
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val now = clock.nowMillis()
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val archetype = args["archetype"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val status = args["status"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val category = args["category"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val entityName = args["entity_name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val contextTag = args["context_tag"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val staleOnly = args["stale_only"]?.jsonPrimitive?.booleanOrNull == true
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 20).coerceIn(1, 50)

        val raw = when {
            staleOnly -> store.lifeHub.listStaleOpenItems(ctx.spaceId.value, now)
            query.isNotEmpty() -> store.lifeHub.searchFts(ctx.spaceId.value, query, limit = limit)
            else -> store.lifeHub.listItems(
                spaceId = ctx.spaceId.value,
                archetype = archetype,
                status = status,
                category = category,
                entityName = entityName,
                contextTag = contextTag,
                limit = limit.toLong(),
            )
        }
        val normCat = category?.let(LifeHubRepository::normalizeText)
        val normCtx = contextTag?.let(LifeHubRepository::normalizeText)
        val normEntity = entityName?.let(LifeHubRepository::normalizeText)
        val filtered = raw.filter { e ->
            (archetype == null || e.item.archetype.equals(archetype, ignoreCase = true)) &&
                (status == null || e.item.status.equals(status, ignoreCase = true)) &&
                (normCat == null || LifeHubRepository.normalizeText(e.item.category) == normCat) &&
                (normCtx == null || LifeHubRepository.normalizeText(e.item.context_tag) == normCtx) &&
                (normEntity == null || e.entityName?.let(LifeHubRepository::normalizeText)?.contains(normEntity) == true)
        }.take(limit)
        val categories = store.lifeHub.listDistinctCategories(ctx.spaceId.value)

        return ToolOutcome.Result(
            data = buildJsonObject {
                put("count", filtered.size)
                put("existing_categories", buildJsonArray { categories.forEach { add(JsonPrimitive(it)) } })
                put("items", buildJsonArray { filtered.forEach { add(lifeItemJson(it, now)) } })
            },
            displayText = buildString {
                if (categories.isNotEmpty()) appendLine("Existing categories: ${categories.joinToString(", ")}")
                if (filtered.isEmpty()) {
                    append("No matching Life Hub items.")
                } else {
                    filtered.forEach { appendLine(lifeItemSummaryLine(it, now)) }
                }
            }.trimEnd(),
        )
    }
}

/** Deletes a Life Hub item by ID. */
class DeleteLifeItemTool(private val store: KiraStore) : KiraTool {
    override val name = "delete_life_item"
    override val description = "Delete a Life Hub item in the current space by ID."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("id", buildJsonObject { put("type", "string"); put("description", "Life Hub item ID") })
        })
        put("required", JsonArray(listOf(JsonPrimitive("id"))))
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val id = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (id.isEmpty()) return ToolOutcome.Error("invalid_args", "id is required")
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "local.life_item_delete", name, "${ctx.spaceId.value}/$id", args),
                displaySummary = "Delete Life Hub item $id",
            )
        }
        return if (store.lifeHub.deleteItem(ctx.spaceId.value, id)) {
            ToolOutcome.Result(
                data = buildJsonObject { put("id", id); put("deleted", true) },
                displayText = "Deleted Life Hub item $id.",
            )
        } else {
            ToolOutcome.Error("not_found", "Life Hub item $id not found in this space.")
        }
    }
}

/**
 * Builds the volatile per-turn `## Life Hub Context` block with:
 * - Existing categories in this Space (so the agent reuses them before creating new ones)
 * - Context-triggered open/pinned items matching entities, tags, or FTS5 terms from the user's message
 * - Time-aware stale open items that have exceeded `stale_after_days`
 */
object LifeHubContextBuilder {
    fun build(store: KiraStore, spaceId: SpaceId, userText: String, nowMillis: Long): String? {
        val categories = store.lifeHub.listDistinctCategories(spaceId.value)
        val stale = store.lifeHub.listStaleOpenItems(spaceId.value, nowMillis).take(5)
        val normText = LifeHubRepository.normalizeText(userText)
        val matched = linkedMapOf<String, LifeItemWithEntity>()
        if (normText.isNotBlank()) {
            // Context-tag & entity name trigger match on open/pinned items.
            val allOpen = store.lifeHub.listItems(spaceId.value, limit = 100L)
                .filter { it.item.status in setOf("open", "pinned") }
            allOpen.forEach { entry ->
                val tag = LifeHubRepository.normalizeText(entry.item.context_tag)
                val ent = entry.entityName?.let(LifeHubRepository::normalizeText).orEmpty()
                if ((tag.length >= 2 && tag in normText) || (ent.length >= 2 && ent in normText)) {
                    matched[entry.item.id] = entry
                }
            }
            // FTS5 relevance match on open/pinned items.
            store.lifeHub.searchFts(spaceId.value, userText, limit = 5)
                .filter { it.item.status in setOf("open", "pinned") }
                .forEach { matched[it.item.id] = it }
        }
        if (categories.isEmpty() && stale.isEmpty() && matched.isEmpty()) return null
        return buildString {
            appendLine("## Life Hub Context")
            if (categories.isNotEmpty()) {
                appendLine("Existing categories (reuse before creating new ones): ${categories.joinToString(", ")}")
            }
            if (matched.isNotEmpty()) {
                appendLine("Relevant open/pinned items:")
                matched.values.take(6).forEach { appendLine(lifeItemSummaryLine(it, nowMillis)) }
            }
            if (stale.isNotEmpty()) {
                appendLine("Stale open items needing attention:")
                stale.forEach { appendLine(lifeItemSummaryLine(it, nowMillis)) }
            }
        }.trimEnd()
    }
}

fun registerLifeHubTools(
    registry: ToolRegistrar,
    store: KiraStore,
    clock: KiraClock = KiraClock.System,
) {
    registry.register(SaveLifeItemTool(store, clock))
    registry.register(UpdateLifeItemTool(store, clock))
    registry.register(QueryLifeItemsTool(store, clock))
    registry.register(DeleteLifeItemTool(store))
}
