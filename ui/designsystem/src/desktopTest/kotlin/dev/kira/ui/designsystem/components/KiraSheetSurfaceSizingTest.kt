package dev.kira.ui.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * #150 regression: the iOS page sheet is a 360 x 600 dp presentation host, but KiraSheet's tinted
 * surface used to wrap its short form, leaving the rest of the presentation black. These tests
 * measure the surface sizing policy directly; the Material actual must keep wrapping.
 */
@OptIn(ExperimentalTestApi::class)
class KiraSheetSurfaceSizingTest {
    @Test fun shortContentFillsThePresentationSurfaceWithoutStretchingItsContent() = runComposeUiTest {
        setContent {
            KiraTheme(dark = true) {
                SheetSurfaceHost(
                    tag = "presented",
                    surfaceModifier = Modifier.kiraSheetSurfaceSizing(fillPresentationSurface = true),
                )
            }
        }

        val surface = onNodeWithTag("presented.surface").getBoundsInRoot()
        val content = onNodeWithTag("presented.content").getBoundsInRoot()

        // Before #150's fix the surface wrapped here (72 dp); it must now cover the presentation host.
        assertEquals(600f, (surface.bottom - surface.top).value, 0.5f, "the sheet surface must reach the bottom of the page-sheet host")
        assertEquals(48f, (content.bottom - content.top).value, 0.5f, "filling the surface must not stretch short content")
        assertEquals(48f, (content.right - content.left).value, 0.5f, "short content keeps its own width")
        assertEquals(12f, content.top.value, 0.5f, "short content stays at the top of the filled surface")
    }

    @Test fun materialSheetsKeepWrappingShortContent() = runComposeUiTest {
        assertFalse(sheetFillsPresentationSurface, "the Material sheet must not claim the full window")
        setContent {
            KiraTheme(dark = true) {
                // No explicit policy: use the actual KiraSheet default for this platform (Material).
                SheetSurfaceHost(tag = "wrapped", surfaceModifier = Modifier.kiraSheetSurfaceSizing())
            }
        }

        val surface = onNodeWithTag("wrapped.surface").getBoundsInRoot()
        val content = onNodeWithTag("wrapped.content").getBoundsInRoot()

        assertEquals(72f, (surface.bottom - surface.top).value, 0.5f, "a wrap-height sheet stays as tall as its padded content")
        assertEquals(48f, (content.bottom - content.top).value, 0.5f)
    }

    @Test fun composerAlignsEnglishLeftAndArabicRightNotCentered() = runComposeUiTest {
        setContent {
            KiraTheme(dark = true) {
                Column(
                    modifier = Modifier.width(380.dp).padding(12.dp).testTag("composer.proof"),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    KiraComposerBox(
                        value = TextFieldValue("hello"),
                        onValueChange = {},
                        placeholder = "Message Kira",
                        sendLabel = "Send",
                        stopLabel = "Stop",
                        voiceLabel = "Voice",
                        onOpenVoice = {},
                        streaming = false,
                        onSend = {},
                        onStop = {},
                        onAttach = {},
                        modifier = Modifier.testTag("composer.en"),
                    )
                    KiraComposerBox(
                        value = TextFieldValue("هاي"),
                        onValueChange = {},
                        placeholder = "Message Kira",
                        sendLabel = "Send",
                        stopLabel = "Stop",
                        voiceLabel = "Voice",
                        onOpenVoice = {},
                        streaming = false,
                        onSend = {},
                        onStop = {},
                        onAttach = {},
                        modifier = Modifier.testTag("composer.ar"),
                    )
                    KiraComposerBox(
                        value = TextFieldValue("تترو\nرننورنن\nتتتتتتتتتت"),
                        onValueChange = {},
                        placeholder = "Message Kira",
                        sendLabel = "Send",
                        stopLabel = "Stop",
                        voiceLabel = "Voice",
                        onOpenVoice = {},
                        streaming = false,
                        onSend = {},
                        onStop = {},
                        onAttach = {},
                        modifier = Modifier.testTag("composer.ar.multi"),
                    )
                }
            }
        }

        val proofImg = onNodeWithTag("composer.proof").captureToImage().toAwtImage()
        System.getenv("KIRA_COMPOSER_DUMP_PNG")?.takeIf { it.isNotBlank() }?.let { path ->
            File(path).apply { parentFile?.mkdirs() }.also { ImageIO.write(proofImg, "png", it) }
        }

        fun brightTextSpanInTextColumn(tag: String): Pair<Int, Int> {
            val img = onNodeWithTag(tag).captureToImage().toAwtImage()
            // Text input column sits between the left 48px attach icon and the right 48px send icon.
            val xStart = (img.width * 0.16).toInt()
            val xEnd = (img.width * 0.84).toInt()
            val yStart = (img.height * 0.20).toInt()
            val yEnd = (img.height * 0.80).toInt()
            var minX = Int.MAX_VALUE
            var maxX = Int.MIN_VALUE
            for (y in yStart until yEnd) {
                for (x in xStart until xEnd) {
                    val rgb = img.getRGB(x, y)
                    val lum = ((rgb ushr 16) and 0xFF) + ((rgb ushr 8) and 0xFF) + (rgb and 0xFF)
                    if (lum > 360) { // Bright onSurface text pixels on dark surfaceElevated background
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                    }
                }
            }
            return minX to maxX
        }

        val enImg = onNodeWithTag("composer.en").captureToImage().toAwtImage()
        val (enMin, enMax) = brightTextSpanInTextColumn("composer.en")
        val (arMin, arMax) = brightTextSpanInTextColumn("composer.ar")
        assertTrue(enMin < enImg.width * 0.26, "English 'hello' must start near the left edge, got $enMin..$enMax of ${enImg.width}")
        assertTrue(arMax > enImg.width * 0.72, "Arabic 'هاي' must start near the right edge (not middle), got $arMin..$arMax of ${enImg.width}")
    }
}

/** A 360 x 600 dp bounded host, like the iPhone page sheet in the #150 evidence. */
@Composable
private fun SheetSurfaceHost(tag: String, surfaceModifier: Modifier) {
    Box(Modifier.size(width = 360.dp, height = 600.dp).testTag("$tag.host")) {
        Surface(
            modifier = surfaceModifier
                .fillMaxWidth()
                .testTag("$tag.surface"),
            color = Kira.colors.surfaceElevated,
        ) {
            Column(Modifier.padding(12.dp)) {
                Box(Modifier.size(48.dp).testTag("$tag.content"))
            }
        }
    }
}
