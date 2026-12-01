package dev.kira.ui.designsystem.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import dev.kira.ui.designsystem.theme.KiraTheme
import dev.kira.ui.designsystem.theme.LocalKiraReducedMotion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * AT-UI-03 reduced motion: the live-voice orb animates continuously, and draws still when the user asked the system
 * for less motion. Before 2026-12-01 it animated regardless of the setting on iOS and desktop (Android's "Remove
 * animations" already stopped it through the animator scale).
 */
@OptIn(ExperimentalTestApi::class)
class ReducedMotionTest {
    /** Two frames of the active orb, 400 ms apart on the test clock. */
    private fun frames(reduced: Boolean): Pair<List<Int>, List<Int>> {
        lateinit var result: Pair<List<Int>, List<Int>>
        runComposeUiTest {
            mainClock.autoAdvance = false
            setContent {
                KiraTheme(dark = true) {
                    CompositionLocalProvider(LocalKiraReducedMotion provides reduced) {
                        KiraVoiceVisualizer(active = true, speaking = true, modifier = Modifier.testTag("orb"))
                    }
                }
            }
            mainClock.advanceTimeBy(100)
            val first = pixels()
            mainClock.advanceTimeBy(400)
            result = first to pixels()
        }
        return result
    }

    private fun ComposeUiTest.pixels(): List<Int> {
        val map = onNodeWithTag("orb").captureToImage().toPixelMap()
        return buildList { for (y in 0 until map.height) for (x in 0 until map.width) add(map[x, y].hashCode()) }
    }

    @Test fun theOrbMovesNormallyAndStandsStillWithReducedMotion() {
        val (moving1, moving2) = frames(reduced = false)
        assertNotEquals(moving1, moving2, "without reduced motion the orb animates (the comparison can see movement)")
        val (still1, still2) = frames(reduced = true)
        assertEquals(still1, still2, "with reduced motion the orb draws the same frame as time passes")
    }
}
