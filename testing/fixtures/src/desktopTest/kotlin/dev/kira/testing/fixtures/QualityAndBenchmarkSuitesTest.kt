package dev.kira.testing.fixtures

import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.ClientMessageId
import dev.kira.core.model.Message
import dev.kira.core.model.MessageId
import dev.kira.core.model.MessagePart
import dev.kira.core.model.MessageRole
import dev.kira.core.model.MessageState
import dev.kira.core.model.Outcome
import dev.kira.core.model.PartKind
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.SpaceId
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.EngineFactory
import dev.kira.security.net.InMemoryEgressLog
import dev.kira.security.net.Origin
import dev.kira.security.secrets.SecretRef
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.conversations.ConversationManagementService
import dev.kira.domain.memory.ContextAssembler
import dev.kira.domain.memory.HybridRetriever
import dev.kira.domain.memory.Int8Quantizer
import dev.kira.domain.memory.MemoryService
import dev.kira.domain.memory.MemoryType
import dev.kira.domain.memory.ProfileBlockBuilder
import dev.kira.domain.memory.VectorIndex
import dev.kira.domain.orchestrator.DeterministicRouter
import dev.kira.domain.orchestrator.T0Decision
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.BundledCatalog
import dev.kira.domain.providers.CredentialResolver
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.usage.CostCalculator
import dev.kira.platform.audio.WavCodec
import dev.kira.domain.providers.GeminiAudioTranscription
import dev.kira.domain.providers.OpenAiTranscription
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Automated offline deterministic unit/contract suites (T-R1-QA-01, QA-03, QA-04, Issue #16).
 *
 * Explicitly labelled as **offline fixture & unit checks** (not live provider benchmarks or physical
 * hardware measurements):
 * - Context-budget & prompt-cache prefix stability unit test (`ContextAssembler` + `CostCalculator` on `TokenUsage`)
 * - Deterministic EN/AR T0 router & hybrid memory retrieval unit test
 * - WAV/PCM audio fixture pipeline through real `OpenAiTranscription` & `GeminiAudioTranscription` adapters
 *   (over Ktor `MockEngine` via `EgressBroker`) + `WordErrorRate` utility verification
 * - Local JVM int8 vector scan & chat export micro-benchmark (reference phone latency requires physical HW)
 */
class QualityAndBenchmarkSuitesTest {
    @Test fun contextBudgetPrefixStabilityCostCalculatorAndBilingualRoutingUnitCheck() = runTest {
        val dir = Files.createTempDirectory("kira-eval-qa01").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val memService = MemoryService(store)
            memService.saveExplicit(spaceId, MemoryType.PREFERENCE, "user", "language", "Arabic & English", "Prefers concise bilingual answers", pinned = true)
            memService.saveExplicit(spaceId, MemoryType.PROJECT, "kirabot", "milestone", "R1", "Kira R1 ships Android, iOS, macOS, desktop")

            val profile = ProfileBlockBuilder.build(memService.listActive(spaceId))
            val all80 = (1..80).map { i ->
                Message(
                    id = MessageId("m$i"),
                    spaceId = spaceId,
                    chatId = ChatId("c1"),
                    parentId = null,
                    branchRootId = null,
                    versionOf = null,
                    role = if (i % 2 == 1) MessageRole.USER else MessageRole.ASSISTANT,
                    state = MessageState.COMPLETE,
                    routeId = null,
                    clientMessageId = ClientMessageId("cm$i"),
                    errorCode = null,
                    createdAt = i.toLong(),
                    updatedAt = i.toLong(),
                    parts = listOf(MessagePart(0, PartKind.TEXT, "Turn $i discussion content with architecture details ".repeat(8), ref = null)),
                )
            }
            val naiveTokens = all80.sumOf { it.text.length } / 4
            val retriever = HybridRetriever(store, memService, VectorIndex(store))
            val hitsA = retriever.retrieve(spaceId, "Kira R1 milestone")
            val hitsB = retriever.retrieve(spaceId, "concise bilingual")

            val ctxA = ContextAssembler.assemble("Be direct.", profile, "Earlier summary of turns 1-68.", all80.takeLast(12), hitsA)
            val ctxB = ContextAssembler.assemble("Be direct.", profile, "Earlier summary of turns 1-68.", all80.takeLast(12), hitsB)

            // Prefix stability: changing retrieved memories never alters the cached system prompt prefix
            assertEquals(ctxA.systemPrompt, ctxB.systemPrompt)
            assertTrue(ctxA.estimatedTokens < naiveTokens / 2, "Expected >=50% context budget reduction: assembled=${ctxA.estimatedTokens}, naive=$naiveTokens")

            // CostCalculator verifies cached prompt discount on realistic provider TokenUsage
            val pricing = BundledCatalog.default.models.first { it.id == "gpt-4.1" }.pricing
            val uncachedCost = CostCalculator.calculate(TokenUsage(inputTokens = 10_000, cachedInputTokens = 0, outputTokens = 500), pricing, "v1")
            val cachedCost = CostCalculator.calculate(TokenUsage(inputTokens = 10_000, cachedInputTokens = 8_000, outputTokens = 500), pricing, "v1")
            assertTrue(cachedCost.costMicros < uncachedCost.costMicros)

            // Deterministic T0 routing bilingual unit check (EN + AR)
            assertTrue(DeterministicRouter.route("145 * 22") is T0Decision.PureMath)
            val rT3 = DeterministicRouter.route("Check status on my T3 machine threads")
            assertTrue(rT3 is T0Decision.ProceedToModel && rT3.heuristicPlan.t3Machines.isNotEmpty())
            val rMemAr = DeterministicRouter.route("هل تتذكر ما قلته لك عن القاهرة؟")
            assertTrue(rMemAr is T0Decision.ProceedToModel && rMemAr.heuristicPlan.retrieveMemory)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test fun wavAudioFixturesRunThroughOpenAiAndGeminiTranscriptionAdaptersWithWerCheck() = runTest {
        val secrets = InMemorySecretStore()
        secrets.put(SecretRef("provider/oa"), "sk-fixture-oa".encodeToByteArray())
        secrets.put(SecretRef("provider/gm"), "AIzaFixtureKey000000000000000000".encodeToByteArray())
        val credentials = CredentialResolver(secrets)

        val policy = DestinationPolicy(
            listOf(
                AllowedDestination(Origin("https", "api.openai.com", 443), setOf(EgressPurpose.PROVIDER), label = "OpenAI"),
                AllowedDestination(Origin("https", "generativelanguage.googleapis.com", 443), setOf(EgressPurpose.PROVIDER), label = "Gemini"),
            ),
        )
        val mockEngine = MockEngine { req ->
            when {
                req.url.host == "api.openai.com" -> respond(
                    """{"text":"ذكرني غدا صباحا بموعد اجتماع الفريق","language":"ar"}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                req.url.host == "generativelanguage.googleapis.com" -> respond(
                    """{"candidates":[{"content":{"parts":[{"text":"Check the status of all T3 machines"}]}}]}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond("not found", HttpStatusCode.NotFound)
            }
        }
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { mockEngine })
        try {
            // Generate real PCM16 WAV bytes and verify FileAudioSource resampling pipeline
            val pcm16 = ByteArray(3200) { i -> (i and 0x7F).toByte() }
            val wav = WavCodec.encodePcm16(pcm16, sampleRateHz = 16_000, channels = 1)
            val frames = FileAudioSource(wav, chunkMillis = 20).startCapture(24_000).toList()
            assertTrue(frames.isNotEmpty())

            // Run WAV fixture through real OpenAiTranscription adapter (MSA Arabic)
            val oaAcc = ProviderAccount(ProviderAccountId("oa"), "OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", false, SecretRef("provider/oa"), emptyMap(), true, null, 0L, 0L)
            val oaRes = assertIs<Outcome.Success<String>>(
                OpenAiTranscription(broker, credentials).transcribe(
                    account = oaAcc,
                    modelId = "gpt-4o-mini-transcribe",
                    audioBytes = wav,
                    filename = "clip.wav",
                    mimeType = "audio/wav",
                    language = "ar",
                ),
            ).value
            val msaWer = WordErrorRate.compute("ذكّرني غداً صباحاً بموعد اجتماع الفريق", oaRes)
            assertTrue(msaWer <= 0.15, "Arabic transcription fixture WER $msaWer exceeded 0.15")

            // Run WAV fixture through real GeminiAudioTranscription adapter (English)
            val gmAcc = ProviderAccount(ProviderAccountId("gm"), "Gemini", Dialect.GEMINI, AuthKind.API_KEY, "https://generativelanguage.googleapis.com", false, SecretRef("provider/gm"), emptyMap(), true, null, 0L, 0L)
            val gmRes = assertIs<Outcome.Success<String>>(
                GeminiAudioTranscription(broker, credentials).transcribe(
                    account = gmAcc,
                    modelId = "gemini-3.8-flash",
                    audioBase64 = Base64.encode(wav),
                    mimeType = "audio/wav",
                ),
            ).value
            assertEquals(0.0, WordErrorRate.compute("Check the status of all T3 machines", gmRes))

            // WordErrorRate unit edge-case check (Egyptian Arabic normalization)
            val egWer = WordErrorRate.compute("ابعت رسالة لمشروع كيرا على الجهاز", "ابعت رسالة لمشروع كيرا علي الجهاز")
            assertTrue(egWer <= 0.25)

            // FixtureSanitizer removes org headers and secrets
            val dirty = "openai-organization: org-12345\nAuthorization: Bearer " + listOf("sk-", "proj-", "abcdef1234567890").joinToString("")
            val clean = FixtureSanitizer.sanitize(dirty)
            assertTrue("org-12345" !in clean)
            assertTrue("abcdef1234567890" !in clean)
        } finally {
            broker.close()
        }
    }

    @Test fun jvmInt8VectorScanAndExportMicroBenchmark() = runTest {
        val dir = Files.createTempDirectory("kira-perf-qa04").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val rng = Random(42)
            val query = FloatArray(128) { rng.nextFloat() - 0.5f }
            val qVec = Int8Quantizer.quantize(query)
            repeat(500) { idx ->
                store.memories.upsertEmbedding("memory", "m-$idx", "emb-bench", 128, qVec.scale, qVec.bytes, "h$idx")
            }
            val index = VectorIndex(store)
            val t0 = System.nanoTime()
            val top = index.search("memory", "emb-bench", query, limit = 10)
            val scanMs = (System.nanoTime() - t0) / 1_000_000.0
            assertEquals(10, top.size)
            assertTrue(scanMs < 500.0, "500-vector int8 scan took ${scanMs}ms")

            val sp = store.spaces.list().first()
            val chat = store.chats.create(sp.id, "Export Bench")
            repeat(200) { i -> store.messages.insertUserMessage(chat.id, "eb-$i", "Message $i") }
            val mgmt = ConversationManagementService(store)
            val tExp = System.nanoTime()
            assertTrue(mgmt.exportJson(SpaceId(sp.id), ChatId(chat.id)) is Outcome.Success<*>)
            val expMs = (System.nanoTime() - tExp) / 1_000_000.0
            assertTrue(expMs < 2_000.0, "Export took ${expMs}ms")
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}
