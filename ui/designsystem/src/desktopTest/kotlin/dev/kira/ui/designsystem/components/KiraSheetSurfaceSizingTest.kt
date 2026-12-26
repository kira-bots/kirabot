package dev.kira.ui.designsystem.components

import dev.kira.ui.kit.components.sheetFillsPresentationSurface
import dev.kira.ui.kit.components.kiraSheetSurfaceSizing
import dev.kira.ui.markdown.isFirstStrongRtl
import dev.kira.ui.markdown.formatInlineMarkdown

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraTheme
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

    @Test fun workLogToolCardKeepsUntrustedPillHorizontalWithoutOverlappingDuration() = runComposeUiTest {
        setContent {
            KiraTheme(dark = true) {
                Surface(
                    color = Kira.colors.surface,
                    modifier = Modifier.width(360.dp).padding(12.dp).testTag("worklog.proof"),
                ) {
                    KiraWorkLogAccordion(
                        messageId = "m-tool-1",
                        reasoningSummary = null,
                        toolCalls = listOf(
                            WorkLogToolItem(
                                id = "tc-1",
                                tool = "mcp_01kpj95y8_t3_attachment_prepare_upload",
                                status = "succeeded",
                                durationMs = 1717L,
                                tainted = true,
                                argsPreview = """{"mimeType":"image/png","sizeBytes":248192}""",
                            ),
                            WorkLogToolItem(
                                id = "tc-2",
                                tool = "mcp_01kpj95y8_t3_thread_send_attachments",
                                status = "succeeded",
                                durationMs = 412L,
                                tainted = false,
                                argsPreview = """{"threadId":"th_99"}""",
                            ),
                        ),
                        streaming = false,
                    )
                }
            }
        }

        // Expand the accordion to inspect the rendered sleek 1-line tool rows.
        onNodeWithTag("chat.msg.m-tool-1.worklog").performClick()
        waitForIdle()

        val shieldBounds = onNodeWithContentDescription("External data", useUnmergedTree = true).getBoundsInRoot()
        val durationBounds = onNodeWithText("1.7s", useUnmergedTree = true).getBoundsInRoot()
        val rowHeight = (durationBounds.bottom - durationBounds.top).value

        assertTrue(
            rowHeight < 28f,
            "Duration text must stay compact single-line (height=$rowHeight dp)",
        )
        val overlaps = shieldBounds.left < durationBounds.right &&
            shieldBounds.right > durationBounds.left &&
            shieldBounds.top < durationBounds.bottom &&
            shieldBounds.bottom > durationBounds.top
        assertFalse(overlaps, "Shield icon ($shieldBounds) must never overlap duration ($durationBounds)")

        val proofPath = System.getenv("KIRA_PROOF_DIR")
        if (!proofPath.isNullOrBlank()) {
            val out = File(proofPath, "worklog-proof.png").apply { parentFile?.mkdirs() }
            ImageIO.write(onNodeWithTag("worklog.proof").captureToImage().toAwtImage(), "png", out)
        }
    }

    @Test fun markdownIsolatesInlineCodeAndRendersMixedArabicEnglishCleanly() = runComposeUiTest {
        assertTrue(isFirstStrongRtl("`t3_attachment_prepare_upload` يجهّز رابط الرفع"))
        assertFalse(isFirstStrongRtl("`t3_attachment_prepare_upload` prepares the upload URL"))

        val formatted = formatInlineMarkdown(
            text = "استخدم أداة `chat_attachment_upload` لرفع الصورة (POST /api/upload) ثم أرسلها (ملاحظة مهمة).",
            codeBg = Color.DarkGray,
            codeFg = Color.White,
            linkColor = Color.Cyan,
        ).text
        assertTrue("\u2066\u202Fchat_attachment_upload\u202F\u2069" in formatted, "inline code must be LTR-isolated: $formatted")
        assertTrue("\u2066(POST /api/upload)\u2069" in formatted, "LTR parenthetical in Arabic prose must be LTR-isolated: $formatted")
        assertTrue("(ملاحظة مهمة)" in formatted, "Arabic parenthetical must stay natural RTL: $formatted")
        assertFalse("\u2066(ملاحظة مهمة)\u2069" in formatted)

        val mixedReply = """
            ### خطوات رفع الصورة إلى T3 Code

            نعم، يمكنني الآن إرسال الصورة مباشرة باستخدام الخطوات التالية:

            1. أستدعي `chat_attachments_list` للحصول على بيانات الصورة (`sha256` و `sizeBytes`).
            2. أطلب رابط رفع من `t3_attachment_prepare_upload` (HTTP POST).
              - يتم التحقق من أن الخادم موثوق (`Trusted server`).
              - تُرفع البايتات الخام بدقة دون تعديل.
            3. أربط المرفق بالمحادثة عبر `t3_thread_send_attachments`.
        """.trimIndent()

        setContent {
            KiraTheme(dark = true) {
                Surface(
                    color = Kira.colors.surface,
                    modifier = Modifier.width(360.dp).padding(12.dp).testTag("markdown.proof"),
                ) {
                    KiraMessageBubble(
                        roleLabel = "Kira",
                        text = mixedReply,
                        isUser = false,
                        messageId = "m-bidi-1",
                    )
                }
            }
        }
        waitForIdle()

        val proofPath = System.getenv("KIRA_PROOF_DIR")
        if (!proofPath.isNullOrBlank()) {
            val out = File(proofPath, "markdown-bidi-proof.png").apply { parentFile?.mkdirs() }
            ImageIO.write(onNodeWithTag("markdown.proof").captureToImage().toAwtImage(), "png", out)
        }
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
