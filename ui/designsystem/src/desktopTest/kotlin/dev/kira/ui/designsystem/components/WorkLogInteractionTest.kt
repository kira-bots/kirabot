@file:Suppress("DEPRECATION")

package dev.kira.ui.designsystem.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import dev.kira.ui.kit.theme.Kira
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import dev.kira.ui.kit.theme.KiraTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class WorkLogInteractionTest {
    @Test fun longPressCopiesAndSingleTapCollapses() = runComposeUiTest {
        var copied = ""
        var collapses = 0
        val reasoning = "First line\nSecond line\nThird line\nالسطر الرابع"
        setContent {
            KiraTheme(dark = true) {
                val platform = LocalClipboardManager.current
                val clipboard = object : ClipboardManager by platform {
                    override fun setText(annotatedString: AnnotatedString) { copied = annotatedString.text }
                }
                CompositionLocalProvider(LocalClipboardManager provides clipboard) {
                    KiraWorkLogAccordion("test", reasoning, emptyList(), false, onReasoningCollapse = { collapses++ })
                }
            }
        }
        onNodeWithTag("chat.msg.test.worklog").performClick()
        val body = onNodeWithTag("chat.msg.test.reasoning")
        body.performTouchInput { longClick() }
        waitForIdle()
        assertEquals(reasoning, copied)
        assertEquals(0, collapses)
        body.performTouchInput { click() }
        body.assertDoesNotExist()
        assertEquals(1, collapses)
    }

    @Test fun renderedToolDotsUseTheSemanticPalette() = runComposeUiTest {
        val states = listOf("succeeded", "partial_failure", "failed")
        var expected = emptyList<Int>()
        setContent {
            KiraTheme(dark = true) {
                expected = listOf(Kira.colors.success, Kira.colors.warning, Kira.colors.danger).map { it.toArgb() }
                KiraWorkLogAccordion(
                    "test", null, states.map { WorkLogToolItem(it, "tool_batch", it, 0L) }, false,
                )
            }
        }
        onNodeWithTag("chat.msg.test.worklog").performClick()
        states.forEachIndexed { index, state ->
            val pixels = onNodeWithTag("chat.msg.test.tool.$state.dot", useUnmergedTree = true).captureToImage().toPixelMap()
            assertEquals(expected[index], pixels[pixels.width / 2, pixels.height / 2].toArgb(), state)
        }
    }

    @Test fun onlyExplicitSuccessIsGreen() {
        for (status in listOf("succeeded", "ok")) assertEquals(KiraPillTone.SUCCESS, workLogTone(status))
        for (status in listOf("partial_failure", "paused", "warning")) assertEquals(KiraPillTone.WARNING, workLogTone(status))
        for (status in listOf("failed", "denied", "error")) assertEquals(KiraPillTone.DANGER, workLogTone(status))
        for (status in listOf("pending", "running")) assertEquals(KiraPillTone.ACCENT, workLogTone(status))
        assertEquals(KiraPillTone.NEUTRAL, workLogTone("unknown"))
    }
}
