package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.domain.tools.effects.TaintSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Lightweight JQ-style JSON projection & compact output helper shared by `ScriptToolService`
 * and `tool_batch` to prevent large raw tool payloads from bloating LLM context windows.
 */
object JsonProjection {
    /**
     * Traverses a dotted path with optional numeric array indices, e.g. `data.amount`, `items.0.title`,
     * or `data.items[0].price`.
     */
    fun selectPath(root: JsonElement, rawPath: String): JsonElement? {
        val clean = rawPath.trim().removePrefix("$").removePrefix(".")
        if (clean.isEmpty()) return root
        val tokens = clean
            .replace("[", ".")
            .replace("]", "")
            .split('.')
            .filter { it.isNotEmpty() }
        var cur: JsonElement = root
        for (tok in tokens) {
            cur = when (cur) {
                is JsonObject -> cur[tok] ?: return null
                is JsonArray -> {
                    val idx = tok.toIntOrNull() ?: return null
                    cur.getOrNull(idx) ?: return null
                }
                else -> return null
            }
        }
        return cur
    }

    /** Picks a subset of fields from an object (or from every object inside an array). */
    fun pickFields(element: JsonElement, fields: List<String>): JsonElement {
        val cleanFields = fields.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanFields.isEmpty()) return element
        return when (element) {
            is JsonObject -> JsonObject(cleanFields.mapNotNull { f -> element[f]?.let { f to it } }.toMap())
            is JsonArray -> JsonArray(element.map { item -> pickFields(item, cleanFields) })
            else -> element
        }
    }

    /** Projects [element] via optional [path], [pickFields], and [maxChars] cap. */
    fun project(
        element: JsonElement,
        path: String? = null,
        pickFields: List<String> = emptyList(),
        maxChars: Int = 4_000,
    ): JsonElement {
        val selected = if (!path.isNullOrBlank()) selectPath(element, path) ?: JsonPrimitive("") else element
        val picked = if (pickFields.isNotEmpty()) pickFields(selected, pickFields) else selected
        val text = picked.toString()
        val cap = maxChars.coerceIn(128, 32_000)
        return if (text.length <= cap) {
            picked
        } else {
            buildJsonObject {
                put("truncated", true)
                put("total_chars", text.length)
                put("preview", text.take(cap))
            }
        }
    }
}

/**
 * Executes multiple independent read-only tool calls in parallel (`mode="parallel"`) OR a chained
 * deterministic sequence of actions (`mode="sequence"`, e.g. `browser_open` → `browser_wait` →
 * `browser_snapshot`) inside ONE LLM turn, with optional JQ-style output projection (`path`, `pick_fields`,
 * `max_chars`) to dramatically cut token usage and multi-turn round-trip latency.
 */
class ToolBatchTool(
    private val toolLookup: (String) -> KiraTool?,
) : KiraTool {
    override val name = "tool_batch"
    override val description = "Run up to 8 tool calls in 1 turn: mode='parallel' (reads) or 'sequence' (ordered chain). Supports optional path, pick_fields, max_chars."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BASE
    override val untrustedByDefault = false
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("mode", buildJsonObject {
                    put("type", "string")
                    put("description", "Execution mode: 'parallel' (read-only calls concurrently) or 'sequence' (ordered chain, default 'parallel')")
                })
                put("calls", buildJsonObject {
                    put("type", "array")
                    put("description", "Up to 8 tool calls: {tool, args, path?, pick_fields?, max_chars?}")
                    put("items", buildJsonObject {
                        put("type", "object")
                        put("properties", buildJsonObject {
                            put("tool", buildJsonObject { put("type", "string"); put("description", "Tool name") })
                            put("args", buildJsonObject { put("type", "object"); put("description", "Tool arguments") })
                            put("path", buildJsonObject { put("type", "string"); put("description", "Optional dot path filter") })
                            put("pick_fields", buildJsonObject {
                                put("type", "array")
                                put("items", buildJsonObject { put("type", "string") })
                                put("description", "Optional fields to keep")
                            })
                            put("max_chars", buildJsonObject { put("type", "integer"); put("description", "Optional output cap") })
                        })
                        put("required", JsonArray(listOf(JsonPrimitive("tool"))))
                    })
                })
            },
        )
        put("required", JsonArray(listOf(JsonPrimitive("calls"))))
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val mode = args["mode"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty().ifEmpty { "parallel" }
        val calls = (args["calls"] as? JsonArray)
            ?: return ToolOutcome.Error("invalid_args", "calls array is required")
        if (calls.isEmpty() || calls.size > MAX_BATCH_CALLS) {
            return ToolOutcome.Error("invalid_args", "calls must contain 1..$MAX_BATCH_CALLS entries")
        }

        data class BatchItemResult(
            val index: Int,
            val toolName: String,
            val ok: Boolean,
            val data: JsonElement,
            val tainted: Boolean,
            val taintSource: TaintSource?,
            val proposedEffect: ToolOutcome.ProposedEffect? = null,
        )

        suspend fun runOne(index: Int, item: JsonObject, allowWrite: Boolean, stepCtx: ToolContext): BatchItemResult {
            val targetName = item["tool"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (
                targetName.isEmpty() ||
                targetName == name ||
                targetName == KIRA_TOOL_CALL_NAME ||
                targetName == KIRA_TOOLS_SEARCH_NAME
            ) {
                return BatchItemResult(index, targetName, false, JsonPrimitive("invalid or recursive tool name"), false, null)
            }
            val tool = toolLookup(targetName)
                ?: return BatchItemResult(index, targetName, false, JsonPrimitive("unknown tool '$targetName'"), false, null)
            if (!allowWrite && tool.effectClass !in READ_ONLY_CLASSES) {
                return BatchItemResult(
                    index,
                    targetName,
                    false,
                    JsonPrimitive("parallel batch only allows read-only tools; use mode='sequence' for '$targetName'"),
                    false,
                    null,
                )
            }
            val toolArgs = when (val rawArgs = item["args"]) {
                null -> JsonObject(emptyMap())
                is JsonObject -> rawArgs
                is JsonPrimitive -> {
                    val trimmed = rawArgs.content.trim()
                    if (trimmed.isEmpty()) {
                        JsonObject(emptyMap())
                    } else {
                        val parsed = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull()
                        if (parsed is JsonObject) {
                            parsed
                        } else {
                            return BatchItemResult(
                                index = index,
                                toolName = targetName,
                                ok = false,
                                data = buildJsonObject {
                                    put("code", "invalid_item_args")
                                    put("message", "args string is not a valid JSON object")
                                },
                                tainted = false,
                                taintSource = null,
                            )
                        }
                    }
                }
                else -> return BatchItemResult(
                    index = index,
                    toolName = targetName,
                    ok = false,
                    data = buildJsonObject {
                        put("code", "invalid_item_args")
                        put("message", "args must be a JSON object")
                    },
                    tainted = false,
                    taintSource = null,
                )
            }
            ToolGuardrail.checkArgs(
                toolName = targetName,
                scope = tool.scope,
                args = toolArgs,
                tainted = stepCtx.isTainted,
                allowedWebUrls = stepCtx.allowedWebUrls,
            )?.let { blocked ->
                return BatchItemResult(
                    index = index,
                    toolName = targetName,
                    ok = false,
                    data = buildJsonObject { put("code", "guardrail_blocked"); put("message", blocked) },
                    tainted = false,
                    taintSource = null,
                )
            }
            val path = item["path"]?.jsonPrimitive?.contentOrNull
            val pickFields = (item["pick_fields"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                .orEmpty()
            val defaultMaxChars = if (targetName == "kira_script_inspect" || targetName == "daemon_logs_read") {
                24_000
            } else {
                6_000
            }
            val maxChars = (
                item["max_chars"]?.jsonPrimitive?.intOrNull
                    ?: toolArgs["max_chars"]?.jsonPrimitive?.intOrNull
                    ?: defaultMaxChars
                ).coerceIn(500, 28_000)
            return when (val out = tool.invoke(stepCtx, toolArgs)) {
                is ToolOutcome.Result -> {
                    if (tool.effectClass == EffectClass.EXTERNAL_WRITE) {
                        return BatchItemResult(
                            index = index,
                            toolName = targetName,
                            ok = false,
                            data = buildJsonObject {
                                put("code", "external_write_bypass_rejected")
                                put("message", "Tool $targetName is EXTERNAL_WRITE and must return ProposedEffect")
                            },
                            tainted = false,
                            taintSource = null,
                        )
                    }
                    val itemTainted = out.tainted || tool.untrustedByDefault
                    val itemSource = out.taintSource ?: if (itemTainted) {
                        when (tool.scope) {
                            ToolScope.WEB -> TaintSource.URL_READ
                            ToolScope.BROWSER -> TaintSource.LIVE_BROWSER
                            ToolScope.MCP, ToolScope.DAEMON -> TaintSource.MCP_TOOL
                            ToolScope.T3 -> TaintSource.T3_TRANSCRIPT
                            ToolScope.CALENDAR -> TaintSource.CALENDAR
                            else -> TaintSource.URL_READ
                        }
                    } else {
                        null
                    }
                    BatchItemResult(
                        index = index,
                        toolName = targetName,
                        ok = true,
                        data = JsonProjection.project(out.data, path, pickFields, maxChars),
                        tainted = itemTainted,
                        taintSource = itemSource,
                    )
                }
                is ToolOutcome.Error -> BatchItemResult(
                    index = index,
                    toolName = targetName,
                    ok = false,
                    data = buildJsonObject { put("code", out.code); put("message", out.message) },
                    tainted = false,
                    taintSource = null,
                )
                is ToolOutcome.ProposedEffect -> BatchItemResult(
                    index = index,
                    toolName = targetName,
                    ok = false,
                    data = JsonPrimitive("requires_approval: ${out.displaySummary}"),
                    tainted = false,
                    taintSource = null,
                    proposedEffect = out,
                )
            }
        }

        val results: List<BatchItemResult> = if (mode == "sequence") {
            val acc = mutableListOf<BatchItemResult>()
            var runningTainted = ctx.isTainted
            var runningPrivateDataAccessed = ctx.privateDataAccessed
            for ((idx, el) in calls.withIndex()) {
                val obj = el as? JsonObject ?: continue
                val stepCtx = ctx.copy(
                    isTainted = runningTainted,
                    privateDataAccessed = runningPrivateDataAccessed,
                )
                val res = runOne(idx, obj, allowWrite = true, stepCtx = stepCtx)
                if (res.toolName in Orchestrator.PRIVATE_DATA_READ_TOOLS) {
                    runningPrivateDataAccessed = true
                }
                if (res.tainted) {
                    runningTainted = true
                }
                if (res.proposedEffect != null && acc.isEmpty()) {
                    return res.proposedEffect
                }
                acc.add(res)
                if (!res.ok) break
            }
            acc
        } else {
            coroutineScope {
                calls.mapIndexedNotNull { idx, el ->
                    val obj = el as? JsonObject ?: return@mapIndexedNotNull null
                    async { runOne(idx, obj, allowWrite = false, stepCtx = ctx) }
                }.awaitAll().sortedBy { it.index }
            }
        }

        val anyTainted = results.any { it.tainted }
        val firstTaint = results.firstNotNullOfOrNull { it.taintSource }
        val succeeded = results.count { it.ok }
        val failed = results.size - succeeded
        val partialFailure = succeeded > 0 && failed > 0
        val resultsArray = buildJsonArray {
            results.forEach { r ->
                add(buildJsonObject {
                    put("index", r.index)
                    put("tool", r.toolName)
                    put("ok", r.ok)
                    put("status", if (r.ok) "ok" else "error")
                    put("result", r.data)
                })
            }
        }
        if (succeeded == 0 && results.isNotEmpty()) {
            val detailJson = buildJsonObject {
                put("status", "error")
                put("ok", false)
                put("partial_failure", false)
                put("mode", mode)
                put("completed", results.size)
                put("succeeded", 0)
                put("failed", failed)
                put("results", resultsArray)
            }.toString()
            return ToolOutcome.Error(
                code = "tool_batch_failed",
                message = "All ${results.size} batched tool call(s) failed: $detailJson",
            )
        }
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("status", if (partialFailure) "partial_failure" else "ok")
                put("ok", true)
                put("partial_failure", partialFailure)
                put("mode", mode)
                put("completed", results.size)
                put("succeeded", succeeded)
                put("failed", failed)
                put("tainted", anyTainted)
                put("results", resultsArray)
            },
            displayText = if (partialFailure) {
                "Executed $succeeded/${results.size} batched tool call(s) ($failed failed, $mode)."
            } else {
                "Executed $succeeded/${results.size} batched tool call(s) ($mode)."
            },
            tainted = anyTainted,
            taintSource = firstTaint,
        )
    }

    companion object {
        const val MAX_BATCH_CALLS = 8
        private val READ_ONLY_CLASSES = setOf(EffectClass.PURE, EffectClass.READ, EffectClass.EXTERNAL_READ)
    }
}

@Serializable
data class DomainNavigationHint(
    val domain: String,
    val note: String,
    val updatedAt: Long,
)

/**
 * Compact per-domain navigation/API scratchpad stored in `store.settings` so Kira remembers working
 * selectors, API endpoints, or quirks for a site without re-scanning full DOM trees on future turns.
 */
class DomainHintService(
    private val store: KiraStore,
    private val clock: KiraClock = KiraClock.System,
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun get(domain: String): DomainNavigationHint? {
        val clean = normalizeDomain(domain)
        if (clean.isEmpty()) return null
        return loadAll()[clean]
    }

    fun save(domain: String, note: String): DomainNavigationHint? {
        val clean = normalizeDomain(domain)
        val cleanNote = note.trim().take(1_200)
        if (clean.isEmpty() || cleanNote.isEmpty()) return null
        val map = loadAll().toMutableMap()
        val entry = DomainNavigationHint(clean, cleanNote, clock.nowMillis())
        map[clean] = entry
        // Keep the 64 most recently updated domains.
        val pruned = map.values.sortedByDescending { it.updatedAt }.take(64).associateBy { it.domain }
        store.settings.put(SETTINGS_KEY, json.encodeToString(pruned))
        return entry
    }

    private fun loadAll(): Map<String, DomainNavigationHint> {
        val raw = store.settings.get(SETTINGS_KEY)?.trim().orEmpty()
        if (raw.isEmpty()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, DomainNavigationHint>>(raw) }
            .getOrDefault(emptyMap())
    }

    companion object {
        const val SETTINGS_KEY = "kira.domain_hints.v1"

        fun normalizeDomain(raw: String): String = raw.trim().lowercase()
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore('/')
            .substringBefore(':')
            .removePrefix("www.")
            .take(120)
    }
}

class DomainHintSaveTool(private val hints: DomainHintService) : KiraTool {
    override val name = "domain_hint_save"
    override val description = "Save a compact site selector/endpoint hint for faster future browsing."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BROWSER
    override val untrustedByDefault = false
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("domain", buildJsonObject { put("type", "string"); put("description", "Domain name, e.g. 'x.com' or 'api.coinbase.com'") })
            put("note", buildJsonObject { put("type", "string"); put("description", "Compact working selector/endpoint hint (no secrets)") })
        })
        put("required", JsonArray(listOf(JsonPrimitive("domain"), JsonPrimitive("note"))))
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val domain = args["domain"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val note = args["note"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val saved = hints.save(domain, note)
            ?: return ToolOutcome.Error("invalid_args", "domain and note are required")
        return ToolOutcome.Result(
            data = buildJsonObject { put("saved", true); put("domain", saved.domain) },
            displayText = "Saved domain hint for ${saved.domain}.",
        )
    }
}

class DomainHintGetTool(private val hints: DomainHintService) : KiraTool {
    override val name = "domain_hint_get"
    override val description = "Load a saved site selector/endpoint hint before browsing."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BROWSER
    override val untrustedByDefault = false
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("domain", buildJsonObject { put("type", "string"); put("description", "Domain name to look up") })
        })
        put("required", JsonArray(listOf(JsonPrimitive("domain"))))
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val domain = args["domain"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val found = hints.get(domain)
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("found", found != null)
                put("domain", DomainHintService.normalizeDomain(domain))
                if (found != null) put("note", found.note)
            },
            displayText = if (found != null) "Loaded domain hint for ${found.domain}." else "No saved hint for $domain.",
        )
    }
}

fun registerAgentEfficiencyTools(
    registry: ToolRegistrar,
    toolLookup: (String) -> KiraTool?,
    hints: DomainHintService,
) {
    registry.register(ToolBatchTool(toolLookup))
    registry.register(DomainHintSaveTool(hints))
    registry.register(DomainHintGetTool(hints))
}
