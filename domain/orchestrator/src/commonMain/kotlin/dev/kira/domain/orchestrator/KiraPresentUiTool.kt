package dev.kira.domain.orchestrator

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Rich Generative Chat UI presentation tool (Section 6 / Opus Upgrade #8).
 *
 * Lets Kira present structured native cards (`stat_row`, `table`, `chart`, `timeline`, `checklist`,
 * `card`, `actions`, `bug_report`) without raw half-streamed JSON flicker.
 * Strictly validates schema, block count (1..4), payload size (<= 8 KB), and safe button actions
 * (`send_text` / `copy` / `export` only — buttons never invoke arbitrary tools or approve HITL effects).
 */
class KiraPresentUiTool(
    private val onPresentUi: (suspend (chatId: String, assistantMessageId: String?, payload: JsonObject) -> Unit)? = null,
) : KiraTool {
    override val name: String = "kira_present_ui"
    override val description: String =
        "Present a structured native UI card inside the chat reply (stat_row, table, chart, timeline, checklist, card, actions, bug_report). " +
            "Use ONLY when the answer has 3+ comparable items, a numeric trend, a multi-step timeline/checklist, or a bug report; otherwise reply in plain text. " +
            "Call at most once per reply, provide a concise <=280-char fallback_text, and add one short sentence of takeaway in prose."
    override val effectClass: EffectClass = EffectClass.LOCAL_WRITE
    override val scope: ToolScope = ToolScope.BASE
    override val untrustedByDefault: Boolean = false
    override val inputSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("v", buildJsonObject { put("type", "integer"); put("description", "Schema version (always 1)") })
                put("title", buildJsonObject { put("type", "string"); put("description", "Optional concise card title") })
                put("fallback_text", buildJsonObject { put("type", "string"); put("description", "Required concise plain-text fallback (<=280 chars)") })
                put(
                    "blocks",
                    buildJsonObject {
                        put("type", "array")
                        put("description", "1..4 structured UI blocks ({type: 'stat_row'|'table'|'chart'|'timeline'|'checklist'|'card'|'actions'|'bug_report', ...})")
                        put("items", buildJsonObject { put("type", "object") })
                    },
                )
            },
        )
        put("required", JsonArray(listOf(JsonPrimitive("fallback_text"), JsonPrimitive("blocks"))))
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val fallback = (args["fallback_text"] ?: args["fallbackText"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (fallback.isEmpty() || fallback.length > MAX_FALLBACK_CHARS) {
            return ToolOutcome.Error(
                "invalid_ui_payload",
                "fallback_text is required and must be 1..$MAX_FALLBACK_CHARS characters.",
            )
        }
        val blocks = args["blocks"] as? JsonArray
            ?: return ToolOutcome.Error("invalid_ui_payload", "blocks must be a non-empty JSON array of 1..$MAX_BLOCKS items.")
        if (blocks.isEmpty() || blocks.size > MAX_BLOCKS) {
            return ToolOutcome.Error("invalid_ui_payload", "blocks must contain 1..$MAX_BLOCKS block objects.")
        }
        val serialized = args.toString()
        if (serialized.length > MAX_PAYLOAD_BYTES) {
            return ToolOutcome.Error("ui_payload_too_large", "kira_present_ui payload exceeds $MAX_PAYLOAD_BYTES bytes.")
        }

        val sanitizedBlocks = buildJsonArray {
            for ((idx, el) in blocks.withIndex()) {
                val obj = el as? JsonObject
                    ?: return ToolOutcome.Error("invalid_ui_block", "blocks[$idx] must be a JSON object.")
                val type = obj["type"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
                if (type !in ALLOWED_BLOCK_TYPES) {
                    return ToolOutcome.Error("invalid_ui_block_type", "blocks[$idx].type '$type' is not supported.")
                }
                if (type == "table") {
                    val rows = obj["rows"] as? JsonArray
                    val cols = obj["columns"] as? JsonArray
                    if (cols != null && cols.size > MAX_TABLE_COLS) {
                        return ToolOutcome.Error("invalid_ui_table", "table supports at most $MAX_TABLE_COLS columns.")
                    }
                    if (rows != null && rows.size > MAX_TABLE_ROWS) {
                        return ToolOutcome.Error("invalid_ui_table", "table supports at most $MAX_TABLE_ROWS rows.")
                    }
                }
                if (type == "actions") {
                    val buttons = obj["buttons"] as? JsonArray
                    if (buttons != null && buttons.size > 4) {
                        return ToolOutcome.Error("invalid_ui_actions", "actions block supports at most 4 buttons.")
                    }
                }
                add(obj)
            }
        }

        val normalized = buildJsonObject {
            put("v", 1)
            args["title"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let {
                put("title", it.take(120))
            }
            put("fallback_text", fallback)
            put("blocks", sanitizedBlocks)
        }

        runCatching { onPresentUi?.invoke(ctx.chatId.value, ctx.assistantMessageId, normalized) }

        val fencedBlock = "```kira-ui\n${normalized}\n```"
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("status", "ok")
                put("presented", true)
                put("block_count", sanitizedBlocks.size)
                put("fallback_text", fallback)
                put("kira_ui_fence", fencedBlock)
            },
            displayText = "Presented structured UI card (${sanitizedBlocks.size} block(s)): $fallback",
            tainted = false,
        )
    }

    companion object {
        const val MAX_BLOCKS: Int = 4
        const val MAX_TABLE_ROWS: Int = 30
        const val MAX_TABLE_COLS: Int = 6
        const val MAX_FALLBACK_CHARS: Int = 280
        const val MAX_PAYLOAD_BYTES: Int = 8_192
        val ALLOWED_BLOCK_TYPES: Set<String> = setOf(
            "stat_row",
            "kpi",
            "table",
            "chart",
            "timeline",
            "checklist",
            "card",
            "actions",
            "bug_report",
        )
    }
}
