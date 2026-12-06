package dev.kira.core.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Issue #118: cancelling the caller while the open on the store dispatcher hands its result back used to drop an
 * opened store that nothing could close, and left the session in Opening. The caller and the store dispatcher are
 * both queues the test drains by hand, so each cancellation point is reached exactly, with no timing.
 */
class StoreOpenCancellationTest {
    /** Runs dispatched work only when the test drains it. */
    private class ManualDispatcher : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(tasks) { tasks.addLast(block) }
        }

        val pending: Boolean get() = synchronized(tasks) { tasks.isNotEmpty() }

        fun drain() {
            while (true) {
                val next = synchronized(tasks) { tasks.removeFirstOrNull() } ?: return
                next.run()
            }
        }
    }

    /** Records every driver the real factory opens, so the test can see whether each one was closed. */
    private class RecordingFactory(private val real: EncryptedDriverFactory) : EncryptedDriverFactory by real {
        val drivers = mutableListOf<SqlDriver>()

        override fun open(name: String, key: StoreKey, schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver =
            real.open(name, key, schema).also { drivers += it }
    }

    private val directory = Files.createTempDirectory("kira-open-cancel").toFile().apply { deleteOnExit() }
    private val factory = RecordingFactory(JvmEncryptedDriverFactory(directory))
    private val keyBytes = Random.nextBytes(StoreKey.SIZE)
    private val keys = storeKeySource { exists -> StoreKeyResult.Ready(StoreKey(keyBytes.copyOf()), created = !exists) }
    private val caller = ManualDispatcher()
    private val io = ManualDispatcher()
    private val session = StoreSession(KiraStoreOpener(factory, keys, appVersion = "test", name = NAME), io)
    private val scope = CoroutineScope(SupervisorJob() + caller)

    @AfterTest fun cleanUp() {
        factory.drivers.forEach { runCatching { it.close() } }
        factory.delete(NAME)
    }

    private fun closed(driver: SqlDriver): Boolean =
        runCatching { driver.queryString("SELECT 1") }.exceptionOrNull()?.message == KiraJdbcSqliteDriver.CLOSED

    private fun startOpen(): Job = scope.launch { session.open() }

    /** Drains both queues until [done], failing if they go idle first. */
    private fun runUntil(what: String, done: () -> Boolean) {
        repeat(1_000) {
            if (done()) return
            caller.drain()
            if (done()) return
            io.drain()
        }
        if (!done()) fail("never reached: $what")
    }

    private fun openToReady() {
        val job = startOpen()
        runUntil("the open completes") { job.isCompleted }
        assertIs<StoreSession.State.Ready>(session.state.value)
    }

    @Test fun cancelledAfterTheStoreOpenedTheStoreIsClosedAndARetryOpensOneLiveDriver() {
        val job = startOpen()
        // The store opens on the store dispatcher; its result now waits in the caller's queue.
        runUntil("the store dispatcher opened a driver") { factory.drivers.isNotEmpty() && !io.pending }
        assertEquals(1, factory.drivers.size)
        assertTrue(caller.pending, "the result is queued for the caller")

        job.cancel()
        caller.drain()
        assertTrue(job.isCancelled)
        assertTrue(closed(factory.drivers.single()), "the opened store the cancelled caller never received is closed")
        assertEquals(StoreSession.State.Closed, session.state.value, "the session is not left in Opening")

        openToReady()
        assertEquals(2, factory.drivers.size)
        assertTrue(!closed(factory.drivers[1]), "the retry's driver is the live one")
        val ready = session.state.value as StoreSession.State.Ready
        ready.data.store.settings.put("after.retry", "ok")

        scope.launch { session.close() }
        caller.drain()
        assertTrue(factory.drivers.all(::closed), "closing the session releases the one live driver")
    }

    @Test fun cancelledBeforeAnyDriverOpenedNothingIsAcquired() {
        val job = startOpen()
        caller.drain() // the existence check is now queued on the store dispatcher
        job.cancel()
        caller.drain()
        io.drain()
        caller.drain()
        assertTrue(job.isCancelled)
        assertEquals(0, factory.drivers.size)
        assertEquals(StoreSession.State.Closed, session.state.value)

        openToReady()
        assertEquals(1, factory.drivers.size)
    }

    @Test fun cancelledAfterTheSessionWasReadyTheStoreStaysOpen() {
        openToReady()
        val job = startOpen() // a second open after Ready returns the same store
        job.cancel()
        caller.drain()
        io.drain()
        assertEquals(1, factory.drivers.size)
        assertTrue(!closed(factory.drivers.single()))
        assertIs<StoreSession.State.Ready>(session.state.value)
    }

    private companion object {
        const val NAME = "cancel.db"
    }
}
