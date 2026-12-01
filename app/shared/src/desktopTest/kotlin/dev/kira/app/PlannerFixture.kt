package dev.kira.app

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.Executors

/**
 * A loopback OpenAI-compatible provider for the planner tests: it records when each planner and reply request
 * arrived, answers the planner after [plannerDelayMs] with [plan], answers memory extraction with no candidates,
 * and answers every reply with "Noted.". With [toolCall] set, a reply request that does not end with a tool result is
 * answered with that tool call instead, and the follow-up request that carries the result is recorded apart.
 */
internal class PlannerRequest(val atNanos: Long, val body: String)

internal class PlannerFixture {
    val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val plannerRequests: MutableList<PlannerRequest> = Collections.synchronizedList(mutableListOf())
    val replyRequests: MutableList<PlannerRequest> = Collections.synchronizedList(mutableListOf())

    /** How long the fixture planner takes to answer. */
    @Volatile var plannerDelayMs: Long = PLANNER_DELAY_MS

    /** The plan the fixture planner answers with. */
    @Volatile var plan: String = LATE_PLAN

    /** When set, replies stream these chunks [chunkGapMs] apart instead of "Noted." in one event. */
    @Volatile var replyChunks: List<String>? = null
    @Volatile var chunkGapMs: Long = 100

    /** When each streamed chunk was flushed to the client, in [System.nanoTime]. */
    val chunkSentAt: MutableList<Long> = Collections.synchronizedList(mutableListOf())

    /** When set, the model asks for this tool (name and JSON arguments) before it answers. */
    @Volatile var toolCall: Pair<String, String>? = null

    /** When each tool-call response was written (just before it closes), and when the request carrying its result had arrived. */
    val toolCallSentAt: MutableList<Long> = Collections.synchronizedList(mutableListOf())
    val toolResultRequests: MutableList<PlannerRequest> = Collections.synchronizedList(mutableListOf())

    init {
        server.createContext("/v1/models") { it.json("""{"object":"list","data":[{"id":"fixture-chat","object":"model"}]}""") }
        server.createContext("/v1/chat/completions") { exchange ->
            val body = exchange.requestBody.readBytes().decodeToString()
            val now = System.nanoTime()
            val planner = "response_format" in body && "memory_extraction" !in body
            if (planner) {
                plannerRequests += PlannerRequest(now, body)
                // By default far past the budget; a plan that arrived would retrieve the isolated space's memory word.
                if (plannerDelayMs > 0) Thread.sleep(plannerDelayMs)
            } else if ("memory_extraction" !in body) {
                replyRequests += PlannerRequest(now, body)
            }
            val call = toolCall.takeUnless { planner || "memory_extraction" in body }
            val endsWithToolResult = call != null && runCatching {
                Json.parseToJsonElement(body).jsonObject["messages"]!!.jsonArray.last().jsonObject["role"]!!.jsonPrimitive.content == "tool"
            }.getOrDefault(false)
            if (endsWithToolResult) toolResultRequests += PlannerRequest(now, body)
            runCatching {
                exchange.responseHeaders.add("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.use { out ->
                    fun event(json: String) = out.write("data: $json\n\n".encodeToByteArray())
                    if (call != null && !endsWithToolResult) {
                        val args = Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(call.second))
                        event(
                            """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_${toolCallSentAt.size}",""" +
                                """"type":"function","function":{"name":"${call.first}","arguments":$args}}]}}]}""",
                        )
                        event("""{"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""")
                        event("[DONE]")
                        out.flush()
                        // Before the close, which the client may read past before this thread runs again. A
                        // measured step therefore includes the close: it can only overstate Kira's overhead.
                        toolCallSentAt += System.nanoTime()
                        out.close()
                        return@use
                    }
                    val chunks = replyChunks.takeUnless { planner || "memory_extraction" in body }
                    chunks?.forEach { chunk ->
                        event("""{"choices":[{"index":0,"delta":{"content":"$chunk"}}]}""")
                        chunkSentAt += System.nanoTime()
                        out.flush()
                        Thread.sleep(chunkGapMs)
                    }
                    val text = when {
                        chunks != null -> ""
                        planner -> plan
                        "memory_extraction" in body -> """{\"candidates\":[]}"""
                        else -> "Noted."
                    }
                    if (text.isNotEmpty()) event("""{"choices":[{"index":0,"delta":{"content":"$text"}}]}""")
                    event("""{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""")
                    event("[DONE]")
                }
            }
        }
        server.executor = Executors.newCachedThreadPool()
        server.start()
    }

    val baseUrl get() = "http://127.0.0.1:${server.address.port}/v1"

    private fun HttpExchange.json(json: String) {
        val bytes = json.encodeToByteArray()
        responseHeaders.add("Content-Type", "application/json")
        sendResponseHeaders(200, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    companion object {
        const val PLANNER_DELAY_MS = 3_000L
        const val LATE_PLAN =
            """{\"retrieveMemory\":true,\"memoryQueries\":[\"Haddad clinic\"],\"t3Machines\":[\"*\"],\"enableCalendar\":true}"""
        const val FAST_PLAN =
            """{\"retrieveMemory\":true,\"memoryQueries\":[\"Lisbon Alfama\"],\"t3Machines\":[],\"enableCalendar\":false}"""
    }
}
