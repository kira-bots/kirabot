package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.SearchQuery
import dev.kira.core.model.ChatId
import dev.kira.core.model.MessageId
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.net.toKiraOutcome
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.NetOutcome
import dev.kira.security.net.Origin
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import dev.kira.domain.memory.MemoryRetriever
import dev.kira.domain.memory.MemorySensitivity
import dev.kira.domain.memory.MemoryToolWriter
import dev.kira.domain.memory.MemoryType
import dev.kira.domain.tools.HtmlReadability
import dev.kira.domain.tools.SafeCalculator
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.TaintSource
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toLocalDateTime
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

private fun stringProp(description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("description", description)
}

private fun objectSchema(properties: Map<String, JsonObject>, required: List<String> = emptyList()): JsonObject =
    buildJsonObject {
        put("type", "object")
        put("properties", JsonObject(properties))
        if (required.isNotEmpty()) {
            put("required", JsonArray(required.map(::JsonPrimitive)))
        }
    }

/** Pure calculator tool (T-R1-TOOL-01). Uses [SafeCalculator] with zero `eval`. */
class CalculatorTool : KiraTool {
    override val name = "calculator"
    override val description = "Evaluate a mathematical arithmetic expression safely."
    override val effectClass = EffectClass.PURE
    override val scope = ToolScope.BASE
    override val inputSchema = objectSchema(
        mapOf("expression" to stringProp("Arithmetic expression using + - * / % ^ and parentheses")),
        required = listOf("expression"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val expr = args["expression"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (expr.isEmpty()) return ToolOutcome.Error("invalid_args", "expression is required")
        return SafeCalculator.evaluate(expr).fold(
            onSuccess = { value ->
                val formatted = if (value % 1.0 == 0.0 && value in -1e15..1e15) value.toLong().toString() else value.toString()
                ToolOutcome.Result(
                    data = buildJsonObject {
                        put("expression", expr)
                        put("result", value)
                        put("formatted", formatted)
                    },
                    displayText = "$expr = $formatted",
                )
            },
            onFailure = { ToolOutcome.Error("calc_error", it.message ?: "invalid expression") },
        )
    }
}

/**
 * Pure current date/time tool (T-R1-TOOL-01). With `date`, it also gives that date's weekday and how many days away
 * it is, so "how many days until October 9?" and "what weekday is March 14?" are computed, not guessed (routing-dev2
 * d2-20 and d2-21: the model counted by hand or called the calculator, since this tool only knew today).
 */
@OptIn(ExperimentalTime::class)
class DateTimeTool(
    private val clock: KiraClock = KiraClock.System,
    private val timeZoneProvider: () -> TimeZone = { TimeZone.currentSystemDefault() },
) : KiraTool {
    override val name = "datetime"
    override val description = "Return the current date, time, epoch milliseconds, and timezone. Give a date to also " +
        "get its weekday and the number of days from today to it."
    override val effectClass = EffectClass.PURE
    override val scope = ToolScope.BASE
    override val inputSchema = objectSchema(
        mapOf(
            "timezone" to stringProp("Optional IANA timezone ID (defaults to device timezone)"),
            "date" to stringProp(
                "Optional date as YYYY-MM-DD, or MM-DD for its next occurrence (today or later): returns its weekday and " +
                    "days_from_today (negative when past).",
            ),
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val tzId = args["timezone"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val tz = if (tzId != null) {
            runCatching { TimeZone.of(tzId) }.getOrElse { return ToolOutcome.Error("invalid_timezone", "Unknown timezone: $tzId") }
        } else {
            timeZoneProvider()
        }
        val nowMs = clock.nowMillis()
        val instant = Instant.fromEpochMilliseconds(nowMs)
        val local = instant.toLocalDateTime(tz)
        val dateArg = args["date"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val target = dateArg?.let { resolveDate(it, local.date) ?: return ToolOutcome.Error("invalid_date", "Use YYYY-MM-DD or MM-DD: $it") }
        val days = target?.let { local.date.daysUntil(it) }
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("epoch_ms", nowMs)
                put("iso_utc", instant.toString())
                put("local_datetime", local.toString())
                put("timezone", tz.id)
                put("day_of_week", local.dayOfWeek.name)
                if (target != null) {
                    put("date", target.toString())
                    put("date_day_of_week", target.dayOfWeek.name)
                    put("days_from_today", days)
                }
            },
            displayText = if (target == null) "$local (${tz.id})" else "$target is a ${target.dayOfWeek.name.lowercase()}, $days days from today ($local, ${tz.id})",
        )
    }

    private fun resolveDate(text: String, today: LocalDate): LocalDate? {
        Regex("""(\d{4})-(\d{1,2})-(\d{1,2})""").matchEntire(text)?.let { m ->
            val (y, mo, d) = m.destructured
            return runCatching { LocalDate(y.toInt(), mo.toInt(), d.toInt()) }.getOrNull()
        }
        Regex("""(\d{1,2})-(\d{1,2})""").matchEntire(text)?.let { m ->
            val (mo, d) = m.destructured
            // The first year from this one where the date exists (February 29) and is not past.
            return (0..8).firstNotNullOfOrNull { k ->
                runCatching { LocalDate(today.year + k, mo.toInt(), d.toInt()) }.getOrNull()?.takeIf { it >= today }
            }
        }
        return null
    }
}

/** Space-scoped FTS5 conversation history search tool (T-R1-TOOL-01). */
class HistorySearchTool(private val store: KiraStore) : KiraTool {
    override val name = "history_search"
    override val description = "Search past conversation messages in the current space."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BASE
    override val inputSchema = objectSchema(
        mapOf(
            "query" to stringProp("Search query in English or Arabic"),
            "limit" to buildJsonObject { put("type", "integer"); put("description", "Max hits (default 8)") },
        ),
        required = listOf("query"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (query.isEmpty()) return ToolOutcome.Error("invalid_args", "query is required")
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 8).coerceIn(1, 20)
        val hits = store.search.search(SearchQuery(spaceId = ctx.spaceId.value, text = query, limit = limit))
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("count", hits.size)
                put("hits", buildJsonArray {
                    hits.forEach { hit ->
                        add(buildJsonObject {
                            put("message_id", hit.messageId)
                            put("chat_id", hit.chatId)
                            put("role", hit.role)
                            put("created_at", hit.createdAt)
                            put("snippet", hit.snippet)
                        })
                    }
                })
            },
            displayText = if (hits.isEmpty()) "No matching messages." else hits.joinToString("\n") { "- [${it.role}] ${it.snippet}" },
            provenanceRefs = hits.map { "msg:${it.messageId}" },
        )
    }
}

/** Hybrid memory search tool (T-R1-TOOL-01, T-R1-MEM-03). */
class MemorySearchTool(
    private val retriever: MemoryRetriever,
    private val queryEmbedder: (suspend (String, SpaceId) -> Pair<String, FloatArray>?)? = null,
) : KiraTool {
    override val name = "memory_search"
    override val description = "Search the user's saved memories visible in the current space."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.MEMORY
    override val inputSchema = objectSchema(
        mapOf(
            "query" to stringProp("What to recall from memory"),
            "include_superseded" to buildJsonObject { put("type", "boolean") },
        ),
        required = listOf("query"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (query.isEmpty()) return ToolOutcome.Error("invalid_args", "query is required")
        val includeSuperseded = args["include_superseded"]?.jsonPrimitive?.booleanOrNull ?: false
        val queryEmbedding = queryEmbedder?.let { embedder ->
            runCatching { withTimeoutOrNull(1_000L) { embedder(query, ctx.spaceId) } }.getOrNull()
        }
        val hits = retriever.retrieve(
            ctx.spaceId,
            query,
            queryEmbedding = queryEmbedding,
            includeSuperseded = includeSuperseded,
            matchAnyTerm = true,
        )
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("count", hits.size)
                put("memories", buildJsonArray {
                    hits.forEach { h ->
                        add(buildJsonObject {
                            put("id", h.item.id)
                            put("type", h.item.type.wire)
                            put("subject", h.item.subject)
                            put("predicate", h.item.predicate)
                            put("value", h.item.valueText)
                            put("display", h.item.displayText)
                            put("status", h.item.status.wire)
                        })
                    }
                })
            },
            displayText = if (hits.isEmpty()) "No matching memories." else hits.joinToString("\n") { "- [m:${it.item.id}] ${it.item.displayText}" },
            provenanceRefs = hits.map { "m:${it.item.id}" },
        )
    }
}

/** Explicit memory save tool (T-R1-TOOL-01, T-R1-MEM-01). Rejects credentials and respects space isolation. */
class MemorySaveTool(private val memoryService: MemoryToolWriter) : KiraTool {
    override val name = "memory_save"
    override val description = "Save a fact, preference, decision, commitment, or instruction to the user's memory."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.MEMORY
    override val inputSchema = objectSchema(
        mapOf(
            "type" to stringProp("preference | fact | person | project | decision | commitment | date | instruction | context"),
            "subject" to stringProp("Short subject"),
            "predicate" to stringProp("Short relation or attribute"),
            "value" to stringProp("Value to remember"),
            "display" to stringProp("Human-readable summary sentence"),
            "sensitive" to buildJsonObject { put("type", "boolean") },
            "search_terms" to buildJsonObject {
                put("type", "array")
                put("items", buildJsonObject { put("type", "string") })
                put("description", "Words someone could later use to ask about this, in English, Arabic dialects and Franco-Arabic")
            },
        ),
        required = listOf("type", "subject", "predicate", "value"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val typeWire = args["type"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val type = MemoryType.entries.firstOrNull { it.wire == typeWire }
            ?: return ToolOutcome.Error("invalid_args", "invalid memory type: $typeWire")
        val subject = args["subject"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val predicate = args["predicate"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val value = args["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (subject.isEmpty() || predicate.isEmpty() || value.isEmpty()) {
            return ToolOutcome.Error("invalid_args", "subject, predicate, and value are required")
        }
        val display = args["display"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: "$subject $predicate: $value"
        val sensitive = args["sensitive"]?.jsonPrimitive?.booleanOrNull ?: false
        val searchTerms = (args["search_terms"] as? kotlinx.serialization.json.JsonArray)
            ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }.orEmpty()
        // In tainted runs, require explicit user approval before even queuing a memory candidate (Issue #17).
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = "local.memory_save",
                    tool = name,
                    target = "${ctx.spaceId.value}/$subject/$predicate",
                    args = args,
                ),
                displaySummary = "Save memory candidate: $display",
            )
        }
        // Model-initiated memory saves NEVER become EXPLICIT/ACTIVE without user confirmation (Issue #17).
        return when (val saved = memoryService.saveFromTool(
            spaceId = ctx.spaceId,
            type = type,
            subject = subject,
            predicate = predicate,
            valueText = value,
            displayText = display,
            sensitivity = if (sensitive) MemorySensitivity.SENSITIVE else MemorySensitivity.NORMAL,
            sourceMessageId = ctx.userMessageId,
            quoteText = ctx.userMessageText,
            searchTerms = searchTerms,
        )) {
            is Outcome.Failure -> ToolOutcome.Error("memory_save_failed", saved.error.detail ?: "failed to save memory")
            is Outcome.Success -> ToolOutcome.Result(
                data = buildJsonObject {
                    put("id", saved.value.id)
                    put("status", saved.value.status.wire)
                    put("scope", saved.value.scope.wire)
                },
                displayText = "Saved candidate [m:${saved.value.id}] (${saved.value.status.wire}): ${saved.value.displayText}",
                provenanceRefs = listOf("m:${saved.value.id}"),
            )
        }
    }
}

/** Updates an existing memory's value and display text in the current space. */
class MemoryUpdateTool(private val memoryService: MemoryToolWriter) : KiraTool {
    override val name = "memory_update"
    override val description = "Update an existing saved memory by ID in the current space."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.MEMORY
    override val inputSchema = objectSchema(
        mapOf(
            "id" to stringProp("Memory ID (e.g. from memory_search or [m:<id>])"),
            "value" to stringProp("Updated value"),
            "display" to stringProp("Updated human-readable summary sentence"),
        ),
        required = listOf("id", "value"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val id = args["id"]?.jsonPrimitive?.contentOrNull?.trim()?.removePrefix("m:").orEmpty()
        val value = args["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val display = args["display"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        if (id.isEmpty() || value.isEmpty()) return ToolOutcome.Error("invalid_args", "id and value are required")
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "local.memory_update", name, "${ctx.spaceId.value}/$id", args),
                displaySummary = "Update memory $id: ${display ?: value}",
            )
        }
        return when (val res = memoryService.updateFromTool(ctx.spaceId, id, value, display)) {
            is Outcome.Failure -> ToolOutcome.Error("memory_update_failed", res.error.detail ?: "failed to update memory")
            is Outcome.Success -> ToolOutcome.Result(
                data = buildJsonObject {
                    put("id", res.value.id)
                    put("display", res.value.displayText)
                    put("status", res.value.status.wire)
                },
                displayText = "Updated memory [m:${res.value.id}]: ${res.value.displayText}",
                provenanceRefs = listOf("m:${res.value.id}"),
            )
        }
    }
}

/** Deletes a saved memory by ID (or by unique search match) in the current space. */
class MemoryDeleteTool(
    private val memoryService: MemoryToolWriter,
    private val retriever: MemoryRetriever,
    private val queryEmbedder: (suspend (String, SpaceId) -> Pair<String, FloatArray>?)? = null,
) : KiraTool {
    override val name = "memory_delete"
    override val description = "Delete/forget a specific saved memory in the current space by ID or search query."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.MEMORY
    override val inputSchema = objectSchema(
        mapOf(
            "id" to stringProp("Exact memory ID (without or with m: prefix)"),
            "query" to stringProp("Search query to locate the memory when ID is unknown"),
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val rawId = args["id"]?.jsonPrimitive?.contentOrNull?.trim()?.removePrefix("m:").orEmpty()
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val targetId = if (rawId.isNotEmpty()) {
            rawId
        } else if (query.isNotEmpty()) {
            val emb = queryEmbedder?.let { e -> runCatching { withTimeoutOrNull(1_000L) { e(query, ctx.spaceId) } }.getOrNull() }
            val hits = retriever.retrieve(ctx.spaceId, query, queryEmbedding = emb, matchAnyTerm = true)
            when {
                hits.isEmpty() -> return ToolOutcome.Error("not_found", "No saved memory matched \"$query\".")
                hits.size == 1 -> hits.single().item.id
                else -> return ToolOutcome.Result(
                    data = buildJsonObject {
                        put("status", "ambiguous")
                        put("candidates", buildJsonArray {
                            hits.take(5).forEach { h ->
                                add(buildJsonObject {
                                    put("id", h.item.id)
                                    put("display", h.item.displayText)
                                })
                            }
                        })
                    },
                    displayText = "Multiple memories matched \"$query\". Call memory_delete with a specific id:\n" +
                        hits.take(5).joinToString("\n") { "- [m:${it.item.id}] ${it.item.displayText}" },
                )
            }
        } else {
            return ToolOutcome.Error("invalid_args", "Either id or query is required")
        }
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "local.memory_delete", name, "${ctx.spaceId.value}/$targetId", buildJsonObject { put("id", targetId) }),
                displaySummary = "Delete memory [m:$targetId]",
            )
        }
        return when (val res = memoryService.forgetFromTool(ctx.spaceId, targetId)) {
            is Outcome.Failure -> ToolOutcome.Error("memory_delete_failed", res.error.detail ?: "failed to delete memory")
            is Outcome.Success -> if (res.value) {
                ToolOutcome.Result(
                    data = buildJsonObject { put("id", targetId); put("deleted", true) },
                    displayText = "Deleted memory [m:$targetId].",
                )
            } else {
                ToolOutcome.Error("not_found", "Memory $targetId not found in this space.")
            }
        }
    }
}

/** Local notes & checklists tools (T-R1-TOOL-01, Issue #17). */
class NoteCreateTool(private val store: KiraStore) : KiraTool {
    override val name = "note_create"
    override val description = "Create a local note in the current space."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = objectSchema(
        mapOf("title" to stringProp("Note title"), "body" to stringProp("Note body text")),
        required = listOf("title"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (title.isEmpty()) return ToolOutcome.Error("invalid_args", "title is required")
        val body = args["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "local.note_create", name, "${ctx.spaceId.value}/$title", args),
                displaySummary = "Create note \"$title\"",
            )
        }
        val note = store.notes.createNote(ctx.spaceId.value, title, body)
        return ToolOutcome.Result(
            data = buildJsonObject { put("id", note.id); put("title", note.title) },
            displayText = "Created note \"${note.title}\" (${note.id})",
        )
    }
}

class NoteListTool(private val store: KiraStore) : KiraTool {
    override val name = "note_list"
    override val description = "List local notes in the current space."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BASE
    override val inputSchema = objectSchema(emptyMap())

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val notes = store.notes.listNotes(ctx.spaceId.value)
        val checklistByNote = store.notes.listChecklistForSpace(ctx.spaceId.value)
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("count", notes.size)
                put("notes", buildJsonArray {
                    notes.forEach { n ->
                        add(buildJsonObject {
                            put("id", n.id)
                            put("title", n.title)
                            put("body", n.body)
                            put("items", buildJsonArray {
                                checklistByNote[n.id].orEmpty().forEach { item ->
                                    add(buildJsonObject {
                                        put("id", item.id)
                                        put("text", item.text)
                                        put("done", item.done != 0L)
                                    })
                                }
                            })
                        })
                    }
                })
            },
            displayText = if (notes.isEmpty()) "No notes in this space." else notes.joinToString("\n") { "- ${it.title} (${it.id})" },
        )
    }
}

class ChecklistAddTool(private val store: KiraStore) : KiraTool {
    override val name = "checklist_add"
    override val description = "Add a checklist item to an existing note in the current space."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = objectSchema(
        mapOf("note_id" to stringProp("Target note ID"), "text" to stringProp("Checklist item text")),
        required = listOf("note_id", "text"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val noteId = args["note_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val text = args["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (noteId.isEmpty() || text.isEmpty()) return ToolOutcome.Error("invalid_args", "note_id and text are required")
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "local.checklist_add", name, "${ctx.spaceId.value}/$noteId", args),
                displaySummary = "Add checklist item to note $noteId",
            )
        }
        return runCatching { store.notes.addChecklistItem(ctx.spaceId.value, noteId, text) }.fold(
            onSuccess = { item ->
                ToolOutcome.Result(
                    data = buildJsonObject { put("id", item.id); put("note_id", item.note_id); put("text", item.text) },
                    displayText = "Added checklist item \"${item.text}\" (${item.id})",
                )
            },
            onFailure = { ToolOutcome.Error("checklist_error", it.message ?: "failed to add item") },
        )
    }
}

class ChecklistToggleTool(private val store: KiraStore) : KiraTool {
    override val name = "checklist_toggle"
    override val description = "Mark a checklist item done or not done."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = objectSchema(
        mapOf(
            "item_id" to stringProp("Checklist item ID"),
            "done" to buildJsonObject { put("type", "boolean") },
        ),
        required = listOf("item_id", "done"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val itemId = args["item_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val done = args["done"]?.jsonPrimitive?.booleanOrNull
        if (itemId.isEmpty() || done == null) return ToolOutcome.Error("invalid_args", "item_id and done are required")
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "local.checklist_toggle", name, "${ctx.spaceId.value}/$itemId", args),
                displaySummary = "Mark checklist item ${if (done) "done" else "open"}",
            )
        }
        if (!store.notes.setChecklistDone(ctx.spaceId.value, itemId, done)) {
            return ToolOutcome.Error("not_found", "No checklist item $itemId in this Space")
        }
        var autoDeletedNoteId: String? = null
        if (done && store.settings.get("app.auto_delete_completed") == "1") {
            val checklistByNote = store.notes.listChecklistForSpace(ctx.spaceId.value)
            val targetNote = checklistByNote.entries.firstOrNull { (_, items) -> items.any { it.id == itemId } }
            if (targetNote != null && targetNote.value.isNotEmpty() && targetNote.value.all { it.done != 0L }) {
                if (store.notes.deleteNote(targetNote.key)) autoDeletedNoteId = targetNote.key
            }
        }
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("item_id", itemId)
                put("done", done)
                if (autoDeletedNoteId != null) put("auto_deleted_note_id", autoDeletedNoteId)
            },
            displayText = if (autoDeletedNoteId != null) {
                "Checklist item $itemId marked done; completed note $autoDeletedNoteId auto-deleted."
            } else {
                "Checklist item $itemId marked ${if (done) "done" else "open"}"
            },
        )
    }
}

/** Updates an existing note's title or body in the current space. */
class NoteUpdateTool(private val store: KiraStore) : KiraTool {
    override val name = "note_update"
    override val description = "Update an existing local note's title or body in the current space."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = objectSchema(
        mapOf(
            "id" to stringProp("Note ID from note_list or note_create"),
            "title" to stringProp("New note title (optional)"),
            "body" to stringProp("New note body text (optional)"),
        ),
        required = listOf("id"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val id = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (id.isEmpty()) return ToolOutcome.Error("invalid_args", "id is required")
        val existing = store.notes.getNote(id)
        if (existing == null || existing.space_id != ctx.spaceId.value) {
            return ToolOutcome.Error("not_found", "Note $id not found in this space.")
        }
        val nextTitle = args["title"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: existing.title
        val nextBody = args["body"]?.jsonPrimitive?.contentOrNull ?: existing.body
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "local.note_update", name, "${ctx.spaceId.value}/$id", buildJsonObject {
                    put("id", id); put("title", nextTitle); put("body", nextBody)
                }),
                displaySummary = "Update note \"$nextTitle\"",
            )
        }
        val updated = store.notes.updateNote(id, nextTitle, nextBody)
        return ToolOutcome.Result(
            data = buildJsonObject { put("id", updated.id); put("title", updated.title) },
            displayText = "Updated note \"${updated.title}\" (${updated.id})",
        )
    }
}

/** Deletes a local note by ID or unique title match in the current space. */
class NoteDeleteTool(private val store: KiraStore) : KiraTool {
    override val name = "note_delete"
    override val description = "Delete a local note (and its checklist items) in the current space by ID or exact title."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = objectSchema(
        mapOf(
            "id" to stringProp("Note ID"),
            "title" to stringProp("Note title (used if id is omitted)"),
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val rawId = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val titleQuery = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val target = if (rawId.isNotEmpty()) {
            store.notes.getNote(rawId)?.takeIf { it.space_id == ctx.spaceId.value }
                ?: return ToolOutcome.Error("not_found", "Note $rawId not found in this space.")
        } else if (titleQuery.isNotEmpty()) {
            val notes = store.notes.listNotes(ctx.spaceId.value)
            val exact = notes.filter { it.title.equals(titleQuery, ignoreCase = true) }
            val matches = exact.ifEmpty { notes.filter { it.title.contains(titleQuery, ignoreCase = true) } }
            when {
                matches.isEmpty() -> return ToolOutcome.Error("not_found", "No note matching \"$titleQuery\" in this space.")
                matches.size == 1 -> matches.single()
                else -> return ToolOutcome.Result(
                    data = buildJsonObject {
                        put("status", "ambiguous")
                        put("candidates", buildJsonArray {
                            matches.forEach { n -> add(buildJsonObject { put("id", n.id); put("title", n.title) }) }
                        })
                    },
                    displayText = "Multiple notes matched \"$titleQuery\". Call note_delete with a specific id:\n" +
                        matches.joinToString("\n") { "- [${it.id}] ${it.title}" },
                )
            }
        } else {
            return ToolOutcome.Error("invalid_args", "Either id or title is required")
        }
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "local.note_delete", name, "${ctx.spaceId.value}/${target.id}", buildJsonObject { put("id", target.id) }),
                displaySummary = "Delete note \"${target.title}\"",
            )
        }
        store.notes.deleteNote(target.id)
        return ToolOutcome.Result(
            data = buildJsonObject { put("id", target.id); put("title", target.title); put("deleted", true) },
            displayText = "Deleted note \"${target.title}\" (${target.id}).",
        )
    }
}

/** Optional user-configured BYOK web search backend (Brave Search, Tavily, Exa, or self-hosted SearXNG). */
data class WebSearchByokConfig(
    /** `"brave"`, `"tavily"`, `"exa"`, or `"searxng"`. */
    val provider: String,
    val apiKey: String = "",
    /** Self-hosted SearXNG origin/base URL (e.g. `http://192.168.1.10:8080` or `https://searx.tailnet.ts.net`). */
    val baseUrl: String? = null,
    /** When true with SearXNG, skips all public search engine fan-out (DDG, Bing, Google News, Wikipedia). */
    val exclusiveMode: Boolean = false,
)

/** One structured open-web search result returned by [WebSearchTool] or provider-native grounding. */
data class WebSearchResultItem(
    val title: String,
    val url: String,
    val snippet: String,
    val source: String,
    val domain: String = extractWebDomain(url),
    val publishedAt: String? = null,
)

internal fun extractWebDomain(url: String): String =
    Origin.parse(url)?.host?.removePrefix("www.") ?: url.substringAfter("://", "").substringBefore('/').removePrefix("www.")

/**
 * True full-internet open-web search tool (`web_search`) working across all providers and models in EN + AR:
 * 1. Optional BYOK Search API (Brave Search / Tavily / Exa) when user configures a key.
 * 2. Direct open-web SERP (`POST https://lite.duckduckgo.com/lite/` + Bing Web RSS) searching GitHub,
 *    StackOverflow, official docs, forums, blogs, product pages, and Arabic/regional sites with zero CAPTCHA.
 * 3. Optional provider-native Google Search Grounding (when user has an enabled Gemini account).
 * 4. Parallel fallback & enrichment via DuckDuckGo Instant Answers, Google News RSS, and Wikipedia API.
 */
class WebSearchTool(
    private val broker: EgressBroker,
    private val byokConfigProvider: (suspend () -> WebSearchByokConfig?)? = null,
    private val googleGroundingProvider: (suspend (query: String, spaceId: SpaceId?, chatId: ChatId?, triggerMessageId: MessageId?) -> List<WebSearchResultItem>)? = null,
) : KiraTool {
    override val name = "web_search"
    override val description = "Search the entire open internet (official docs, GitHub, StackOverflow, forums, blogs, product pages, local sites, and current news in English & Arabic). Returns real URLs, domains, titles, and snippets; follow up with url_read to read any result page in full."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.WEB
    override val inputSchema = objectSchema(
        mapOf(
            "query" to stringProp("Search query in English or Arabic"),
            "limit" to buildJsonObject { put("type", "integer"); put("description", "Max results (default 8, max 12)") },
        ),
        required = listOf("query"),
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val ddgLock = dev.kira.core.common.SimpleLock()
    private var ddgBlockedAt: kotlin.time.TimeSource.Monotonic.ValueTimeMark? = null
    private val ddgSemaphore = kotlinx.coroutines.sync.Semaphore(permits = 2)

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (query.isEmpty()) return ToolOutcome.Error("invalid_args", "query is required")
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 8).coerceIn(1, 12)
        // Guard against covert private-data exfiltration via query parameters after reading private data.
        // Follow-up public searches during a web research turn with no private data accessed run directly.
        if (ctx.privateDataAccessed) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "web.search", name, query.take(160), args),
                displaySummary = "Search the web for \"$query\"",
            )
        }
        val searchOutcome = searchDetailed(query, limit, ctx.spaceId, ctx.chatId, ctx.userMessageId?.let(::MessageId))
        if (searchOutcome.items.isEmpty() && searchOutcome.errorHint != null) {
            return ToolOutcome.Error("searxng_error", searchOutcome.errorHint, retryable = false)
        }
        val items = searchOutcome.items
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("query", query)
                put("count", items.size)
                searchOutcome.errorHint?.let { put("warning", it) }
                put("results", buildJsonArray {
                    items.forEach { item ->
                        add(buildJsonObject {
                            put("title", item.title)
                            put("url", item.url)
                            put("domain", item.domain)
                            put("snippet", item.snippet)
                            put("source", item.source)
                            item.publishedAt?.let { put("published_at", it) }
                        })
                    }
                })
            },
            displayText = if (items.isEmpty()) {
                "No public web search results found for \"$query\"."
            } else {
                items.joinToString("\n") { item ->
                    val pub = item.publishedAt?.let { " ($it)" }.orEmpty()
                    val dom = item.domain.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                    "- [${item.source}$dom] ${item.title}$pub — ${item.snippet.take(260)} (${item.url})"
                }
            },
            tainted = true,
            taintSource = TaintSource.URL_READ,
            provenanceRefs = items.mapNotNull { it.url.takeIf(String::isNotBlank)?.let { u -> "url:$u" } },
        )
    }

    suspend fun searchFormatted(query: String, limit: Int = 8): String {
        val outcome = searchDetailed(query, limit)
        if (outcome.items.isEmpty() && outcome.errorHint != null) {
            return outcome.errorHint
        }
        val items = outcome.items
        return if (items.isEmpty()) {
            "No public web search results found for \"$query\"."
        } else {
            items.joinToString("\n") { item ->
                val pub = item.publishedAt?.let { " ($it)" }.orEmpty()
                val dom = item.domain.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                "- [${item.source}$dom] ${item.title}$pub — ${item.snippet.take(260)} (${item.url})"
            }
        }
    }

    private data class SearchOutcome(
        val items: List<WebSearchResultItem>,
        val errorHint: String? = null,
    )

    suspend fun search(
        query: String,
        limit: Int = 8,
        spaceId: SpaceId? = null,
        chatId: ChatId? = null,
        triggerMessageId: MessageId? = null,
    ): List<WebSearchResultItem> = searchDetailed(query, limit, spaceId, chatId, triggerMessageId).items

    private suspend fun searchDetailed(
        query: String,
        limit: Int = 8,
        spaceId: SpaceId? = null,
        chatId: ChatId? = null,
        triggerMessageId: MessageId? = null,
    ): SearchOutcome = withContext(Dispatchers.Default) {
        coroutineScope {
            val encoded = encodeQueryParam(query)
            val hasArabic = query.any { it in '\u0600'..'\u06FF' }
            val byok = runCatching { byokConfigProvider?.invoke() }.getOrNull()
            val isSearxng = byok != null &&
                byok.provider.trim().equals("searxng", ignoreCase = true) &&
                !byok.baseUrl.isNullOrBlank()

            if (isSearxng && byok!!.exclusiveMode) {
                val res = runCatching {
                    withTimeoutOrNull(10_000L) { searchSearxng(byok, encoded, hasArabic, limit) }
                        ?: SearchOutcome(emptyList(), "SearXNG request timed out.")
                }.getOrElse { err ->
                    SearchOutcome(emptyList(), "SearXNG request failed: ${err.message ?: err::class.simpleName}")
                }
                return@coroutineScope res.copy(
                    items = res.items.distinctBy { canonicalDedupKey(it) }.take(limit),
                )
            }

            val reader = broker.urlReader(maxRedirects = 3, maxBodyBytes = 768L * 1024L)

            val byokJob = async {
                if (byok == null) return@async SearchOutcome(emptyList())
                if (isSearxng) {
                    runCatching {
                        withTimeoutOrNull(8_000L) { searchSearxng(byok, encoded, hasArabic, limit) }
                            ?: SearchOutcome(emptyList())
                    }.getOrDefault(SearchOutcome(emptyList()))
                } else if (byok.apiKey.isBlank()) {
                    SearchOutcome(emptyList())
                } else {
                    val items = runCatching {
                        withTimeoutOrNull(8_000L) { searchByok(reader, byok, query, encoded, limit) }.orEmpty()
                    }.getOrDefault(emptyList())
                    SearchOutcome(items)
                }
            }
            val ddgLiteJob = async {
                runCatching {
                    val isCoolingDown = ddgLock.withLock {
                        val mark = ddgBlockedAt
                        mark != null && mark.elapsedNow().inWholeMilliseconds < 300_000L
                    }
                    if (isCoolingDown) return@runCatching emptyList()
                    ddgSemaphore.acquire()
                    try {
                        val formBody = if (hasArabic) "q=$encoded&kl=xa-ar" else "q=$encoded"
                        val headers = mapOf(
                            "User-Agent" to SERP_USER_AGENT,
                            "Accept" to "text/html,application/xhtml+xml",
                            "Accept-Language" to if (hasArabic) "ar,en-US;q=0.8,en;q=0.7" else "en-US,en;q=0.9,ar;q=0.6",
                        )
                        val liteRes = withTimeoutOrNull(9_000L) {
                            reader.post(
                                url = "https://lite.duckduckgo.com/lite/",
                                body = formBody,
                                contentType = "application/x-www-form-urlencoded",
                                headers = headers,
                            )
                        } as? NetOutcome.Success
                        val liteStatus = liteRes?.value?.status
                        if (liteStatus == 202 || liteStatus == 429) {
                            // Anti-bot challenge detected: enter 5-min DDG cooldown and skip html.duckduckgo.com.
                            ddgLock.withLock { ddgBlockedAt = kotlin.time.TimeSource.Monotonic.markNow() }
                            return@runCatching emptyList()
                        }
                        val liteItems = if (liteRes != null && liteStatus == 200) {
                            parseDuckDuckGoLiteHtml(liteRes.value.body.decodeToString(), maxItems = limit)
                        } else {
                            emptyList()
                        }
                        if (liteItems.isNotEmpty()) return@runCatching liteItems
                        // Fallback to DuckDuckGo HTML endpoint only when Lite returned 200 with empty parse (never on 202/429).
                        if (liteStatus != 200) return@runCatching emptyList()
                        val htmlRes = withTimeoutOrNull(8_000L) {
                            reader.post(
                                url = "https://html.duckduckgo.com/html/",
                                body = formBody,
                                contentType = "application/x-www-form-urlencoded",
                                headers = headers,
                            )
                        } as? NetOutcome.Success ?: return@runCatching emptyList()
                        if (htmlRes.value.status == 202 || htmlRes.value.status == 429) {
                            ddgLock.withLock { ddgBlockedAt = kotlin.time.TimeSource.Monotonic.markNow() }
                            return@runCatching emptyList()
                        }
                        if (htmlRes.value.status != 200) return@runCatching emptyList()
                        parseDuckDuckGoHtml(htmlRes.value.body.decodeToString(), maxItems = limit)
                    } finally {
                        ddgSemaphore.release()
                    }
                }.getOrDefault(emptyList())
            }
            val googleGroundingJob = async {
                val provider = googleGroundingProvider ?: return@async emptyList()
                runCatching {
                    withTimeoutOrNull(10_000L) { provider(query, spaceId, chatId, triggerMessageId) }.orEmpty()
                }.getOrDefault(emptyList())
            }
            val bingWebJob = async {
                // Bing Web RSS returns 0 items for setlang=ar and unrelated English results without it; use only for non-Arabic queries.
                if (hasArabic) return@async emptyList()
                runCatching {
                    val url = "https://www.bing.com/search?q=$encoded&format=rss&setlang=en&cc=US"
                    val res = withTimeoutOrNull(8_000L) {
                        reader.read(
                            url,
                            headers = mapOf("User-Agent" to SERP_USER_AGENT),
                        )
                    } as? NetOutcome.Success ?: return@runCatching emptyList()
                    if (res.value.status !in 200..299) return@runCatching emptyList()
                    parseBingWebRss(res.value.body.decodeToString(), maxItems = limit.coerceAtMost(6))
                }.getOrDefault(emptyList())
            }
            val ddgInstantJob = async {
                runCatching {
                    val url = "https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1"
                    val res = withTimeoutOrNull(6_000L) {
                        reader.read(url, headers = mapOf("User-Agent" to SERP_USER_AGENT))
                    } as? NetOutcome.Success ?: return@runCatching emptyList()
                    parseDuckDuckGo(res.value.body.decodeToString())
                }.getOrDefault(emptyList())
            }
            val newsJob = async {
                runCatching {
                    val locale = if (hasArabic) "hl=ar&gl=EG&ceid=EG:ar" else "hl=en-US&gl=US&ceid=US:en"
                    val url = "https://news.google.com/rss/search?q=$encoded&$locale"
                    val res = withTimeoutOrNull(8_000L) {
                        reader.read(
                            url,
                            headers = mapOf(
                                "User-Agent" to SERP_USER_AGENT,
                                "Accept" to "application/rss+xml, application/xml, text/xml",
                                "Accept-Language" to if (hasArabic) "ar-EG,ar;q=0.9,en;q=0.6" else "en-US,en;q=0.9",
                            ),
                        )
                    } as? NetOutcome.Success ?: return@runCatching emptyList()
                    parseGoogleNewsRss(res.value.body.decodeToString(), maxItems = limit.coerceAtMost(4))
                }.getOrDefault(emptyList())
            }
            val wikiJob = async {
                runCatching {
                    val lang = if (hasArabic) "ar" else "en"
                    val url = "https://$lang.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&utf8=&format=json&srlimit=3"
                    val res = withTimeoutOrNull(6_000L) {
                        reader.read(url, headers = mapOf("User-Agent" to "KiraBot/1.0 (https://github.com/kira-bots/kirabot)"))
                    } as? NetOutcome.Success ?: return@runCatching emptyList()
                    parseWikipedia(res.value.body.decodeToString(), lang)
                }.getOrDefault(emptyList())
            }

            // Priority order: BYOK open-web API -> DuckDuckGo Lite full-web SERP -> Google Grounding -> Bing Web SERP -> Instant Answers -> News -> Wikipedia.
            val byokOutcome = byokJob.await()
            val primaryOpenWeb = byokOutcome.items + ddgLiteJob.await() + googleGroundingJob.await() + bingWebJob.await()
            val enrichment = ddgInstantJob.await() + newsJob.await() + wikiJob.await()
            val combined = if (primaryOpenWeb.size >= limit) {
                // Keep top open-web results plus at most 2 enrichment hits (e.g., instant answer or breaking news) when relevant.
                primaryOpenWeb.take((limit - 2).coerceAtLeast(1)) + enrichment.take(2) + primaryOpenWeb.drop((limit - 2).coerceAtLeast(1))
            } else {
                primaryOpenWeb + enrichment
            }
            SearchOutcome(
                items = combined.distinctBy { canonicalDedupKey(it) }.take(limit),
                errorHint = byokOutcome.errorHint,
            )
        }
    }

    /**
     * Queries a user-configured self-hosted SearXNG instance through [EgressBroker.client] under
     * [EgressPurpose.SEARCH], allowing LAN/localhost/Tailscale endpoints without weakening [SsrfGuard] for `url_read`.
     */
    private suspend fun searchSearxng(
        cfg: WebSearchByokConfig,
        encodedQuery: String,
        hasArabic: Boolean,
        limit: Int,
    ): SearchOutcome {
        val base = cfg.baseUrl?.trim()?.trimEnd('/').orEmpty()
        val origin = Origin.parse(base)
            ?: return SearchOutcome(emptyList(), "Invalid SearXNG base URL: \"$base\".")
        val client = broker.client(EgressPurpose.SEARCH, origin)
        val lang = if (hasArabic) "ar" else "en"
        val url = "$base/search?q=$encodedQuery&format=json&language=$lang"
        val response = client.get(url) {
            header("Accept", "application/json")
            header("User-Agent", "KiraBot/1.0")
            if (cfg.apiKey.isNotBlank()) {
                header("Authorization", "Bearer ${cfg.apiKey.trim()}")
            }
        }
        val status = response.status.value
        if (status == 403) {
            return SearchOutcome(
                items = emptyList(),
                errorHint = SEARXNG_FORBIDDEN_HINT,
            )
        }
        if (status !in 200..299) {
            return SearchOutcome(
                items = emptyList(),
                errorHint = "SearXNG returned HTTP $status.",
            )
        }
        val bodyText = run {
            val channel = response.bodyAsChannel()
            val maxBytes = 768 * 1024
            val out = ByteArray(maxBytes)
            val chunk = ByteArray(8 * 1024)
            var total = 0
            while (total < maxBytes) {
                val n = channel.readAvailable(chunk, 0, minOf(chunk.size, maxBytes - total))
                if (n <= 0) break
                chunk.copyInto(out, destinationOffset = total, startIndex = 0, endIndex = n)
                total += n
            }
            out.decodeToString(0, total)
        }
        val root = runCatching { json.parseToJsonElement(bodyText).jsonObject }.getOrNull()
            ?: return SearchOutcome(emptyList(), "SearXNG returned invalid JSON response.")
        val items = root["results"]?.jsonArray.orEmpty().take(limit).mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val link = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val content = obj["content"]?.jsonPrimitive?.contentOrNull
                ?.replace(HTML_TAG_REGEX, "")
                ?.let(::decodeXmlEntities)
                ?.trim()
                .orEmpty()
            val engine = obj["engine"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val published = obj["publishedDate"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            if (title.isEmpty() || link.isEmpty()) {
                null
            } else {
                WebSearchResultItem(
                    title = title,
                    url = link,
                    snippet = content.ifBlank { title }.take(340),
                    source = if (engine != null) "SearXNG ($engine)" else "SearXNG",
                    publishedAt = published,
                )
            }
        }
        return SearchOutcome(items = items)
    }

    private suspend fun searchByok(
        reader: dev.kira.security.net.UrlReader,
        cfg: WebSearchByokConfig,
        query: String,
        encodedQuery: String,
        limit: Int,
    ): List<WebSearchResultItem> = when (cfg.provider.trim().lowercase()) {
        "brave" -> {
            val url = "https://api.search.brave.com/res/v1/web/search?q=$encodedQuery&count=${limit.coerceAtMost(10)}"
            val res = reader.read(
                url,
                headers = mapOf(
                    "Accept" to "application/json",
                    "X-Subscription-Token" to cfg.apiKey,
                ),
            ) as? NetOutcome.Success ?: return emptyList()
            if (res.value.status !in 200..299) return emptyList()
            val root = runCatching { json.parseToJsonElement(res.value.body.decodeToString()).jsonObject }.getOrNull() ?: return emptyList()
            ((root["web"] as? JsonObject)?.get("results")?.jsonArray).orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val link = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val desc = obj["description"]?.jsonPrimitive?.contentOrNull?.replace(HTML_TAG_REGEX, "")?.let(::decodeXmlEntities)?.trim().orEmpty()
                if (title.isEmpty() || link.isEmpty()) null
                else WebSearchResultItem(title = title, url = link, snippet = desc.ifBlank { title }.take(340), source = "Brave Search")
            }
        }
        "tavily" -> {
            val body = buildJsonObject {
                put("api_key", cfg.apiKey)
                put("query", query)
                put("max_results", limit.coerceAtMost(10))
                put("search_depth", "basic")
            }.toString()
            val res = reader.post("https://api.tavily.com/search", body, "application/json") as? NetOutcome.Success ?: return emptyList()
            if (res.value.status !in 200..299) return emptyList()
            val root = runCatching { json.parseToJsonElement(res.value.body.decodeToString()).jsonObject }.getOrNull() ?: return emptyList()
            root["results"]?.jsonArray.orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val link = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val desc = obj["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (title.isEmpty() || link.isEmpty()) null
                else WebSearchResultItem(title = title, url = link, snippet = desc.ifBlank { title }.take(340), source = "Tavily")
            }
        }
        "exa" -> {
            val body = buildJsonObject {
                put("query", query)
                put("numResults", limit.coerceAtMost(10))
                put("contents", buildJsonObject { put("highlights", true) })
            }.toString()
            val res = reader.post(
                "https://api.exa.ai/search",
                body,
                "application/json",
                headers = mapOf("x-api-key" to cfg.apiKey),
            ) as? NetOutcome.Success ?: return emptyList()
            if (res.value.status !in 200..299) return emptyList()
            val root = runCatching { json.parseToJsonElement(res.value.body.decodeToString()).jsonObject }.getOrNull() ?: return emptyList()
            root["results"]?.jsonArray.orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val link = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val highlights = obj["highlights"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }?.joinToString(" ").orEmpty()
                val desc = highlights.ifBlank { obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }.trim()
                if (title.isEmpty() || link.isEmpty()) null
                else WebSearchResultItem(title = title, url = link, snippet = desc.ifBlank { title }.take(340), source = "Exa")
            }
        }
        else -> emptyList()
    }

    internal fun parseDuckDuckGoLiteHtml(html: String, maxItems: Int): List<WebSearchResultItem> {
        val links = DDG_LITE_LINK_A.findAll(html).toList().ifEmpty { DDG_LITE_LINK_B.findAll(html).toList() }
        if (links.isEmpty()) return emptyList()
        val snippets = DDG_LITE_SNIPPET.findAll(html).map { m ->
            m.groupValues[1].replace(HTML_TAG_REGEX, " ").let(::decodeXmlEntities).replace(MULTI_SPACE_REGEX, " ").trim()
        }.toList()
        val out = mutableListOf<WebSearchResultItem>()
        for ((idx, m) in links.withIndex()) {
            if (out.size >= maxItems) break
            val rawHref = decodeXmlEntities(m.groupValues[1]).trim()
            val url = unwrapDdgRedirect(rawHref)
            if (!url.startsWith("http://") && !url.startsWith("https://")) continue
            // Skip DuckDuckGo internal ad/tracker links.
            if (url.contains("duckduckgo.com/y.js")) continue
            val title = m.groupValues[2].replace(HTML_TAG_REGEX, "").let(::decodeXmlEntities).replace(MULTI_SPACE_REGEX, " ").trim()
            if (title.isEmpty()) continue
            val snippet = snippets.getOrNull(idx).orEmpty().ifBlank { title }.take(340)
            out += WebSearchResultItem(
                title = title,
                url = url,
                snippet = snippet,
                source = "Web",
            )
        }
        return out
    }

    internal fun parseDuckDuckGoHtml(html: String, maxItems: Int): List<WebSearchResultItem> {
        val links = DDG_HTML_LINK_A.findAll(html).toList().ifEmpty { DDG_HTML_LINK_B.findAll(html).toList() }
        if (links.isEmpty()) return emptyList()
        val snippets = DDG_HTML_SNIPPET.findAll(html).map { m ->
            m.groupValues[1].replace(HTML_TAG_REGEX, " ").let(::decodeXmlEntities).replace(MULTI_SPACE_REGEX, " ").trim()
        }.toList()
        val out = mutableListOf<WebSearchResultItem>()
        for ((idx, m) in links.withIndex()) {
            if (out.size >= maxItems) break
            val rawHref = decodeXmlEntities(m.groupValues[1]).trim()
            val url = unwrapDdgRedirect(rawHref)
            if (!url.startsWith("http://") && !url.startsWith("https://")) continue
            val title = m.groupValues[2].replace(HTML_TAG_REGEX, "").let(::decodeXmlEntities).replace(MULTI_SPACE_REGEX, " ").trim()
            if (title.isEmpty()) continue
            val snippet = snippets.getOrNull(idx).orEmpty().ifBlank { title }.take(340)
            out += WebSearchResultItem(
                title = title,
                url = url,
                snippet = snippet,
                source = "Web",
            )
        }
        return out
    }

    internal fun unwrapDdgRedirect(rawHref: String): String {
        val href = when {
            rawHref.startsWith("//") -> "https:$rawHref"
            else -> rawHref
        }
        if (href.contains("duckduckgo.com/y.js") || href.contains("ad_domain=")) return ""
        val marker = "uddg="
        val idx = href.indexOf(marker)
        if (idx < 0) return href
        val encoded = href.substring(idx + marker.length).substringBefore('&')
        return percentDecodeUtf8(encoded).takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: href
    }

    private fun parseBingWebRss(xml: String, maxItems: Int): List<WebSearchResultItem> {
        val out = mutableListOf<WebSearchResultItem>()
        val itemRegex = Regex("<item>([\\s\\S]*?)</item>", setOf(RegexOption.IGNORE_CASE))
        for (match in itemRegex.findAll(xml)) {
            if (out.size >= maxItems) break
            val block = match.groupValues[1]
            val title = extractXmlTag(block, "title").let(::decodeXmlEntities).trim()
            val link = extractXmlTag(block, "link").let(::decodeXmlEntities).trim()
            val desc = extractXmlTag(block, "description").replace(HTML_TAG_REGEX, "").let(::decodeXmlEntities).trim()
            val pubDate = extractXmlTag(block, "pubDate").trim().takeIf { it.isNotEmpty() }
            if (title.isNotEmpty() && (link.startsWith("http://") || link.startsWith("https://"))) {
                out += WebSearchResultItem(
                    title = title,
                    url = link,
                    snippet = desc.ifBlank { title }.take(340),
                    source = "Bing Web",
                    publishedAt = pubDate,
                )
            }
        }
        return out
    }

    private fun parseDuckDuckGo(raw: String): List<WebSearchResultItem> {
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return emptyList()
        val out = mutableListOf<WebSearchResultItem>()
        val answer = obj["Answer"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (answer.isNotEmpty()) {
            out += WebSearchResultItem(
                title = obj["Heading"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Instant Answer",
                url = obj["AbstractURL"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                snippet = answer,
                source = "DuckDuckGo",
            )
        }
        val abstractText = obj["AbstractText"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val abstractUrl = obj["AbstractURL"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (abstractText.isNotEmpty()) {
            out += WebSearchResultItem(
                title = obj["Heading"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Summary",
                url = abstractUrl,
                snippet = abstractText.take(360),
                source = obj["AbstractSource"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "DuckDuckGo",
            )
        }
        obj["RelatedTopics"]?.jsonArray.orEmpty().take(3).forEach { el ->
            val topic = el as? JsonObject ?: return@forEach
            val text = topic["Text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val url = topic["FirstURL"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (text.isNotEmpty() && url.isNotEmpty()) {
                out += WebSearchResultItem(
                    title = text.substringBefore(" - ").take(90),
                    url = url,
                    snippet = text.take(260),
                    source = "DuckDuckGo",
                )
            }
        }
        return out
    }

    private fun parseGoogleNewsRss(xml: String, maxItems: Int): List<WebSearchResultItem> {
        val out = mutableListOf<WebSearchResultItem>()
        val itemRegex = Regex("<item>([\\s\\S]*?)</item>", setOf(RegexOption.IGNORE_CASE))
        for (match in itemRegex.findAll(xml)) {
            if (out.size >= maxItems) break
            val block = match.groupValues[1]
            val title = extractXmlTag(block, "title").let(::decodeXmlEntities).trim()
            val link = extractXmlTag(block, "link").let(::decodeXmlEntities).trim()
            val pubDate = extractXmlTag(block, "pubDate").trim().takeIf { it.isNotEmpty() }
            val source = extractXmlTag(block, "source").let(::decodeXmlEntities).trim().ifEmpty { "Google News" }
            val sourceUrl = GOOGLE_NEWS_SOURCE_URL.find(block)?.groupValues?.get(1)?.let(::decodeXmlEntities)?.trim().orEmpty()
            val publisherDomain = sourceUrl.takeIf { it.isNotBlank() }?.let(::extractWebDomain)?.takeIf { it.isNotBlank() }
                ?: extractWebDomain(link)
            if (title.isNotEmpty() && link.isNotEmpty()) {
                out += WebSearchResultItem(
                    title = title,
                    url = link,
                    snippet = title,
                    source = source,
                    domain = publisherDomain,
                    publishedAt = pubDate,
                )
            }
        }
        return out
    }

    private fun parseWikipedia(raw: String, lang: String): List<WebSearchResultItem> {
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return emptyList()
        val hits = (obj["query"] as? JsonObject)?.get("search")?.jsonArray.orEmpty()
        return hits.mapNotNull { el ->
            val item = el as? JsonObject ?: return@mapNotNull null
            val title = item["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val pageId = item["pageid"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val rawSnippet = item["snippet"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val snippet = rawSnippet.replace(HTML_TAG_REGEX, "").let(::decodeXmlEntities).trim()
            if (title.isEmpty() || pageId.isEmpty()) return@mapNotNull null
            WebSearchResultItem(
                title = title,
                url = "https://$lang.wikipedia.org/?curid=$pageId",
                snippet = snippet.take(300),
                source = "Wikipedia ($lang)",
            )
        }
    }

    private fun canonicalDedupKey(item: WebSearchResultItem): String =
        item.url.trim().trimEnd('/').lowercase().ifBlank { item.title.trim().lowercase() }

    private fun extractXmlTag(xml: String, tag: String): String {
        val regex = Regex("<$tag(?:\\s[^>]*)?>([\\s\\S]*?)</$tag>", setOf(RegexOption.IGNORE_CASE))
        val inner = regex.find(xml)?.groupValues?.get(1).orEmpty()
        return inner.removePrefix("<![CDATA[").removeSuffix("]]>")
    }

    private fun decodeXmlEntities(text: String): String = text
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&apos;", "'")
        .replace("&nbsp;", " ")

    private fun percentDecodeUtf8(input: String): String {
        val bytes = ArrayList<Byte>(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '%' && i + 2 < input.length) {
                val hi = hexNibble(input[i + 1])
                val lo = hexNibble(input[i + 2])
                if (hi >= 0 && lo >= 0) {
                    bytes.add(((hi shl 4) or lo).toByte())
                    i += 3
                    continue
                }
            }
            if (ch == '+') {
                bytes.add(' '.code.toByte())
                i++
            } else {
                ch.toString().encodeToByteArray().forEach { bytes.add(it) }
                i++
            }
        }
        return bytes.toByteArray().decodeToString()
    }

    private fun hexNibble(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private fun encodeQueryParam(value: String): String = buildString {
        for (b in value.encodeToByteArray()) {
            val c = b.toInt() and 0xFF
            when {
                (c in 'a'.code..'z'.code) || (c in 'A'.code..'Z'.code) || (c in '0'.code..'9'.code) ||
                    c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code -> append(c.toChar())
                c == ' '.code -> append('+')
                else -> {
                    append('%')
                    append("0123456789ABCDEF"[c shr 4])
                    append("0123456789ABCDEF"[c and 0x0F])
                }
            }
        }
    }

    companion object {
        const val BYOK_PROVIDER_SETTING = "web_search.byok.provider"
        const val BYOK_KEY_SECRET_REF = "web_search.byok.api_key"
        const val BYOK_BASE_URL_SETTING = "web_search.byok.base_url"
        const val BYOK_EXCLUSIVE_SETTING = "web_search.byok.exclusive"
        const val SEARXNG_FORBIDDEN_HINT =
            "SearXNG returned HTTP 403 Forbidden. Enable JSON output in your SearXNG settings.yml by adding '- json' under search.formats, then restart SearXNG."
        private const val SERP_USER_AGENT =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"
        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private val DDG_LITE_LINK_A = Regex(
            """<a[^>]*class=['"][^'"]*result-link[^'"]*['"][^>]*href=['"]([^'"]+)['"][^>]*>([\s\S]*?)</a>""",
            setOf(RegexOption.IGNORE_CASE),
        )
        private val DDG_LITE_LINK_B = Regex(
            """<a[^>]*href=['"]([^'"]+)['"][^>]*class=['"][^'"]*result-link[^'"]*['"][^>]*>([\s\S]*?)</a>""",
            setOf(RegexOption.IGNORE_CASE),
        )
        private val DDG_LITE_SNIPPET = Regex(
            """<td[^>]*class=['"][^'"]*result-snippet[^'"]*['"][^>]*>([\s\S]*?)</td>""",
            setOf(RegexOption.IGNORE_CASE),
        )
        private val DDG_HTML_LINK_A = Regex(
            """<a[^>]*class=['"][^'"]*result__a[^'"]*['"][^>]*href=['"]([^'"]+)['"][^>]*>([\s\S]*?)</a>""",
            setOf(RegexOption.IGNORE_CASE),
        )
        private val DDG_HTML_LINK_B = Regex(
            """<a[^>]*href=['"]([^'"]+)['"][^>]*class=['"][^'"]*result__a[^'"]*['"][^>]*>([\s\S]*?)</a>""",
            setOf(RegexOption.IGNORE_CASE),
        )
        private val DDG_HTML_SNIPPET = Regex(
            """<a[^>]*class=['"][^'"]*result__snippet[^'"]*['"][^>]*>([\s\S]*?)</a>""",
            setOf(RegexOption.IGNORE_CASE),
        )
        private val GOOGLE_NEWS_SOURCE_URL = Regex(
            """<source[^>]*url=['"]([^'"]+)['"]""",
            setOf(RegexOption.IGNORE_CASE),
        )
    }
}

/**
 * SSRF-guarded URL reader tool (T-R1-TOOL-02, AT-SEC-14/19).
 * Uses [EgressBroker.urlReader], extracts readable text via [HtmlReadability] (200 KB cap),
 * and ALWAYS taints the run with [TaintSource.URL_READ].
 */
class UrlReadTool(private val broker: EgressBroker) : KiraTool {
    override val name = "url_read"
    override val description = "Fetch and read a public web page (SSRF-guarded, read-only)."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.WEB
    override val inputSchema = objectSchema(
        mapOf("url" to stringProp("Public http(s) URL to read")),
        required = listOf("url"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val url = args["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (url.isEmpty()) return ToolOutcome.Error("invalid_args", "url is required")
        // Block covert exfiltration through url_read after private data access, or to unapproved URLs when tainted (Issue #17).
        // Exact URLs returned by web_search in this run (or written directly by the user) may be opened without approval spam.
        val normalizedUrl = normalizeAllowedWebUrl(url)
        val allowedFromSearchOrUser = normalizedUrl.isNotEmpty() && normalizedUrl in ctx.allowedWebUrls
        if (ctx.privateDataAccessed || (ctx.isTainted && !allowedFromSearchOrUser)) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "web.url_read", name, url.take(200), args),
                displaySummary = "Fetch external URL after private/untrusted context: $url",
            )
        }
        val reader = broker.urlReader(maxRedirects = 5, maxBodyBytes = 2L * 1024 * 1024)
        return when (val res = reader.read(url).toKiraOutcome()) {
            is Outcome.Failure -> ToolOutcome.Error("url_read_blocked", res.error.detail ?: "URL could not be read")
            is Outcome.Success -> {
                val raw = res.value.body.decodeToString()
                val isHtml = res.value.contentType?.contains("html", ignoreCase = true) == true || raw.trimStart().startsWith("<")
                val extracted = if (isHtml) {
                    HtmlReadability.extract(raw, maxChars = 200_000)
                } else {
                    val trunc = raw.length > 200_000
                    HtmlReadability.ExtractedPage(title = null, text = if (trunc) raw.take(200_000) else raw, truncated = trunc)
                }
                ToolOutcome.Result(
                    data = buildJsonObject {
                        put("final_url", res.value.finalUrl)
                        put("status", res.value.status)
                        if (extracted.title != null) put("title", extracted.title)
                        put("text", extracted.text)
                        put("truncated", extracted.truncated || res.value.truncated)
                    },
                    displayText = buildString {
                        if (extracted.title != null) appendLine("# ${extracted.title}")
                        appendLine("Source: ${res.value.finalUrl}")
                        append(extracted.text)
                    },
                    tainted = true,
                    taintSource = TaintSource.URL_READ,
                    provenanceRefs = listOf("url:${res.value.finalUrl}"),
                )
            }
        }
    }
}

/** Registers the full R1 native tool suite (T-R1-TOOL-01 & T-R1-TOOL-02). */
fun registerNativeTools(
    registry: ToolRegistrar,
    store: KiraStore,
    memoryService: MemoryToolWriter,
    retriever: MemoryRetriever,
    egressBroker: EgressBroker,
    clock: KiraClock = KiraClock.System,
    queryEmbedder: (suspend (String, SpaceId) -> Pair<String, FloatArray>?)? = null,
    webSearchByokConfig: (suspend () -> WebSearchByokConfig?)? = null,
    webSearchGrounding: (suspend (query: String, spaceId: SpaceId?, chatId: ChatId?, triggerMessageId: MessageId?) -> List<WebSearchResultItem>)? = null,
) {
    listOf(
        CalculatorTool(),
        DateTimeTool(clock),
        HistorySearchTool(store),
        MemorySearchTool(retriever, queryEmbedder),
        MemorySaveTool(memoryService),
        MemoryUpdateTool(memoryService),
        MemoryDeleteTool(memoryService, retriever, queryEmbedder),
        NoteCreateTool(store),
        NoteListTool(store),
        NoteUpdateTool(store),
        NoteDeleteTool(store),
        ChecklistAddTool(store),
        ChecklistToggleTool(store),
        WebSearchTool(egressBroker, webSearchByokConfig, webSearchGrounding),
        UrlReadTool(egressBroker),
    ).forEach(registry::register)
}
