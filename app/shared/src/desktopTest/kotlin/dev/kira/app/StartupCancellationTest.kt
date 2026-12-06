package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.model.Outcome
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.notifications.LocalNotifierPort
import dev.kira.domain.notifications.NotificationPermissionState
import dev.kira.domain.notifications.ScheduledOsNotification
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Issue #124: cancelling the caller of [KiraAppController.start] while a recovery step was suspended let the
 * cancellation be swallowed, the workers start, and a later step stop the rest of initialization, while the cached
 * runtime made every later start return at once. A notifier holds the start at the notification step's suspension
 * point, so the cancellation lands exactly there.
 */
class StartupCancellationTest {
    /** Holds [replaceScheduled] until [release] completes, and reports when a start reached it. */
    private class GatedNotifier : LocalNotifierPort {
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        override suspend fun permissionState() = NotificationPermissionState.GRANTED

        override suspend fun replaceScheduled(items: List<ScheduledOsNotification>): Outcome<Int> {
            reached.complete(Unit)
            release.await()
            return Outcome.Success(items.size)
        }

        override suspend fun cancelAll() {}
    }

    @Test fun aStartCancelledDuringRecoveryStillLeavesOneFullyInitializedRuntime() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("kira-startup-cancel").toFile().apply { deleteOnExit() }
        val notifier = GatedNotifier()
        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val callerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore(), notifier = notifier)).koin, controllerScope)
        try {
            withTimeout(60_000) {
                // The caller (the Compose effect in the app) is cancelled while the notification step is suspended.
                val caller = callerScope.launch { controller.start() }
                notifier.reached.await()
                caller.cancelAndJoin()
                assertTrue(caller.isCancelled)
                notifier.release.complete(Unit)

                // A later start waits for the same initialization and returns its runtime, fully set up.
                val rt = assertNotNull(controller.start())
                assertSame(rt, controller.start(), "the runtime is built once")
                assertTrue(controller.ui.value.ready, "initialization finished: the UI is ready")

                // The observers installed at the end of initialization run: a store write reaches the open chat.
                val space = rt.store.spaces.list().first().id
                val chat = rt.store.chats.list(space, state = "active", limit = 50).first().id
                rt.store.messages.insertUserMessage(chat, "after-cancelled-start", "Written after a cancelled start")
                controller.ui.first { ui -> ui.chat.messages.any { it.text == "Written after a cancelled start" } }
            }
        } finally {
            notifier.release.complete(Unit)
            callerScope.cancel()
            controller.shutdown()
            controllerScope.cancel()
        }
    }
}
