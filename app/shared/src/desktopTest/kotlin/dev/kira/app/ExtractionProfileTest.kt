package dev.kira.app

import dev.kira.app.di.KiraRuntime
import dev.kira.app.di.isolatedKira
import dev.kira.core.model.ChatId
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.memory.MemoryStatus
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.DecisionProfile
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.EmbedRequest
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.RemoteModel
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.TokenUsage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.koin.dsl.module
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Verifies [DecisionProfile.extractionModel] and [DecisionProfile.supportsStructuredOutput] in
 * [PostTurnMemoryExtraction] and [dev.kira.domain.memory.AutomaticMemoryExtractor]:
 * - Substitutes [DecisionProfile.extractionModel] when no explicit Fast route exists, keeping confirmation gates intact.
 * - Preserves an explicit user-configured Fast route without substitution.
 * - Records model refusal and falls back to the route's own model on retry.
 * - Omits strict `responseSchema` when `supportsStructuredOutput = false`.
 */
class ExtractionProfileTest {
    private class ProfiledExtractionPort(
        override val dialect: Dialect,
        override val decisionProfile: DecisionProfile,
        private val respond: (InferenceRequest) -> List<InferenceEvent>,
    ) : InferencePort {
        val requests = mutableListOf<InferenceRequest>()
        override suspend fun listModels(account: ProviderAccount) = Outcome.Success(emptyList<RemoteModel>())
        override fun stream(request: InferenceRequest): Flow<InferenceEvent> = flow {
            synchronized(requests) { requests += request }
            respond(request).forEach { emit(it) }
        }
        override suspend fun embed(request: EmbedRequest) = Outcome.Failure(KiraError.Policy("unused"))
    }

    private fun withRuntime(
        port: ProfiledExtractionPort,
        routeModel: String = "chat-main-model",
        routeRole: ModelRole = ModelRole.MAIN,
        block: suspend (KiraRuntime, ChatId, SpaceId, CoroutineScope) -> Unit,
    ) = runBlocking {
        val dir = Files.createTempDirectory("kira-extract-profile").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var runtime: KiraRuntime? = null
        try {
            val koin = isolatedKira(
                testPlatform(dir, InMemorySecretStore()),
                extra = listOf(module { single { DialectRegistry(listOf(port)) } }),
            ).koin
            val controller = KiraAppController(koin, scope, memoryDebounceMillis = 3_600_000L)
            val rt = assertNotNull(controller.start())
            runtime = rt
            val baseUrl = when (port.dialect) {
                Dialect.ANTHROPIC_MESSAGES -> "https://api.anthropic.com/v1"
                Dialect.GEMINI -> "https://generativelanguage.googleapis.com"
                else -> "https://api.openai.com/v1"
            }
            val account = (rt.accounts.addAccount("Provider", port.dialect, AuthKind.API_KEY, baseUrl, "sk-test") as Outcome.Success).value
            rt.routes.addRoute(account.id, routeModel, routeModel, routeRole)
            val spaceId = SpaceId(rt.store.spaces.list().first().id)
            val chat = rt.store.chats.create(spaceId.value, "Extraction test")
            rt.store.messages.insertUserMessage(chat.id, "msg-1", "I live in Alexandria and I am allergic to peanuts.")
            block(rt, ChatId(chat.id), spaceId, scope)
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
            runtime?.store?.close()
            dir.deleteRecursively()
        }
    }

    private fun extractionEvents(jsonPayload: String): List<InferenceEvent> = listOf(
        InferenceEvent.TextDelta(jsonPayload),
        InferenceEvent.Usage(TokenUsage(inputTokens = 180, outputTokens = 60)),
        InferenceEvent.Completed(StopReason.END_TURN),
    )

    @Test fun profileExtractionModelSubstitutesOnMainRouteAndKeepsConfirmationGatesIntact() {
        val port = ProfiledExtractionPort(
            dialect = Dialect.OPENAI_RESPONSES,
            decisionProfile = DecisionProfile(extractionModel = "fast-extractor-v2"),
            respond = {
                extractionEvents(
                    """{"candidates":[
                        {"op":"ADD","type":"fact","subject":"user","predicate":"home_city","value":"Alexandria","displayText":"Lives in Alexandria","quote":"I live in Alexandria","confidence":0.95,"sensitivity":"normal","searchTerms":{"en":["Alexandria"],"msa":["الإسكندرية"]}},
                        {"op":"ADD","type":"fact","subject":"user","predicate":"allergy","value":"peanuts","displayText":"Allergic to peanuts","quote":"I am allergic to peanuts","confidence":0.95,"sensitivity":"normal","searchTerms":{"en":["peanuts","allergy"]}},
                        {"op":"ADD","type":"fact","subject":"user","predicate":"hobby","value":"chess","displayText":"Plays chess","quote":"I play chess every Sunday","confidence":0.95,"sensitivity":"normal"}
                    ]}""",
                )
            },
        )
        withRuntime(port) { rt, chatId, spaceId, scope ->
            val extraction = PostTurnMemoryExtraction(rt, scope, debounceMillis = 10L, retryMillis = 10L)
            assertTrue(extraction.extractOnce(chatId))
            val req = port.requests.single()
            assertEquals("fast-extractor-v2", req.route.modelId, "profile extractionModel should substitute on Main route")
            assertNotNull(req.responseSchema)

            val active = rt.memoryService.listActive(spaceId)
            val pending = rt.memoryService.listPendingConfirmation(spaceId)
            assertEquals(listOf("Alexandria"), active.map { it.valueText }, "normal grounded fact saved active")
            assertEquals(listOf("peanuts"), pending.map { it.valueText }, "sensitive health fact stays pending confirmation even if model marked normal")
            assertEquals(MemoryStatus.PENDING_CONFIRMATION, pending.single().status)
            assertTrue(extraction.lastRejected.any { it.candidate.value == "chess" }, "unverified quote still rejected by MemoryExtractionProcessor")
        }
    }

    @Test fun explicitFastRouteIsNotOverriddenByProfileExtractionModel() {
        val port = ProfiledExtractionPort(
            dialect = Dialect.OPENAI_RESPONSES,
            decisionProfile = DecisionProfile(extractionModel = "fast-extractor-v2"),
            respond = { extractionEvents("""{"candidates":[]}""") },
        )
        withRuntime(port, routeModel = "user-chosen-fast", routeRole = ModelRole.FAST) { rt, chatId, _, scope ->
            val extraction = PostTurnMemoryExtraction(rt, scope, debounceMillis = 10L, retryMillis = 10L)
            assertTrue(extraction.extractOnce(chatId))
            assertEquals("user-chosen-fast", port.requests.single().route.modelId)
        }
    }

    @Test fun refusedProfileExtractionModelFallsBackToRoutesOwnModelAndOmitsSchemaWhenUnsupported() {
        val port = ProfiledExtractionPort(
            dialect = Dialect.ANTHROPIC_MESSAGES,
            decisionProfile = DecisionProfile(
                extractionModel = "unavailable-extractor",
                supportsStructuredOutput = false,
            ),
            respond = { req ->
                if (req.route.modelId == "unavailable-extractor") {
                    listOf(InferenceEvent.Failed(KiraError.ProviderUnavailable("model not found")))
                } else {
                    extractionEvents(
                        """{"candidates":[{"op":"ADD","type":"fact","subject":"user","predicate":"home_city","value":"Alexandria","displayText":"Lives in Alexandria","quote":"I live in Alexandria","confidence":0.95,"sensitivity":"normal"}]}""",
                    )
                }
            },
        )
        withRuntime(port, routeModel = "claude-sonnet-4-5", routeRole = ModelRole.MAIN) { rt, chatId, spaceId, scope ->
            val extraction = PostTurnMemoryExtraction(rt, scope, debounceMillis = 10L, retryMillis = 10L)
            assertEquals(false, extraction.extractOnce(chatId), "first attempt fails on refused model")
            assertEquals("unavailable-extractor", port.requests.first().route.modelId)
            assertNull(port.requests.first().responseSchema, "supportsStructuredOutput=false omits schema")

            assertTrue(extraction.extractOnce(chatId), "second attempt falls back to route's own model and succeeds")
            assertEquals(2, port.requests.size)
            assertEquals("claude-sonnet-4-5", port.requests[1].route.modelId)
            assertNull(port.requests[1].responseSchema)
            assertEquals(listOf("Alexandria"), rt.memoryService.listActive(spaceId).map { it.valueText })
        }
    }
}
