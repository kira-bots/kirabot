package dev.kira.core.database

import app.cash.sqldelight.Query
import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.test.runTest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SqliteVecProbeTest {
    private suspend fun openTestStore(dir: java.io.File): KiraStore =
        (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0").open() as StoreOpenResult.Opened).store

    @Test fun embeddingGenerationIgnoresChatStreamingAndBumpsOnlyOnEmbeddingWrites() = runTest {
        val dir = Files.createTempDirectory("kira-emb-gen").toFile()
        val store = openTestStore(dir)
        try {
            val space = store.spaces.list().single()
            val gen0 = store.embeddingGeneration.value
            val commits0 = store.changes.value

            // Streaming chat tokens and message commits advance store.changes, NEVER embeddingGeneration.
            val chat = store.chats.create(space.id, "Stream perf")
            val user = store.messages.insertUserMessage(chat.id, "u1", "Hello").message
            val reply = store.messages.startAssistant(chat.id, user.id, "r1", "a1")
            repeat(15) { i ->
                store.messages.checkpoint(reply.id, 0, "text", "Token $i")
            }
            store.messages.transition(reply.id, "streaming", "complete")
            assertTrue(store.changes.value > commits0)
            assertEquals(gen0, store.embeddingGeneration.value, "chat streaming must not bump embeddingGeneration")

            // Embedding upsert bumps embeddingGeneration.
            store.memories.upsertEmbedding("memory", "m1", "embed-v1", 4, 0.1, byteArrayOf(1, 2, 3, 4), "h1")
            val gen1 = store.embeddingGeneration.value
            assertEquals(gen0 + 1, gen1)

            // Embedding delete bumps embeddingGeneration.
            store.memories.deleteEmbeddingsForOwner("memory", "m1")
            val gen2 = store.embeddingGeneration.value
            assertEquals(gen1 + 1, gen2)

            // Memory trash and forget also bump embeddingGeneration.
            val mem = store.memories.create(space.id, "personal", "fact", "user", "city", "Cairo", displayText = "Lives in Cairo")
            assertEquals(gen2, store.embeddingGeneration.value)
            store.memories.trash(mem.id)
            assertEquals(gen2 + 1, store.embeddingGeneration.value)
            store.memories.forget(mem.id)
            assertEquals(gen2 + 2, store.embeddingGeneration.value)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun hardDeletesRecordContentFreeTombstonesAcrossEntities() = runTest {
        val dir = Files.createTempDirectory("kira-tombstones").toFile()
        val store = openTestStore(dir)
        try {
            val space = store.spaces.list().single()

            val chat = store.chats.create(space.id, "To purge")
            store.chats.trash(chat.id)
            assertTrue(store.chats.deleteTrashedNow(chat.id))
            assertTrue(store.memories.hasDeletion("chat", chat.id))

            val note = store.notes.createNote(space.id, "Note", "Body")
            assertTrue(store.notes.hardDeleteNote(note.id))
            assertTrue(store.memories.hasDeletion("note", note.id))

            val rem = store.notifications.createReminder(space.id, "Pay bills", "", 1_900_000_000_000L, "UTC", "2030-01-01T00:00:00")
            assertTrue(store.notifications.hardDeleteReminder(space.id, rem.id))
            assertTrue(store.memories.hasDeletion("reminder", rem.id))

            val life = (store.lifeHub.saveItem(space.id, "action", "Buy milk") as LifeItemSaveResult.Saved).entry.item
            assertTrue(store.lifeHub.hardDeleteItem(space.id, life.id))
            assertTrue(store.memories.hasDeletion("life_item", life.id))

            val skill = store.skills.create(space.id, "deploy", "Deploy", "Run deploy", sha256 = "abc", bodyMd = "# Deploy")
            assertTrue(store.skills.deletePermanently(skill.id))
            assertTrue(store.memories.hasDeletion("skill", skill.id))

            // Purging expired trashed skills must also record a deletion tombstone.
            val trashedSkill = store.skills.create(space.id, "old", "Old", "Expired", sha256 = "def", bodyMd = "# Old")
            assertTrue(store.skills.softDelete(trashedSkill.id))
            assertEquals(1, store.skills.purgeExpiredTrash(Long.MAX_VALUE))
            assertTrue(store.memories.hasDeletion("skill", trashedSkill.id))

            // Applying a remote message tombstone must relink children and remove FTS search doc.
            val syncChat = store.chats.create(space.id, "Branch sync")
            val rootMsg = store.messages.insertUserMessage(syncChat.id, "sync-m1", "Root question").message
            val midMsg = store.messages.startAssistant(syncChat.id, rootMsg.id, "r1", "sync-m2")
            store.messages.checkpoint(midMsg.id, 0L, "text", "UniqueTombstoneToken991")
            store.messages.transition(midMsg.id, "streaming", "complete")
            val childMsg = store.messages.insertUserMessage(syncChat.id, "sync-m3", "Follow-up", parentId = midMsg.id).message
            assertEquals(midMsg.id, store.messages.get(childMsg.id)?.parent_id)
            assertTrue(store.search.search(SearchQuery(space.id, "UniqueTombstoneToken991")).isNotEmpty())
            assertTrue(store.syncOps.applyAtomic { applyTombstone("message", midMsg.id, 1_900_000_000_000L) })
            assertNull(store.messages.get(midMsg.id))
            assertEquals(rootMsg.id, store.messages.get(childMsg.id)?.parent_id, "child parent_id must be relinked")
            assertTrue(store.search.search(SearchQuery(space.id, "UniqueTombstoneToken991")).isEmpty(), "FTS doc must be removed")

            // Incognito chat purge must NOT leak into syncable deletion_log.
            val incog = store.chats.create(space.id, "Secret", incognito = true)
            store.chats.trash(incog.id)
            assertTrue(store.chats.deleteTrashedNow(incog.id))
            assertFalse(store.memories.hasDeletion("chat", incog.id))
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun probeReturnsNullWhenExtensionMissingAndValidatesFloatEncodingAndMockDriver() = runTest {
        val dir = Files.createTempDirectory("kira-vec-probe").toFile()
        val store = openTestStore(dir)
        try {
            // Standard JVM sqlite-jdbc-mc build does not load sqlite-vec; probe must return null gracefully.
            assertNull(SqliteVecProbe.vecVersion(store))
            assertFalse(SqliteVecProbe.ensureVecTable(store, "kira_vec_test", 4))
            assertEquals(emptyList(), SqliteVecProbe.queryVecKnn(store, "kira_vec_test", floatArrayOf(1f, 0f, 0f, 0f), 5))
        } finally {
            store.close()
            dir.deleteRecursively()
        }

        // Little-endian float32 encoding verification
        val bytes = SqliteVecProbe.floatArrayToLittleEndianBytes(floatArrayOf(1.5f, -2.25f))
        val expected = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(1.5f).putFloat(-2.25f).array()
        assertContentEquals(expected, bytes)

        // SQL injection protection on table name
        assertFailsWith<IllegalArgumentException> {
            SqliteVecProbe.requireValidTableName("bad; DROP TABLE memory_item;--")
        }

        // Mock SqlDriver proving raw vec0 SQL execution path
        val driver = FakeVecSqlDriver()
        assertEquals("v0.1.9", SqliteVecProbe.vecVersion(driver))
        assertTrue(SqliteVecProbe.ensureVecTable(driver, "kira_vec_mem_test_2", 2))
        assertTrue(SqliteVecProbe.upsertVec(driver, "kira_vec_mem_test_2", "m1", floatArrayOf(1f, 0f)))
        assertTrue(SqliteVecProbe.upsertVec(driver, "kira_vec_mem_test_2", "m2", floatArrayOf(0f, 1f)))
        val hits = SqliteVecProbe.queryVecKnn(driver, "kira_vec_mem_test_2", floatArrayOf(1f, 0f), limit = 5, allowedIds = setOf("m1"))
        assertEquals(1, hits.size)
        assertEquals("m1", hits.single().ownerId)
        assertNotNull(driver.executedSql.firstOrNull { it.contains("USING vec0") })
        assertTrue(SqliteVecProbe.deleteVec(driver, "kira_vec_mem_test_2", "m1"))

        // Progressive fetchK widening finds rare Space-B hits past 100 Space-A rows.
        val multiSpaceDriver = FakeVecSqlDriver(respectK = true)
        for (i in 1..100) {
            SqliteVecProbe.upsertVec(multiSpaceDriver, "kira_vec_multi_2", "spaceA_$i", floatArrayOf(1f, 0f))
        }
        SqliteVecProbe.upsertVec(multiSpaceDriver, "kira_vec_multi_2", "spaceB_1", floatArrayOf(1f, 0f))
        SqliteVecProbe.upsertVec(multiSpaceDriver, "kira_vec_multi_2", "spaceB_2", floatArrayOf(1f, 0f))
        val spaceBHits = SqliteVecProbe.queryVecKnn(
            multiSpaceDriver,
            "kira_vec_multi_2",
            floatArrayOf(1f, 0f),
            limit = 2,
            allowedIds = setOf("spaceB_1", "spaceB_2"),
        )
        assertEquals(listOf("spaceB_1", "spaceB_2"), spaceBHits.map { it.ownerId })
        assertTrue(multiSpaceDriver.observedKs.size >= 2, "Expected progressive k widening: ${multiSpaceDriver.observedKs}")
    }

    private class FakeVecSqlDriver(private val respectK: Boolean = false) : SqlDriver {
        val executedSql = mutableListOf<String>()
        val observedKs = mutableListOf<Long>()
        private val rows = linkedMapOf<String, ByteArray>()

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            executedSql += sql
            val bound = CapturingStatement().apply { binders?.invoke(this) }
            when {
                sql.startsWith("DELETE FROM") -> rows.remove(bound.strings[0])
                sql.startsWith("INSERT INTO") -> rows[bound.strings[0]!!] = bound.bytes[1]!!
            }
            return QueryResult.Value(1L)
        }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            executedSql += sql
            val bound = CapturingStatement().apply { binders?.invoke(this) }
            return when {
                sql == "SELECT vec_version()" -> mapper(ListCursor(listOf(arrayOf<Any?>("v0.1.9"))))
                sql.contains("MATCH ?") -> {
                    val k = bound.longs[1]
                    if (k != null) observedKs += k
                    val keys = if (respectK && k != null) rows.keys.take(k.toInt()) else rows.keys.toList()
                    val items = keys.mapIndexed { i, id -> arrayOf<Any?>(id, i * 0.001) }
                    mapper(ListCursor(items))
                }
                else -> mapper(ListCursor(emptyList()))
            }
        }

        override fun newTransaction(): QueryResult<Transacter.Transaction> = throw UnsupportedOperationException()
        override fun currentTransaction(): Transacter.Transaction? = null
        override fun addListener(vararg queryKeys: String, listener: Query.Listener) = Unit
        override fun removeListener(vararg queryKeys: String, listener: Query.Listener) = Unit
        override fun notifyListeners(vararg queryKeys: String) = Unit
        override fun close() = Unit
    }

    private class CapturingStatement : SqlPreparedStatement {
        val strings = mutableMapOf<Int, String?>()
        val bytes = mutableMapOf<Int, ByteArray?>()
        val longs = mutableMapOf<Int, Long?>()
        override fun bindBoolean(index: Int, boolean: Boolean?) = Unit
        override fun bindBytes(index: Int, bytes: ByteArray?) { this.bytes[index] = bytes }
        override fun bindDouble(index: Int, double: Double?) = Unit
        override fun bindLong(index: Int, long: Long?) { longs[index] = long }
        override fun bindString(index: Int, string: String?) { strings[index] = string }
    }

    private class ListCursor(private val rows: List<Array<Any?>>) : SqlCursor {
        private var idx = -1
        override fun next(): QueryResult<Boolean> = QueryResult.Value(++idx < rows.size)
        override fun getBoolean(index: Int): Boolean? = rows[idx][index] as? Boolean
        override fun getBytes(index: Int): ByteArray? = rows[idx][index] as? ByteArray
        override fun getDouble(index: Int): Double? = rows[idx][index] as? Double
        override fun getLong(index: Int): Long? = rows[idx][index] as? Long
        override fun getString(index: Int): String? = rows[idx][index] as? String
    }
}
