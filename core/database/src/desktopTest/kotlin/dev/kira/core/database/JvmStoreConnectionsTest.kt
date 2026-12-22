package dev.kira.core.database

import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.sql.DriverManager
import java.util.Collections
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The desktop driver gives each thread its own connection and pools them ([KiraJdbcSqliteDriver]). These tests
 * hold it to what that needs: a write waits for another connection's write lock instead of failing with
 * `SQLITE_BUSY` (seen on CI while the app seeded data), every connection is durable and waits for locks,
 * connections are reused, and a closed store closes its connections and stays closed.
 */
class JvmStoreConnectionsTest {
    private val directory = Files.createTempDirectory("kira-store-connections").toFile().apply { deleteOnExit() }
    private val factory = JvmEncryptedDriverFactory(directory)
    private val key = StoreKey(Random.nextBytes(StoreKey.SIZE))
    private val name = "connections.db"
    private var nowMillis = 1_800_000_000_000L

    private fun open(): KiraStore = runBlocking {
        val keys = storeKeySource { StoreKeyResult.Ready(StoreKey(key.bytes()), created = false) }
        val opener = KiraStoreOpener(factory, keys, appVersion = "test", name = name, clock = { nowMillis++ })
        assertIs<StoreOpenResult.Opened>(opener.open()).store
    }

    @AfterTest fun cleanUp() {
        factory.delete(name)
    }

    @Test fun aWriteThatReadsFirstWaitsForAnotherConnectionsWriteLock() {
        val store = open()
        try {
            val locked = CountDownLatch(1)
            val holder = thread(name = "lock-holder") {
                val properties = Properties().apply {
                    setProperty("cipher", "sqlcipher")
                    setProperty("legacy", "4")
                    setProperty("key", key.rawKeyLiteral())
                }
                DriverManager.getConnection("jdbc:sqlite:${factory.path(name)}", properties).use { connection ->
                    connection.createStatement().use { it.execute("BEGIN IMMEDIATE") }
                    locked.countDown()
                    Thread.sleep(HOLD_MILLIS)
                    connection.createStatement().use { it.execute("COMMIT") }
                }
            }
            assertTrue(locked.await(10, TimeUnit.SECONDS), "the other connection took the write lock")

            // Read, then write, in one transaction: the shape of most repository writes (attachPart, for one).
            val started = System.nanoTime()
            store.write {
                assertNull(db.settingsQueries.getSetting("after.lock").executeAsOneOrNull())
                db.settingsQueries.putSetting("after.lock", "written", now)
            }
            val waitedMillis = (System.nanoTime() - started) / 1_000_000
            holder.join()

            assertEquals("written", store.settings.get("after.lock"))
            assertTrue(waitedMillis >= HOLD_MILLIS / 2, "the write waited for the lock (waited $waitedMillis ms)")
        } finally {
            store.close()
        }
    }

    @Test fun concurrentWritersAndReadersAllSucceed() {
        val store = open()
        try {
            val failures = Collections.synchronizedList(mutableListOf<Throwable>())
            val writersDone = CountDownLatch(WRITERS)
            val writers = (0 until WRITERS).map { w ->
                thread(name = "writer-$w") {
                    try {
                        repeat(WRITES_EACH) { i ->
                            store.write {
                                val previous = db.settingsQueries.getSetting("w$w.last").executeAsOneOrNull()
                                db.settingsQueries.putSetting("w$w.i$i", previous.orEmpty(), now)
                                db.settingsQueries.putSetting("w$w.last", "$i", now)
                            }
                        }
                    } catch (t: Throwable) {
                        failures += t
                    } finally {
                        writersDone.countDown()
                    }
                }
            }
            val readers = (0 until READERS).map { r ->
                thread(name = "reader-$r") {
                    try {
                        while (writersDone.count > 0) {
                            store.settings.listAll()
                            store.read { store.settings.get("w0.last") }
                        }
                    } catch (t: Throwable) {
                        failures += t
                    }
                }
            }
            (writers + readers).forEach { it.join(60_000) }

            if (failures.isNotEmpty()) fail("${failures.size} failure(s), first: ${failures.first()}")
            for (w in 0 until WRITERS) {
                assertEquals("${WRITES_EACH - 1}", store.settings.get("w$w.last"))
                assertEquals("${WRITES_EACH - 2}", store.settings.get("w$w.i${WRITES_EACH - 1}"))
            }
        } finally {
            store.close()
        }
    }

    @Test fun everyConnectionIsDurableAndWaitsForLocks() {
        val store = open()
        try {
            // Each thread has its own connection; ask from a thread the store has not used.
            var synchronous: String? = null
            var busyTimeout: String? = null
            thread {
                synchronous = store.rawDriver().queryString("PRAGMA synchronous")
                busyTimeout = store.rawDriver().queryString("PRAGMA busy_timeout")
            }.join()
            assertEquals("1", synchronous, "synchronous=NORMAL in WAL mode")
            assertEquals(JvmEncryptedDriverFactory.BUSY_TIMEOUT_MILLIS.toString(), busyTimeout)
        } finally {
            store.close()
        }
    }

    @Test fun aClosedStoreRefusesReadsAndWrites() {
        val store = open()
        store.settings.put("before.close", "kept")
        store.close()

        val write = assertFailsWith<IllegalStateException> { store.settings.put("after.close", "lost") }
        assertEquals(KiraJdbcSqliteDriver.CLOSED, write.message)
        assertFailsWith<IllegalStateException> { store.settings.get("before.close") }

        val reopened = open()
        try {
            assertEquals("kept", reopened.settings.get("before.close"))
            assertNull(reopened.settings.get("after.close"), "nothing was written after close")
        } finally {
            reopened.close()
        }
    }

    @Test fun connectionsAreReusedAcrossStatementsAndThreads() {
        val store = open()
        try {
            val driver = store.rawDriver() as KiraJdbcSqliteDriver
            val before = driver.openedConnections
            repeat(50) { i ->
                store.settings.put("reuse.$i", "$i")
                assertEquals("$i", store.settings.get("reuse.$i"))
                store.read { store.settings.listAll() }
            }
            assertTrue(driver.openedConnections - before <= 1, "one thread reuses its connection (opened ${driver.openedConnections - before})")
            thread { repeat(20) { store.settings.get("reuse.$it") } }.join()
            assertTrue(driver.openedConnections - before <= 1, "another thread takes the pooled connection (opened ${driver.openedConnections - before})")
        } finally {
            store.close()
        }
    }

    @Test fun closingTheStoreClosesPooledConnectionsAndCheckpoints() {
        val store = open()
        repeat(20) { store.settings.put("kept.$it", "$it") }
        var fromOtherThread: String? = null
        thread { fromOtherThread = store.settings.get("kept.3") }.join()
        assertEquals("3", fromOtherThread)
        store.close()
        // The last connection closing checkpoints the WAL into the store file, which snapshots copy.
        val wal = java.io.File(factory.path(name) + "-wal")
        assertTrue(!wal.exists() || wal.length() == 0L, "the WAL was checkpointed on close (${wal.length()} bytes left)")
        val reopened = open()
        try {
            assertEquals("19", reopened.settings.get("kept.19"))
        } finally {
            reopened.close()
        }
    }

    @Test fun walReadsRunConcurrentlyDuringWriteLockAndBatchedQueriesMatch() {
        val store = open()
        try {
            val spaceId = store.spaces.list().first().id
            val chat = store.chats.create(spaceId, "Concurrent")
            store.settings.put("prefix.a", "1")
            store.settings.put("prefix.b", "2")
            store.settings.put("other.c", "3")
            val note = store.notes.createNote(spaceId, "Groceries", "Milk")
            store.notes.addChecklistItem(spaceId, note.id, "Eggs")
            val run = store.runs.start(chat.id, "m-1")
            store.runs.startToolCall(run.id, "web_search", """{"q":"btc"}""", tainted = false)

            // Verify batched queries return exact records without N+1 loops
            assertEquals(mapOf("prefix.a" to "1", "prefix.b" to "2"), store.settings.listByPrefix("prefix."))
            assertEquals(1, store.notes.listChecklistForSpace(spaceId).size)
            assertEquals(1, store.runs.toolCallsForChat(chat.id).size)

            // Hold an exclusive BEGIN IMMEDIATE write lock on a separate connection; KiraStore.read must NOT block!
            val locked = CountDownLatch(1)
            val release = CountDownLatch(1)
            val holder = thread(name = "wal-write-holder") {
                val properties = Properties().apply {
                    setProperty("cipher", "sqlcipher")
                    setProperty("legacy", "4")
                    setProperty("key", key.rawKeyLiteral())
                }
                DriverManager.getConnection("jdbc:sqlite:${factory.path(name)}", properties).use { connection ->
                    connection.createStatement().use { it.execute("BEGIN IMMEDIATE") }
                    locked.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    connection.createStatement().use { it.execute("COMMIT") }
                }
            }
            assertTrue(locked.await(5, TimeUnit.SECONDS))
            val readStarted = System.nanoTime()
            val value = store.read { store.settings.get("prefix.a") }
            val readMs = (System.nanoTime() - readStarted) / 1_000_000
            release.countDown()
            holder.join(5_000)

            assertEquals("1", value)
            assertTrue(readMs < 500L, "WAL KiraStore.read must not block on an active write lock (took ${readMs}ms)")
        } finally {
            store.close()
        }
    }

    private companion object {
        const val HOLD_MILLIS = 800L
        const val WRITERS = 6
        const val WRITES_EACH = 60
        const val READERS = 3
    }
}
