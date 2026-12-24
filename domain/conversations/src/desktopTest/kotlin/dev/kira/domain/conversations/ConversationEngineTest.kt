package dev.kira.domain.conversations

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.OutboxWorker
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.database.toModel
import dev.kira.core.model.ChatId
import dev.kira.core.model.ClientMessageId
import dev.kira.core.model.KiraError
import dev.kira.core.model.MessageRole
import dev.kira.core.model.MessageState
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.AccountRepository
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.BundledCatalog
import dev.kira.domain.providers.CapabilityOverrides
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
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
        gate: RetrievalGate? = null,
        rewriter: MemoryQueryRewriter? = null,
        queryEmbedder: (suspend (String, SpaceId) -> Pair<String, FloatArray>?)? = null,
        tz: kotlinx.datetime.TimeZone = kotlinx.datetime.TimeZone.UTC,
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
                    retriever = gate?.let {
                        val memories = dev.kira.domain.memory.MemoryService(store)
                        dev.kira.domain.memory.HybridRetriever(store, memories, dev.kira.domain.memory.VectorIndex(store))
                    },
                    retrievalGate = gate,
                    queryEmbedder = queryEmbedder,
                    queryRewriter = rewriter,
                    timeZoneProvider = { tz },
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

    @Test fun aCitationOfAMemoryThatDoesNotExistIsDroppedFromTheSavedReply() = runTest {
        var realId = ""
        withEnv(
            onStream = {
                flow {
                    emit(InferenceEvent.TextDelta("You are planning a Lisbon trip [m:$realId] "))
                    // The live bench saw this: a fact found in chat history, cited with an id one past a real one.
                    emit(InferenceEvent.TextDelta("and you follow a vegetarian diet [m:${realId}X]."))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
            },
        ) { store, spaceId, chatId, engine, _ ->
            val saved = dev.kira.domain.memory.MemoryService(store).saveExplicit(
                spaceId, dev.kira.domain.memory.MemoryType.CONTEXT, "user", "trip", "Lisbon in March", "Planning a trip to Lisbon in March",
            )
            realId = assertIs<Outcome.Success<dev.kira.domain.memory.MemoryItem>>(saved).value.id
            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "What do you remember about me?"))
            engine.awaitTurn(chatId)
            val reply = store.messages.list(chatId.value).last()
            assertEquals(
                "You are planning a Lisbon trip [m:$realId] and you follow a vegetarian diet.",
                store.messages.parts(reply.id).first { it.kind == "text" }.body,
            )
        }
    }

    // Live qualification 47505050978: with no memory found, the model said "as I remember, Laila teaches English"
    // when the saved memory said pharmacist. A recall claim with no citation is kept but marked.
    @Test fun aReplyThatClaimsToRememberWithoutACitedMemoryIsMarked() = runTest {
        val replies = ArrayDeque(
            listOf(
                "حسب ما أتذكر، أختك ليلى بتشتغل مدرسة إنجليزي.",
                "As I remember, your sister teaches English.",
                "If you prefer, I can remember her job when you tell me.",
            ),
        )
        withEnv(
            onStream = {
                val text = replies.removeFirst()
                flow {
                    emit(InferenceEvent.TextDelta(text))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
            },
        ) { store, spaceId, chatId, engine, _ ->
            val saved = mutableListOf<String>()
            for (question in listOf("اختي ليلى بتشتغل ايه؟", "What does my sister do?", "Do you know her job?")) {
                assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, question))
                engine.awaitTurn(chatId)
                val reply = store.messages.list(chatId.value).last()
                saved += store.messages.parts(reply.id).first { it.kind == "text" }.body
            }
            assertEquals("حسب ما أتذكر، أختك ليلى بتشتغل مدرسة إنجليزي.\n\n(ملاحظة من Kira: لا توجد ذكرى محفوظة تؤكد هذا الكلام، فتحقق منه.)", saved[0])
            assertEquals("As I remember, your sister teaches English.\n\n(Note from Kira: no saved memory supports this, so please check it.)", saved[1])
            assertEquals("If you prefer, I can remember her job when you tell me.", saved[2], "an offer is not a recall claim")
        }
    }

    // Memory eval 46876784713: the planner's English keywords alone missed an Arabic fact the question itself finds.
    @Test fun aPlannedSearchAlsoUsesTheUsersOwnWords() = runTest {
        var systemPrompt: String? = null
        withEnv(
            gate = { _, _, _ -> RetrievalDecision(memory = true, queries = listOf("current employer")) },
            onStream = { request ->
                systemPrompt = request.systemPrompt
                flow { emit(InferenceEvent.Completed(StopReason.END_TURN)) }
            },
        ) { store, spaceId, chatId, engine, _ ->
            dev.kira.domain.memory.MemoryService(store).saveExplicit(
                spaceId, dev.kira.domain.memory.MemoryType.CONTEXT, "user", "employer", "اورنج", "انتقلت للعمل في شركة اورنج",
            )
            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "في اي شركة اعمل الان؟"))
            engine.awaitTurn(chatId)
            // A context memory is not in the always-on profile block: only the search can bring it in.
            assertTrue(systemPrompt.orEmpty().contains("شركة اورنج"), "the user's own words find the Arabic fact")
            assertTrue(ConversationEngine.NO_MEMORY_MATCHED_NOTE !in systemPrompt.orEmpty())
        }
    }

    // Arabic memory option 2, hard cases: a question that shares no word with the memory is rewritten once, and only
    // then; the rewrite's hits pass the same relevance threshold, so a question with no saved answer still finds none.
    @Test fun aQuestionWhoseWordsFindNoMemoryIsRewrittenOnce() = runTest {
        val prompts = mutableListOf<String>()
        val asked = mutableListOf<String>()
        withEnv(
            gate = { _, _, text -> RetrievalDecision(memory = "?" in text) },
            rewriter = { _, text ->
                asked += text
                if ("hair" in text) listOf("barbershop", "حلاق") else listOf("unrelated words")
            },
            onStream = { request ->
                prompts += request.systemPrompt.orEmpty()
                flow { emit(InferenceEvent.Completed(StopReason.END_TURN)) }
            },
        ) { store, spaceId, chatId, engine, _ ->
            dev.kira.domain.memory.MemoryService(store).saveExplicit(
                spaceId, dev.kira.domain.memory.MemoryType.CONTEXT, "user", "barber", "Hassan's barbershop", "I go to Hassan's barbershop",
            )
            suspend fun ask(text: String) {
                assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, text))
                engine.awaitTurn(chatId)
            }
            ask("Who cuts my hair?")
            assertEquals(listOf("Who cuts my hair?"), asked, "no shared word: one rewrite")
            assertTrue("Hassan's barbershop" in prompts.last(), "the rewritten queries find the memory")

            ask("Where is Hassan's barbershop?")
            assertEquals(1, asked.size, "a question whose own words find the memory is not rewritten")

            ask("What is my blood type?")
            assertEquals(2, asked.size)
            assertTrue(ConversationEngine.NO_MEMORY_MATCHED_NOTE in prompts.last(), "a rewrite that finds nothing relevant adds nothing")

            ask("Thanks, that's all.")
            assertEquals(2, asked.size, "a turn that needs no memory is never rewritten")
        }
    }

    // PR #184 latency gate (AT-ORCH-06): the rewrite waited 2.5 s on every memory turn of a space with no memories and
    // on a paused planner route. It runs only when the planner's route is usable and there is a memory to find.
    @Test fun noRewriteInASpaceWithoutMemoriesOrOnAPausedPlannerRoute() = runTest {
        val asked = mutableListOf<String>()
        withEnv(
            gate = { _, _, text -> RetrievalDecision(memory = "?" in text, contextLimited = "slow" in text, rewriteAllowed = "slow" !in text) },
            rewriter = { _, text -> asked += text; listOf("barbershop") },
            onStream = { flow { emit(InferenceEvent.Completed(StopReason.END_TURN)) } },
        ) { store, spaceId, chatId, engine, _ ->
            suspend fun ask(text: String) {
                assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, text))
                engine.awaitTurn(chatId)
            }
            ask("Who cuts my hair?")
            assertEquals(emptyList(), asked, "no memory in the space: nothing a rewrite could find")

            dev.kira.domain.memory.MemoryService(store).saveExplicit(
                spaceId, dev.kira.domain.memory.MemoryType.CONTEXT, "user", "barber", "Hassan's barbershop", "I go to Hassan's barbershop",
            )
            ask("Who cuts my hair, slow planner?")
            assertEquals(emptyList(), asked, "the planner route is paused or failed: it is not asked again")

            ask("Who cuts my hair?")
            assertEquals(listOf("Who cuts my hair?"), asked)
        }
    }

    // Live OpenAI qualification 2026-12-05: without today's date the model guessed one for "tomorrow at 9am", the
    // reminder was refused as past twice, and nothing was stored.
    @Test fun everyTurnTellsTheModelTheLocalDateTimeAndTimezone() = runTest {
        var systemPrompt: String? = null
        withEnv(
            now = 1_796_466_600_000L, // 2026-12-05T10:30:00Z
            tz = kotlinx.datetime.TimeZone.of("Africa/Cairo"),
            onStream = { request ->
                systemPrompt = request.systemPrompt
                flow { emit(InferenceEvent.Completed(StopReason.END_TURN)) }
            },
        ) { _, spaceId, chatId, engine, _ ->
            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Remind me tomorrow at 9am to call the bank."))
            engine.awaitTurn(chatId)
            assertTrue(
                "Saturday 2026-12-05, 12:30 (timezone Africa/Cairo)" in systemPrompt.orEmpty(),
                "the prompt names the local date, weekday, time and zone: ${systemPrompt.orEmpty().takeLast(200)}",
            )
            // A value saved in a note must come from the tool that computes it, not be written alongside it
            // (live OpenAI qualification 47529920884 saved 700665 for 1234 * 5678).
            assertTrue("wait for its result, and only then call the next" in systemPrompt.orEmpty())
            // Knowing the date must not turn date arithmetic into mental math (routing-dev2 d2-20, 2026-12-05).
            assertTrue("call the datetime tool with that date" in systemPrompt.orEmpty() && "with the calculator" in systemPrompt.orEmpty())
        }
    }

    @Test fun cancelMarksPartialReplyStoppedAndNetworkErrorMarksInterrupted() = runTest {
        withEnv(
            onStream = {
                flow {
                    emit(InferenceEvent.TextDelta("Partial answer"))
                    delay(60_000L)
                }
            },
        ) { store, spaceId, chatId, engine, _ ->
            val sent = engine.send(spaceId, chatId, "Long question")
            assertIs<Outcome.Success<SendResult>>(sent)
            val assistantId = sent.value.assistantMessage!!.id.value
            // Wait for the engine to show the text, not for the fake provider to have sent it: failWhenIdle hands events
            // over through a channel, so the provider can run ahead of the engine (gate run 46808345318).
            engine.liveReplies.first { it[assistantId] == "Partial answer" }
            assertTrue(engine.cancel(chatId))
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

    @Test fun retryDeduplicatesRegeneratedRepliesEnforcesBudgetAndTrimsOverContextWindow() = runTest {
        val captured = mutableListOf<InferenceRequest>()
        var replyNum = 0
        withEnv(
            onStream = { req ->
                captured += req
                val n = ++replyNum
                flow {
                    emit(InferenceEvent.TextDelta("Reply #$n"))
                    emit(InferenceEvent.Usage(TokenUsage(inputTokens = 100, outputTokens = 10)))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
            },
        ) { store, spaceId, chatId, engine, usage ->
            val first = (engine.send(spaceId, chatId, "Question 1") as Outcome.Success).value
            engine.awaitTurn(chatId)
            val firstReplyId = first.assistantMessage!!.id

            // Retry Question 1 -> creates a new reply with version_of pointing to firstReplyId
            val retried = (engine.retry(spaceId, chatId, first.userMessage.id) as Outcome.Success).value
            engine.awaitTurn(chatId)
            assertEquals(firstReplyId, retried.versionOf)

            // Next user turn must send ONLY Reply #2 (NOT both Reply #1 and Reply #2, Issue #18)
            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Question 2"))
            engine.awaitTurn(chatId)
            val assistantTextsSent = captured.last().messages
                .filter { it.role == MessageRole.ASSISTANT }
                .flatMap { it.parts }
                .filterIsInstance<dev.kira.domain.providers.InferencePart.Text>()
                .map { it.text }
            assertEquals(listOf("Reply #2"), assistantTextsSent)

            // BudgetGuard must also block retry() (Issue #21)
            val accountId = store.providers.listAccounts().first().id
            store.usage.createBudget(accountId = accountId, periodKind = "daily", limitMicros = 1L, warnPercent = 50, blockOnExceed = true)
            val worker = OutboxWorker(store, mapOf(usage.outboxHandler()))
            worker.drain()
            val blockedRetry = engine.retry(spaceId, chatId, first.userMessage.id)
            assertIs<Outcome.Failure>(blockedRetry)
            assertIs<KiraError.Policy>(blockedRetry.error)
        }
    }

    @Test fun editingTheFirstPromptKeepsTheOriginalConversationAndUsesOnlyTheNewBranch() = runTest {
        val requests = mutableListOf<InferenceRequest>()
        withEnv(onStream = { request ->
            requests += request
            flow {
                emit(InferenceEvent.TextDelta("A reply"))
                emit(InferenceEvent.Completed(StopReason.END_TURN))
            }
        }) { store, spaceId, chatId, engine, _ ->
            val original = assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Original prompt")).value
            engine.awaitTurn(chatId)
            val followUp = assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Original follow-up")).value
            engine.awaitTurn(chatId)
            val edit = assertIs<Outcome.Success<SendResult>>(
                engine.edit(spaceId, chatId, original.userMessage.id, "Edited prompt"),
            ).value
            engine.awaitTurn(chatId)

            assertEquals(original.userMessage.id, edit.userMessage.versionOf)
            assertEquals(null, edit.userMessage.parentId)
            val history = store.messages.list(chatId.value).map { it.toModel(store.messages.parts(it.id)) }
            assertEquals(
                listOf(original.userMessage.id, edit.userMessage.id),
                ActiveBranchResolver.versions(history)[edit.userMessage.id],
            )
            assertEquals(
                listOf(original.userMessage.id, original.assistantMessage!!.id, followUp.userMessage.id, followUp.assistantMessage!!.id),
                ActiveBranchResolver.visible(history, original.userMessage.id).map { it.id },
            )
            assertEquals(listOf(edit.userMessage.id, edit.assistantMessage!!.id), ActiveBranchResolver.visible(history, null).map { it.id })
            val lastRequestText = requests.last().messages.flatMap { it.parts }
                .filterIsInstance<dev.kira.domain.providers.InferencePart.Text>()
                .map { it.text }
            assertEquals(listOf("Edited prompt"), lastRequestText)
        }
    }

    @Test fun cancelRecordsEstimatedUsageAndImmediateFailureClearsStreamingChats() = runTest {
        withEnv(
            onStream = {
                flow {
                    emit(InferenceEvent.TextDelta("Some partial output tokens"))
                    delay(60_000L)
                }
            },
        ) { store, spaceId, chatId, engine, usage ->
            val sent = engine.send(spaceId, chatId, "Cancel me")
            assertIs<Outcome.Success<SendResult>>(sent)
            val assistantId = sent.value.assistantMessage!!.id.value
            // Wait for the engine to show the text, not for the fake provider to have sent it: failWhenIdle hands events
            // over through a channel, so the provider can run ahead of the engine (gate run 46808345318).
            engine.liveReplies.first { it[assistantId] == "Some partial output tokens" }
            assertTrue(engine.cancel(chatId))
            assertTrue(chatId !in engine.streamingChats.value)
            val worker = OutboxWorker(store, mapOf(usage.outboxHandler()))
            assertEquals(1, worker.drain(), "cancelled turn must still record estimated usage (Issue #21)")
            assertEquals(1, usage.aggregateSince(0L).totalCalls)
        }

        // Immediate failure on Default dispatcher must never leave chat stuck in streamingChats (Issue #25)
        withEnv(
            onStream = {
                flow { emit(InferenceEvent.Failed(KiraError.Auth("missing key"))) }
            },
        ) { _, spaceId, chatId, engine, _ ->
            repeat(10) { i ->
                assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Quick fail $i"))
                engine.awaitTurn(chatId)
                assertTrue(chatId !in engine.streamingChats.value, "chat must not stay stuck in streamingChats")
            }
        }
    }

    @Test fun fallbackMemorySearchRunsConcurrentlyWithGateAndAvoidsDuplicateUserEmbedding() = runTest {
        val embeddedQueries = mutableListOf<String>()
        val capturedPrompts = mutableListOf<String>()
        val embedStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gate = object : RetrievalGate {
            override fun shouldPrefetchFallbackMemory(spaceId: SpaceId, userText: String): Boolean =
                "diet" in userText.lowercase()

            override suspend fun decide(spaceId: SpaceId, chatId: ChatId, userText: String): RetrievalDecision {
                return if ("diet" in userText.lowercase()) {
                    // Only completes if fallback embedding actually started concurrently while decide() is suspended.
                    embedStarted.await()
                    RetrievalDecision(memory = true, queries = listOf(userText), contextLimited = true, rewriteAllowed = false)
                } else {
                    RetrievalDecision(memory = false)
                }
            }
        }
        withEnv(
            gate = gate,
            queryEmbedder = { query, _ ->
                embeddedQueries += query
                embedStarted.complete(Unit)
                "text-embedding-3-small" to floatArrayOf(1f, 0f)
            },
            onStream = { req ->
                capturedPrompts += req.systemPrompt.orEmpty()
                flow {
                    emit(InferenceEvent.TextDelta("Vegetarian."))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
            },
        ) { store, spaceId, chatId, engine, _ ->
            val mem = dev.kira.domain.memory.MemoryService(store)
            mem.saveExplicit(spaceId, dev.kira.domain.memory.MemoryType.PREFERENCE, "user", "diet", "Vegetarian diet", "User follows a vegetarian diet")

            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "What is my diet?"))
            engine.awaitTurn(chatId)
            assertTrue(embedStarted.isCompleted, "fallback embedding ran concurrently with RetrievalGate.decide")
            assertEquals(listOf("What is my diet?"), embeddedQueries, "user query embedded exactly once")
            assertTrue("vegetarian diet" in capturedPrompts.single().lowercase())

            // Non-memory turn with shouldPrefetchFallbackMemory=false never calls queryEmbedder.
            embeddedQueries.clear()
            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Thanks!"))
            engine.awaitTurn(chatId)
            assertTrue(embeddedQueries.isEmpty(), "ordinary turn never runs speculative embedding")
        }
    }

    @Test fun automaticFailoverSwitchesOnPreOutputRateLimitButRespectsExplicitRoute() = runTest {
        val attemptedModels = mutableListOf<String>()
        withEnv(
            onStream = { req ->
                attemptedModels += req.route.modelId
                if (req.route.modelId == "gpt-4.1") {
                    flow { emit(InferenceEvent.Failed(KiraError.RateLimit(5_000L))) }
                } else {
                    flow {
                        emit(InferenceEvent.TextDelta("Served by fallback ${req.route.modelId}"))
                        emit(InferenceEvent.Usage(TokenUsage(inputTokens = 10, outputTokens = 5)))
                        emit(InferenceEvent.Completed(StopReason.END_TURN))
                    }
                }
            },
        ) { store, spaceId, chatId, engine, usage ->
            val accountId = store.providers.listAccounts().first().id
            val primaryRouteId = store.providers.listRoutes().first().id
            val fallbackRoute = store.providers.createRoute(
                accountId = accountId,
                modelId = "gpt-4o-mini",
                displayName = "GPT-4o mini",
                role = ModelRole.MAIN.wire,
                priority = 5L,
                enabled = true,
                capabilitiesJson = "{}",
                optionsJson = "{}",
            )

            // Auto selection fails over from gpt-4.1 (429) to gpt-4o-mini before any text is emitted.
            val autoSend = assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Hello fallback")).value
            engine.awaitTurn(chatId)
            assertEquals(listOf("gpt-4.1", "gpt-4o-mini"), attemptedModels)
            val replyId = autoSend.assistantMessage!!.id.value
            assertEquals(MessageState.COMPLETE.wire, store.messages.get(replyId)!!.state)
            assertEquals("Served by fallback gpt-4o-mini", store.messages.parts(replyId).first { it.kind == "text" }.body)
            assertEquals(fallbackRoute.id, store.messages.get(replyId)!!.route_id, "message.route_id must match failover serving route")

            // Usage is recorded against the route that actually served the turn.
            val worker = OutboxWorker(store, mapOf(usage.outboxHandler()))
            worker.drain()
            val recorded = store.usage.listSince(0L)
            assertEquals(fallbackRoute.id, recorded.last().route_id)

            // Explicit route selection MUST NEVER silently switch to another model.
            attemptedModels.clear()
            val explicitSend = assertIs<Outcome.Success<SendResult>>(
                engine.send(spaceId, chatId, "Stay explicit", explicitRouteId = dev.kira.core.model.RouteId(primaryRouteId)),
            ).value
            engine.awaitTurn(chatId)
            assertEquals(listOf("gpt-4.1"), attemptedModels)
            assertEquals(MessageState.FAILED.wire, store.messages.get(explicitSend.assistantMessage!!.id.value)!!.state)
        }
    }

    @Test fun incognitoChatNeverInjectsMemoriesAndIsExcludedFromBackups() = runTest {
        val prompts = mutableListOf<String>()
        withEnv(
            onStream = { req ->
                prompts += req.systemPrompt.orEmpty()
                flow {
                    emit(InferenceEvent.TextDelta("Private reply"))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
            },
        ) { store, spaceId, _, engine, _ ->
            val mem = dev.kira.domain.memory.MemoryService(store)
            mem.saveExplicit(spaceId, dev.kira.domain.memory.MemoryType.FACT, "user", "secret_hobby", "beekeeping", "User keeps honeybees", pinned = true)

            val privateChatId = ChatId(store.chats.create(spaceId.value, "Private", incognito = true).id)
            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, privateChatId, "Hello private"))
            engine.awaitTurn(privateChatId)

            assertTrue("honeybees" !in prompts.single().lowercase(), "incognito prompt must never include personal memories")
            val snapshot = store.backups.captureSnapshot()
            assertTrue(snapshot.chats.none { it.id == privateChatId.value }, "incognito chats must be excluded from backups")
        }
    }

    @Test fun cancelCleansUpOrphanedStreamingRowsWhenNoActiveTurnExists() = runTest {
        withEnv(
            onStream = { flow { emit(InferenceEvent.Completed(StopReason.END_TURN)) } },
        ) { store, _, chatId, engine, _ ->
            val user = (store.messages.insertUserMessage(chatId.value, "orphan-u1", "Hello") as dev.kira.core.database.UserMessageInsert.Inserted).message
            store.messages.transition(user.id, MessageState.SENDING.wire, MessageState.COMPLETE.wire)
            val stuckAssistant = store.messages.startAssistant(chatId.value, user.id, routeId = null, clientMsgId = "orphan-a1")
            val stuckRun = store.runs.start(chatId.value, user.id)

            // activeTurns has no entry for chatId, yet Stop must still unstick the orphaned DB rows.
            assertTrue(engine.cancel(chatId))
            assertEquals(MessageState.STOPPED.wire, store.messages.get(stuckAssistant.id)!!.state)
            assertEquals("stopped", store.runs.get(stuckRun.id)!!.state)
        }
    }

    @Test fun strictAutoOnlyComplexityRoutingNeverOverridesManualSelectionAndRunsSingleRetrieval() = runTest {
        val servedModels = mutableListOf<String>()
        val capturedPrompts = mutableListOf<String>()
        var gateCalls = 0
        var nextComplexity = TurnComplexity.SIMPLE_FAST
        val gate = RetrievalGate { _, _, _ ->
            gateCalls++
            RetrievalDecision(memory = false, complexity = nextComplexity)
        }
        withEnv(
            gate = gate,
            onStream = { req ->
                servedModels += req.route.modelId
                capturedPrompts += req.systemPrompt.orEmpty()
                flow {
                    emit(InferenceEvent.TextDelta("reply from ${req.route.modelId}"))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
            },
        ) { store, spaceId, chatId, engine, _ ->
            val accountId = store.providers.listAccounts().single().id
            val mainRouteId = store.providers.listRoutes().single { it.role == ModelRole.MAIN.wire }.id
            // Add a dedicated FAST route so Auto SIMPLE_FAST can pick it.
            val fastRoute = store.providers.createRoute(
                accountId = accountId,
                modelId = "gpt-4.1-mini",
                displayName = "GPT-4.1 Mini",
                role = ModelRole.FAST.wire,
                priority = 0L,
                enabled = true,
                capabilitiesJson = "{}",
                optionsJson = "{}",
            )

            // 1. Auto mode + SIMPLE_FAST -> routes to FAST model with exactly 1 gate call.
            nextComplexity = TurnComplexity.SIMPLE_FAST
            gateCalls = 0
            val r1 = assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Hey!")).value
            engine.awaitTurn(chatId)
            assertEquals("gpt-4.1-mini", servedModels.last())
            assertEquals(fastRoute.id, store.messages.get(r1.assistantMessage!!.id.value)!!.route_id)
            assertEquals(1, gateCalls, "retrieval must run once per turn, never duplicated")
            assertTrue(
                ConversationEngine.VISION_RECEIPT_LIFE_HUB_HINT !in capturedPrompts.last(),
                "text-only turns must not receive vision hint (preserves prompt cache)",
            )

            // 2. Auto mode + COMPLEX_MAIN -> routes to MAIN model.
            nextComplexity = TurnComplexity.COMPLEX_MAIN
            val r2 = assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Explain Paxos vs Raft")).value
            engine.awaitTurn(chatId)
            assertEquals("gpt-4.1", servedModels.last())
            assertEquals(mainRouteId, store.messages.get(r2.assistantMessage!!.id.value)!!.route_id)

            // 3. HARD INVARIANT: Manual selection is NEVER overridden even when gate returns SIMPLE_FAST.
            nextComplexity = TurnComplexity.SIMPLE_FAST
            val r3 = assertIs<Outcome.Success<SendResult>>(
                engine.send(spaceId, chatId, "Hi", explicitRouteId = dev.kira.core.model.RouteId(mainRouteId)),
            ).value
            engine.awaitTurn(chatId)
            assertEquals("gpt-4.1", servedModels.last(), "Manual model pick must NEVER be downgraded to FAST")
            assertEquals(mainRouteId, store.messages.get(r3.assistantMessage!!.id.value)!!.route_id)

            // 4. Image attachment on active turn -> stays on MAIN (non-empty requirements) AND injects Vision hint.
            nextComplexity = TurnComplexity.SIMPLE_FAST
            val attDir = Files.createTempDirectory("kira-att-test").toFile().apply { deleteOnExit() }
            val attStore = dev.kira.core.database.AttachmentStore(
                store,
                dev.kira.core.database.StoreKey(ByteArray(32) { 7 }),
                dev.kira.core.database.FileBlobStorage(attDir),
            )
            val storedImg = (
                attStore.put(spaceId.value, "image/jpeg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())) as Outcome.Success
            ).value
            val r4 = assertIs<Outcome.Success<SendResult>>(
                engine.send(
                    spaceId,
                    chatId,
                    "Save this receipt",
                    attachments = listOf(OutgoingAttachment(storedImg.sha256, "receipt.jpg", "image/jpeg")),
                ),
            ).value
            engine.awaitTurn(chatId)
            assertEquals("gpt-4.1", servedModels.last(), "Attachment turn with capability requirements must stay on MAIN")
            assertEquals(mainRouteId, store.messages.get(r4.assistantMessage!!.id.value)!!.route_id)
            assertTrue(
                ConversationEngine.VISION_RECEIPT_LIFE_HUB_HINT in capturedPrompts.last(),
                "image attachment turn must include concise vision receipt extraction hint",
            )
        }
    }

    @Test fun homeChatAutoSpawnsChildThreadCopiesAttachmentsTracksLifecycleAndKeepsInMain() = runTest {
        val gate = object : RetrievalGate {
            override suspend fun decide(spaceId: SpaceId, chatId: ChatId, userText: String) = RetrievalDecision(memory = false)
            override suspend fun decideForTurn(
                spaceId: SpaceId,
                chatId: ChatId,
                userText: String,
                triggerMessageId: dev.kira.core.model.MessageId?,
                isHomeChat: Boolean,
                incognito: Boolean,
            ): RetrievalDecision = RetrievalDecision(
                memory = false,
                spawnThread = isHomeChat && !incognito,
                suggestedThreadTitle = "Deploy K8s Cluster",
                complexity = TurnComplexity.COMPLEX_MAIN,
            )
        }
        withEnv(
            gate = gate,
            onStream = {
                flow {
                    emit(InferenceEvent.TextDelta("Step 1: Provision cluster nodes and configure ingress cleanly."))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
            },
        ) { store, spaceId, _, engine, _ ->
            val home = store.chats.ensureHomeChat(spaceId.value)
            assertEquals(1L, home.is_home)
            val attDir = Files.createTempDirectory("kira-spawn-att").toFile().apply { deleteOnExit() }
            val attStore = dev.kira.core.database.AttachmentStore(
                store,
                dev.kira.core.database.StoreKey(ByteArray(32) { 9 }),
                dev.kira.core.database.FileBlobStorage(attDir),
            )
            val storedSpec = (
                attStore.put(spaceId.value, "text/plain", "k8s spec".encodeToByteArray()) as Outcome.Success
            ).value
            val sendRes = assertIs<Outcome.Success<SendResult>>(
                engine.send(
                    spaceId = spaceId,
                    chatId = ChatId(home.id),
                    text = "Build a complete Kubernetes deployment plan",
                    attachments = listOf(OutgoingAttachment(storedSpec.sha256, "spec.txt", "text/plain")),
                ),
            ).value
            val childId = sendRes.spawnedThreadId
            assertTrue(childId != null, "Main Kira turn must auto-spawn child thread")
            engine.awaitTurn(childId)

            val childRow = store.chats.get(childId.value)!!
            assertEquals(home.id, childRow.parent_chat_id)
            assertEquals(sendRes.userMessage.id.value, childRow.spawn_source_message_id)
            assertEquals("Deploy K8s Cluster", childRow.title)
            assertEquals("completed", childRow.thread_status)
            assertTrue(!childRow.summary_receipt.isNullOrBlank() && childRow.summary_receipt!!.length <= 140)

            // Attachment part must be copied onto child's user message too.
            val childMsgs = store.messages.list(childId.value)
            assertEquals(2, childMsgs.size)
            val childUserParts = store.messages.parts(childMsgs.first().id)
            assertTrue(childUserParts.any { it.kind == "attachment" && it.ref == storedSpec.sha256 })

            // Keep in Main copies reply inline under u_home and archives the child thread.
            val kept = assertIs<Outcome.Success<dev.kira.core.model.Message?>>(engine.keepThreadInMain(spaceId, childId)).value
            assertTrue(kept != null && "Step 1:" in kept.text)
            assertEquals(sendRes.userMessage.id, kept.parentId)
            assertEquals("archived", store.chats.get(childId.value)!!.state)
            val homeMsgs = store.messages.list(home.id)
            assertEquals(2, homeMsgs.size, "Main Kira now holds both u_home and the inline reply")
        }
    }

    @Test fun sendReleasesImmediatelyWhileRetrievalRunsInBackgroundAndPrefetchesEmbedding() = runTest {
        val gateRelease = kotlinx.coroutines.CompletableDeferred<Unit>()
        val embedStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val embeddedQueries = mutableListOf<String>()
        val capturedPrompts = mutableListOf<String>()
        val gate = object : RetrievalGate {
            override suspend fun maySpawnThread(spaceId: SpaceId, userText: String): Boolean = false
            override suspend fun shouldPrefetchQueryEmbedding(spaceId: SpaceId, userText: String): Boolean = true
            override suspend fun decide(spaceId: SpaceId, chatId: ChatId, userText: String): RetrievalDecision {
                // Only completes once concurrent query embedding starts AND caller releases gateRelease.
                embedStarted.await()
                gateRelease.await()
                return RetrievalDecision(memory = true, queries = listOf(userText))
            }
        }
        withEnv(
            gate = gate,
            queryEmbedder = { query, _ ->
                embeddedQueries += query
                embedStarted.complete(Unit)
                "emb-1" to floatArrayOf(1f, 0f)
            },
            onStream = { req ->
                capturedPrompts += req.systemPrompt.orEmpty()
                flow {
                    emit(InferenceEvent.TextDelta("Espresso."))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
            },
        ) { store, spaceId, chatId, engine, _ ->
            assertTrue(ConversationEngine.RESCUE_BUDGET_MILLIS in 1_500L..4_000L, "rescue budget must allow fast rewrites without timing out at 1200ms")

            // Quiet writes must NOT bump store.changes, while normal writes do; slow query callback works.
            val changesBefore = store.changes.value
            store.settings.putQuiet("internal.test", "v1")
            assertEquals(changesBefore, store.changes.value, "putQuiet must not bump store.changes")
            assertEquals("v1", store.settings.get("internal.test"))
            store.settings.deleteQuiet("internal.test")
            assertEquals(changesBefore, store.changes.value, "deleteQuiet must not bump store.changes")

            // send() returns IMMEDIATELY with user COMPLETE + assistant STREAMING before gate finishes!
            val sent = assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "What coffee do I drink?")).value
            assertEquals(MessageState.COMPLETE, sent.userMessage.state)
            assertEquals(MessageState.STREAMING, sent.assistantMessage?.state)
            assertTrue(!gateRelease.isCompleted, "send() must return before retrieval gate finishes")

            // Now let the background job finish retrieval + streaming.
            gateRelease.complete(Unit)
            engine.awaitTurn(chatId)
            assertTrue(embedStarted.isCompleted, "query embedding must prefetch concurrently alongside decision gate")
            assertEquals(listOf("What coffee do I drink?"), embeddedQueries, "user query embedded exactly once")
            assertEquals(MessageState.COMPLETE.wire, store.messages.get(sent.assistantMessage!!.id.value)!!.state)
        }
    }

    @Test fun compactContextPresetUpdatesRollingSummaryOnlyOnAnchorRolloverAndKeepsStablePrefixByteIdentical() = runTest {
        val capturedRequests = mutableListOf<InferenceRequest>()
        withEnv(
            onStream = { req ->
                capturedRequests += req
                flow {
                    emit(InferenceEvent.TextDelta("Ack ${capturedRequests.size}"))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
            },
        ) { store, spaceId, chatId, engine, _ ->
            store.settings.put(dev.kira.domain.memory.CHAT_CONTEXT_SIZE_SETTING, dev.kira.domain.memory.ChatContextPreset.COMPACT.storageKey)
            val anchorKey = ConversationEngine.contextAnchorKey(chatId)
            val summaryKey = ConversationEngine.rollingSummaryKey(chatId)

            // 12 turns = 24 messages (within COMPACT 8t + 4t slack = 24 msgs): no anchor rollover, no summary churn!
            for (t in 1..12) {
                assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Turn $t detail"))
                engine.awaitTurn(chatId)
            }
            assertEquals(null, store.settings.get(anchorKey))
            assertEquals(null, store.settings.get(summaryKey))
            assertEquals(23, capturedRequests.last().messages.size) // 11 pairs + current user msg

            // Turn 13 (25th message > 24): runs non-blocking post-turn async compaction so TTFT is 0ms,
            // then persists anchor + rolling summary for Turn 14 onward!
            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Turn 13 triggers rollover"))
            engine.awaitTurn(chatId)
            engine.awaitCompaction(chatId)
            val anchorAfterRollover = store.settings.get(anchorKey)
            val summaryAfterRollover = store.settings.get(summaryKey)
            assertTrue(!anchorAfterRollover.isNullOrBlank(), "anchor must be persisted on rollover")
            assertTrue(!summaryAfterRollover.isNullOrBlank(), "rolling summary must be persisted on rollover")
            assertTrue("Turn 1 detail" in summaryAfterRollover || "Turn 2 detail" in summaryAfterRollover)
            assertTrue("Turn 13 triggers rollover" !in summaryAfterRollover, "kept messages must not be duplicated in rolling summary")

            // Turn 14 consumes the persisted rolling summary; Turn 15 stays inside the slack window ->
            // anchor, summary, and stableSystem stay BYTE-IDENTICAL across turns between rollovers!
            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Turn 14 consumes summary"))
            engine.awaitTurn(chatId)
            val stablePrefixTurn14 = capturedRequests.last().systemPrompt!!.substringBefore("\n\n## Current Time")
            val summaryAfterTurn14 = store.settings.get(summaryKey)

            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Turn 15 stays append-only"))
            engine.awaitTurn(chatId)
            assertEquals(anchorAfterRollover, store.settings.get(anchorKey))
            assertEquals(summaryAfterTurn14, store.settings.get(summaryKey))
            val stablePrefixTurn15 = capturedRequests.last().systemPrompt!!.substringBefore("\n\n## Current Time")
            assertEquals(stablePrefixTurn14, stablePrefixTurn15, "stableSystem must stay byte-identical across turns between rollovers")
        }
    }

    @Test fun mainKiraPairsSpawnedThreadPromptWithHandoffReceiptSoLaterTurnNeverReExecutesIt() = runTest {
        val captured = mutableListOf<InferenceRequest>()
        withEnv(
            onStream = { req ->
                captured += req
                flow {
                    emit(InferenceEvent.TextDelta("Bitcoin is trading around $100,000."))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
            },
        ) { store, spaceId, _, engine, _ ->
            val homeChat = store.chats.ensureHomeChat(spaceId.value)
            val homeId = ChatId(homeChat.id)
            // Simulate an earlier prompt in Main Kira that spawned a child thread (no inline assistant row in Main Kira).
            val spawnedUser = store.messages.insertUserMessage(homeId.value, "cm-x", "Check my X notifications and reply to Ahmed").message
            store.messages.transition(spawnedUser.id, "sending", "complete")
            val childThread = store.chats.createThread(
                spaceId = spaceId.value,
                parentChatId = homeId.value,
                spawnSourceMessageId = spawnedUser.id,
                title = "X Notifications & DM",
                threadStatus = "completed",
            )
            store.chats.updateThreadMeta(childThread.id, "completed", "Checked X notifications and drafted reply.")

            // Send an unrelated prompt in Main Kira (Bitcoin price).
            val sent = engine.send(spaceId, homeId, "What is Bitcoin price today?", allowSpawn = false)
            assertIs<Outcome.Success<SendResult>>(sent)
            engine.awaitTurn(homeId)

            val msgs = captured.single().messages
            // Expected history: [User(X task), Synthetic Assistant(Delegated handoff receipt), User(Bitcoin price)]
            assertEquals(3, msgs.size, "spawned user prompt must be paired with a synthetic assistant handoff receipt")
            assertEquals(MessageRole.USER, msgs[0].role)
            assertEquals(MessageRole.ASSISTANT, msgs[1].role)
            val receiptText = msgs[1].parts.filterIsInstance<dev.kira.domain.providers.InferencePart.Text>().joinToString("") { it.text }
            assertTrue("X Notifications & DM" in receiptText)
            assertTrue("do NOT re-execute" in receiptText)
            assertEquals(MessageRole.USER, msgs[2].role)
        }
    }

    @Test fun stepLimitPersistsContinueCodeAndContinueAfterStepLimitResumesCleanly() = runTest {
        val captured = mutableListOf<InferenceRequest>()
        var turnNum = 0
        withEnv(
            onStream = { req ->
                captured += req
                turnNum++
                flow {
                    if (turnNum == 1) {
                        emit(InferenceEvent.TextDelta("Completed steps 1-5 so far."))
                        emit(InferenceEvent.Completed(StopReason.MAX_TOKENS))
                    } else {
                        emit(InferenceEvent.TextDelta("Finished remaining steps 6-8!"))
                        emit(InferenceEvent.Completed(StopReason.END_TURN))
                    }
                }
            },
        ) { store, spaceId, chatId, engine, _ ->
            val sent = assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Do multi-step research"))
            engine.awaitTurn(chatId)
            val pausedId = sent.value.assistantMessage!!.id
            val pausedMsg = store.messages.get(pausedId.value)!!
            assertEquals("complete", pausedMsg.state)
            assertEquals(ConversationEngine.STEP_LIMIT_CONTINUE_CODE, pausedMsg.error_code)

            val continued = assertIs<Outcome.Success<dev.kira.core.model.Message>>(
                engine.continueAfterStepLimit(spaceId, chatId, pausedId),
            )
            engine.awaitTurn(chatId)
            assertEquals(pausedId, continued.value.id, "continuation must reuse the same assistant message in-place")
            val finalMsg = store.messages.get(continued.value.id.value)!!
            assertEquals("complete", finalMsg.state)
            assertEquals(null, finalMsg.error_code)
            val allAssistantMsgs = store.messages.list(chatId.value).filter { it.role == "assistant" }
            assertEquals(1, allAssistantMsgs.size, "continuation must not fork a < 1/2 > sibling version branch")
            val combinedText = store.messages.parts(finalMsg.id).filter { it.kind == "text" }.joinToString("") { it.body }
            assertTrue("Completed steps 1-5 so far." in combinedText, "pre-pause text must be preserved: $combinedText")
            assertTrue("Finished remaining steps 6-8!" in combinedText, "continuation text must be appended: $combinedText")
            assertTrue("Step-Budget Continuation" in captured.last().systemPrompt.orEmpty())
            assertTrue("Completed steps 1-5 so far." in captured.last().systemPrompt.orEmpty())
        }
    }

    @Test fun continueAfterEffectsPreservesSingleAssistantTurnWithAccumulatedUsageAndZeroVersionSplit() = runTest {
        var turnNum = 0
        withEnv(
            onStream = {
                turnNum++
                flow {
                    if (turnNum == 1) {
                        emit(InferenceEvent.TextDelta("Paused to request encrypted X PIN."))
                        emit(InferenceEvent.Usage(TokenUsage(inputTokens = 200, outputTokens = 20)))
                        emit(InferenceEvent.Completed(StopReason.END_TURN))
                    } else {
                        emit(InferenceEvent.TextDelta("PIN filled and notifications checked!"))
                        emit(InferenceEvent.Usage(TokenUsage(inputTokens = 300, outputTokens = 35)))
                        emit(InferenceEvent.Completed(StopReason.END_TURN))
                    }
                }
            },
        ) { store, spaceId, chatId, engine, _ ->
            val sent = assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Check my X DMs"))
            engine.awaitTurn(chatId)
            val userMsgId = sent.value.userMessage.id
            val firstAssistantId = sent.value.assistantMessage!!.id

            val resumed = assertIs<Outcome.Success<dev.kira.core.model.Message>>(
                engine.continueAfterEffects(
                    spaceId = spaceId,
                    chatId = chatId,
                    userMessageId = userMsgId,
                    approvedResultsBlock = "## Encrypted Browser Secret Saved\nThe user saved secret 'x_pin'.",
                ),
            )
            engine.awaitTurn(chatId)

            assertEquals(firstAssistantId, resumed.value.id, "secret continuation must stay in the exact same assistant message")
            val assistantRows = store.messages.list(chatId.value).filter { it.role == "assistant" }
            assertEquals(1, assistantRows.size, "must not fork a second assistant version branch (< 1/2 >)")
            assertEquals(null, assistantRows.single().version_of)
            val combinedText = store.messages.parts(firstAssistantId.value).filter { it.kind == "text" }.joinToString("") { it.body }
            assertTrue("Paused to request encrypted X PIN." in combinedText)
            assertTrue("PIN filled and notifications checked!" in combinedText)

            val allMsgs = store.messages.list(chatId.value).map { it.toModel(store.messages.parts(it.id)) }
            val versions = ActiveBranchResolver.versions(allMsgs)
            assertTrue((versions[firstAssistantId]?.size ?: 0) <= 1, "no < 1/2 > version switcher should appear on continuation")
        }
    }

    @Test fun combinedRouteFailoverAndPreTokenRetriesCapAtThreeAttempts() = runTest {
        var totalAttempts = 0
        withEnv(
            onStream = {
                totalAttempts++
                flow {
                    emit(InferenceEvent.Failed(KiraError.Network("socket dropped before first token")))
                }
            },
        ) { store, spaceId, chatId, engine, _ ->
            // Add 2 extra backup MAIN routes (3 routes total x 4 retries would be 12 attempts without the cap!).
            val existingAcc = store.providers.listAccounts().first()
            val routeRepo = RouteRepository(store)
            routeRepo.addRoute(dev.kira.core.model.ProviderAccountId(existingAcc.id), "gpt-4.1-mini", "Backup 1", ModelRole.MAIN, priority = 1)
            routeRepo.addRoute(dev.kira.core.model.ProviderAccountId(existingAcc.id), "gpt-4.1-nano", "Backup 2", ModelRole.MAIN, priority = 2)
            assertIs<Outcome.Success<SendResult>>(engine.send(spaceId, chatId, "Check retry cap"))
            engine.awaitTurn(chatId)
            assertTrue(totalAttempts in 1..3, "Combined failover x pre-token retries must cap at <= 3 attempts, got $totalAttempts")
        }
    }
}
