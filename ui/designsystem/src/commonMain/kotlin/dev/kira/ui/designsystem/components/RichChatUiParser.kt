package dev.kira.ui.designsystem.components

import androidx.compose.runtime.Immutable
import kotlinx.serialization.json.*

@Immutable
internal sealed interface RichPart {
    @Immutable
    data class Markdown(val text: String) : RichPart
    @Immutable
    data class Card(val type: String, val data: JsonObject) : RichPart
    @Immutable
    data object Preparing : RichPart
    @Immutable
    data object Unavailable : RichPart
}

internal fun JsonObject.field(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.rows(name: String = "items") =
    (get(name) as? JsonArray)?.filterIsInstance<JsonObject>()?.take(48).orEmpty()

internal val richChatMarkers = listOf("```kira-ui", "[[kira-ui]]", "```kira-bug-report", "[[kira-bug-report]]")
private val types = setOf("metrics", "summary", "key_value", "comparison", "timeline", "checklist",
    "tabs", "callout", "diff", "bars", "sparkline", "actions")

// Ignore delimiters in JSON strings (including embedded Markdown in tab bodies).
// Valid JSON strings cannot contain unescaped literal newlines, so reset `quoted` on raw `\n`
// to prevent malformed model output with an unclosed quote from swallowing subsequent prose.
internal fun richChatClosingIndex(text: String, start: Int, end: String): Int {
    var quoted = false
    var escaped = false
    for (i in start until text.length) {
        val ch = text[i]
        if (escaped) escaped = false
        else if (quoted && ch == '\\') escaped = true
        else if (ch == '"') quoted = !quoted
        else if (quoted && ch == '\n') quoted = false
        else if (!quoted && text.startsWith(end, i)) return i
    }
    return -1
}

internal fun decodeRichChatCard(raw: String, report: Boolean): RichPart {
    if (raw.length > 65536) return RichPart.Unavailable
    // Limit nesting before calling the recursive JSON decoder on model output.
    var depth = 0
    var quoted = false
    var escaped = false
    for (c in raw) {
        if (escaped) escaped = false
        else if (quoted && c == '\\') escaped = true
        else if (c == '"') quoted = !quoted
        else if (!quoted) when (c) {
            '[', '{' -> if (++depth > 16) return RichPart.Unavailable
            ']', '}' -> depth--
        }
    }
    val data = try {
        Json.parseToJsonElement(raw) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    } ?: return RichPart.Unavailable
    val type = if (report) "bug_report" else data.field("type").takeIf { it in types } ?: return RichPart.Unavailable
    return RichPart.Card(type, data)
}

internal fun parseRichChatUi(text: String, streaming: Boolean): List<RichPart> = buildList {
    var offset = 0
    while (offset < text.length) {
        val match = text.findAnyOf(richChatMarkers, offset)
        if (match == null) {
            val tail = text.substring(offset)
            val partial = if (streaming) richChatMarkers.maxOf { marker ->
                (marker.length - 1 downTo 1).firstOrNull { tail.endsWith(marker.take(it)) } ?: 0
            } else 0
            if (partial < tail.length) add(RichPart.Markdown(tail.dropLast(partial)))
            break
        }
        val (index, marker) = match
        if (index > offset) add(RichPart.Markdown(text.substring(offset, index)))
        val end = if (marker.startsWith("[")) marker.replace("[[", "[[/") else "```"
        val start = index + marker.length
        val close = richChatClosingIndex(text, start, end)
        if (close < 0) {
            add(if (streaming) RichPart.Preparing else RichPart.Unavailable)
            break
        }
        add(decodeRichChatCard(text.substring(start, close), "bug-report" in marker))
        offset = close + end.length
    }
}

/** List previews may end mid-block. Never expose a report, raw payload or partial delimiter. */
fun richChatPreview(text: String): String {
    if ("[[" !in text && "```" !in text) return text
    return parseRichChatUi(text, streaming = true).mapNotNull {
        when (it) {
            is RichPart.Markdown -> it.text.trim()
            is RichPart.Card -> if (it.type == "bug_report") null else it.data.field("title")
            else -> null
        }
    }.filter { it.isNotBlank() }.joinToString(" ")
}
