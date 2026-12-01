package dev.kira.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.runDesktopComposeUiTest
import dev.kira.app.di.isolatedKira
import dev.kira.core.database.StoreSession
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A tapped reminder notification hands its `kira://reminders/<id>` link to the app, which must open the Inbox.
 * Before this, Android built the notification's intent for a `kira://` filter no activity declared, so the tap
 * did nothing, and no host passed links to [KiraApp] at all (found by the R1 reminder qualification, 2026-12-01).
 */
@OptIn(ExperimentalTestApi::class)
class NotificationDeepLinkUiTest {
    /** Android 13+ starts with notifications off and Kira never asked, so reminders were dropped silently. */
    @Test fun theFirstReminderAsksForNotificationPermission() = runDesktopComposeUiTest(width = 400, height = 900) {
        val directory = Files.createTempDirectory("kira-notify-permission").toFile().apply { deleteOnExit() }
        val koin = isolatedKira(testPlatform(directory, InMemorySecretStore())).koin
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = KiraAppController(koin, scope)
        var asked = 0
        try {
            setContent { KiraApp(controller = controller, requestNotifications = { asked++ }) }
            waitUntil(timeoutMillis = 20_000) { controller.ui.value.ready }
            waitForIdle()
            assertEquals(0, asked, "no reminder yet, so no prompt")
            controller.createQuickReminder("Call the dentist")
            waitUntil(timeoutMillis = 10_000) { controller.ui.value.inbox.reminders.isNotEmpty() }
            waitForIdle()
            assertEquals(1, asked, "the first reminder asks once")
        } finally {
            runBlocking {
                scope.coroutineContext.job.cancelAndJoin()
                koin.get<StoreSession>().close()
            }
        }
    }

    @Test fun aReminderLinkOpensTheInbox() = runDesktopComposeUiTest(width = 400, height = 900) {
        val directory = Files.createTempDirectory("kira-deeplink-ui").toFile().apply { deleteOnExit() }
        val koin = isolatedKira(testPlatform(directory, InMemorySecretStore())).koin
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = KiraAppController(koin, scope)
        val links = MutableStateFlow<String?>(null)
        try {
            setContent { KiraApp(controller = controller, deepLinks = links) }
            waitUntil(timeoutMillis = 20_000) { controller.ui.value.ready }
            waitForIdle()
            waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("inbox.root")).fetchSemanticsNodes().isEmpty() }

            links.value = "kira://reminders/rem-42"
            waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag("inbox.root")).fetchSemanticsNodes().isNotEmpty() }
        } finally {
            runBlocking {
                scope.coroutineContext.job.cancelAndJoin()
                koin.get<StoreSession>().close()
            }
        }
    }
}
