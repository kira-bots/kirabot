package dev.kira.app

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.kira.app.di.isolatedKira
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.ui.chat.ChatIssue
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A reply the provider refuses while streaming is reported to the user (AT-CHAT-01). The live OpenAI benchmark
 * found turns that failed with HTTP 400 left an empty reply and no reason in the chat; the stored message had the
 * error code all along. The provider here is a fixture that answers every chat request with [status].
 */
class FailedReplyFlowTest {
    private class Fixture(status: Int, error: String) {
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

        init {
            server.createContext("/v1/models") { it.json(200, """{"object":"list","data":[{"id":"fixture-chat","object":"model"}]}""") }
            server.createContext("/v1/chat/completions") { exchange ->
                exchange.requestBody.readBytes()
                exchange.json(status, """{"error":{"message":"$error","type":"invalid_request_error"}}""")
            }
            server.executor = Executors.newCachedThreadPool()
            server.start()
        }

        val baseUrl get() = "http://127.0.0.1:${server.address.port}/v1"

        private fun HttpExchange.json(status: Int, json: String) {
            val bytes = json.encodeToByteArray()
            responseHeaders.add("Content-Type", "application/json")
            sendResponseHeaders(status, bytes.size.toLong())
            responseBody.use { it.write(bytes) }
        }
    }

    private var fixture: Fixture? = null

    @AfterTest fun stop() {
        fixture?.server?.stop(0)
    }

    @Test fun aRefusedRequestShowsWhyTheReplyFailed() = failedTurn(400, "Invalid schema for function", ChatIssue.SEND_FAILED)

    @Test fun aRejectedKeyPointsToProviderSettings() = failedTurn(401, "Incorrect API key provided", ChatIssue.PROVIDER_SETTINGS)

    @Test fun aRateLimitSaysToWait() = failedTurn(429, "Rate limit reached", ChatIssue.RATE_LIMIT)

    // A provider's own failure interrupts the reply. It used to show no banner and no Retry, and an error before the
    // stream pointed the user at their settings, which were fine.
    @Test fun aServerErrorOffersRetry() = failedTurn(500, "The server had an error", ChatIssue.PROVIDER_UNAVAILABLE, "interrupted")

    @Test fun anOverloadedProviderOffersRetry() = failedTurn(503, "Service unavailable", ChatIssue.PROVIDER_UNAVAILABLE, "interrupted")

    private fun failedTurn(status: Int, error: String, expected: ChatIssue, state: String = "failed") = runBlocking {
        val server = Fixture(status, error).also { fixture = it }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(60_000) {
                val dir = Files.createTempDirectory("kira-failed-reply").toFile().apply { deleteOnExit() }
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
                assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, server.baseUrl, "fixture-key", "fixture-chat", "")))

                // sendMessage returns once the turn has ended.
                controller.sendMessage("Hello?")

                val chat = controller.ui.value.chat
                val reply = assertNotNull(chat.messages.lastOrNull { !it.isUser }, "the failed reply is kept")
                assertEquals(state, reply.stateLabel)
                assertEquals(expected, chat.issue, "the chat says why the reply failed")
                assertTrue(!chat.streaming)
            }
        } finally {
            scope.cancel()
        }
    }
}
