package dev.kira.domain.providers

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which schemas OpenAI accepts in strict mode ([StrictJsonSchema]). */
class StrictJsonSchemaTest {
    private fun schema(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test fun acceptsAClosedObjectWithEveryPropertyRequired() {
        assertTrue(
            StrictJsonSchema.accepts(
                schema(
                    """{"type":"object","additionalProperties":false,"required":["q","when","tags"],"properties":{
                      "q":{"type":"string","description":"query"},
                      "when":{"type":["string","null"],"format":"date-time"},
                      "tags":{"type":"array","items":{"type":"object","additionalProperties":false,"required":["name"],"properties":{"name":{"type":"string","enum":["a","b"]}}}}
                    }}""",
                ),
            ),
        )
        assertTrue(StrictJsonSchema.accepts(schema("""{"type":"object","properties":{},"additionalProperties":false}""")))
    }

    @Test fun rejectsWhatOpenAiRejects() {
        val rejected = mapOf(
            "optional property" to """{"type":"object","additionalProperties":false,"required":["a"],"properties":{"a":{"type":"string"},"b":{"type":"string"}}}""",
            "no additionalProperties" to """{"type":"object","required":["a"],"properties":{"a":{"type":"string"}}}""",
            "open nested object" to """{"type":"object","additionalProperties":false,"required":["o"],"properties":{"o":{"type":"object","properties":{"x":{"type":"string"}},"required":["x"]}}}""",
            "unsupported keyword" to """{"type":"object","additionalProperties":false,"required":["a"],"properties":{"a":{"type":"string","default":"x"}}}""",
            "oneOf" to """{"type":"object","additionalProperties":false,"required":["a"],"properties":{"a":{"oneOf":[{"type":"string"},{"type":"integer"}]}}}""",
            "root anyOf" to """{"anyOf":[{"type":"object","additionalProperties":false,"properties":{},"required":[]}]}""",
            "root not an object" to """{"type":"string"}""",
            "empty schema" to """{}""",
        )
        rejected.forEach { (why, json) -> assertFalse(StrictJsonSchema.accepts(schema(json)), why) }
    }

    @Test fun rejectsNestingDeeperThanTheLimit() {
        var nested = """{"type":"string"}"""
        repeat(StrictJsonSchema.MAX_DEPTH) {
            nested = """{"type":"object","additionalProperties":false,"required":["n"],"properties":{"n":$nested}}"""
        }
        assertFalse(StrictJsonSchema.accepts(schema(nested)))
    }
}
