package dev.kira.app

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.kira.app.di.isolatedKira
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Usage reaches the ledger in the running app (T-R1-PROV-07, AT-PROV-05, AT-TOK-05): a chat turn records both the
 * context-planner call and the reply, with the tokens the provider reported, so cost meters and budgets see them.
 * Before the outbox worker ran in the app, records were queued and never written.
 */
class UsageLedgerFlowTest {
    /** An OpenAI-compatible model that reports different usage for the planner call and the reply. */
    private class Fixture {
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

        init {
            server.createContext("/v1/models") { it.json("""{"object":"list","data":[{"id":"fixture-chat","object":"model"}]}""") }
            server.createContext("/v1/chat/completions") { exchange ->
                val body = exchange.requestBody.readBytes().decodeToString()
                exchange.responseHeaders.add("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.use { out ->
                    fun event(json: String) = out.write("data: $json\n\n".encodeToByteArray())
                    val planner = "response_format" in body
                    val text = if (planner) {
                        """{\"retrieveMemory\":false,\"retrieveHistory\":false,\"memoryQueries\":[],\"historyQueries\":[],\"t3Machines\":[],\"mcpServers\":[],\"enableWeb\":false,\"enableCalendar\":false}"""
                    } else {
                        "Four."
                    }
                    event("""{"choices":[{"index":0,"delta":{"content":"$text"}}]}""")
                    event("""{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""")
                    val usage = if (planner) PLANNER_USAGE else REPLY_USAGE
                    event("""{"choices":[],"usage":$usage}""")
                    event("[DONE]")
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
    }

    private val fixture = Fixture()

    @AfterTest fun stop() = fixture.server.stop(0)

    @Test fun aChatTurnRecordsThePlannerAndTheReplyInTheLedger() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(60_000) {
                val dir = Files.createTempDirectory("kira-usage-ledger").toFile().apply { deleteOnExit() }
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "")))
                val since = System.currentTimeMillis() - 1_000

                controller.sendMessageAsync("What is two plus two?")
                val answered = withTimeoutOrNull(20_000) {
                    controller.ui.first { ui -> !ui.chat.streaming && ui.chat.messages.lastOrNull { !it.isUser }?.text == "Four." }
                }
                assertNotNull(answered, "no reply; last messages: ${controller.ui.value.chat.messages.takeLast(2)}")

                // The outbox worker writes the queued records shortly after the turn commits.
                var rows = rt.store.usage.listSince(since)
                val deadline = System.currentTimeMillis() + 20_000
                while (rows.size < 2 && System.currentTimeMillis() < deadline) {
                    delay(100)
                    rows = rt.store.usage.listSince(since)
                }
                if (rows.size < 2) {
                    val jobs = listOf("pending", "running", "done", "dead").joinToString { "$it=${rt.store.outbox.count(it)}" }
                    val logs = rt.logs.snapshot().takeLast(15).joinToString("\n") { "${it.tag}: ${it.message}" }
                    fail("usage rows: ${rows.size} (${rows.map { it.tokens_in }}); outbox jobs: $jobs\n$logs")
                }
                val planner = rows.single { it.tokens_in == 140L }
                val reply = rows.single { it.tokens_in == 520L }
                assertEquals(9L, planner.tokens_out)
                assertEquals(256L, reply.tokens_cached)
                assertEquals(3L, reply.tokens_out)
                assertTrue(rows.all { it.model_id == "fixture-chat" })
                assertNotNull(planner.chat_id, "the planner call is billed to the chat it planned")
                assertEquals(reply.chat_id, planner.chat_id)

                val summary = rt.usageService.aggregateSince(since)
                assertEquals(2, summary.totalCalls)
                assertEquals(660L, summary.tokensIn)
                assertEquals(12L, summary.tokensOut)
            }
        } finally {
            scope.cancel()
        }
    }

    private companion object {
        const val PLANNER_USAGE = """{"prompt_tokens":140,"completion_tokens":9,"total_tokens":149}"""
        const val REPLY_USAGE = """{"prompt_tokens":520,"completion_tokens":3,"total_tokens":523,"prompt_tokens_details":{"cached_tokens":256}}"""
    }
}
