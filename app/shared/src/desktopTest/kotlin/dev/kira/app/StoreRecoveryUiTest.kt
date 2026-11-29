package dev.kira.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import dev.kira.app.di.isolatedKira
import dev.kira.core.database.StoreSession
import dev.kira.core.secrets.SecretStoreException
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.ui.designsystem.i18n.KiraStrings
import kotlinx.coroutines.runBlocking
import org.koin.core.Koin
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The real app shell with a failing platform secret store (Issue #37): the user sees the localized explanation,
 * never internal state text, and Retry or a return to the foreground opens the store once it is available.
 */
@OptIn(ExperimentalTestApi::class)
class StoreRecoveryUiTest {
    private val strings = KiraStrings.English
    private val retryInBanner = hasText(strings.retry) and hasAnyAncestor(hasTestTag("chat.error"))

    private class LockedApp(val secrets: InMemorySecretStore, val koin: Koin) {
        val controller = KiraAppController(koin)

        fun close() = runBlocking { koin.get<StoreSession>().close() }
    }

    private fun lockedApp(): LockedApp {
        val directory = Files.createTempDirectory("kira-recovery-ui").toFile().apply { deleteOnExit() }
        val secrets = InMemorySecretStore().apply { failWith = SecretStoreException.Kind.UNAVAILABLE }
        return LockedApp(secrets, isolatedKira(testPlatform(directory, secrets)).koin)
    }

    @Test fun lockedKeychainShowsTheLocalizedBannerAndRetryOpensTheStore() = runComposeUiTest {
        val app = lockedApp()
        val controller = app.controller
        setContent { KiraApp(controller = controller) }

        waitUntil(timeoutMillis = 15_000) { controller.ui.value.storeIssue == StoreIssue.UNAVAILABLE }
        onNodeWithTag("chat.error").assertExists()
        onNodeWithText(strings.storeUnavailable).assertExists()
        onNodeWithText(strings.storeNotOpenStatus).assertExists()
        onNodeWithText("Opening vault…").assertDoesNotExist()
        for (internal in listOf("Encrypted store status", "Failed(", "Storage(", "UNAVAILABLE")) {
            onAllNodesWithText(internal, substring = true).fetchSemanticsNodes().let {
                assertEquals(0, it.size, "internal text '$internal' is on screen")
            }
        }

        // Retry while still locked keeps the explanation.
        onNode(retryInBanner).performClick()
        waitForIdle()
        onNodeWithText(strings.storeUnavailable).assertExists()

        // The keychain becomes available: Retry opens the store and the banner goes away.
        app.secrets.failWith = null
        onNode(retryInBanner).performClick()
        waitUntil(timeoutMillis = 15_000) { controller.ui.value.ready }
        waitForIdle()
        onNodeWithText(strings.storeUnavailable).assertDoesNotExist()
        onNodeWithTag("chat.error").assertDoesNotExist()
        onNodeWithText(strings.storeNotOpenStatus).assertDoesNotExist()
        app.close()
    }

    @Test fun returningToTheForegroundRetriesTheStore() = runComposeUiTest {
        val app = lockedApp()
        val controller = app.controller
        setContent { KiraApp(controller = controller) }
        waitUntil(timeoutMillis = 15_000) { controller.ui.value.storeIssue == StoreIssue.UNAVAILABLE }
        onNodeWithText(strings.storeUnavailable).assertExists()

        app.secrets.failWith = null
        KiraAppEvents.notifyResumed()
        waitUntil(timeoutMillis = 15_000) { controller.ui.value.ready }
        waitForIdle()
        onNodeWithText(strings.storeUnavailable).assertDoesNotExist()
        app.close()
    }
}
