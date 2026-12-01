package dev.kira.app

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.kira.app.di.isolatedKira
import dev.kira.core.database.StoreSession
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.ui.chat.ChatIssue
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Streaming stop, retry and recovery through the controller and the real OpenAI-compatible client and egress broker
 * (AT-CHAT-02/03, T-R1-DATA-02): the provider is an in-process SSE fixture on loopback that can hold a reply open,
 * drop the connection mid-reply, or answer in full.
 */
class StreamingRecoveryFlowTest {
    private enum class Mode { HOLD, DROP, ANSWER }

    private class Fixture {
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        @Volatile var mode = Mode.ANSWER
        val firstChunk = CountDownLatch(1)
        val release = CountDownLatch(1)
        @Volatile var answers = 0

        init {
            server.createContext("/v1/models") { it.json("""{"object":"list","data":[{"id":"fixture-chat","object":"model"}]}""") }
            server.createContext("/v1/chat/completions") { exchange ->
                val body = exchange.requestBody.readBytes().decodeToString()
                exchange.responseHeaders.add("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, 0)
                val out = exchange.responseBody
                fun chunk(text: String) {
                    val escaped = text.replace("\\", "\\\\").replace("\"", "\\\"")
                    out.write("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"$escaped\"}}]}\n\n".encodeToByteArray())
                    out.flush()
                }
                fun done() {
                    out.write("data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n".encodeToByteArray())
                    out.write("data: [DONE]\n\n".encodeToByteArray())
                }
                try {
                    if ("response_format" in body) {
                        // The planner: no memory, history or tools.
                        chunk("""{"retrieveMemory":false,"retrieveHistory":false,"memoryQueries":[],"historyQueries":[],"t3Machines":[],"mcpServers":[],"enableWeb":false,"enableCalendar":false}""")
                        done()
                        return@createContext
                    }
                    when (mode) {
                        Mode.HOLD -> {
                            chunk("Partial answer")
                            firstChunk.countDown()
                            release.await(30, TimeUnit.SECONDS)
                        }
                        Mode.DROP -> {
                            chunk("Before the drop")
                            firstChunk.countDown()
                            // Closing without [DONE] or finish_reason is a connection lost mid-reply.
                            exchange.close()
                            return@createContext
                        }
                        Mode.ANSWER -> {
                            answers++
                            chunk("Full answer")
                            done()
                        }
                    }
                } catch (_: java.io.IOException) {
                    // The client went away (Stop, or the app was killed).
                } finally {
                    runCatching { out.close() }
                }
            }
            // A held reply must not block the next request (the default executor is a single thread).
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

    @AfterTest fun stop() {
        fixture.release.countDown()
        fixture.server.stop(0)
    }

    private fun flowTest(body: suspend (CoroutineScope) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(60_000) { body(scope) }
        } finally {
            scope.cancel()
        }
    }

    private suspend fun KiraAppController.useFixture() {
        assertTrue(configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "")))
    }

    private fun KiraAppController.reply() = ui.value.chat.messages.lastOrNull { !it.isUser }

    private fun awaitFirstChunk() = assertTrue(fixture.firstChunk.await(20, TimeUnit.SECONDS), "the fixture sent the first chunk")

    @Test fun stopKeepsThePartialReplyAndRetryAnswersInFull() = flowTest { scope ->
        val dir = Files.createTempDirectory("kira-stream-stop").toFile().apply { deleteOnExit() }
        val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
        assertNotNull(controller.start())
        controller.useFixture()

        fixture.mode = Mode.HOLD
        controller.sendMessageAsync("Write the release notes")
        awaitFirstChunk()
        // Stop once the chat shows what arrived, long before the store's 1.5 s checkpoint would have it.
        controller.ui.first { ui -> ui.chat.streaming && ui.chat.messages.lastOrNull { !it.isUser }?.text == "Partial answer" }
        controller.stopActiveTurn()
        val stopped = controller.ui.first { !it.chat.streaming && it.chat.messages.any { m -> !m.isUser } }
        val partial = assertNotNull(stopped.chat.messages.lastOrNull { !it.isUser })
        assertEquals("stopped", partial.stateLabel)
        assertEquals("Partial answer", partial.text, "Stop keeps what already arrived")
        assertNull(stopped.chat.issue, "stopping is not an error")
        // Stop raises no banner, so Regenerate on the reply is how the user asks again; it used to be hidden.
        assertTrue(partial.canModify, "a stopped reply can be regenerated")

        fixture.mode = Mode.ANSWER
        controller.regenerateReply(partial.id)
        val answered = controller.ui.first { ui -> !ui.chat.streaming && ui.chat.messages.lastOrNull { !it.isUser }?.text == "Full answer" }
        assertNull(answered.chat.messages.last { !it.isUser }.stateLabel, "the retried reply is complete")
        assertEquals(1, answered.chat.messages.count { it.isUser }, "retry answers the same prompt; nothing is resent as new")
        assertEquals(1, fixture.answers)
    }

    @Test fun aDroppedConnectionIsInterruptedAndRetryRecovers() = flowTest { scope ->
        val dir = Files.createTempDirectory("kira-stream-drop").toFile().apply { deleteOnExit() }
        val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
        assertNotNull(controller.start())
        controller.useFixture()

        fixture.mode = Mode.DROP
        controller.sendMessageAsync("Summarize the meeting")
        awaitFirstChunk()
        val dropped = controller.ui.first { ui -> !ui.chat.streaming && ui.chat.messages.lastOrNull { !it.isUser }?.stateLabel != null }
        val interrupted = assertNotNull(dropped.chat.messages.lastOrNull { !it.isUser })
        assertEquals("interrupted", interrupted.stateLabel, "a lost connection is never shown as a finished reply")
        assertEquals("Before the drop", interrupted.text, "what arrived before the drop is kept")
        assertTrue(interrupted.canModify, "an interrupted reply can be regenerated")
        assertEquals(0, fixture.answers, "Kira does not resend on its own")
        // The chat says why and offers Retry; an interrupted reply used to get neither.
        assertEquals(ChatIssue.NETWORK, controller.ui.first { it.chat.issue != null }.chat.issue)

        fixture.mode = Mode.ANSWER
        controller.retryLastTurn()
        val recovered = controller.ui.first { ui -> !ui.chat.streaming && ui.chat.messages.lastOrNull { !it.isUser }?.text == "Full answer" }
        assertNull(recovered.chat.messages.last { !it.isUser }.stateLabel)
        assertNull(recovered.chat.issue, "a successful retry clears the banner")
        assertEquals(1, recovered.chat.messages.count { it.isUser }, "retry answers the same prompt; nothing is resent as new")
        assertEquals(1, fixture.answers)
    }

    @Test fun aReplyStreamingWhenTheAppIsKilledIsInterruptedOnRelaunchAndCanBeRetried() = flowTest { scope ->
        val dir = Files.createTempDirectory("kira-stream-kill").toFile().apply { deleteOnExit() }
        val secrets = InMemorySecretStore()
        // A killed process reports nothing. The frozen first app keeps reacting to store changes and reads its
        // closed store, which the driver refuses; those refusals are collected here instead of escaping into later
        // tests, and checked below to be the only thing it raised.
        val deadAppErrors = Collections.synchronizedList(mutableListOf<Throwable>())
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> deadAppErrors += e })
        val first = isolatedKira(testPlatform(dir, secrets))
        val before = KiraAppController(first.koin, firstScope)
        assertNotNull(before.start())
        before.useFixture()

        fixture.mode = Mode.HOLD
        before.sendMessageAsync("Plan the trip")
        awaitFirstChunk()
        before.ui.first { it.chat.streaming }
        val chat = assertNotNull(before.ui.value.chat.activeChatId)

        // A kill: the first app freezes mid-stream and never runs again, so nothing can record the reply as stopped.
        // Its store is closed and its turn stays blocked on the held response until the checks below are done;
        // cancelling it now would run its cancellation path, which a killed process never does.
        first.koin.get<StoreSession>().close()
        try {
            fixture.mode = Mode.ANSWER
            val controller = KiraAppController(isolatedKira(testPlatform(dir, secrets)).koin, scope)
            assertNotNull(controller.start())
            controller.selectChat(chat)
            val relaunched = controller.ui.first { ui -> ui.chat.activeChatId == chat && ui.chat.messages.any { !it.isUser } }
            assertFalse(relaunched.chat.streaming, "nothing is left streaming after a restart")
            assertEquals("interrupted", relaunched.chat.messages.last { !it.isUser }.stateLabel)
            assertNull(relaunched.chat.issue, "a reply interrupted before the restart raises no banner on opening the chat")
            assertEquals(0, fixture.answers, "startup recovery resends nothing")

            controller.retryLastTurn()
            val recovered = controller.ui.first { ui -> !ui.chat.streaming && ui.chat.messages.lastOrNull { !it.isUser }?.text == "Full answer" }
            assertNull(recovered.chat.messages.last { !it.isUser }.stateLabel)
            assertEquals(1, fixture.answers)
        } finally {
            firstScope.cancel()
            fixture.release.countDown()
        }
        val unexpected = synchronized(deadAppErrors) { deadAppErrors.filterNot { it is IllegalStateException && it.message == "the store is closed" } }
        assertTrue(unexpected.isEmpty(), "the killed app raised only closed-store refusals: $unexpected")
    }
}
