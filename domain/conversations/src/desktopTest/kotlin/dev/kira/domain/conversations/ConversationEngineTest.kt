package dev.kira.domain.conversations

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.OutboxWorker
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.ClientMessageId
import dev.kira.core.model.KiraError
import dev.kira.core.model.MessageState
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.AccountRepository
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.BundledCatalog
import dev.kira.domain.providers.CatalogService
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.EmbedRequest
import dev.kira.domain.providers.EmbedResult
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.RemoteModel
import dev.kira.domain.providers.RouteRepository
import dev.kira.domain.providers.RouteSelector
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.usage.BudgetGuard
import dev.kira.domain.usage.UsageService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Send, idempotency, streaming checkpoint, cancel -> stopped, network error -> interrupted, offline queue (T-R1-CORE-03). */
class ConversationEngineTest {
    private class ScriptedPort(
        private val onStream: (InferenceRequest) -> Flow<InferenceEvent>,
    ) : InferencePort {
        override val dialect = Dialect.OPENAI_RESPONSES
        override suspend fun listModels(account: ProviderAccount): Outcome<List<RemoteModel>> = Outcome.Success(emptyList())
        override fun stream(request: InferenceRequest): Flow<InferenceEvent> = onStream(request)
        override suspend fun embed(request: EmbedRequest): Outcome<EmbedResult> = Outcome.Failure(KiraError.Policy("unused"))
    }

    private suspend fun withEnv(
        now: Long = BundledCatalog.GENERATED_AT_MILLIS + 10_000L,
        online: () -> Boolean = { true },
        onStream: (InferenceRequest) -> Flow<InferenceEvent>,
        block: suspend (KiraStore, SpaceId, ChatId, ConversationEngine, UsageService) -> Unit,
    ) {
        val dir = Files.createTempDirectory("kira-conv-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test", clock = { now })
        val opened = opener.open() as StoreOpenResult.Opened
        val store = opened.store
        try {
            val clock = KiraClock { now }
            val accounts = AccountRepository(store, secrets)
            val routes = RouteRepository(store)
            val catalog = CatalogService(pinnedPublicKey = null, clock = clock)
            val acc = (accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", "sk-1") as Outcome.Success).value
            routes.addRoute(acc.id, "gpt-4.1", "GPT-4.1", ModelRole.MAIN)
            val selector = RouteSelector(accounts, routes, catalog)
            val registry = DialectRegistry(listOf(ScriptedPort(onStream)))
            val usage = UsageService(store, catalog, clock)
            val guard = BudgetGuard(store, clock)
            val spaceId = SpaceId(store.spaces.list().first().id)
            val chatId = ChatId(store.chats.create(spaceId.value, "Test").id)
            kotlinx.coroutines.coroutineScope {
                val engine = ConversationEngine(
                    store = store,
                    routeSelector = selector,
                    turnExecutor = DirectProviderTurnExecutor(registry),
                    usageService = usage,
                    budgetGuard = guard,
                    scope = this,
                    clock = clock,
                    checkpointIntervalMillis = 10L,
                    isOnline = online,
                )
                block(store, spaceId, chatId, engine, usage)
            }
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun sendsStreamsCheckpointsDeduplicatesAndRecordsUsage() = runTest {
        withEnv(
            onStream = {
                flow {
                    emit(InferenceEvent.TextDelta("Hello "))
                    emit(InferenceEvent.TextDelta("Kira!"))
                    emit(InferenceEvent.Usage(TokenUsage(inputTokens = 100, outputTokens = 20)))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
            },
        ) { store, spaceId, chatId, engine, usage ->
            val clientId = ClientMessageId("msg-idemp-1")
            val first = engine.send(spaceId, chatId, "Hi", clientMessageId = clientId)
            assertIs<Outcome.Success<SendResult>>(first)
            engine.awaitTurn(chatId)

            // Re-sending the same clientMessageId is a no-op (no duplicate message)
            val dup = engine.send(spaceId, chatId, "Hi", clientMessageId = clientId)
            assertIs<Outcome.Success<SendResult>>(dup)
            assertEquals(first.value.userMessage.id, dup.value.userMessage.id)

            val msgs = store.messages.list(chatId.value)
            assertEquals(2, msgs.size)
            assertEquals(MessageState.COMPLETE.wire, msgs[0].state)
            assertEquals(MessageState.COMPLETE.wire, msgs[1].state)
            assertEquals("Hello Kira!", store.messages.parts(msgs[1].id).first { it.kind == "text" }.body)

            // Usage job enqueued in outbox and drains cleanly
            val worker = OutboxWorker(store, mapOf(usage.outboxHandler()))
            assertEquals(1, worker.drain())
            assertEquals(1, usage.aggregateSince(0L).totalCalls)
        }
    }

    @Test fun cancelMarksPartialReplyStoppedAndNetworkErrorMarksInterrupted() = runTest {
        val started = CompletableDeferred<Unit>()
        withEnv(
            onStream = {
                flow {
                    emit(InferenceEvent.TextDelta("Partial answer"))
                    started.complete(Unit)
                    delay(60_000L)
                }
            },
        ) { store, spaceId, chatId, engine, _ ->
            val sent = engine.send(spaceId, chatId, "Long question")
            assertIs<Outcome.Success<SendResult>>(sent)
            started.await()
            assertTrue(engine.cancel(chatId))
            val assistantId = sent.value.assistantMessage!!.id.value
            val row = store.messages.get(assistantId)!!
            assertEquals(MessageState.STOPPED.wire, row.state)
            assertEquals("Partial answer", store.messages.parts(assistantId).first { it.kind == "text" }.body)
        }

        // Network failure leaves message interrupted
        withEnv(
            onStream = {
                flow {
                    emit(InferenceEvent.TextDelta("Before drop"))
                    emit(InferenceEvent.Failed(KiraError.Network("socket reset")))
                }
            },
        ) { store, spaceId, chatId, engine, _ ->
            val sent = engine.send(spaceId, chatId, "Drop mid stream")
            assertIs<Outcome.Success<SendResult>>(sent)
            engine.awaitTurn(chatId)
            val assistantId = sent.value.assistantMessage!!.id.value
            assertEquals(MessageState.INTERRUPTED.wire, store.messages.get(assistantId)!!.state)
        }
    }

    @Test fun offlineSendQueuesAndFlushesOnReconnect() = runTest {
        var online = false
        withEnv(
            online = { online },
            onStream = {
                flow {
                    emit(InferenceEvent.TextDelta("Back online!"))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
            },
        ) { store, spaceId, chatId, engine, _ ->
            val sent = engine.send(spaceId, chatId, "Queued while offline")
            assertIs<Outcome.Success<SendResult>>(sent)
            assertTrue(sent.value.queuedOffline)
            assertEquals(MessageState.QUEUED.wire, store.messages.get(sent.value.userMessage.id.value)!!.state)

            online = true
            val stale = engine.flushOfflineQueue(spaceId, chatId)
            assertTrue(stale.isEmpty())
            engine.awaitTurn(chatId)
            val msgs = store.messages.list(chatId.value)
            assertEquals(2, msgs.size)
            assertEquals(MessageState.COMPLETE.wire, msgs[1].state)
        }
    }
}
