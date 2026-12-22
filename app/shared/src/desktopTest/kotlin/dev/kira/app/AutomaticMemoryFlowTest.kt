package dev.kira.app

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.kira.app.di.isolatedKira
import dev.kira.core.model.ChatId
import dev.kira.core.model.MemoryScope
import dev.kira.core.model.SpaceId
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
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Automatic memory in the running app (T-R1-MEM-02, AT-AMEM-01/02, ADR-015): after a chat goes quiet, one
 * extraction call reads the user's new messages and the stated facts are saved with their source message.
 * The model here is a fixture; extraction quality on real models is the memory eval's job.
 */
class AutomaticMemoryFlowTest {
    private class Fixture {
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val extractionBodies: MutableList<String> = Collections.synchronizedList(mutableListOf())

        @Volatile var extraction = EXTRACTION

        init {
            server.createContext("/v1/models") { it.json("""{"object":"list","data":[{"id":"fixture-chat","object":"model"}]}""") }
            server.createContext("/v1/chat/completions") { exchange ->
                val body = exchange.requestBody.readBytes().decodeToString()
                exchange.responseHeaders.add("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.use { out ->
                    fun event(json: String) = out.write("data: $json\n\n".encodeToByteArray())
                    val (text, usage) = when {
                        "memory_extraction" in body -> {
                            extractionBodies += body
                            extraction to """{"prompt_tokens":333,"completion_tokens":44}"""
                        }
                        "response_format" in body -> PLAN to """{"prompt_tokens":140,"completion_tokens":9}"""
                        else -> "Noted." to """{"prompt_tokens":520,"completion_tokens":3}"""
                    }
                    event("""{"choices":[{"index":0,"delta":{"content":"$text"}}]}""")
                    event("""{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""")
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

    @Test fun statedFactsAreSavedWithTheirSourceAfterTheChatGoesQuiet() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(90_000) {
                val dir = Files.createTempDirectory("kira-auto-memory").toFile().apply { deleteOnExit() }
                val koin = isolatedKira(testPlatform(dir, InMemorySecretStore())).koin
                val controller = KiraAppController(koin, scope, memoryDebounceMillis = 3_000)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "")))

                // Two turns inside one quiet window: one extraction call reads both.
                controller.sendMessage(FIRST)
                controller.sendMessage(SECOND)
                assertEquals(2, controller.ui.value.chat.messages.count { it.isUser })

                val chatId = assertNotNull(controller.ui.value.chat.activeChatId)
                val spaceId = SpaceId(assertNotNull(rt.store.chats.get(chatId)).space_id)
                var active = rt.memoryService.listActive(spaceId)
                while (active.isEmpty()) {
                    delay(100)
                    active = rt.memoryService.listActive(spaceId)
                }
                val memory = active.single()
                assertEquals("Alexandria", memory.valueText)

                // The call read the user's words only, and the memory links to the message that stated it.
                val request = fixture.extractionBodies.single()
                assertTrue("Alexandria" in request && "tea" in request, "both user turns were read")
                assertTrue("Noted." !in request, "assistant text is never read")
                val userMessages = rt.store.messages.list(chatId).filter { it.role == "user" }
                val source = rt.store.memories.sources(memory.id).single()
                assertEquals(userMessages.first().id, source.message_id)
                assertEquals("I moved to Alexandria last month", source.quote_text)

                // The extraction call is billed like the turn.
                var rows = rt.store.usage.listSince(0)
                while (rows.none { it.tokens_in == 333L }) {
                    delay(100)
                    rows = rt.store.usage.listSince(0)
                }
                assertEquals(1, rows.count { it.tokens_in == 333L })

                // The next window reads only the new message; what was read before is not sent again.
                controller.sendMessage(THIRD)
                while (fixture.extractionBodies.size < 2) delay(100)
                val second = fixture.extractionBodies[1]
                assertTrue(THIRD in second, "the new message is read")
                assertTrue(FIRST !in second && SECOND !in second, "already-read messages are not sent again")
                assertEquals(listOf("Alexandria"), rt.memoryService.listActive(spaceId).map { it.valueText })
            }
        } finally {
            scope.cancel()
        }
    }

    @Test fun aWindowWhoseExtractionFailsTwiceIsSkippedAndSaysWhy() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(60_000) {
                fixture.extraction = "not json"
                val dir = Files.createTempDirectory("kira-auto-memory-fail").toFile().apply { deleteOnExit() }
                val koin = isolatedKira(testPlatform(dir, InMemorySecretStore())).koin
                // The app's own window stays closed; this test runs a short one directly.
                val controller = KiraAppController(koin, scope, memoryDebounceMillis = 3_600_000)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "")))
                controller.sendMessage(FIRST)
                val chatId = assertNotNull(controller.ui.value.chat.activeChatId)
                val spaceId = SpaceId(assertNotNull(rt.store.chats.get(chatId)).space_id)

                val extraction = PostTurnMemoryExtraction(rt, scope, debounceMillis = 50, retryMillis = 50)
                extraction.schedule(ChatId(chatId))
                while (extraction.lastSkipped == null) delay(50)

                // Both attempts were made, nothing was saved, and the skip says why instead of passing as "nothing to remember".
                assertEquals(chatId, extraction.lastSkipped)
                assertTrue("not valid JSON" in assertNotNull(extraction.lastFailure), extraction.lastFailure)
                assertTrue("not json" !in assertNotNull(extraction.lastFailure), "the reply's text is not copied into the diagnostic")
                assertEquals(2, fixture.extractionBodies.size)
                assertTrue(rt.memoryService.listActive(spaceId).isEmpty())
            }
        } finally {
            scope.cancel()
        }
    }

    /** #129: a chat moved into an isolated Space before its window runs is read under that Space's policy. */
    @Test fun aChatMovedBeforeItsWindowRunsIsReadInItsNewSpace() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(60_000) {
                val dir = Files.createTempDirectory("kira-auto-memory-moved").toFile().apply { deleteOnExit() }
                val koin = isolatedKira(testPlatform(dir, InMemorySecretStore())).koin
                // The app's own window stays closed; the test runs the window itself after the move.
                val controller = KiraAppController(koin, scope, memoryDebounceMillis = 3_600_000)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "")))
                // Create a regular focused thread (Main Kira home stream is pinned to its Space and cannot be moved).
                controller.createNewChat()
                controller.sendMessage(FIRST)
                val chatId = assertNotNull(controller.ui.value.chat.activeChatId)
                val sharedSpace = SpaceId(assertNotNull(rt.store.chats.get(chatId)).space_id)
                val clinic = SpaceId(rt.store.spaces.create("Clinic", MemoryScope.ISOLATED.wire).id)
                assertTrue(rt.store.chats.move(chatId, sharedSpace.value, clinic.value))

                val extraction = PostTurnMemoryExtraction(rt, scope, debounceMillis = 50, retryMillis = 50)
                assertTrue(extraction.extractOnce(ChatId(chatId)))

                assertEquals(listOf("Alexandria"), rt.memoryService.listActive(clinic).map { it.valueText })
                assertTrue(rt.memoryService.listActive(sharedSpace).isEmpty(), "nothing said in the Clinic reaches shared Spaces")
            }
        } finally {
            scope.cancel()
        }
    }

    @Test fun postTurnExtractionSkipsSyntheticSpawnInitAndRelayPrompts() = runBlocking {
        val dir = Files.createTempDirectory("kira-mem-skip-synthetic").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(60_000) {
                val koin = isolatedKira(testPlatform(dir, InMemorySecretStore())).koin
                val controller = KiraAppController(koin, scope, memoryDebounceMillis = 3_600_000)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "")))
                val spaceId = rt.store.spaces.list().first().id
                val chat = rt.store.chats.create(spaceId, "Spawned")
                // Insert synthetic spawn-init & relay prompts (must NEVER trigger extraction LLM calls!)
                val m1 = (rt.store.messages.insertUserMessage(chat.id, "spawn-init:abc123", FIRST) as dev.kira.core.database.UserMessageInsert.Inserted).message
                rt.store.messages.transition(m1.id, "sending", "complete")
                val m2 = (rt.store.messages.insertUserMessage(chat.id, "relay:def456", SECOND) as dev.kira.core.database.UserMessageInsert.Inserted).message
                rt.store.messages.transition(m2.id, "sending", "complete")

                val extraction = PostTurnMemoryExtraction(rt, scope, debounceMillis = 50, retryMillis = 50)
                assertTrue(extraction.extractOnce(ChatId(chat.id)))
                assertEquals(0, fixture.extractionBodies.size, "Synthetic spawn-init:/relay: turns must not trigger PostTurnMemoryExtraction")
            }
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    private companion object {
        const val FIRST = "I moved to Alexandria last month for a new job."
        const val SECOND = "Also, I usually drink tea in the morning."
        const val THIRD = "I prefer reading science fiction books on the weekend."
        const val PLAN =
            """{\"retrieveMemory\":false,\"retrieveHistory\":false,\"memoryQueries\":[],\"historyQueries\":[],\"t3Machines\":[],\"mcpServers\":[],\"enableWeb\":false,\"enableCalendar\":false}"""
        const val EXTRACTION =
            """{\"candidates\":[{\"op\":\"ADD\",\"type\":\"fact\",\"subject\":\"user\",\"predicate\":\"home city\",\"value\":\"Alexandria\",\"displayText\":\"Lives in Alexandria\",\"quote\":\"I moved to Alexandria last month\",\"language\":\"en\",\"sensitivity\":\"normal\",\"confidence\":0.95}]}"""
    }
}
