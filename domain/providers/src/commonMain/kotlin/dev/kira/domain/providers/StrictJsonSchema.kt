package dev.kira.domain.providers

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Whether OpenAI accepts a JSON schema in strict mode (Structured Outputs; strict function calling). OpenAI rejects
 * the whole request with HTTP 400 when a strict schema breaks its rules, so a schema that fails this check is sent
 * non-strict, which accepts any valid JSON schema. Tool schemas from MCP servers and Kira's own tools with optional
 * arguments do not meet these rules.
 *
 * The rules checked, from OpenAI's Structured Outputs guide (checked 2026-11-30):
 * - the root is an object, not `anyOf`;
 * - every object sets `additionalProperties: false` and lists every property in `required`;
 * - only supported keywords appear (anything else, such as `default`, `oneOf` or `allOf`, fails the check);
 * - nesting is at most [MAX_DEPTH] levels and there are at most [MAX_PROPERTIES] properties in all.
 */
object StrictJsonSchema {
    const val MAX_DEPTH = 10
    const val MAX_PROPERTIES = 5_000

    private val SUPPORTED = setOf(
        "type", "properties", "required", "additionalProperties", "items", "enum", "const", "anyOf",
        "description", "title", "\$defs", "definitions", "\$ref",
        "pattern", "format", "minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf",
        "minItems", "maxItems",
    )

    fun accepts(schema: JsonObject): Boolean {
        if (schema["anyOf"] != null) return false
        if (schema.type() != "object") return false
        val counter = intArrayOf(0)
        return check(schema, depth = 1, counter) && counter[0] <= MAX_PROPERTIES
    }

    private fun check(node: JsonElement, depth: Int, properties: IntArray): Boolean {
        if (depth > MAX_DEPTH) return false
        val schema = node as? JsonObject ?: return false
        if (schema.keys.any { it !in SUPPORTED }) return false
        if (schema.type() == "object" || schema["properties"] != null) {
            val props = schema["properties"] as? JsonObject ?: JsonObject(emptyMap())
            if (schema["additionalProperties"] != JsonPrimitive(false)) return false
            val required = (schema["required"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet().orEmpty()
            if (required != props.keys) return false
            properties[0] += props.size
            if (!props.values.all { check(it, depth + 1, properties) }) return false
        }
        schema["items"]?.let { if (!check(it, depth + 1, properties)) return false }
        (schema["anyOf"] as? JsonArray)?.let { options -> if (!options.all { check(it, depth + 1, properties) }) return false }
        for (key in listOf("\$defs", "definitions")) {
            (schema[key] as? JsonObject)?.let { defs -> if (!defs.values.all { check(it, depth + 1, properties) }) return false }
        }
        return true
    }

    /** The schema's type; a list such as `["string", "null"]` reports its non-null member. */
    private fun JsonObject.type(): String? = when (val t = this["type"]) {
        is JsonPrimitive -> t.contentOrNull
        is JsonArray -> t.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.firstOrNull { it != "null" }
        else -> null
    }
}
