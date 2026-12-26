package dev.kira.ui.chat

import dev.kira.browser.ui.RemoteTakeoverReasonUi

import dev.kira.browser.ui.RemoteViewportMode

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.ProvideKiraLocale
import dev.kira.ui.designsystem.theme.KiraTheme
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class RemoteBrowserCanvasTest {
    @Test fun canvasRendersControlsArabicInsertPasskeyHandoffAndDoneCallback() = runDesktopComposeUiTest(width = 430, height = 860) {
        var insertedText: String? = null
        val keys = mutableListOf<String>()
        var toggledMode: RemoteViewportMode? = null
        var continuePhoneUrl: String? = null
        var doneClicked = false

        val callbacks = object : RemoteBrowserCallbacks {
            override fun onTap(cssX: Double, cssY: Double) = Unit
            override fun onScroll(cssX: Double, cssY: Double, deltaX: Double, deltaY: Double) = Unit
            override fun onInsertText(text: String) { insertedText = text }
            override fun onKey(key: String) { keys += key }
            override fun onToggleViewport(mode: RemoteViewportMode) { toggledMode = mode }
            override fun onContinueOnPhone(url: String) { continuePhoneUrl = url }
            override fun onDoneHandBack() { doneClicked = true }
        }

        val state = RemoteBrowserCanvasUiState(
            url = "https://accounts.example.com/webauthn",
            daemonLabel = "oblien",
            viewportMode = RemoteViewportMode.MOBILE,
            passwordFieldFocused = true,
            passkeyDetected = true,
            takeoverReason = RemoteTakeoverReasonUi.PASSWORD,
        )

        setContent {
            ProvideKiraLocale(KiraLanguage.AR) {
                KiraTheme(dark = true) {
                    RemoteBrowserCanvas(state = state, callbacks = callbacks)
                }
            }
        }

        onNodeWithTag("remote_browser_target_badge").assertIsDisplayed()
        onNodeWithTag("remote_browser_blind_badge").assertIsDisplayed()
        onNodeWithTag("remote_browser_passkey_banner").assertIsDisplayed()
        onNodeWithTag("remote_browser_reason_hint").assertIsDisplayed()
        onNodeWithTag("remote_browser_canvas").assertIsDisplayed()

        // Toggle Desktop viewport
        onNodeWithTag("remote_browser_viewport_desktop").performClick()
        assertEquals(RemoteViewportMode.DESKTOP, toggledMode)

        // 1-tap Continue on Phone (Tier 1)
        onNodeWithTag("remote_browser_continue_phone_btn").performClick()
        assertEquals("https://accounts.example.com/webauthn", continuePhoneUrl)

        // Arabic text insertion via Input.insertText
        onNodeWithTag("remote_browser_text_input").performTextInput("مرحبا")
        onNodeWithTag("remote_browser_insert_btn").performClick()
        assertEquals("مرحبا", insertedText)

        // Special keys
        onNodeWithTag("remote_browser_key_backspace").performClick()
        onNodeWithTag("remote_browser_key_tab").performClick()
        onNodeWithTag("remote_browser_key_enter").performClick()
        assertEquals(listOf("Backspace", "Tab", "Enter"), keys)

        // Done — Hand Back to Kira
        onNodeWithTag("remote_browser_done_btn").performClick()
        assertTrue(doneClicked)
    }

    @Test fun liveBrowserBarRendersPhoneAndDaemonTargetBadges() = runDesktopComposeUiTest(width = 375, height = 260) {
        setContent {
            ProvideKiraLocale(KiraLanguage.EN) {
                KiraTheme(dark = true) {
                    androidx.compose.foundation.layout.Column {
                        KiraLiveBrowserBar(
                            session = LiveBrowserBarUi(
                                url = "https://x.com/notifications",
                                domain = "x.com",
                                title = "Notifications / X",
                                isDaemonTarget = true,
                                daemonLabel = "oblien",
                            ),
                            onTakeControl = {},
                            onReturnControl = {},
                            onClose = {},
                        )
                        KiraLiveBrowserBar(
                            session = LiveBrowserBarUi(
                                url = "https://x.com/home",
                                domain = "x.com",
                                title = "Home / X",
                                isDaemonTarget = false,
                                canSyncToWorkspace = true,
                            ),
                            onTakeControl = {},
                            onReturnControl = {},
                            onClose = {},
                            onSyncToWorkspace = {},
                        )
                    }
                }
            }
        }
        onNodeWithText("Daemon · oblien").assertIsDisplayed()
        onNodeWithText("Phone Browser").assertIsDisplayed()
        onNodeWithTag("chat.browser.sync-workspace").assertIsDisplayed()
    }

    @Test fun remoteBrowserEnAndArResourcesStayCompleteAndMatched() {
        val base = File("../designsystem/src/commonMain/composeResources")
        fun load(folder: String): Map<String, String> {
            val file = File(base, "$folder/remote_browser.xml")
            assertTrue(file.isFile, "missing ${file.path}")
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            return (0 until nodes.length).associate { i ->
                val el = nodes.item(i) as Element
                el.getAttribute("name") to el.textContent
            }
        }

        val en = load("values")
        val ar = load("values-ar")
        assertTrue(en.isNotEmpty())
        assertEquals(en.keys, ar.keys, "EN and AR remote_browser.xml keys must match")
        en.forEach { (k, v) ->
            assertTrue(v.isNotBlank(), "EN $k blank")
            assertTrue(ar.getValue(k).isNotBlank(), "AR $k blank")
        }
    }
}
