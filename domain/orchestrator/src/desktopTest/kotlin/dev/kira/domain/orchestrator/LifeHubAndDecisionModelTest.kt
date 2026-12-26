package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.LifeHubRepository
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressLogSink
import dev.kira.security.net.EngineFactory
import dev.kira.security.net.IpAddress
import dev.kira.security.net.SsrfGuard
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.memory.HybridRetriever
import dev.kira.domain.memory.MemoryService
import dev.kira.domain.memory.VectorIndex
import dev.kira.domain.providers.AccountRepository
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.BackgroundCall
import dev.kira.domain.providers.BackgroundUsageSink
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
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.providers.ToolChoice
import dev.kira.domain.tools.effects.TaintSource
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LifeHubAndDecisionModelTest {
    private suspend fun openTempStore(prefix: String, clock: KiraClock = KiraClock.System): Pair<KiraStore, java.io.File> {
        val dir = Files.createTempDirectory(prefix).toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test", clock = { clock.nowMillis() })
        val store = (opener.open() as StoreOpenResult.Opened).store
        return store to dir
    }

    @Test fun lifeHubArabicNormalizationDeduplicationTurnIdempotencyAndStaleContext() = runTest {
        var now = 1_790_000_000_000L
        val clock = KiraClock { now }
        val (store, dir) = openTempStore("kira-lifehub", clock)
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)

            // Arabic normalization: alif variants, ta marbuta, alif maqsura, diacritics.
            assertEquals(LifeHubRepository.normalizeText("أحمد"), LifeHubRepository.normalizeText("احمد"))
            assertEquals(LifeHubRepository.normalizeText("مدرسة"), LifeHubRepository.normalizeText("مدرسه"))
            assertEquals(LifeHubRepository.normalizeText("علي"), LifeHubRepository.normalizeText("على"))
            assertEquals(LifeHubRepository.normalizeText("كِتَابٌ"), LifeHubRepository.normalizeText("كتاب"))

            val saveTool = SaveLifeItemTool(store, clock)
            val updateTool = UpdateLifeItemTool(store, clock)
            val queryTool = QueryLifeItemsTool(store, clock)
            val deleteTool = DeleteLifeItemTool(store)

            val turn1 = ToolContext(spaceId, ChatId("c1"), RunId("r1"), isTainted = false, userMessageId = "msg-1")
            // 1. Save an exchange with "أحمد"
            val firstSave = assertIs<ToolOutcome.Result>(
                saveTool.invoke(
                    turn1,
                    buildJsonObject {
                        put("archetype", "exchange")
                        put("title", "سلف 500 جنيه لأحمد")
                        put("category", "مالية")
                        put("entity_name", "أحمد")
                        put("context_tag", "finance")
                        put("stale_after_days", 7)
                        put("attributes", buildJsonObject { put("amount", 500); put("currency", "EGP") })
                    },
                ),
            )
            assertEquals("saved", firstSave.data["status"]?.jsonPrimitive?.content)
            val savedId = firstSave.data["item"]!!.jsonObject["id"]!!.jsonPrimitive.content

            // 2. Turn-level idempotency: retrying same save in the same turn returns idempotent_existing (no duplicate!)
            val replaySave = assertIs<ToolOutcome.Result>(
                saveTool.invoke(
                    turn1,
                    buildJsonObject {
                        put("archetype", "exchange")
                        put("title", "سلف 500 جنيه لاحمد")
                        put("category", "مالية")
                        put("entity_name", "احمد")
                    },
                ),
            )
            assertEquals("idempotent_existing", replaySave.data["status"]?.jsonPrimitive?.content)
            assertEquals(savedId, replaySave.data["item"]!!.jsonObject["id"]!!.jsonPrimitive.content)

            // 3. New turn with Arabic variant "احمد" -> entity + archetype dedup gate soft-blocks!
            val turn2 = ToolContext(spaceId, ChatId("c1"), RunId("r2"), isTainted = false, userMessageId = "msg-2")
            val blocked = assertIs<ToolOutcome.Result>(
                saveTool.invoke(
                    turn2,
                    buildJsonObject {
                        put("archetype", "exchange")
                        put("title", "مبلغ مستحق عند احمد")
                        put("entity_name", "احمد")
                    },
                ),
            )
            assertEquals("possible_duplicate", blocked.data["status"]?.jsonPrimitive?.content)
            assertTrue(blocked.data["candidates"]!!.jsonArray.any { it.jsonObject["id"]?.jsonPrimitive?.content == savedId })

            // 4. FTS5 title similarity gate on action with ta-marbuta variant (مدرسة vs مدرسه)
            val actSave = assertIs<ToolOutcome.Result>(
                saveTool.invoke(
                    turn2,
                    buildJsonObject {
                        put("archetype", "action")
                        put("title", "دفع مصاريف مدرسة الأولاد")
                        put("category", "التزامات")
                        put("context_tag", "family")
                        put("stale_after_days", 3)
                    },
                ),
            )
            assertEquals("saved", actSave.data["status"]?.jsonPrimitive?.content)
            val actId = actSave.data["item"]!!.jsonObject["id"]!!.jsonPrimitive.content

            val turn3 = ToolContext(spaceId, ChatId("c1"), RunId("r3"), isTainted = false, userMessageId = "msg-3")
            val ftsBlocked = assertIs<ToolOutcome.Result>(
                saveTool.invoke(
                    turn3,
                    buildJsonObject {
                        put("archetype", "action")
                        put("title", "دفع مصاريف مدرسه الاولاد")
                    },
                ),
            )
            assertEquals("possible_duplicate", ftsBlocked.data["status"]?.jsonPrimitive?.content)

            // 5. Explicit force=true bypasses duplicate gate
            val forced = assertIs<ToolOutcome.Result>(
                saveTool.invoke(
                    turn3,
                    buildJsonObject {
                        put("archetype", "action")
                        put("title", "دفع مصاريف مدرسه الاولاد الترم الثاني")
                        put("force", true)
                    },
                ),
            )
            assertEquals("saved", forced.data["status"]?.jsonPrimitive?.content)
            val forcedId = forced.data["item"]!!.jsonObject["id"]!!.jsonPrimitive.content

            // 6. Advance clock 10 days -> LifeHubContextBuilder surfaces existing categories, context-triggered item, and stale items!
            now += 10L * 86_400_000L
            val ctxBlock = assertNotNull(LifeHubContextBuilder.build(store, spaceId, "هكلم احمد النهاردة في موضوع finance", now))
            assertTrue("## Life Hub Context" in ctxBlock)
            assertTrue("مالية" in ctxBlock && "التزامات" in ctxBlock, "must pass existing categories to reuse")
            assertTrue("STALE(" in ctxBlock, "must surface stale open items")
            assertTrue(savedId in ctxBlock, "must surface context/entity-matched exchange")

            // 7. Update exchange to settled and delete forced item
            val settled = assertIs<ToolOutcome.Result>(
                updateTool.invoke(turn3, buildJsonObject { put("id", savedId); put("status", "settled") }),
            )
            assertEquals("settled", settled.data["item"]!!.jsonObject["status"]!!.jsonPrimitive.content)

            val querySettled = assertIs<ToolOutcome.Result>(
                queryTool.invoke(turn3, buildJsonObject { put("archetype", "exchange"); put("status", "settled") }),
            )
            assertEquals(1, querySettled.data["count"]?.jsonPrimitive?.content?.toInt())

            val delRes = assertIs<ToolOutcome.Result>(deleteTool.invoke(turn3, buildJsonObject { put("id", forcedId) }))
            assertEquals("true", delRes.data["deleted"]?.jsonPrimitive?.content)
            assertEquals(2, store.lifeHub.listItems(spaceId.value).size)
            assertNotNull(actId)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun decisionModelAutoActivationGuardrailsRateLimitAndTimeoutFallback() = runTest {
        val (store, dir) = openTempStore("kira-decision")
        try {
            val secrets = InMemorySecretStore()
            val accounts = AccountRepository(store, secrets)
            val routes = RouteRepository(store)
            val catalog = CatalogService(pinnedPublicKey = null)
            val account = (
                accounts.addAccount(
                    label = "OpenCode Go",
                    dialect = Dialect.OPENAI_CHAT_COMPAT,
                    authKind = AuthKind.API_KEY,
                    baseUrl = "https://opencode.ai/inference/go/openai/v1",
                    apiKey = "test-key",
                ) as Outcome.Success
                ).value
            routes.addRoute(account.id, "deepseek-v4.1-flash", role = ModelRole.MAIN, priority = 0)

            var hasCred = true
            val resolver = DecisionModelConfigResolver(store, accounts, routes, catalog, hasCredential = { hasCred })

            // 1. Smart auto-activation: hidden/null when unconfigured!
            assertNull(resolver.resolve(), "must be hidden when agent.decision_model is unset")

            // 2. Configure decision model -> auto-resolves!
            store.settings.put(ConsultDecisionModelTool.DECISION_MODEL_SETTING, "${account.id.value}::deepseek-v4.1-flash")
            val resolved = assertNotNull(resolver.resolve(), "must auto-activate once configured")
            assertEquals("deepseek-v4.1-flash", resolved.route.modelId)

            // 3. Missing API key -> auto-hides!
            hasCred = false
            assertNull(resolver.resolve(), "must hide if credential is missing")
            hasCred = true

            // 4. Verify pure reasoning (0 tools, ToolChoice.None), focused payload, max 1/turn, and usage tracking.
            val capturedRequests = mutableListOf<InferenceRequest>()
            val recordedUsage = mutableListOf<BackgroundCall>()
            var simulatedDelayMs = 0L
            var simulateError = false
            val fakePort = object : InferencePort {
                override val dialect = Dialect.OPENAI_CHAT_COMPAT
                override fun stream(request: InferenceRequest): Flow<InferenceEvent> = flow {
                    capturedRequests += request
                    if (simulatedDelayMs > 0L) delay(simulatedDelayMs)
                    if (simulateError) {
                        emit(InferenceEvent.Failed(dev.kira.core.model.KiraError.Network("offline")))
                        return@flow
                    }
                    emit(InferenceEvent.TextDelta("Recommend Option B because it minimizes risk."))
                    emit(InferenceEvent.Usage(TokenUsage(inputTokens = 120, outputTokens = 45)))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
                override suspend fun listModels(account: ProviderAccount): Outcome<List<RemoteModel>> =
                    Outcome.Success(emptyList())
                override suspend fun embed(request: EmbedRequest): Outcome<EmbedResult> =
                    Outcome.Failure(dev.kira.core.model.KiraError.InvalidRequest("unused"))
            }
            val dialects = DialectRegistry(listOf(fakePort))

            var online = true
            val tool = ConsultDecisionModelTool(
                resolveRoute = resolver::resolve,
                dialects = dialects,
                usageSink = BackgroundUsageSink { recordedUsage += it },
                isOnline = { online },
                timeoutMillis = 80L,
            )

            val spaceId = SpaceId(store.spaces.list().first().id)
            val ctxRun1 = ToolContext(spaceId, ChatId("c1"), RunId("run-1"), isTainted = false)
            val ok = assertIs<ToolOutcome.Result>(
                tool.invoke(
                    ctxRun1,
                    buildJsonObject {
                        put("question", "Should we pick Option A or Option B?")
                        put("context_summary", "Budget is $500; deadline is Friday.")
                        put("options", JsonArray(listOf(JsonPrimitive("Option A"), JsonPrimitive("Option B"))))
                    },
                ),
            )
            assertEquals("ok", ok.data["status"]?.jsonPrimitive?.content)
            assertTrue("Option B" in ok.data["analysis"]!!.jsonPrimitive.content)
            assertEquals(1, capturedRequests.size)
            assertTrue(capturedRequests.first().tools.isEmpty(), "decision model must NEVER receive tools")
            assertEquals(ToolChoice.None, capturedRequests.first().toolChoice)
            assertEquals(1, recordedUsage.size)
            assertEquals("decision_model", recordedUsage.first().purpose)

            // 5. Max 1 call per turn guardrail!
            val secondInSameRun = assertIs<ToolOutcome.Error>(
                tool.invoke(
                    ctxRun1,
                    buildJsonObject {
                        put("question", "Second question in same turn")
                        put("context_summary", "More context")
                    },
                ),
            )
            assertEquals("turn_limit_reached", secondInSameRun.code)
            assertEquals(1, capturedRequests.size, "second call in same turn must not hit provider")

            // 6. Strict timeout graceful fallback (new turn run-2)
            simulatedDelayMs = 400L
            val timedOut = assertIs<ToolOutcome.Result>(
                tool.invoke(
                    ToolContext(spaceId, ChatId("c1"), RunId("run-2"), isTainted = false),
                    buildJsonObject {
                        put("question", "Timeout check")
                        put("context_summary", "Context")
                    },
                ),
            )
            assertEquals("unavailable", timedOut.data["status"]?.jsonPrimitive?.content)
            assertEquals("timeout", timedOut.data["code"]?.jsonPrimitive?.content)

            // 7. Offline graceful fallback (new turn run-3)
            simulatedDelayMs = 0L
            online = false
            val offlineRes = assertIs<ToolOutcome.Result>(
                tool.invoke(
                    ToolContext(spaceId, ChatId("c1"), RunId("run-3"), isTainted = false),
                    buildJsonObject {
                        put("question", "Offline check")
                        put("context_summary", "Context")
                    },
                ),
            )
            assertEquals("unavailable", offlineRes.data["status"]?.jsonPrimitive?.content)
            assertEquals("offline", offlineRes.data["code"]?.jsonPrimitive?.content)

            // 8. Provider error graceful fallback (new turn run-4)
            online = true
            simulateError = true
            val errorRes = assertIs<ToolOutcome.Result>(
                tool.invoke(
                    ToolContext(spaceId, ChatId("c1"), RunId("run-4"), isTainted = false),
                    buildJsonObject {
                        put("question", "Error check")
                        put("context_summary", "Context")
                    },
                ),
            )
            assertEquals("unavailable", errorRes.data["status"]?.jsonPrimitive?.content)
            assertEquals("provider_error", errorRes.data["code"]?.jsonPrimitive?.content)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun webSearchAndMemoryNoteCrudAndAutoDeleteChecklistWorkEndToEnd() = runTest {
        val (store, dir) = openTempStore("kira-tools-crud")
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val memService = MemoryService(store)
            val retriever = HybridRetriever(store, memService, VectorIndex(store))
            val ctx = ToolContext(spaceId, ChatId("c1"), RunId("r1"), isTainted = false)

            // Memory update & delete tools
            val saveMem = MemorySaveTool(memService)
            val updateMem = MemoryUpdateTool(memService)
            val deleteMem = MemoryDeleteTool(memService, retriever)

            val createdMem = assertIs<ToolOutcome.Result>(
                saveMem.invoke(
                    ctx,
                    buildJsonObject {
                        put("type", "preference")
                        put("subject", "user")
                        put("predicate", "drink")
                        put("value", "green tea")
                        put("display", "Prefers green tea")
                    },
                ),
            )
            val memId = createdMem.data["id"]!!.jsonPrimitive.content
            val updatedMem = assertIs<ToolOutcome.Result>(
                updateMem.invoke(
                    ctx,
                    buildJsonObject {
                        put("id", memId)
                        put("value", "black coffee")
                        put("display", "Prefers black coffee")
                    },
                ),
            )
            assertEquals("Prefers black coffee", updatedMem.data["display"]?.jsonPrimitive?.content)
            val deletedMem = assertIs<ToolOutcome.Result>(
                deleteMem.invoke(ctx, buildJsonObject { put("id", memId) }),
            )
            assertEquals("true", deletedMem.data["deleted"]?.jsonPrimitive?.content)
            assertTrue(memService.listActive(spaceId).none { it.id == memId })

            // Note update, delete & auto-delete completed checklist
            val noteCreate = NoteCreateTool(store)
            val noteUpdate = NoteUpdateTool(store)
            val noteDelete = NoteDeleteTool(store)
            val checkAdd = ChecklistAddTool(store)
            val checkToggle = ChecklistToggleTool(store)

            val n1 = assertIs<ToolOutcome.Result>(
                noteCreate.invoke(ctx, buildJsonObject { put("title", "Groceries"); put("body", "Weekly list") }),
            ).data["id"]!!.jsonPrimitive.content
            assertIs<ToolOutcome.Result>(
                noteUpdate.invoke(ctx, buildJsonObject { put("id", n1); put("title", "Weekend Groceries") }),
            )
            assertEquals("Weekend Groceries", store.notes.getNote(n1)?.title)

            val item1 = assertIs<ToolOutcome.Result>(
                checkAdd.invoke(ctx, buildJsonObject { put("note_id", n1); put("text", "Milk") }),
            ).data["id"]!!.jsonPrimitive.content
            store.settings.put("app.auto_delete_completed", "1")
            val toggled = assertIs<ToolOutcome.Result>(
                checkToggle.invoke(ctx, buildJsonObject { put("item_id", item1); put("done", true) }),
            )
            assertEquals(n1, toggled.data["auto_deleted_note_id"]?.jsonPrimitive?.content)
            assertNull(store.notes.getNote(n1), "completed checklist note should auto-delete when setting is enabled")

            val n2 = assertIs<ToolOutcome.Result>(
                noteCreate.invoke(ctx, buildJsonObject { put("title", "Temp Note"); put("body", "remove me") }),
            ).data["id"]!!.jsonPrimitive.content
            assertIs<ToolOutcome.Result>(noteDelete.invoke(ctx, buildJsonObject { put("id", n2) }))
            assertNull(store.notes.getNote(n2))

            // WebSearchTool parses DuckDuckGo + Google News RSS + Wikipedia in parallel & marks run tainted
            val mockEngine = MockEngine { req ->
                val url = req.url.toString()
                when {
                    "api.duckduckgo.com" in url -> respond(
                        content = """{"Heading":"Kotlin","AbstractText":"Kotlin is a modern programming language.","AbstractURL":"https://kotlinlang.org","RelatedTopics":[]}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    "news.google.com" in url -> respond(
                        content = """<rss><channel><item><title>Kotlin 2.4 Released - Tech News</title><link>https://news.example.com/kotlin</link><pubDate>Sat, 19 Dec 2026</pubDate></item></channel></rss>""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/xml"),
                    )
                    else -> respond(
                        content = """{"query":{"search":[{"pageid":12345,"title":"Kotlin (programming language)","snippet":"Cross-platform language"}]}}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            }
            val broker = EgressBroker(
                policy = DestinationPolicy(),
                guard = SsrfGuard(resolver = { listOf(IpAddress.parse("93.184.216.34")!!) }),
                log = EgressLogSink { },
                engines = EngineFactory { mockEngine },
            )
            val webSearch = WebSearchTool(broker)
            val searchRes = assertIs<ToolOutcome.Result>(
                webSearch.invoke(ctx, buildJsonObject { put("query", "Kotlin latest release"); put("limit", 5) }),
            )
            assertTrue(searchRes.tainted)
            assertEquals(TaintSource.URL_READ, searchRes.taintSource)
            assertTrue(searchRes.data["results"]!!.jsonArray.size >= 2, "Expected >=2 search results, got: ${searchRes.data}")
            assertTrue("Kotlin" in searchRes.displayText)

            // Guard: when privateDataAccessed=true, web_search proposes an effect for approval instead of running blindly!
            val privateCtx = ctx.copy(privateDataAccessed = true)
            val proposed = assertIs<ToolOutcome.ProposedEffect>(
                webSearch.invoke(privateCtx, buildJsonObject { put("query", "secret") }),
            )
            assertEquals("web.search", proposed.request.kind)
            assertFalse(proposed.displaySummary.isBlank())
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}
