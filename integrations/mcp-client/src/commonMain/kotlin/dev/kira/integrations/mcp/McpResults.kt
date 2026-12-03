package dev.kira.integrations.mcp

import dev.kira.domain.mcp.McpCallResult
import dev.kira.domain.mcp.McpToolSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/** Reads MCP `tools/list` and `tools/call` results, the same for every transport. */
internal object McpResults {
    fun tools(page: JsonObject): List<McpToolSpec> = page["tools"]?.jsonArray.orEmpty().mapNotNull { el ->
        val t = el as? JsonObject ?: return@mapNotNull null
        val name = t["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        McpToolSpec(
            name = name,
            description = t["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            inputSchema = (t["inputSchema"] as? JsonObject) ?: JsonObject(emptyMap()),
            annotations = (t["annotations"] as? JsonObject) ?: JsonObject(emptyMap()),
        )
    }

    fun nextCursor(page: JsonObject): String? = page["nextCursor"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

    /** Formats non-text and `structuredContent` tool outputs safely. */
    fun callResult(obj: JsonObject?): McpCallResult {
        if (obj == null) return McpCallResult("")
        val isError = obj["isError"]?.jsonPrimitive?.booleanOrNull == true
        val structured = (obj["structuredContent"] as? JsonObject) ?: JsonObject(emptyMap())
        val parts = obj["content"]?.jsonArray.orEmpty().mapNotNull { el ->
            val item = el as? JsonObject ?: return@mapNotNull null
            when (item["type"]?.jsonPrimitive?.contentOrNull) {
                "text", null -> item["text"]?.jsonPrimitive?.contentOrNull
                "image" -> {
                    val mime = item["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image/*"
                    val bytes = item["data"]?.jsonPrimitive?.contentOrNull?.length ?: 0
                    "[image content: $mime, $bytes base64 chars]"
                }
                "audio" -> {
                    val mime = item["mimeType"]?.jsonPrimitive?.contentOrNull ?: "audio/*"
                    "[audio content: $mime]"
                }
                "resource" -> {
                    val r = item["resource"] as? JsonObject
                    val uri = r?.get("uri")?.jsonPrimitive?.contentOrNull ?: "resource"
                    val txt = r?.get("text")?.jsonPrimitive?.contentOrNull
                    if (!txt.isNullOrBlank()) "[$uri]\n$txt" else "[resource: $uri]"
                }
                "resource_link" -> {
                    val uri = item["uri"]?.jsonPrimitive?.contentOrNull ?: ""
                    val name = item["name"]?.jsonPrimitive?.contentOrNull ?: uri
                    "[resource_link: $name ($uri)]"
                }
                else -> item["text"]?.jsonPrimitive?.contentOrNull ?: item.toString()
            }
        }
        val contentText = parts.joinToString("\n").ifBlank { if (structured.isNotEmpty()) structured.toString() else "" }
        return McpCallResult(text = contentText, structured = structured, isError = isError)
    }
}
