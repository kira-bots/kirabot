package dev.kira.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.kira.app.di.isolatedKira
import dev.kira.core.database.StoreSession
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.cancel
import dev.kira.ui.designsystem.resources.forget
import dev.kira.ui.designsystem.resources.memory_title
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.koin.core.Koin
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The whole app shell at phone, tablet and desktop widths, in English and in Arabic (AT-UI-01/02/04): each main
 * destination is checked for labelled controls, touch targets and horizontal overflow, and the shell must switch
 * layout at its breakpoints and mirror in right-to-left.
 *
 * Touch targets: every control must be at least 24 x 24 dp (WCAG 2.2 SC 2.5.8, level AA). On touch screens Compose
 * also widens the hit area of smaller nodes to the platform minimum (48 dp on Android), so the visual size is the
 * part this test can hold to a rule.
 */
@OptIn(ExperimentalTestApi::class)
class AdaptiveLayoutA11yUiTest {
    private enum class Width(val dp: Int) { PHONE(360), TABLET(800), DESKTOP(1280) }

    private class App(val koin: Koin) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = KiraAppController(koin, scope)

        /** The controller's work stops before the store closes, as when the app exits. */
        fun close() = runBlocking {
            scope.coroutineContext.job.cancelAndJoin()
            koin.get<StoreSession>().close()
        }
    }

    private fun app(): App {
        val directory = Files.createTempDirectory("kira-adaptive-ui").toFile().apply { deleteOnExit() }
        return App(isolatedKira(testPlatform(directory, InMemorySecretStore())).koin)
    }

    /** [fontScale] 2 is the platform's largest text setting (200%), as a user who needs large text sets it. */
    private fun shell(width: Width, language: KiraLanguage, fontScale: Float = 1f, block: DesktopComposeUiTest.(App) -> Unit) =
        runDesktopComposeUiTest(width = width.dp, height = 900) {
            val app = app()
            setContent {
                val base = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale)) {
                    KiraApp(controller = app.controller, seedPopulated = true)
                }
            }
            waitUntil(timeoutMillis = 20_000) { app.controller.ui.value.ready }
            // The seed writes captions before refreshAll publishes the stored rows.
            waitUntil(timeoutMillis = 30_000) {
                val ui = app.controller.ui.value
                ui.voice.captionsText.isNotEmpty() && ui.memory.activeMemories.isNotEmpty()
            }
            runOnIdle { app.controller.setLanguage(language) }
            waitUntil(timeoutMillis = 10_000) { app.controller.ui.value.language == language }
            waitForIdle()
            try {
                block(app)
            } finally {
                app.close()
            }
        }

    // Breakpoints (KiraApp: expanded at 720 dp, inspector at 900 dp).

    @Test fun phoneUsesTheDrawerAndNoFloatingBarOrSidebar() = shell(Width.PHONE, KiraLanguage.EN) {
        onNodeWithTag("shell.drawer").assertExists()
        onNodeWithTag("shell.more").assertExists()
        onNodeWithTag("nav.floating-bar").assertDoesNotExist()
        onNodeWithTag("sidebar.new-chat").assertDoesNotExist()
        onNodeWithTag("desktop.inspector.toggle").assertDoesNotExist()
        onNodeWithTag("shell.drawer").performClick()
        waitForIdle()
        onNodeWithTag("shell.drawer.panel").assertExists()
        onNodeWithTag("nav.chat").assertExists()
        onNodeWithTag("nav.memory").assertExists()
        onNodeWithTag("nav.machines").assertExists()
        onNodeWithTag("nav.inbox").assertExists()
    }

    @Test fun tabletUsesTheSidebarWithoutTheInspector() = shell(Width.TABLET, KiraLanguage.EN) {
        onNodeWithTag("sidebar.new-chat").assertExists()
        onNodeWithTag("nav.floating-bar").assertDoesNotExist()
        onNodeWithTag("desktop.inspector.toggle").assertDoesNotExist()
    }

    @Test fun desktopAddsTheInspector() = shell(Width.DESKTOP, KiraLanguage.EN) {
        onNodeWithTag("sidebar.new-chat").assertExists()
        onNodeWithTag("desktop.inspector.toggle").assertExists()
    }

    // Right-to-left mirroring.

    @Test fun theSidebarMovesToTheRightInArabic() {
        shell(Width.TABLET, KiraLanguage.EN) { assertTrue(centerX("nav.chat") < rootWidth() / 2, "English sidebar is on the left") }
        shell(Width.TABLET, KiraLanguage.AR) {
            assertTrue(centerX("nav.chat") > rootWidth() / 2, "Arabic sidebar is on the right")
            assertArabic("nav.chat")
        }
    }

    @Test fun theDrawerIsMirroredInArabic() {
        shell(Width.PHONE, KiraLanguage.EN) {
            assertTrue(centerX("shell.drawer") < rootWidth() / 2, "English drawer button is on the left")
            onNodeWithTag("shell.drawer").performClick()
            waitForIdle()
            assertTrue(centerX("shell.drawer.panel") < rootWidth() / 2, "English drawer opens on the left")
        }
        shell(Width.PHONE, KiraLanguage.AR) {
            assertTrue(centerX("shell.drawer") > rootWidth() / 2, "Arabic drawer button is on the right")
            onNodeWithTag("shell.drawer").performClick()
            waitForIdle()
            assertTrue(centerX("shell.drawer.panel") > rootWidth() / 2, "Arabic drawer opens on the right")
            assertArabic("nav.chat")
        }
    }

    // Every main destination, at every width, in both languages.

    @Test fun phoneEnglish() = audit(Width.PHONE, KiraLanguage.EN)
    @Test fun phoneArabic() = audit(Width.PHONE, KiraLanguage.AR)
    @Test fun tabletEnglish() = audit(Width.TABLET, KiraLanguage.EN)
    @Test fun tabletArabic() = audit(Width.TABLET, KiraLanguage.AR)
    @Test fun desktopEnglish() = audit(Width.DESKTOP, KiraLanguage.EN)
    @Test fun desktopArabic() = audit(Width.DESKTOP, KiraLanguage.AR)

    // 200% text (AT-UI-02): the same audit with the largest system font scale.

    @Test fun phoneEnglishLargeText() = audit(Width.PHONE, KiraLanguage.EN, fontScale = 2f)
    @Test fun phoneArabicLargeText() = audit(Width.PHONE, KiraLanguage.AR, fontScale = 2f)
    @Test fun tabletArabicLargeText() = audit(Width.TABLET, KiraLanguage.AR, fontScale = 2f)

    // The model picker sheet and a confirmation dialog, over the screen that opens them, at 100% and 200% text.

    @Test fun pickerAndDialogPhoneEnglish() = auditOverlays(Width.PHONE, KiraLanguage.EN)
    @Test fun pickerAndDialogPhoneArabicLargeText() = auditOverlays(Width.PHONE, KiraLanguage.AR, fontScale = 2f)
    @Test fun pickerAndDialogPhoneEnglishLargeText() = auditOverlays(Width.PHONE, KiraLanguage.EN, fontScale = 2f)
    @Test fun pickerAndDialogTabletArabicLargeText() = auditOverlays(Width.TABLET, KiraLanguage.AR, fontScale = 2f)

    private fun auditOverlays(width: Width, language: KiraLanguage, fontScale: Float = 1f) {
        shell(width, language, fontScale) {
            onNodeWithTag("chat.model").performClick()
            waitForIdle()
            onNodeWithTag("picker.sheet").assertExists()
            val problems = auditScreen("model picker") + squeezedText("model picker")
            if (problems.isNotEmpty()) fail("${width.name} ${language.name} text x$fontScale: ${problems.size} problem(s)\n" + problems.joinToString("\n"))
        }
        shell(width, language, fontScale) { app ->
            if (width == Width.PHONE) {
                onNodeWithTag("shell.drawer").performClick()
                waitForIdle()
            }
            onNodeWithTag("nav.memory").performClick()
            waitForIdle()
            val memory = app.controller.ui.value.memory.activeMemories.first()
            val forgetRowAction = "memory.forget.${memory.id}"
            onNodeWithTag("memory.list").performScrollToNode(hasTestTag(forgetRowAction))
            onNodeWithTag(forgetRowAction).performScrollTo().assertIsDisplayed().performClick()
            waitForIdle()
            val dialogAction = hasAnyAncestor(hasTestTag("memory.forget.dialog")) and hasClickAction()
            val forget = onNode(dialogAction and hasText(localizedText(Res.string.forget, language.tag)))
            val cancel = onNode(dialogAction and hasText(localizedText(Res.string.cancel, language.tag)))
            forget.assertIsDisplayed()
            cancel.assertIsDisplayed()
            val problems = auditScreen("forget-memory dialog")
            if (problems.isNotEmpty()) fail("${width.name} ${language.name} text x$fontScale: ${problems.size} problem(s)\n" + problems.joinToString("\n"))
            cancel.performClick()
            waitForIdle()
            onNodeWithTag("memory.forget.dialog").assertDoesNotExist()
            assertTrue(app.controller.ui.value.memory.activeMemories.any { it.id == memory.id })
        }
    }

    /**
     * Text squeezed into a sliver: narrower than 32 dp and more than three times as tall as it is wide. At large
     * text a Row of badges crushed the price badge into a one-character column (iOS, 2026-12-01).
     */
    private fun DesktopComposeUiTest.squeezedText(screen: String): List<String> {
        val narrow = with(density) { 32.dp.toPx() }
        return onAllNodes(hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { node ->
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ").orEmpty()
            val (w, h) = node.size.width to node.size.height
            if (node.layoutInfo.isPlaced && text.length > 3 && w < narrow && h > 3 * w) "$screen: text \"$text\" squeezed to ${w}x$h px" else null
        }
    }

    private fun audit(width: Width, language: KiraLanguage, fontScale: Float = 1f) = shell(width, language, fontScale) {
        val problems = mutableListOf<String>()
        fun checkPhoneTitle(node: SemanticsNodeInteraction = onNodeWithTag("kira.placeholder", useUnmergedTree = true)) {
            if (width == Width.PHONE) {
                val layouts = mutableListOf<TextLayoutResult>()
                node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> read(layouts) }
                val title = layouts.single()
                assertTrue(title.lineCount == 1 && !title.hasVisualOverflow, "$language ${fontScale}x: ${title.layoutInput.text} must fit its available title width")
            }
        }
        checkPhoneTitle()
        problems += auditScreen("chat")
        if (width == Width.PHONE) {
            onNodeWithTag("shell.drawer").performClick()
            waitForIdle()
            problems += auditScreen("drawer")
            onNodeWithTag("shell.drawer.close").performClick()
            waitForIdle()
        }
        for (destination in listOf("memory", "machines", "inbox")) {
            if (width == Width.PHONE) {
                onNodeWithTag("shell.drawer").performClick()
                waitForIdle()
            }
            onNodeWithTag("nav.$destination").performClick()
            waitForIdle()
            if (destination == "memory") {
                val heading = hasText(localizedText(Res.string.memory_title, language.tag)) and hasAnyAncestor(hasTestTag("memory.list"))
                checkPhoneTitle(onNode(heading, useUnmergedTree = true))
            }
            problems += auditScreen(destination)
        }
        if (width == Width.PHONE) onNodeWithTag("shell.more").performClick().also { waitForIdle() }
        onNodeWithTag("nav.settings").performClick()
        waitForIdle()
        checkPhoneTitle()
        problems += auditScreen("settings")
        if (problems.isNotEmpty()) fail("${width.name} ${language.name} text x$fontScale: ${problems.size} problem(s)\n" + problems.joinToString("\n"))
    }

    /** Labels, target sizes and overflow for every clickable control on the current screen. */
    private fun DesktopComposeUiTest.auditScreen(screen: String): List<String> {
        val minimum = with(density) { 24.dp.toPx() }
        val rootWidth = rootWidth()
        return onAllNodes(hasClickAction()).fetchSemanticsNodes().flatMap { node ->
            if (!node.layoutInfo.isPlaced) return@flatMap emptyList()
            val where = "$screen: ${describe(node)}"
            buildList {
                if (label(node).isBlank()) add("$where has no accessible label")
                if (node.size.width < minimum || node.size.height < minimum) {
                    add("$where is ${node.size.width}x${node.size.height} px, under 24 dp")
                }
                val left = node.positionInRoot.x
                val right = left + node.size.width
                if (!insideHorizontalScroll(node) && (left < -1f || right > rootWidth + 1f)) {
                    add("$where spans x=$left..$right outside the ${rootWidth}px window")
                }
            }
        }
    }

    private fun label(node: SemanticsNode): String = buildString {
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { append(it) }
        node.config.getOrNull(SemanticsProperties.Text)?.forEach { append(it.text) }
        node.config.getOrNull(SemanticsProperties.EditableText)?.let { append(it.text) }
    }

    private fun describe(node: SemanticsNode): String {
        val tag = node.config.getOrNull(SemanticsProperties.TestTag)
        val text = label(node).take(40)
        return listOfNotNull(tag?.let { "[$it]" }, text.ifBlank { null }?.let { "\"$it\"" }, "#${node.id}").joinToString(" ")
    }

    private fun insideHorizontalScroll(node: SemanticsNode): Boolean {
        var current: SemanticsNode? = node
        while (current != null) {
            if (current.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null) return true
            current = current.parent
        }
        return false
    }

    private fun DesktopComposeUiTest.rootWidth(): Float = onNodeWithTag("kira.root").fetchSemanticsNode().size.width.toFloat()

    private fun DesktopComposeUiTest.centerX(tag: String): Float =
        onNodeWithTag(tag).fetchSemanticsNode().let { it.positionInRoot.x + it.size.width / 2f }

    private fun DesktopComposeUiTest.assertArabic(tag: String) {
        val text = label(onNodeWithTag(tag).fetchSemanticsNode())
        assertTrue(text.any { it in '؀'..'ۿ' }, "[$tag] is labelled in Arabic, was \"$text\"")
    }

    @Test
    fun settingsSubscreensReturnToSettingsOnPhone() = shell(Width.PHONE, KiraLanguage.EN) {
        onNodeWithTag("shell.more").performClick()
        waitForIdle()
        onNodeWithTag("nav.settings").performClick()
        waitForIdle()
        onNodeWithTag("settings.root").assertExists()

        // Settings -> Setup Guide -> Back returns to Settings.
        onNodeWithTag("settings.onboarding").performClick()
        waitForIdle()
        onNodeWithTag("onboarding.root").assertExists()
        onNodeWithTag("onboarding.back").performClick()
        waitForIdle()
        onNodeWithTag("settings.root").assertExists()

        // Settings -> MCP Servers -> Back returns to Settings.
        onNodeWithTag("settings.list").performScrollToNode(hasTestTag("settings.mcp"))
        waitForIdle()
        onNodeWithTag("settings.mcp").performClick()
        waitForIdle()
        onNodeWithTag("agents.tab.1").assertExists()
        onNodeWithTag("shell.back").performClick()
        waitForIdle()
        onNodeWithTag("settings.root").assertExists()

        // Settings -> Back returns to Chat.
        onNodeWithTag("shell.back").performClick()
        waitForIdle()
        onNodeWithTag("chat.root").assertExists()
    }
}
