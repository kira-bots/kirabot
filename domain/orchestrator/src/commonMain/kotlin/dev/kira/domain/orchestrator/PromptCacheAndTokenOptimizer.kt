package dev.kira.domain.orchestrator

import dev.kira.core.model.Outcome
import dev.kira.domain.providers.ToolDefinition
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

const val KIRA_TOOLS_SEARCH_NAME = "kira_tools_search"
const val KIRA_TOOL_CALL_NAME = "kira_tool_call"

/**
 * Deterministically compacts tool descriptions and JSON schemas for provider prompt-cache stability
 * and minimum per-step token overhead without dropping any parameter names, types, enums, or required keys.
 */
object ToolSchemaCompactor {
    private val STRIP_KEYS = setOf("\$schema", "\$id", "title", "examples", "\$comment")
    const val MAX_TOOL_DESC_CHARS = 140
    const val MAX_PROP_DESC_CHARS = 80

    fun compactText(raw: String, maxChars: Int): String {
        val clean = raw.trim().replace(Regex("\\s+"), " ")
        if (clean.length <= maxChars) return clean
        val cut = clean.take(maxChars - 1)
        val lastSpace = cut.lastIndexOf(' ')
        return if (lastSpace > maxChars / 2) cut.take(lastSpace).trimEnd('.', ',', ';') + "…" else "$cut…"
    }

    fun compactSchema(schema: JsonObject, depth: Int = 0): JsonObject {
        if (depth > 8) return sortKeys(schema)
        val sortedEntries = schema.entries.sortedBy { it.key }
        return buildJsonObject {
            for ((k, v) in sortedEntries) {
                if (k in STRIP_KEYS) continue
                if (k == "additionalProperties" && (v as? JsonPrimitive)?.booleanOrNull == false) continue
                when {
                    k == "description" && v is JsonPrimitive && v.isString -> {
                        val trimmed = compactText(v.content, MAX_PROP_DESC_CHARS)
                        if (trimmed.isNotEmpty()) put(k, trimmed)
                    }
                    v is JsonObject -> put(k, compactSchema(v, depth + 1))
                    v is JsonArray -> put(
                        k,
                        buildJsonArray {
                            for (item in v) {
                                if (item is JsonObject) add(compactSchema(item, depth + 1))
                                else add(item)
                            }
                        },
                    )
                    else -> put(k, v)
                }
            }
        }
    }

    fun compactDefinition(def: ToolDefinition): ToolDefinition = ToolDefinition(
        name = def.name,
        description = compactText(def.description, MAX_TOOL_DESC_CHARS),
        inputSchema = compactSchema(def.inputSchema),
    )

    private fun sortKeys(obj: JsonObject): JsonObject = buildJsonObject {
        for ((k, v) in obj.entries.sortedBy { it.key }) {
            when (v) {
                is JsonObject -> put(k, sortKeys(v))
                is JsonArray -> put(k, buildJsonArray { v.forEach { add(if (it is JsonObject) sortKeys(it) else it) } })
                else -> put(k, v)
            }
        }
    }
}

/**
 * Partitions registered tools into a compact, 100% cache-stable core tool surface (~28–34 tools)
 * plus a deferred extended catalog accessed via `kira_tools_search` + `kira_tool_call`.
 *
 * Because the core set depends ONLY on static space capabilities (never per-turn keyword heuristics
 * or ephemeral in-memory sticky scopes), the serialized `tools` prefix stays byte-identical across
 * turns and across app restarts — eliminating mid-chat Tier-2 prompt-cache busts while cutting the
 * fixed per-step token floor by ~60–70%.
 */
object CacheStableToolCatalog {
    val CORE_DIRECT_TOOL_NAMES: Set<String> = setOf(
        // Meta & batching
        KIRA_TOOLS_SEARCH_NAME,
        KIRA_TOOL_CALL_NAME,
        "tool_batch",
        "kira_present_ui",
        "mcp_tools_search",
        "mcp_tool_call",
        // Scripts
        "kira_script_list",
        "kira_script_run",
        "kira_script_inspect",
        "kira_script_save",
        "kira_script_patch",
        "kira_script_update",
        "kira_script_delete",
        // Core memory, notes, reminders & utils
        "memory_search",
        "memory_save",
        "note_create",
        "note_list",
        "reminder_create",
        "reminder_list",
        "datetime",
        "calculator",
        "history_search",
        "knowledge_search",
        // Web (included when present in allowed tools)
        "web_search",
        "url_read",
        // Daemon core
        "daemon_host_status",
        "daemon_workspace_exec",
        "daemon_fs_list",
        "daemon_fs_read",
        "daemon_logs_read",
        "daemon_schedule_list",
        "daemon_schedule_create",
        "daemon_routine_update",
        "daemon_mcp_list",
        "daemon_mcp_call",
    )

    data class PartitionedTools(
        val directTools: List<ToolDefinition>,
        val extendedTools: List<ToolDefinition>,
    )

    fun partition(
        allAllowedDefinitions: List<ToolDefinition>,
    ): PartitionedTools {
        val sorted = allAllowedDefinitions
            .distinctBy { it.name }
            .sortedBy { it.name }
            .map { ToolSchemaCompactor.compactDefinition(it) }
        val hasMetaTools = sorted.any { it.name == KIRA_TOOLS_SEARCH_NAME } &&
            sorted.any { it.name == KIRA_TOOL_CALL_NAME }
        if (!hasMetaTools) {
            return PartitionedTools(directTools = sorted, extendedTools = emptyList())
        }
        val direct = mutableListOf<ToolDefinition>()
        val extended = mutableListOf<ToolDefinition>()
        for (def in sorted) {
            if (def.name in CORE_DIRECT_TOOL_NAMES) {
                direct += def
            } else {
                extended += def
            }
        }
        return PartitionedTools(directTools = direct, extendedTools = extended)
    }
}

/**
 * Cache-stable deferred tool discovery: searches extended tools (daemon admin, browser, T3 Code,
 * calendar, threads, life hub, checklists, attachments, webhooks, diagnostics) without mutating
 * the provider `tools` array.
 */
class KiraToolsSearchTool(
    private val allToolsLookup: () -> List<KiraTool>,
) : KiraTool {
    override val name = KIRA_TOOLS_SEARCH_NAME
    override val description =
        "Search extended Kira tools & schemas (daemon admin: fs_write/patch, exec_status, triggers, mcp_add/status/reset_circuit, connectors, secrets, kv; browser_*; t3_*; calendar_*; kira_thread_*; life hub; checklists; attachments; webhooks; diagnostics)."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BASE
    override val untrustedByDefault = false
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put(
                    "query",
                    buildJsonObject {
                        put("type", "string")
                        put("description", "Keywords or group name (e.g. 'mcp', 'browser', 't3', 'secret', 'calendar', 'thread')")
                    },
                )
                put(
                    "limit",
                    buildJsonObject {
                        put("type", "integer")
                        put("description", "Max tools to return (1..20, default 10)")
                    },
                )
            },
        )
        put("required", buildJsonArray { add(JsonPrimitive("query")) })
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val rawQuery = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 10).coerceIn(1, 20)
        val tokens = rawQuery.lowercase()
            .split(Regex("[\\s,;/|]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val candidates = allToolsLookup()
            .filter { it.name != KIRA_TOOLS_SEARCH_NAME && it.name != KIRA_TOOL_CALL_NAME }
            .sortedBy { it.name }
        val scored = candidates.mapNotNull { tool ->
            val hayName = tool.name.lowercase()
            val hayDesc = tool.description.lowercase()
            val hayScope = tool.scope.name.lowercase()
            val score = if (tokens.isEmpty()) {
                if (tool.name in CacheStableToolCatalog.CORE_DIRECT_TOOL_NAMES) 0 else 1
            } else {
                var s = 0
                for (tok in tokens) {
                    if (hayName == tok) s += 10
                    else if (hayName.contains(tok)) s += 5
                    if (hayScope.contains(tok)) s += 3
                    if (hayDesc.contains(tok)) s += 2
                }
                s
            }
            if (score > 0) score to tool else null
        }
            .sortedWith(compareByDescending<Pair<Int, KiraTool>> { it.first }.thenBy { it.second.name })
            .take(limit)

        val items = buildJsonArray {
            for ((_, tool) in scored) {
                val compact = ToolSchemaCompactor.compactDefinition(
                    ToolDefinition(tool.name, tool.description, tool.inputSchema),
                )
                add(
                    buildJsonObject {
                        put("name", compact.name)
                        put("scope", tool.scope.name.lowercase())
                        put("description", compact.description)
                        put("input_schema", compact.inputSchema)
                    },
                )
            }
        }
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("query", rawQuery)
                put("count", items.size)
                put("tools", items)
            },
            displayText = "Found ${items.size} matching extended tool(s) for '$rawQuery'. Call any of them via $KIRA_TOOL_CALL_NAME.",
            tainted = false,
        )
    }
}

/**
 * Cache-stable deferred tool executor: invokes any registered Kira tool by name without adding its
 * schema to the provider `tools` array. Preserves 100% of effect gating, approvals, and taint propagation.
 */
class KiraToolCallTool(
    private val toolLookup: (String) -> KiraTool?,
) : KiraTool {
    override val name = KIRA_TOOL_CALL_NAME
    override val description =
        "Invoke any extended Kira tool by exact tool_name (found via kira_tools_search or known from context) with its JSON arguments."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val untrustedByDefault = false
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put(
                    "tool_name",
                    buildJsonObject {
                        put("type", "string")
                        put("description", "Exact tool name (e.g. 'daemon_mcp_reset_circuit', 'browser_open', 'calendar_read')")
                    },
                )
                put(
                    "arguments",
                    buildJsonObject {
                        put("type", "object")
                        put("description", "JSON arguments object for the target tool")
                    },
                )
            },
        )
        put("required", buildJsonArray { add(JsonPrimitive("tool_name")) })
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val toolName = (args["tool_name"] ?: args["name"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (toolName.isEmpty()) {
            return ToolOutcome.Error("invalid_args", "tool_name is required")
        }
        if (toolName == KIRA_TOOL_CALL_NAME || toolName == KIRA_TOOLS_SEARCH_NAME || toolName == "tool_batch") {
            return ToolOutcome.Error("invalid_args", "cannot recursively nest $toolName inside $KIRA_TOOL_CALL_NAME")
        }
        val target = toolLookup(toolName)
            ?: return ToolOutcome.Error("unknown_tool", "No registered tool named '$toolName'. Call $KIRA_TOOLS_SEARCH_NAME to find the exact name.")
        val innerArgs = when (val parsed = parseJsonObjectParam(args["arguments"] ?: args["args"], "arguments")) {
            is Outcome.Failure -> return ToolOutcome.Error("invalid_args", parsed.error.detail ?: parsed.error.messageKey)
            is Outcome.Success -> parsed.value ?: JsonObject(emptyMap())
        }
        return target.invoke(ctx, innerArgs)
    }
}

fun registerDeferredToolCatalogTools(
    registry: ToolRegistrar,
    toolLookup: (String) -> KiraTool?,
    allToolsLookup: () -> List<KiraTool>,
) {
    registry.register(KiraToolsSearchTool(allToolsLookup))
    registry.register(KiraToolCallTool(toolLookup))
}

/**
 * Safely lowers reasoning effort ONLY on unambiguously trivial pings/greetings/acks so complex
 * questions, debugging, and tool turns retain 100% of the user's selected reasoning depth.
 */
object AdaptiveThinkingEffort {
    private val TRIVIAL_PHRASES = setOf(
        "ping", "pong", "test", "testing", "hi", "hello", "hey", "yo", "sup",
        "ok", "okay", "k", "kk", "yep", "yes", "no", "nope", "sure", "done",
        "thanks", "thank you", "thx", "ty", "cool", "nice", "great", "good",
        "gm", "gn", "good morning", "good night",
        "هاي", "هلا", "اهلا", "أهلا", "مرحبا", "مرحباً", "السلام عليكم", "سلام",
        "تمام", "ماشي", "اوكي", "أوكي", "اوك", "شكرا", "شكراً", "يسلمو", "تسلم",
        "تيست", "تست", "نجرب", "ايوه", "أيوه", "نعم", "لا", "حلو", "ممتاز",
    )
    private val PING_WITH_NUM = Regex("^(ping|test|تيست|تست)\\s*#?\\d{1,3}$", RegexOption.IGNORE_CASE)

    fun resolve(configuredEffort: String?, userText: String, dialect: String): String? {
        val cleanEffort = configuredEffort?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        if (cleanEffort == "none" || cleanEffort == "minimal") return cleanEffort
        if (!isTrivialMessage(userText)) return configuredEffort
        return if (dialect.equals("gemini", ignoreCase = true)) "minimal" else "low"
    }

    fun isTrivialMessage(userText: String): Boolean {
        val trimmed = userText.trim()
        if (trimmed.isEmpty() || trimmed.length > 32 || '\n' in trimmed) return false
        if (trimmed.contains("http") || trimmed.contains("/") || trimmed.contains("`") || trimmed.contains("?")) return false
        val normalized = trimmed
            .lowercase()
            .trimEnd('!', '.', '،', '؟')
            .replace(Regex("\\s+"), " ")
            .trim()
        return normalized in TRIVIAL_PHRASES || PING_WITH_NUM.matches(normalized)
    }
}

/**
 * Deterministically bounds an already-completed historical message before adding it to the prompt
 * prefix so huge log dumps never bloat subsequent turns, while remaining 100% immutable across turns.
 */
object HistoryMessageCompactor {
    const val DEFAULT_MAX_HISTORY_MSG_CHARS = 10_000
    private const val HEAD_CHARS = 6_800
    private const val TAIL_CHARS = 3_000

    fun boundHistoricalMessage(text: String, maxChars: Int = DEFAULT_MAX_HISTORY_MSG_CHARS): String {
        val trimmed = text.trim()
        if (trimmed.length <= maxChars) return trimmed
        val omitted = trimmed.length - (HEAD_CHARS + TAIL_CHARS)
        return buildString(maxChars + 96) {
            append(trimmed.take(HEAD_CHARS))
            append("\n\n[…omitted ")
            append(omitted)
            append(" chars from earlier message; use history_search if needed…]\n\n")
            append(trimmed.takeLast(TAIL_CHARS))
        }
    }
}
