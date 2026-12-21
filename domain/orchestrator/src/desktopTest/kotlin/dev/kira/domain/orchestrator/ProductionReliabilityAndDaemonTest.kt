package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.ClientMessageId
import dev.kira.core.model.KiraError
import dev.kira.core.model.Message
import dev.kira.core.model.MessageId
import dev.kira.core.model.MessagePart
import dev.kira.core.model.MessageRole
import dev.kira.core.model.MessageState
import dev.kira.core.model.Outcome
import dev.kira.core.model.PartKind
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.core.net.isTransientNetworkFailure
import dev.kira.core.net.toKiraError
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.conversations.PreparedTurnContext
import dev.kira.domain.memory.CredentialFilter
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.CapabilitySet
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.EmbedRequest
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.providers.RemoteModel
import dev.kira.domain.providers.ResolvedRoute
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.tools.daemon.DaemonBridgePort
import dev.kira.domain.tools.daemon.DaemonEventRecord
import dev.kira.domain.tools.daemon.DaemonHostInfo
import dev.kira.domain.tools.daemon.DaemonOtaRequest
import dev.kira.domain.tools.effects.EffectBroker
import dev.kira.domain.tools.effects.TaintTracker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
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

class ProductionReliabilityAndDaemonTest {

    private fun testRoute(): ResolvedRoute {
        val acc = ProviderAccount(
            id = ProviderAccountId("acc-test"),
            dialect = Dialect.GEMINI,
            label = "Gemini",
            authKind = AuthKind.API_KEY,
            baseUrl = "https://generativelanguage.googleapis.com",
            allowCleartext = false,
            extraHeaders = emptyMap(),
            secretRef = null,
            enabled = true,
            validatedAt = 1L,
            createdAt = 1L,
            updatedAt = 1L,
        )
        val route = ProviderRoute(
            id = RouteId("route-test"),
            accountId = acc.id,
            modelId = "gemini-4-helium",
            displayName = "Gemini 4 Helium",
            role = ModelRole.MAIN,
            priority = 0,
            enabled = true,
            createdAt = 1L,
            updatedAt = 1L,
        )
        return ResolvedRoute(route = route, account = acc, capabilities = CapabilitySet(tools = true), pricing = null)
    }

    private fun userMessage(spaceId: SpaceId, chatId: ChatId, id: String, text: String) = Message(
        id = MessageId(id),
        chatId = chatId,
        spaceId = spaceId,
        role = MessageRole.USER,
        state = MessageState.COMPLETE,
        parentId = null,
        branchRootId = MessageId(id),
        versionOf = null,
        routeId = null,
        clientMessageId = ClientMessageId("client-$id"),
        errorCode = null,
        parts = listOf(MessagePart(0, PartKind.TEXT, text, ref = null)),
        createdAt = 1L,
        updatedAt = 1L,
    )

    private fun withTempStore(block: suspend (KiraStore, SpaceId, ChatId) -> Unit) = runTest {
        val dir = Files.createTempDirectory("kira-rel-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val chat = store.chats.create(spaceId.value, "Test")
            block(store, spaceId, ChatId(chat.id))
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun transientStaleSocketErrorSanitizesHexDumpAndRetriesBeforeFirstToken() = withTempStore { store, spaceId, chatId ->
        val rawDarwinEx = RuntimeException(
            """Exception in http request: Error Domain=NSURLErrorDomain Code=-1005 "The network connection was lost." UserInfo={_kCFStreamErrorCodeKey=54, NSUnderlyingError=0x150c756b0 {Error Domain=kCFErrorDomainCFNetwork}}""",
        )
        val mapped = rawDarwinEx.toKiraError()
        assertIs<KiraError.Network>(mapped)
        assertTrue(isTransientNetworkFailure(mapped))
        assertFalse(mapped.detail.orEmpty().contains("0x150c756b0"), "Must never leak Objective-C hex pointers")
        assertFalse(mapped.detail.orEmpty().contains("NSURLErrorDomain"), "Must never leak raw NSURLErrorDomain dump")

        // Simulate step 1 failing once with -1005 before tokens, succeeding with tool call, then step 2 failing once with -1005 before tokens and succeeding!
        var attempts = 0
        var resetCalls = 0
        val port = object : InferencePort {
            override val dialect = Dialect.GEMINI
            override fun stream(request: InferenceRequest): Flow<InferenceEvent> = flow {
                attempts++
                when (attempts) {
                    1 -> emit(InferenceEvent.Failed(mapped))
                    2 -> {
                        emit(InferenceEvent.ToolCallStart("c1", "echo_tool"))
                        emit(InferenceEvent.ToolCallArgsDelta("c1", "{}"))
                        emit(InferenceEvent.ToolCallEnd("c1"))
                        emit(InferenceEvent.Usage(TokenUsage(inputTokens = 10, outputTokens = 5)))
                        emit(InferenceEvent.Completed(StopReason.TOOL_USE))
                    }
                    3 -> emit(InferenceEvent.Failed(KiraError.Network("Network connection was reset by peer")))
                    else -> {
                        emit(InferenceEvent.TextDelta("Recovered cleanly!"))
                        emit(InferenceEvent.Usage(TokenUsage(inputTokens = 12, outputTokens = 8)))
                        emit(InferenceEvent.Completed(StopReason.END_TURN))
                    }
                }
            }
            override suspend fun listModels(account: ProviderAccount) = Outcome.Success(emptyList<RemoteModel>())
            override suspend fun embed(request: EmbedRequest) = Outcome.Failure(KiraError.Policy("unused"))
        }

        val registry = ToolRegistry()
        registry.register(object : KiraTool {
            override val name = "echo_tool"
            override val description = "Echo"
            override val inputSchema = buildJsonObject { put("type", "object") }
            override val effectClass = EffectClass.PURE
            override val scope = ToolScope.BASE
            override suspend fun invoke(ctx: ToolContext, args: JsonObject) =
                ToolOutcome.Result(buildJsonObject { put("ok", true) }, "ok")
        })

        val taint = TaintTracker(store)
        val orchestrator = Orchestrator(
            store = store,
            dialects = DialectRegistry(listOf(port)),
            registry = registry,
            effectBroker = EffectBroker(store, KiraClock.System, taint).gateway,
            taintTracker = taint,
            allowedScopesProvider = { _, _, _ -> setOf(ToolScope.BASE) },
            onTransientNetworkReset = { resetCalls++ },
        )
        val userMsg = userMessage(spaceId, chatId, "u1", "hi")
        val events = orchestrator.executePrepared(
            spaceId = spaceId,
            chatId = chatId,
            userMessage = userMsg,
            assistantMessageId = MessageId("a1"),
            route = testRoute(),
            prepared = PreparedTurnContext("sys", listOf(userMsg)),
        ).toList()

        assertEquals(2, resetCalls, "Connection pool should flush before each transient retry")
        assertEquals(4, attempts, "Both step 1 and step 2 should transparently retry after -1005")
        assertTrue(events.none { it is InferenceEvent.Failed }, "Should recover transparently without Failed event")
        assertEquals("Recovered cleanly!", events.filterIsInstance<InferenceEvent.TextDelta>().joinToString("") { it.text })
    }

    @Test
    fun marathonContinueLiftsPerBatchStepLimit() = withTempStore { store, spaceId, chatId ->
        var stepCalls = 0
        val port = object : InferencePort {
            override val dialect = Dialect.GEMINI
            override fun stream(request: InferenceRequest): Flow<InferenceEvent> = flow {
                stepCalls++
                if (stepCalls <= 5) {
                    emit(InferenceEvent.ToolCallStart("c$stepCalls", "step_tool"))
                    emit(InferenceEvent.ToolCallArgsDelta("c$stepCalls", """{"n":$stepCalls}"""))
                    emit(InferenceEvent.ToolCallEnd("c$stepCalls"))
                    emit(InferenceEvent.Completed(StopReason.TOOL_USE))
                } else {
                    emit(InferenceEvent.TextDelta("Finished marathon after $stepCalls steps"))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
            }
            override suspend fun listModels(account: ProviderAccount) = Outcome.Success(emptyList<RemoteModel>())
            override suspend fun embed(request: EmbedRequest) = Outcome.Failure(KiraError.Policy("unused"))
        }

        val registry = ToolRegistry()
        registry.register(object : KiraTool {
            override val name = "step_tool"
            override val description = "Step"
            override val inputSchema = buildJsonObject { put("type", "object") }
            override val effectClass = EffectClass.READ
            override val scope = ToolScope.BASE
            override suspend fun invoke(ctx: ToolContext, args: JsonObject) =
                ToolOutcome.Result(buildJsonObject { put("step", args["n"] ?: buildJsonObject {}) }, "done")
        })

        val taint = TaintTracker(store)
        val orchestrator = Orchestrator(
            store = store,
            dialects = DialectRegistry(listOf(port)),
            registry = registry,
            effectBroker = EffectBroker(store, KiraClock.System, taint).gateway,
            taintTracker = taint,
            limits = OrchestratorLimits(maxSteps = 2),
            allowedScopesProvider = { _, _, _ -> setOf(ToolScope.BASE) },
        )
        val userMsg = userMessage(spaceId, chatId, "u1", "finish task")
        val events = orchestrator.executePrepared(
            spaceId = spaceId,
            chatId = chatId,
            userMessage = userMsg,
            assistantMessageId = MessageId("a1"),
            route = testRoute(),
            prepared = PreparedTurnContext(
                systemPrompt = "base\n\n${Orchestrator.STEP_LIMIT_MARATHON_MARKER}",
                historyMessages = listOf(userMsg),
            ),
        ).toList()

        assertEquals(6, stepCalls, "Marathon mode must continue beyond default maxSteps=2 without pausing")
        assertTrue(events.filterIsInstance<InferenceEvent.TextDelta>().joinToString("") { it.text }.contains("Finished marathon"))
    }

    @Test
    fun pairedDaemonToolsExposeSchedulesAndWorkspaceExecWithApproval() = withTempStore { store, spaceId, chatId ->
        store.daemons.upsert(
            id = "node_vps_1",
            label = "My VPS",
            endpointUrl = "https://127.0.0.1:8443",
            spkiSha256 = "a".repeat(64),
            hostPubkeyHex = "b".repeat(64),
            status = "online",
            version = "1.0.0",
            osArch = "linux-x86_64",
            lastSeenAt = 1_000L,
            enabled = true,
        )

        val recordedRpc = mutableListOf<Pair<String, JsonObject>>()
        val fakeBridge = object : DaemonBridgePort {
            override val supported = true
            override suspend fun health(daemonId: String) = Outcome.Success(
                DaemonHostInfo(daemonId, "My VPS", "1.0.0", "linux-x86_64", "a".repeat(64), "b".repeat(64), "online"),
            )
            override suspend fun callRpc(daemonId: String, method: String, params: JsonObject): Outcome<JsonObject> {
                recordedRpc += method to params
                return Outcome.Success(buildJsonObject { put("ok", true); put("method", method) })
            }
            override suspend fun pollEvents(daemonId: String, afterSeq: Long, limit: Int) = Outcome.Success(emptyList<DaemonEventRecord>())
            override suspend fun requestOtaUpdate(daemonId: String, request: DaemonOtaRequest) = Outcome.Success("ok")
        }

        val fixedClock = KiraClock { 1_700_000_000_000L }
        val registry = ToolRegistry()
        var wakeScheduledAt: Long? = null
        registerDaemonWorkspaceTools(
            registry = registry,
            store = store,
            bridge = fakeBridge,
            clock = fixedClock,
            onLocalWakeScheduled = { _, _, ts -> wakeScheduledAt = ts },
        )

        // TurnRouter must include ToolScope.DAEMON whenever a daemon is paired (both EN & AR).
        val router = TurnRouter(hasDaemons = { true })
        val scopesAr = router.scopesFor(spaceId, chatId, "اعمل سجدجوال كمان تلت دقايق يبعتلي سعر البيتكوين")
        assertTrue(ToolScope.DAEMON in scopesAr, "Arabic schedule request must include DAEMON tool scope")

        val ctx = ToolContext(spaceId, chatId, RunId("run1"), isTainted = false)
        val schedOut = registry.get("daemon_schedule_create")!!.invoke(
            ctx,
            buildJsonObject {
                put("name", "BTC Price Alert")
                put("delay_minutes", 3)
                put("fetch_url", "https://api.coinbase.com/v2/prices/BTC-USD/spot")
                put("message", "Bitcoin spot price: {{prev}}")
            },
        )
        assertIs<ToolOutcome.Result>(schedOut)
        assertEquals(1_700_000_180_000L, wakeScheduledAt)
        val upsertCall = recordedRpc.single { it.first == "routines.upsert" }.second
        assertEquals("once:1700000180000", upsertCall["cron_expr"]?.jsonPrimitive?.content)

        // daemon_workspace_exec MUST propose an EffectRequest (never execute silently).
        val execOut = registry.get("daemon_workspace_exec")!!.invoke(
            ctx,
            buildJsonObject { put("command", "uptime") },
        )
        val proposed = assertIs<ToolOutcome.ProposedEffect>(execOut)
        assertEquals(KIND_DAEMON_EXEC, proposed.request.kind)
        assertFalse(proposed.request.autoApproveTrusted)
    }

    @Test
    fun guardrailAllowsNumericIdsInUrlsWhileBlockingRealPaymentCardsAndSecrets() {
        // Numeric Snowflake / order / ticket / UUID IDs in URL paths and queries across ANY site must NEVER be blocked!
        val safeUrls = listOf(
            "https://social.example.com/i/chat/2045403283791843328",
            "https://shop.example.com/orders/9876543210123456?invoice=1234567890123456789",
            "https://app.example.org/projects/550e8400-e29b-41d4-a716-446655440000/runs/50748359922001234",
        )
        for (url in safeUrls) {
            assertFalse(CredentialFilter.containsCredential(url), "Numeric URL ID must not trip CredentialFilter: $url")
            val blocked = ToolGuardrail.checkArgs(
                toolName = "browser_open",
                scope = ToolScope.BROWSER,
                args = buildJsonObject { put("url", url) },
                tainted = true,
            )
            assertNull(blocked, "Numeric URL ID must not be blocked by ToolGuardrail: $url")
        }

        // Real Luhn-valid Visa/Mastercard numbers & API keys MUST still be blocked!
        assertTrue(CredentialFilter.containsCredential("card=4111-1111-1111-1111"))
        assertTrue(CredentialFilter.containsCredential("token sk-proj-abcdefghijklmnop123456"))
        assertTrue(CredentialFilter.containsCredential("AIzaSyDummyKeyValue1234567890"))

        val cardBlocked = ToolGuardrail.checkArgs(
            toolName = "browser_interact",
            scope = ToolScope.BROWSER,
            args = buildJsonObject { put("text", "4111 1111 1111 1111") },
            tainted = true,
        )
        assertNotNull(cardBlocked, "Real Luhn-valid Visa card in outbound tainted args must be blocked")

        // Non-Luhn 16-digit non-card numeric ID in text must NOT be misclassified as a credit card!
        assertFalse(CredentialFilter.containsCredential("order reference 9876543210123456"))
    }
}
