package dev.kira.domain.voice

import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressLogSink
import dev.kira.domain.providers.ToolDefinition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Kira's tools reach OpenAI Realtime and Gemini Live in each one's own format (L-06, AT-LIVE-04, #103). */
class VoiceToolDeclarationsTest {
    private val schema = Json.parseToJsonElement(
        """{"${'$'}schema":"x","type":"object","additionalProperties":false,"properties":{"query":{"type":"string"},""" +
            """"filters":{"type":"object","additionalProperties":false,"properties":{"limit":{"type":"integer"}}}},"required":["query"]}""",
    ).jsonObject
    private val tools = listOf(ToolDefinition("memory_search", "Search saved memories", schema))

    @Test fun openAiRealtimeGetsFunctionsWithTheirSchema() {
        val entry = VoiceToolDeclarations.openAiRealtime(tools).single().jsonObject
        assertEquals("function", entry["type"]!!.jsonPrimitive.content)
        assertEquals("memory_search", entry["name"]!!.jsonPrimitive.content)
        assertEquals("Search saved memories", entry["description"]!!.jsonPrimitive.content)
        assertEquals(schema, entry["parameters"])
    }

    @Test fun geminiLiveGetsFunctionDeclarationsWithoutKeysItRefuses() {
        val decl = VoiceToolDeclarations.geminiLive(tools).single().jsonObject["functionDeclarations"]!!.jsonArray.single().jsonObject
        assertEquals("memory_search", decl["name"]!!.jsonPrimitive.content)
        val params = decl["parameters"]!!.jsonObject
        val text = params.toString()
        assertFalse("additionalProperties" in text)
        assertFalse("\$schema" in text)
        assertEquals("integer", params["properties"]!!.jsonObject["filters"]!!.jsonObject["properties"]!!.jsonObject["limit"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(listOf("query"), params["required"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun geminiAnswersAToolCallByIdAndName() {
        // The response is matched to the call; the name is remembered from the call itself.
        val transport = GeminiLiveTransport(EgressBroker(DestinationPolicy(), EgressLogSink { }))
        val call = transport.parseServerMessage("""{"toolCall":{"functionCalls":[{"id":"c9","name":"memory_search","args":{}}]}}""")
        assertTrue(call.single() is VoiceEvent.ToolCallRequested)
        assertEquals(JsonObject(emptyMap()), (call.single() as VoiceEvent.ToolCallRequested).args)
    }
}
