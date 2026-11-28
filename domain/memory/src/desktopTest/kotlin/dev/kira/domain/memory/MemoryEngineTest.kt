package dev.kira.domain.memory

import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.MemoryScope
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Memory store, space isolation, transactional forget, extraction anti-invention, int8 vectors and hybrid RRF (T-R1-MEM-01..04). */
class MemoryEngineTest {
    @Test fun extractionEnforcesQuoteVerificationSensitivityCredentialsAndSupersession() = runTest {
        val dir = Files.createTempDirectory("kira-mem-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val service = MemoryService(store)
            val processor = MemoryExtractionProcessor(store, service)

            val turns = listOf(
                UserTurnSample("m1", "I prefer green tea over coffee and my API key is sk-live1234567890abcdef"),
                UserTurnSample("m2", "I was diagnosed with mild asthma last year"),
            )
            val candidates = listOf(
                // Valid normal preference
                ExtractionCandidate("ADD", "preference", "user", "drink", "green tea", quote = "prefer green tea", confidence = 0.95),
                // Invented quote (not in user messages!) -> rejected
                ExtractionCandidate("ADD", "fact", "user", "pet", "golden retriever", quote = "my golden retriever", confidence = 0.99),
                // Credential -> blocked
                ExtractionCandidate("ADD", "fact", "user", "key", "sk-live1234567890abcdef", quote = "sk-live1234567890abcdef", confidence = 0.95),
                // Sensitive health fact -> must become pending_confirmation, never active
                ExtractionCandidate("ADD", "fact", "user", "health", "mild asthma", quote = "mild asthma", sensitivity = "sensitive", confidence = 0.90),
            )

            val outcomes = processor.processCandidates(spaceId, turns, candidates)
            val applied = outcomes.filterIsInstance<ExtractionOutcome.Applied>()
            val rejected = outcomes.filterIsInstance<ExtractionOutcome.Rejected>()
            assertEquals(2, applied.size)
            assertEquals(2, rejected.size)
            assertTrue(rejected.any { it.reason == "unverified_quote" })
            assertTrue(rejected.any { it.reason == "credential_blocked" })

            val active = service.listActive(spaceId)
            assertEquals(1, active.size)
            assertEquals("green tea", active.single().valueText)

            val pending = service.listPendingConfirmation(spaceId)
            assertEquals(1, pending.size)
            assertEquals("mild asthma", pending.single().valueText)

            // Contradiction: user now prefers espresso -> SUPERSEDE preserves old history
            val turn3 = listOf(UserTurnSample("m3", "Actually I switched to espresso now"))
            val supersedeOutcome = processor.processCandidates(
                spaceId,
                turn3,
                listOf(ExtractionCandidate("SUPERSEDE", "preference", "user", "drink", "espresso", quote = "switched to espresso", confidence = 0.92)),
            )
            assertEquals(1, supersedeOutcome.filterIsInstance<ExtractionOutcome.Applied>().size)
            val activeAfter = service.listActive(spaceId)
            assertEquals(1, activeAfter.size)
            assertEquals("espresso", activeAfter.single().valueText)
            assertEquals("superseded", store.memories.get(active.single().id)!!.status)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun spaceIsolationHybridSearchInt8VectorsAndTransactionalForgetWork() = runTest {
        val dir = Files.createTempDirectory("kira-mem-iso-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val sharedSpace = SpaceId(store.spaces.list().first().id)
            val isolatedSpace = SpaceId(store.spaces.create("Work Secret", MemoryScope.ISOLATED.wire).id)
            val service = MemoryService(store)

            val mShared = (service.saveExplicit(sharedSpace, MemoryType.PREFERENCE, "user", "city", "القاهرة", "يعيش في القاهرة", language = "ar", pinned = true) as Outcome.Success).value
            val mIsolated = (service.saveExplicit(isolatedSpace, MemoryType.PROJECT, "project", "codename", "Apollo", "Project Apollo deadline") as Outcome.Success).value

            // Isolated space NEVER sees shared personal memories, and shared space NEVER sees isolated memories
            assertEquals(listOf(mIsolated.id), service.listActive(isolatedSpace).map { it.id })
            assertEquals(listOf(mShared.id), service.listActive(sharedSpace).map { it.id })

            // Store quantized int8 embedding and run hybrid RRF search with Arabic normalization
            val vec = FloatArray(16) { if (it == 0) 1.0f else 0.0f }
            val q = Int8Quantizer.quantize(vec)
            store.memories.upsertEmbedding("memory", mShared.id, "emb-1", 16, q.scale, q.bytes, "h1")

            val retriever = HybridRetriever(store, service, VectorIndex(store))
            val hits = retriever.retrieve(sharedSpace, query = "القاهره", queryEmbedding = "emb-1" to vec)
            assertEquals(1, hits.size)
            assertEquals(mShared.id, hits.single().item.id)
            assertTrue((hits.single().vectorScore ?: 0f) > 0.99f)

            // Profile block & context assembly & grounding check
            val profile = ProfileBlockBuilder.build(service.listActive(sharedSpace))
            assertTrue("[m:${mShared.id}]" in profile)
            assertTrue(GroundingChecker.hasUngroundedRecallClaim("You told me you live in Cairo."))
            assertFalse(GroundingChecker.hasUngroundedRecallClaim("You told me [m:${mShared.id}] you live in Cairo."))

            // Transactional forget removes item, FTS row, embedding, and logs content-free deletion_log
            assertIs<Outcome.Success<Boolean>>(service.forget(mShared.id))
            assertTrue(service.listActive(sharedSpace).isEmpty())
            assertTrue(retriever.retrieve(sharedSpace, query = "القاهره", queryEmbedding = "emb-1" to vec).isEmpty())
            assertTrue(store.memories.listEmbeddings("memory", "emb-1").isEmpty())
            assertEquals(1, store.memories.deletionRecords(mShared.id).size)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}
