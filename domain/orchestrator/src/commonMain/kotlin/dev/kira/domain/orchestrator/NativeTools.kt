package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.SearchQuery
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.net.EgressBroker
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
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
                                store.notes.listChecklist(n.id).forEach { item ->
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
        return ToolOutcome.Result(
            data = buildJsonObject { put("item_id", itemId); put("done", done) },
            displayText = "Checklist item $itemId marked ${if (done) "done" else "open"}",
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
        // Block covert exfiltration through url_read after untrusted content or private data access (Issue #17).
        if (ctx.isTainted || ctx.privateDataAccessed) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "web.url_read", name, url.take(200), args),
                displaySummary = "Fetch external URL after private/untrusted context: $url",
            )
        }
        val reader = broker.urlReader(maxRedirects = 5, maxBodyBytes = 2L * 1024 * 1024)
        return when (val res = reader.read(url)) {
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
) {
    listOf(
        CalculatorTool(),
        DateTimeTool(clock),
        HistorySearchTool(store),
        MemorySearchTool(retriever, queryEmbedder),
        MemorySaveTool(memoryService),
        NoteCreateTool(store),
        NoteListTool(store),
        ChecklistAddTool(store),
        ChecklistToggleTool(store),
        UrlReadTool(egressBroker),
    ).forEach(registry::register)
}
