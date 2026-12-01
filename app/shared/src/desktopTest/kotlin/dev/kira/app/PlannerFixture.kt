package dev.kira.app

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.Executors

/**
 * A loopback OpenAI-compatible provider for the planner tests: it records when each planner and reply request
 * arrived, answers the planner after [plannerDelayMs] with [plan], answers memory extraction with no candidates,
 * and answers every reply with "Noted.".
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
            runCatching {
                exchange.responseHeaders.add("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.use { out ->
                    fun event(json: String) = out.write("data: $json\n\n".encodeToByteArray())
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
