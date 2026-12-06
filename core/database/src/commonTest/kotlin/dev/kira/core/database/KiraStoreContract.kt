package dev.kira.core.database

import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import dev.kira.core.database.db.KiraDatabase
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * Schema v1, repositories, event log, outbox, recovery and the schema guard (T-R1-DATA-02). Each platform
 * runs it: JVM desktop tests, Android device tests on an emulator, iOS simulator tests.
 */
abstract class KiraStoreContract {
    abstract val factory: EncryptedDriverFactory

    private val keyBytes = Random.nextBytes(StoreKey.SIZE)
    private val name = "contract-${Random.nextLong().toULong()}.db"
    private var nowMillis = 1_800_000_000_000L

    private fun opener(
        schema: SqlSchema<QueryResult.Value<Unit>> = KiraSchema,
        keys: StoreKeySource = storeKeySource { StoreKeyResult.Ready(StoreKey(keyBytes), created = false) },
    ) = KiraStoreOpener(factory, keys, appVersion = "test", name = name, clock = { nowMillis++ }, schema = schema)

    private suspend fun openStore(schema: SqlSchema<QueryResult.Value<Unit>> = KiraSchema): StoreOpenResult.Opened =
        assertIs<StoreOpenResult.Opened>(opener(schema).open())

    private fun cleanUp() {
        val snapshots = SnapshotManager(factory.path(name))
        snapshots.deleteAllExcept(keep = null)
        factory.delete(name)
    }

    @Test fun firstOpenCreatesSchemaAndPersonalSpace() = runTest {
        val opened = openStore()
        try {
            assertTrue(opened.created)
            val spaces = opened.store.spaces.list()
            assertEquals(listOf(SpaceRepository.PERSONAL_NAME), spaces.map { it.name })
            assertEquals("ok", opened.store.integrityCheck())
            assertEquals(KiraStore.SCHEMA_VERSION, opened.store.db.metaQueries.getMeta().executeAsOne().version)
        } finally {
            opened.store.close()
            cleanUp()
        }
    }

    @Test fun reopenKeepsDataAndIdentity() = runTest {
        val first = openStore()
        val space = first.store.spaces.list().single()
        val chat = first.store.chats.create(space.id, title = "Trip")
        val identity = first.store.identity
        first.store.close()
        val second = openStore()
        try {
            assertFalse(second.created)
            assertEquals(identity, second.store.identity)
            assertEquals("Trip", second.store.chats.get(chat.id)?.title)
            assertEquals(1, second.store.spaces.list().size) // Personal is not seeded twice
        } finally {
            second.store.close()
            cleanUp()
        }
    }

    @Test fun everyAuthoritativeWriteAppendsAnEvent() = runTest {
        val opened = openStore()
        val store = opened.store
        try {
            val space = store.spaces.list().single()
            val before = store.events.count()
            val chat = store.chats.create(space.id)
            store.chats.rename(chat.id, "Plans")
            store.chats.setPinned(chat.id, true)
            val user = store.messages.insertUserMessage(chat.id, "c-1", "hello").message
            assertTrue(store.messages.transition(user.id, "sending", "complete"))
            val reply = store.messages.startAssistant(chat.id, user.id, "route-1", "a-1")
            store.messages.checkpoint(reply.id, 0, "text", "Hi")
            store.messages.checkpoint(reply.id, 0, "text", "Hi there")
            assertTrue(store.messages.transition(reply.id, "streaming", "complete"))
            val run = store.runs.start(chat.id, user.id)
            store.runs.recordUsage(run.id, RunUsage(steps = 1, tokensIn = 10, tokensOut = 5))
            assertTrue(store.runs.transition(run.id, "running", "completed"))
            store.chats.archive(chat.id)
            val writes = 13L
            assertEquals(before + writes, store.events.count())

            val messageEvents = store.events.forEntity("message", reply.id).map { it.op }
            assertEquals(listOf("create", "checkpoint", "checkpoint", "state"), messageEvents)
            val final = store.events.forEntity("message", reply.id).last().payload_json
            assertFalse(final.contains("Hi there"), "event_log must not store user/assistant message text (Issue #29)")
            assertTrue(final.contains("part_count"), "completion event records part count metadata")
            assertTrue(final.contains("body_bytes"), "completion event records byte size metadata")
            val userCreateEvent = store.events.forEntity("message", user.id).first().payload_json
            assertFalse(userCreateEvent.contains("hello"), "user create event must not store plaintext message")
            store.events.forEntity("message", reply.id).forEach {
                assertEquals(store.identity.lineageId, it.lineage_id)
                assertEquals(space.id, it.space_id)
            }
        } finally {
            store.close()
            cleanUp()
        }
    }

    @Test fun theLatestMessageIsTheLastOneTheHistoryLists() = runTest {
        // Issue #95: the sidebar preview read each chat's whole history to take its last message.
        val opened = openStore()
        val store = opened.store
        try {
            val space = store.spaces.list().single()
            val busy = store.chats.create(space.id, "Busy")
            val empty = store.chats.create(space.id, "Empty")
            val other = store.chats.create(space.id, "Other")
            repeat(30) { store.messages.insertUserMessage(busy.id, "b-$it", "message $it") }
            store.messages.insertUserMessage(other.id, "o-0", "only one")

            assertEquals(store.messages.list(busy.id).last().id, store.messages.latest(busy.id)?.id)
            assertEquals("message 29", store.messages.parts(store.messages.latest(busy.id)!!.id).first { it.kind == "text" }.body)
            assertEquals(store.messages.list(other.id).single().id, store.messages.latest(other.id)?.id)
            assertNull(store.messages.latest(empty.id))
        } finally {
            store.close()
            cleanUp()
        }
    }

    @Test fun onlyTheOwningSpaceCanToggleAChecklistItem() = runTest {
        // Issue #130: the update matched the item ID alone and logged the event under whichever Space asked.
        val opened = openStore()
        val store = opened.store
        try {
            val home = store.spaces.list().single()
            val work = store.spaces.create("Work")
            val homeItem = store.notes.addChecklistItem(home.id, store.notes.createNote(home.id, "Packing").id, "Passport")
            val workItem = store.notes.addChecklistItem(work.id, store.notes.createNote(work.id, "Launch").id, "Slides")
            val before = store.events.count()

            assertFalse(store.notes.setChecklistDone(home.id, workItem.id, true), "another Space's item")
            assertFalse(store.notes.setChecklistDone(home.id, "no-such-item", true), "an unknown item")
            assertEquals(before, store.events.count(), "a rejected toggle writes no event")
            fun done(id: String, noteId: String) = store.notes.listChecklist(noteId).single { it.id == id }.done
            assertEquals(0L, done(workItem.id, workItem.note_id))
            assertEquals(0L, done(homeItem.id, homeItem.note_id))

            assertTrue(store.notes.setChecklistDone(work.id, workItem.id, true))
            assertEquals(1L, done(workItem.id, workItem.note_id))
            assertEquals(0L, done(homeItem.id, homeItem.note_id))
            val toggle = store.events.forEntity("checklist_item", workItem.id).last()
            assertEquals("toggle", toggle.op)
            assertEquals(work.id, toggle.space_id)
        } finally {
            store.close()
            cleanUp()
        }
    }

    @Test fun purgedChatLeavesZeroUserContentAcrossAllTables() = runTest {
        val store = openStore().store
        try {
            val sentinel = "SENTINEL_SECRET_PURGE_99482"
            val space = store.spaces.list().single()
            val chat = store.chats.create(space.id, title = "Temp $sentinel")
            val user = store.messages.insertUserMessage(chat.id, "purge-u", "My note $sentinel").message
            assertTrue(store.messages.transition(user.id, "sending", "complete"))
            val reply = store.messages.startAssistant(chat.id, user.id, "route-1", "purge-a")
            store.messages.checkpoint(reply.id, 0, "text", "Reply $sentinel")
            assertTrue(store.messages.transition(reply.id, "streaming", "complete"))

            store.chats.trash(chat.id)
            assertEquals(1, store.chats.purgeTrashed(Long.MAX_VALUE))

            // FTS search must return zero hits
            assertTrue(store.search.search(SearchQuery(spaceId = space.id, text = sentinel)).isEmpty())

            // Scan every non-virtual table in SQLite for the sentinel string (Issue #29)
            val tables = store.rawDriver().executeQuery(
                identifier = null,
                sql = "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND sql NOT LIKE 'CREATE VIRTUAL TABLE%'",
                mapper = { cursor ->
                    val out = mutableListOf<String>()
                    while (cursor.next().value) out += cursor.getString(0)!!
                    QueryResult.Value(out)
                },
                parameters = 0,
            ).value
            for (table in tables) {
                val cols = store.rawDriver().executeQuery(
                    identifier = null,
                    sql = "PRAGMA table_info('$table')",
                    mapper = { cursor ->
                        val out = mutableListOf<String>()
                        while (cursor.next().value) out += cursor.getString(1)!!
                        QueryResult.Value(out)
                    },
                    parameters = 0,
                ).value
                for (col in cols) {
                    val hits = store.rawDriver().executeQuery(
                        identifier = null,
                        sql = "SELECT count(*) FROM \"$table\" WHERE CAST(\"$col\" AS TEXT) LIKE ?",
                        mapper = { cursor ->
                            cursor.next()
                            QueryResult.Value(cursor.getLong(0) ?: 0L)
                        },
                        parameters = 1,
                    ) { bindString(0, "%$sentinel%") }.value
                    assertEquals(0L, hits, "Purged chat content leaked in table=$table column=$col")
                }
            }
        } finally {
            store.close()
            cleanUp()
        }
    }

    @Test fun clientMessageIdIsTheDuplicateGuard() = runTest {
        val store = openStore().store
        try {
            val chat = store.chats.create(store.spaces.list().single().id)
            val first = store.messages.insertUserMessage(chat.id, "same-id", "once")
            val again = store.messages.insertUserMessage(chat.id, "same-id", "once")
            assertIs<UserMessageInsert.Inserted>(first)
            assertIs<UserMessageInsert.Duplicate>(again)
            assertEquals(first.message.id, again.message.id)
            assertEquals(1, store.messages.list(chat.id).size)
            assertEquals("once", store.messages.parts(first.message.id).single().body)
        } finally {
            store.close()
            cleanUp()
        }
    }

    @Test fun startupRecoveryInterruptsStreamsAndMarksDispatchUnknown() = runTest {
        val store = openStore().store
        val chat = store.chats.create(store.spaces.list().single().id)
        val user = store.messages.insertUserMessage(chat.id, "u", "question").message
        val reply = store.messages.startAssistant(chat.id, user.id, null, "a")
        store.messages.checkpoint(reply.id, 0, "text", "partial ans")
        val run = store.runs.start(chat.id, user.id)
        val effect = store.effects.propose(chat.space_id, run.id, "t3.thread_send", "thread-1", "{}", "hash-1")
        assertTrue(store.effects.transition(effect.id, "proposed", "approved"))
        val approval = store.effects.recordDecision(effect.id, approved = true)
        store.effects.beginDispatch(effect.id, approval)
        store.close() // the "crash": nothing finished

        val reopened = openStore()
        val s = reopened.store
        try {
            assertEquals(setOf(user.id, reply.id), reopened.recovery.interruptedMessages.toSet())
            assertEquals("interrupted", s.messages.get(user.id)?.state)
            assertEquals("interrupted", s.messages.get(reply.id)?.state)
            assertEquals("partial ans", s.messages.parts(reply.id).single().body, "the partial reply is kept")
            assertEquals("interrupted", s.runs.get(run.id)?.state)
            assertEquals("outcome_unknown", s.effects.get(effect.id)?.state, "never retried blindly")
            assertEquals(listOf(effect.id), reopened.recovery.unknownEffects)
            // A second start finds nothing more to recover.
            s.close()
            val third = openStore()
            assertFalse(third.recovery.changedAnything)
            third.store.close()
        } finally {
            cleanUp()
        }
    }

    @Test fun approvalsAreSingleUseAndBoundToTheCeoHash() = runTest {
        val store = openStore().store
        try {
            val spaceId = store.spaces.list().single().id
            val effect = store.effects.propose(spaceId, null, "mcp.call", "server/tool", "{\"a\":1}", "hash-a")
            assertTrue(store.effects.transition(effect.id, "proposed", "approved"))
            val approval = store.effects.recordDecision(effect.id, approved = true)
            assertEquals("dispatching", store.effects.beginDispatch(effect.id, approval).state)
            assertTrue(store.effects.transition(effect.id, "dispatching", "outcome_unknown"))
            assertFailsWith<StoreConflictException> { store.effects.beginDispatch(effect.id, approval) }

            val denied = store.effects.propose(spaceId, null, "mcp.call", "server/tool", "{}", "hash-b")
            assertTrue(store.effects.transition(denied.id, "proposed", "approved"))
            val no = store.effects.recordDecision(denied.id, approved = false)
            assertFailsWith<StoreConflictException> { store.effects.beginDispatch(denied.id, no) }
            assertEquals("approved", store.effects.get(denied.id)?.state, "a failed dispatch changes nothing")
            assertFailsWith<IllegalArgumentException> { store.effects.transition(denied.id, "approved", "dispatching") }
        } finally {
            store.close()
            cleanUp()
        }
    }

    @Test fun outboxRunsAfterCommitAtLeastOnceWithDedupe() = runTest {
        val store = openStore().store
        try {
            assertTrue(store.write { enqueue("notify", "notify:1", "p1") })
            assertFalse(store.write { enqueue("notify", "notify:1", "p1-again") }, "same dedupe key is ignored")
            store.write { enqueue("unknown-kind", "x:1", "") }
            var calls = 0
            val seen = mutableListOf<OutboxJob>()
            val worker = OutboxWorker(
                store,
                mapOf("notify" to outboxHandler { job ->
                    calls++
                    seen += job
                    if (calls == 1) error("transient failure")
                }),
                baseBackoffMillis = 0,
            )
            assertEquals(0, worker.drain())
            assertEquals("pending", store.outbox.byKey("notify:1")?.state)
            assertEquals("dead", store.outbox.byKey("x:1")?.state, "a kind with no handler is dead-lettered")
            assertEquals(1, worker.drain())
            assertEquals("done", store.outbox.byKey("notify:1")?.state)
            assertEquals(listOf(1L, 2L), seen.map { it.attempt })
            assertEquals(setOf("p1"), seen.map { it.payload }.toSet())
            assertEquals(0, worker.drain(), "done jobs never run again")
        } finally {
            store.close()
            cleanUp()
        }
    }

    @Test fun runningOutboxJobsReturnToPendingAfterACrash() = runTest {
        val store = openStore().store
        store.write { enqueue("index", "index:1", "") }
        val id = assertNotNull(store.outbox.byKey("index:1")).id
        store.write { db.outboxQueries.claimJob(now = now, id = id) } // claimed, then the process died
        store.close()
        val reopened = openStore()
        try {
            assertEquals(1, reopened.recovery.requeuedJobs)
            assertEquals("pending", reopened.store.outbox.get(id)?.state)
        } finally {
            reopened.store.close()
            cleanUp()
        }
    }

    @Test fun migrationKeepsASnapshotAndANewerSchemaIsRefused() = runTest {
        val v1 = openStore()
        val chatId = v1.store.chats.create(v1.store.spaces.list().single().id).id
        v1.store.close()

        val v2 = openStore(NextVersionSchema(fail = false))
        try {
            assertEquals(KiraStore.SCHEMA_VERSION, v2.migratedFrom)
            assertNotNull(v2.store.chats.get(chatId))
        } finally {
            v2.store.close()
        }
        assertEquals(1, SnapshotManager(factory.path(name)).labels().size, "the pre-migration snapshot is kept")

        val downgrade = opener().open()
        try {
            val refused = assertIs<StoreOpenResult.NewerSchema>(downgrade)
            assertEquals(KiraStore.SCHEMA_VERSION + 1, refused.found)
            assertEquals(KiraStore.SCHEMA_VERSION, refused.supported)
            // The refused open must not have changed the file: the newer build still opens it.
            openStore(NextVersionSchema(fail = false)).store.close()
        } finally {
            cleanUp()
        }
    }

    @Test fun failedMigrationRestoresTheSnapshot() = runTest {
        val v1 = openStore()
        val chatId = v1.store.chats.create(v1.store.spaces.list().single().id, title = "keep me").id
        v1.store.close()

        val failed = assertIs<StoreOpenResult.MigrationFailed>(opener(NextVersionSchema(fail = true)).open())
        assertTrue(failed.restored)
        assertEquals(KiraStore.SCHEMA_VERSION, failed.from)

        val again = openStore()
        try {
            assertEquals("keep me", again.store.chats.get(chatId)?.title)
            assertEquals("ok", again.store.integrityCheck())
        } finally {
            again.store.close()
            cleanUp()
        }
    }

    /** #98: a rollback that died after deleting the store is finished from the snapshot on the next start. */
    @Test fun aRollbackInterruptedAfterDeletingTheStoreIsFinishedOnTheNextStart() = runTest {
        val v1 = openStore()
        val chatId = v1.store.chats.create(v1.store.spaces.list().single().id, title = "keep me").id
        val lineage = v1.store.identity.lineageId
        v1.store.close()

        // The process dies mid-restore: the restore was recorded and the live store deleted, nothing copied yet.
        val path = factory.path(name)
        val snapshots = SnapshotManager(path)
        val label = snapshots.take("v${KiraStore.SCHEMA_VERSION}-interrupted")
        snapshots.beginRestore(label)
        listOf("", "-wal", "-shm", "-journal").forEach { StoreFiles.delete(path + it) }

        val again = openStore()
        try {
            assertFalse(again.created, "the user's store is put back, not replaced by a new one")
            assertEquals("keep me", again.store.chats.get(chatId)?.title)
            assertEquals(lineage, again.store.identity.lineageId)
            assertEquals("ok", again.store.integrityCheck())
            assertFalse(StoreFiles.exists("$path.restore-pending"))
        } finally {
            again.store.close()
            cleanUp()
        }
    }

    @Test fun missingKeyForAnExistingStoreIsReportedAsLost() = runTest {
        openStore().store.close()
        try {
            val provider = StoreKeyProvider(dev.kira.core.testing.InMemorySecretStore())
            assertEquals(StoreOpenResult.KeyLost, opener(keys = provider).open())
        } finally {
            cleanUp()
        }
    }

    @Test fun eventLogIsCompactedAfterNinetyDays() = runTest {
        val store = openStore().store
        try {
            val spaceId = store.spaces.list().single().id
            store.chats.create(spaceId)
            val before = store.events.count()
            assertTrue(before >= 2)
            assertEquals(0L, store.events.compact())
            nowMillis += EventLogReader.RETENTION_MILLIS + 1
            store.chats.create(spaceId) // a fresh event that must survive
            assertEquals(before, store.events.compact())
            assertEquals(1L, store.events.count())
        } finally {
            store.close()
            cleanUp()
        }
    }

    @Test fun streamingCheckpointWriteTime() = runTest {
        val store = openStore().store
        try {
            val chat = store.chats.create(store.spaces.list().single().id)
            val user = store.messages.insertUserMessage(chat.id, "perf-u", "go").message
            val reply = store.messages.startAssistant(chat.id, user.id, null, "perf-a")
            val text = StringBuilder()
            val samples = (1..200).map { i ->
                text.append("token$i ")
                val mark = TimeSource.Monotonic.markNow()
                store.messages.checkpoint(reply.id, 0, "text", text.toString())
                mark.elapsedNow().inWholeMicroseconds
            }.sorted()
            val p95 = samples[(samples.size * 95) / 100 - 1]
            println("[DATA-02] checkpoint write p50=${samples[samples.size / 2]}us p95=${p95}us (target <= 5 ms p95 on the reference phone)")
            // A loose bound for CI machines; the 5 ms target is measured on the reference phone (T-R1-QA).
            assertTrue(p95 < 100_000, "p95 checkpoint write ${p95}us")
        } finally {
            store.close()
            cleanUp()
        }
    }
}

/** A stand-in for a future schema v(N+1): adds a column, or fails half-way when [fail] is set. */
private class NextVersionSchema(private val fail: Boolean) : SqlSchema<QueryResult.Value<Unit>> {
    private val base = KiraSchema
    override val version: Long = base.version + 1

    override fun create(driver: SqlDriver): QueryResult.Value<Unit> {
        base.create(driver)
        driver.execute(null, "ALTER TABLE chat ADD COLUMN v2_flag INTEGER NOT NULL DEFAULT 0", 0)
        return QueryResult.Unit
    }

    override fun migrate(driver: SqlDriver, oldVersion: Long, newVersion: Long, vararg callbacks: AfterVersion): QueryResult.Value<Unit> {
        driver.execute(null, "ALTER TABLE chat ADD COLUMN v2_flag INTEGER NOT NULL DEFAULT 0", 0)
        if (fail) error("simulated migration failure")
        return QueryResult.Unit
    }
}
