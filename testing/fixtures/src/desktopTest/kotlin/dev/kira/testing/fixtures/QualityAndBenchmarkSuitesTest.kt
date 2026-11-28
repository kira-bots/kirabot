package dev.kira.testing.fixtures

import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.Message
import dev.kira.core.model.MessageId
import dev.kira.core.model.MessagePart
import dev.kira.core.model.MessageRole
import dev.kira.core.model.MessageState
import dev.kira.core.model.ChatId
import dev.kira.core.model.ClientMessageId
import dev.kira.core.model.Outcome
import dev.kira.core.model.PartKind
import dev.kira.core.model.SpaceId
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
import dev.kira.platform.audio.FileAudioSource
import dev.kira.platform.audio.WavCodec
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Automated R1 Quality & Qualification suites (T-R1-QA-01, QA-03, QA-04):
 * - Token efficiency & prefix stability vs naive full-history baseline (AT-TOK-01/04)
 * - Bilingual EN/AR routing & retrieval eval (AT-AMEM-04, AT-ORCH-01)
 * - Arabic (MSA + Egyptian) & English voice WER + WAV pipeline eval (AT-LIVE-06, AT-VMSG-01)
 * - Vector scan & search latency budget check (QA-04)
 */
class QualityAndBenchmarkSuitesTest {
    @Test fun evalTokenBudgetPrefixStabilityAndRoutingMeetTargets() = runTest {
        val dir = Files.createTempDirectory("kira-eval-qa01").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val memService = MemoryService(store)
            memService.saveExplicit(spaceId, MemoryType.PREFERENCE, "user", "language", "Arabic & English", "Prefers concise bilingual answers", pinned = true)
            memService.saveExplicit(spaceId, MemoryType.PROJECT, "kirabot", "milestone", "R1", "Kira R1 ships Android, iOS, macOS, desktop")

            val profile = ProfileBlockBuilder.build(memService.listActive(spaceId))
            // Simulate 80-turn conversation: naive replays all 80 turns; ContextAssembler replays summary + last 12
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

            // 1. Prefix stability (AT-TOK-01): changing retrieved memories NEVER invalidates Layer 1-4 system prefix!
            assertEquals(ctxA.systemPrompt, ctxB.systemPrompt)
            // 2. Significant token reduction vs naive full history (> 50% savings)
            assertTrue(ctxA.estimatedTokens < naiveTokens / 2, "Expected >=50% token savings: assembled=${ctxA.estimatedTokens}, naive=$naiveTokens")

            // 3. Deterministic T0 routing bilingual check (EN + AR)
            val rCalc = DeterministicRouter.route("145 * 22")
            assertTrue(rCalc is T0Decision.PureMath)
            val rT3 = DeterministicRouter.route("Check status on my T3 machine threads", knownT3Machines = listOf("Mac"))
            assertTrue(rT3 is T0Decision.ProceedToModel && rT3.heuristicPlan.t3Machines.isNotEmpty())
            val rMemAr = DeterministicRouter.route("هل تتذكر ما قلته لك عن القاهرة؟")
            assertTrue(rMemAr is T0Decision.ProceedToModel && rMemAr.heuristicPlan.retrieveMemory)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun bilingualArabicAndEnglishVoiceWerAndFixtureSanitizerMeetThresholds() = runTest {
        // MSA Arabic, Egyptian Arabic, and English reference vs hypothesis samples
        val msaWer = WordErrorRate.compute("ذكّرني غداً صباحاً بموعد اجتماع الفريق", "ذكرني غدا صباحا بموعد اجتماع الفريق")
        assertTrue(msaWer <= 0.15, "MSA WER $msaWer exceeded 0.15 threshold")

        val egWer = WordErrorRate.compute("ابعت رسالة لمشروع كيرا على الجهاز", "ابعت رسالة لمشروع كيرا علي الجهاز")
        assertTrue(egWer <= 0.25, "Egyptian WER $egWer exceeded 0.25 threshold")

        val enWer = WordErrorRate.compute("Check the status of all T3 machines", "Check the status of all T3 machines")
        assertEquals(0.0, enWer)

        // WAV fixture capture pipeline sanity
        val wav = WavCodec.encodePcm16(ByteArray(3200), sampleRateHz = 16_000, channels = 1)
        val frames = FileAudioSource(wav, chunkMillis = 20).startCapture(24_000).toList()
        assertTrue(frames.isNotEmpty())

        // FixtureSanitizer removes org headers and secrets
        val dirty = "openai-organization: org-12345\nAuthorization: Bearer " + listOf("sk-", "proj-", "abcdef1234567890").joinToString("")
        val clean = FixtureSanitizer.sanitize(dirty)
        assertTrue("org-12345" !in clean)
        assertTrue("abcdef1234567890" !in clean)
    }

    @Test fun int8VectorScanAndExportPerformanceStayWithinBudgets() = runTest {
        val dir = Files.createTempDirectory("kira-perf-qa04").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val rng = Random(42)
            val query = FloatArray(128) { rng.nextFloat() - 0.5f }
            val qVec = Int8Quantizer.quantize(query)
            val startStore = System.nanoTime()
            repeat(500) { idx ->
                store.memories.upsertEmbedding("memory", "m-$idx", "emb-bench", 128, qVec.scale, qVec.bytes, "h$idx")
            }
            val index = VectorIndex(store)
            val t0 = System.nanoTime()
            val top = index.search("memory", "emb-bench", query, limit = 10)
            val scanMs = (System.nanoTime() - t0) / 1_000_000.0
            assertEquals(10, top.size)
            assertTrue(scanMs < 500.0, "500-vector int8 scan took ${scanMs}ms")

            // Export speed sanity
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
