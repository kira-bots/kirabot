package dev.kira.domain.memory

import dev.kira.agent.memory.Int8Quantizer
import dev.kira.agent.memory.QuantizedVector
import dev.kira.agent.memory.VectorHit
import dev.kira.agent.memory.VectorSearchBackend

import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.SqliteVecHit
import dev.kira.core.database.SqliteVecOperations
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VectorBackendTest {
    private suspend fun openTestStore(dir: java.io.File): KiraStore =
        (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0").open() as StoreOpenResult.Opened).store

    @Test fun vectorIndexDoesNotReloadOnStreamingCommitsAndReloadsOnEmbeddingBump() = runTest {
        val dir = Files.createTempDirectory("kira-vec-perf").toFile()
        val store = openTestStore(dir)
        try {
            val space = store.spaces.list().single()
            val q1 = Int8Quantizer.quantize(floatArrayOf(1f, 0f, 0f, 0f))
            store.memories.upsertEmbedding("memory", "m1", "embed-1", 4, q1.scale, q1.bytes, "h1")

            val index = VectorIndex(store)
            val firstHits = index.search("memory", "embed-1", floatArrayOf(1f, 0f, 0f, 0f), limit = 5)
            assertEquals(listOf("m1"), firstHits.map { it.ownerId })
            assertEquals(1L, index.matrixReloadCount)

            // Simulate 25 streaming token checkpoints & message commits — store.changes spikes, matrix MUST NOT reload!
            val chat = store.chats.create(space.id, "Streaming chat")
            val user = store.messages.insertUserMessage(chat.id, "u1", "Tell me a story").message
            val reply = store.messages.startAssistant(chat.id, user.id, "route-1", "a1")
            repeat(25) { i ->
                store.messages.checkpoint(reply.id, 0, "text", "token-$i")
                val hits = index.search("memory", "embed-1", floatArrayOf(1f, 0f, 0f, 0f), limit = 5)
                assertEquals(1, hits.size)
            }
            store.messages.transition(reply.id, "streaming", "complete")
            assertEquals(1L, index.matrixReloadCount, "VectorIndex must NOT reload on unrelated store.changes commits")

            // Now add a second embedding -> embeddingGeneration bumps -> matrix reloads once and sees m2!
            val q2 = Int8Quantizer.quantize(floatArrayOf(0f, 1f, 0f, 0f))
            store.memories.upsertEmbedding("memory", "m2", "embed-1", 4, q2.scale, q2.bytes, "h2")
            val secondHits = index.search("memory", "embed-1", floatArrayOf(0f, 1f, 0f, 0f), limit = 5)
            assertEquals("m2", secondHits.first().ownerId)
            assertEquals(2L, index.matrixReloadCount)

            // Deleting m2 bumps embeddingGeneration -> matrix reloads and m2 disappears.
            store.memories.deleteEmbeddingsForOwner("memory", "m2")
            val afterDelete = index.search("memory", "embed-1", floatArrayOf(0f, 1f, 0f, 0f), limit = 5)
            assertEquals(listOf("m1"), afterDelete.map { it.ownerId })
            assertEquals(3L, index.matrixReloadCount)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun sqliteVecBackendFallsBackTransparentlyWhenVec0Unavailable() = runTest {
        val dir = Files.createTempDirectory("kira-vec-fallback").toFile()
        val store = openTestStore(dir)
        try {
            val q1 = Int8Quantizer.quantize(floatArrayOf(1f, 0f, 0f, 0f))
            val q2 = Int8Quantizer.quantize(floatArrayOf(0f, 1f, 0f, 0f))
            store.memories.upsertEmbedding("memory", "m1", "embed-1", 4, q1.scale, q1.bytes, "h1")
            store.memories.upsertEmbedding("memory", "m2", "embed-1", 4, q2.scale, q2.bytes, "h2")

            val fallback = VectorIndex(store)
            val backend = SqliteVecBackend(store, fallback = fallback)
            assertFalse(backend.isNativeAvailable)
            assertEquals("int8-memory", backend.backendName)

            val hits = backend.search("memory", "embed-1", floatArrayOf(0.95f, 0.05f, 0f, 0f), allowedIds = setOf("m1", "m2"), limit = 2)
            assertEquals(listOf("m1", "m2"), hits.map { it.ownerId })
            assertTrue(hits.first().score > 0.9f)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun sqliteVecBackendExecutesNativeKnnAndRespectsEmbeddingGenerationAndDeletes() = runTest {
        val dir = Files.createTempDirectory("kira-vec-native").toFile()
        val store = openTestStore(dir)
        try {
            val space = store.spaces.list().single()
            val q1 = Int8Quantizer.quantize(floatArrayOf(1f, 0f, 0f, 0f))
            val q2 = Int8Quantizer.quantize(floatArrayOf(0f, 1f, 0f, 0f))
            store.memories.upsertEmbedding("memory", "m1", "embed-1", 4, q1.scale, q1.bytes, "h1")
            store.memories.upsertEmbedding("memory", "m2", "embed-1", 4, q2.scale, q2.bytes, "h2")

            val fakeVec = InMemorySqliteVecOperations()
            val fallback = VectorIndex(store)
            val backend = SqliteVecBackend(store, fallback = fallback, probe = fakeVec)

            assertTrue(backend.isNativeAvailable)
            assertEquals("sqlite-vec", backend.backendName)

            val hits1 = backend.search("memory", "embed-1", floatArrayOf(1f, 0f, 0f, 0f), limit = 5)
            assertEquals(listOf("m1", "m2"), hits1.map { it.ownerId })
            assertEquals(1L, backend.nativeSyncCount)
            assertEquals(0L, fallback.matrixReloadCount, "native vec0 path should not load in-memory fallback")

            // Unrelated chat write does NOT trigger re-sync of vec0 partition.
            store.chats.create(space.id, "Unrelated")
            val filtered = backend.search("memory", "embed-1", floatArrayOf(1f, 0f, 0f, 0f), allowedIds = setOf("m2"), limit = 5)
            assertEquals(listOf("m2"), filtered.map { it.ownerId })
            assertEquals(1L, backend.nativeSyncCount)

            // Deleting m1 syncs delete to vec0 on next search.
            store.memories.deleteEmbeddingsForOwner("memory", "m1")
            val afterDelete = backend.search("memory", "embed-1", floatArrayOf(1f, 0f, 0f, 0f), limit = 5)
            assertEquals(listOf("m2"), afterDelete.map { it.ownerId })
            assertEquals(2L, backend.nativeSyncCount)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun sqliteVecBackendPartialFailureDoesNotCommitStaleSyncStateAndRetriesCleanly() = runTest {
        val dir = Files.createTempDirectory("kira-vec-partial-fail").toFile()
        val store = openTestStore(dir)
        try {
            val q1 = Int8Quantizer.quantize(floatArrayOf(1f, 0f, 0f, 0f))
            val q2 = Int8Quantizer.quantize(floatArrayOf(0f, 1f, 0f, 0f))
            store.memories.upsertEmbedding("memory", "m1", "embed-1", 4, q1.scale, q1.bytes, "h1")
            store.memories.upsertEmbedding("memory", "m2", "embed-1", 4, q2.scale, q2.bytes, "h2")

            val delegate = InMemorySqliteVecOperations()
            var failOnSecondUpsert = true
            var upsertAttempts = 0
            val flakyVec = object : SqliteVecOperations by delegate {
                override fun upsertVec(store: KiraStore, tableName: String, ownerId: String, vector: FloatArray): Boolean {
                    upsertAttempts++
                    if (failOnSecondUpsert && upsertAttempts == 2) return false
                    return delegate.upsertVec(store, tableName, ownerId, vector)
                }
            }
            val fallback = VectorIndex(store)
            val backend = SqliteVecBackend(store, fallback = fallback, probe = flakyVec)

            // First search hits partial failure -> falls back cleanly, nativeSyncCount stays 0.
            val firstHits = backend.search("memory", "embed-1", floatArrayOf(0f, 1f, 0f, 0f), limit = 5)
            assertEquals("m2", firstHits.first().ownerId)
            assertEquals(0L, backend.nativeSyncCount)

            // Once failure clears, next search retries full sync (no stale signatures/generation cached).
            failOnSecondUpsert = false
            val recoveredHits = backend.search("memory", "embed-1", floatArrayOf(0f, 1f, 0f, 0f), limit = 5)
            assertEquals("m2", recoveredHits.first().ownerId)
            assertEquals(1L, backend.nativeSyncCount)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    private class InMemorySqliteVecOperations : SqliteVecOperations {
        private val tables = mutableMapOf<String, MutableMap<String, FloatArray>>()

        override fun vecVersion(store: KiraStore): String = "v0.1.9"

        override fun ensureVecTable(store: KiraStore, tableName: String, dims: Int): Boolean {
            tables.getOrPut(tableName) { linkedMapOf() }
            return true
        }

        override fun upsertVec(store: KiraStore, tableName: String, ownerId: String, vector: FloatArray): Boolean {
            tables.getOrPut(tableName) { linkedMapOf() }[ownerId] = vector.copyOf()
            return true
        }

        override fun deleteVec(store: KiraStore, tableName: String, ownerId: String): Boolean {
            tables[tableName]?.remove(ownerId)
            return true
        }

        override fun queryVecKnn(
            store: KiraStore,
            tableName: String,
            query: FloatArray,
            limit: Int,
            allowedIds: Set<String>?,
        ): List<SqliteVecHit> {
            val entries = tables[tableName] ?: return emptyList()
            val qNorm = norm(query)
            if (qNorm == 0.0) return emptyList()
            return entries.entries
                .filter { allowedIds == null || it.key in allowedIds }
                .map { (id, vec) ->
                    var dot = 0.0
                    for (i in query.indices) dot += query[i] * vec[i]
                    val cos = dot / (qNorm * norm(vec))
                    SqliteVecHit(id, 1.0 - cos)
                }
                .sortedBy { it.distance }
                .take(limit)
        }

        private fun norm(v: FloatArray): Double = sqrt(v.sumOf { (it * it).toDouble() })
    }
}
