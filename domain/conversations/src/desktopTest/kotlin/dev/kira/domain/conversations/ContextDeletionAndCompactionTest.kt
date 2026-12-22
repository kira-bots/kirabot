package dev.kira.domain.conversations

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.SearchQuery
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.Message
import dev.kira.core.model.MessageId
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.memory.CHAT_CONTEXT_SIZE_SETTING
import dev.kira.domain.memory.ChatContextPreset
import dev.kira.domain.providers.AccountRepository
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.BundledCatalog
import dev.kira.domain.providers.CatalogService
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ResolvedRoute
import dev.kira.domain.providers.RouteRepository
import dev.kira.domain.providers.RouteSelector
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.usage.BudgetGuard
import dev.kira.domain.usage.UsageService
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ContextDeletionAndCompactionTest {

    private class CapturingExecutor : TurnExecutor {
        val capturedPrompts = mutableListOf<Pair<String, List<String>>>()

        override fun execute(
            spaceId: SpaceId,
            chatId: ChatId,
            userMessage: Message,
            assistantMessageId: MessageId,
            route: ResolvedRoute,
            history: List<Message>,
            systemPrompt: String?,
        ) = flow {
            capturedPrompts += (systemPrompt.orEmpty() to history.map { it.text })
            emit(InferenceEvent.TextDelta("Ack: ${userMessage.text.take(30)}"))
            emit(InferenceEvent.Usage(TokenUsage(10, 5)))
            emit(InferenceEvent.Completed(StopReason.END_TURN))
        }
    }

    private suspend fun withTestEnv(
        compactor: (suspend (SpaceId, ChatId, String?, List<Message>) -> String?)? = null,
        block: suspend (KiraStore, SpaceId, ChatId, ConversationEngine, CapturingExecutor) -> Unit,
    ) {
        val now = BundledCatalog.GENERATED_AT_MILLIS + 10_000L
        val dir = Files.createTempDirectory("kira-compaction-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test", clock = { now })
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val clock = KiraClock { now }
            val accounts = AccountRepository(store, secrets)
            val routes = RouteRepository(store)
            val catalog = CatalogService(pinnedPublicKey = null, clock = clock)
            val acc = (accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", "sk-1") as Outcome.Success).value
            routes.addRoute(acc.id, "gpt-4.1", "GPT-4.1", ModelRole.MAIN)
            val selector = RouteSelector(accounts, routes, catalog)
            val usage = UsageService(store, catalog, clock)
            val guard = BudgetGuard(store, clock)
            val spaceId = SpaceId(store.spaces.list().first().id)
            val chatId = ChatId(store.chats.create(spaceId.value, "Test").id)
            val executor = CapturingExecutor()
            coroutineScope {
                val engine = ConversationEngine(
                    store = store,
                    routeSelector = selector,
                    turnExecutor = executor,
                    usageService = usage,
                    budgetGuard = guard,
                    scope = this,
                    clock = clock,
                    checkpointIntervalMillis = 10L,
                    contextCompactor = compactor,
                )
                block(store, spaceId, chatId, engine, executor)
            }
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun dualModeDeletionExcludeFromContextVsPermanentDeletePreservesChain() = runTest {
        withTestEnv { store, spaceId, chatId, engine, executor ->
            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Turn 1: Secret word ALPHA_KEEP")).value
            engine.awaitTurn(chatId)
            val t2 = assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Turn 2: Mistake BETA_EXCLUDE")).value
            engine.awaitTurn(chatId)
            val t3 = assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Turn 3: Noise GAMMA_DELETE")).value
            engine.awaitTurn(chatId)

            // Mode 1: Exclude Turn 2 (user + paired reply) from AI context only
            val excludedIds = engine.setMessageExcludedFromContext(chatId, t2.userMessage.id, excluded = true, includePairedReply = true)
            assertEquals(2, excludedIds.size)
            assertTrue(engine.isMessageExcludedFromContext(t2.userMessage.id))
            assertTrue(store.messages.list(chatId.value).any { it.id == t2.userMessage.id.value })

            // Turn 4: LLM prompt excludes BETA_EXCLUDE while retaining ALPHA_KEEP & GAMMA_DELETE
            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Turn 4: Check context")).value
            engine.awaitTurn(chatId)
            val hist4 = executor.capturedPrompts.last().second
            assertTrue(hist4.any { "ALPHA_KEEP" in it })
            assertFalse(hist4.any { "BETA_EXCLUDE" in it })
            assertTrue(hist4.any { "GAMMA_DELETE" in it })

            // Re-include Turn 2 -> LLM prompt sees BETA_EXCLUDE again!
            engine.setMessageExcludedFromContext(chatId, t2.userMessage.id, excluded = false, includePairedReply = true)
            assertFalse(engine.isMessageExcludedFromContext(t2.userMessage.id))
            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Turn 5: Re-included check")).value
            engine.awaitTurn(chatId)
            assertTrue(executor.capturedPrompts.last().second.any { "BETA_EXCLUDE" in it })

            // Mode 2: Delete Turn 3 (user + paired reply) permanently from chat & FTS, relinking children cleanly
            val deletedIds = engine.deleteMessageFromChat(chatId, t3.userMessage.id, includePairedReply = true)
            assertEquals(2, deletedIds.size)
            assertFalse(store.messages.list(chatId.value).any { it.id == t3.userMessage.id.value })
            assertTrue(store.search.search(SearchQuery(spaceId.value, "GAMMA_DELETE")).isEmpty())

            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Turn 6: Post-delete continuity")).value
            engine.awaitTurn(chatId)
            val hist6 = executor.capturedPrompts.last().second
            assertTrue(hist6.any { "ALPHA_KEEP" in it }, "Relinked parent chain must preserve Turn 1 after middle delete")
            assertFalse(hist6.any { "GAMMA_DELETE" in it })
        }
    }

    @Test
    fun autoContextCompactionRetainsEarlyFactsAcrossMultipleRolloversAndSupportsManualCompact() = runTest {
        var compactorCalls = 0
        withTestEnv(
            compactor = { _, _, prevSummary, newlyEvicted ->
                compactorCalls++
                buildString {
                    if (!prevSummary.isNullOrBlank()) appendLine(prevSummary)
                    newlyEvicted.forEach { m ->
                        if ("ZEPHYR-9941" in m.text) appendLine("- Early critical fact: Project ZEPHYR-9941")
                        else appendLine("- Compacted: ${m.text.take(40)}")
                    }
                }.trim()
            },
        ) { store, spaceId, chatId, engine, executor ->
            store.settings.put(CHAT_CONTEXT_SIZE_SETTING, ChatContextPreset.COMPACT.storageKey)

            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Remember codename ZEPHYR-9941 for our launch.")).value
            engine.awaitTurn(chatId)
            for (i in 2..16) {
                assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Follow-up discussion turn #$i with extra details.")).value
                engine.awaitTurn(chatId)
                engine.awaitCompaction(chatId)
            }

            assertTrue(compactorCalls >= 1, "Auto-compaction should trigger when crossing COMPACT rollover budget")
            val lastSystemPrompt = executor.capturedPrompts.last().first
            assertTrue("## Earlier Conversation Summary" in lastSystemPrompt)
            assertTrue("ZEPHYR-9941" in lastSystemPrompt, "Early fact ZEPHYR-9941 must be preserved in rolling summary after rollover")

            val manual = assertIs<Outcome.Success<String>>(engine.compactChat(spaceId, chatId, keepRecentTurns = 2)).value
            assertTrue(manual.isNotBlank())
        }
    }
}
