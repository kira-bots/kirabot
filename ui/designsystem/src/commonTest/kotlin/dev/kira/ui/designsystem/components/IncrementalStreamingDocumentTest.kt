package dev.kira.ui.designsystem.components

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class IncrementalStreamingDocumentTest {
    private val darkTheme = RenderThemeSpec(
        isDark = true,
        inlineCodeBg = Color(0x1CFFFFFF),
        inlineCodeFg = Color(0xEBFFFFFF),
        linkColor = Color(0xFF4C8DFF),
        keywordColor = Color(0xFF4C8DFF),
        stringColor = Color(0xFF34D399),
        commentColor = Color(0xFF94A3B8),
        numberColor = Color(0xFFFBBF24),
    )

    private val altDarkTheme = darkTheme.copy(keywordColor = Color(0xFFFF55AA))

    @Test fun streamingFreezesPrefixAndPreservesReferenceIdentityAcrossIntraBlockTicks() {
        val session = IncrementalStreamingSession("msg-1", darkTheme)
        val tick1 = session.update("First paragraph.\n\nSecond", darkTheme)
        assertEquals(1, tick1.frozenBlocks.items.size)
        val frozenRef = tick1.frozenBlocks
        val tail1 = assertIs<RenderedBlock.Paragraph>(tick1.activeTailBlock)
        assertEquals("msg-1:b:1", tail1.key)

        // Intra-block streaming ticks MUST keep the exact same frozenBlocks reference (===).
        val tick2 = session.update("First paragraph.\n\nSecond paragraph growing", darkTheme)
        assertSame(frozenRef, tick2.frozenBlocks)
        val tail2 = assertIs<RenderedBlock.Paragraph>(tick2.activeTailBlock)
        assertEquals("msg-1:b:1", tail2.key)

        // When a third paragraph starts, block #1 freezes with the EXACT same key.
        val tick3 = session.update("First paragraph.\n\nSecond paragraph growing.\n\nThird", darkTheme)
        assertEquals(2, tick3.frozenBlocks.items.size)
        assertEquals("msg-1:b:1", tick3.frozenBlocks.items[1].key)
        assertEquals("msg-1:b:2", tick3.activeTailBlock?.key)

        val finished = session.finish("First paragraph.\n\nSecond paragraph growing.\n\nThird.", darkTheme)
        assertEquals(false, finished.isStreaming)
        assertNull(finished.activeTailBlock)
        assertEquals(3, finished.frozenBlocks.items.size)
        assertSame(tick3.frozenBlocks.items[0], finished.frozenBlocks.items[0])
        assertSame(tick3.frozenBlocks.items[1], finished.frozenBlocks.items[1])
    }

    @Test fun incrementalFinishMatchesOneShotFinalizedAcrossMarkdownArabicTablesCodeAndRichUi() {
        val sample = buildString {
            append("## Status (R1)\n\n")
            append("مرحباً كيرة — هذا ملخص سريع مع **تنسيق** و `code`.\n\n")
            append("- First bullet\n- Second bullet\n\n")
            append("| الاسم | Status |\n| --- | --- |\n| كيرة | PASS |\n\n")
            append("```kotlin\nval answer = 42\nprintln(\"ok\")\n```\n\n")
            append("""[[kira-ui]]{"type":"metrics","title":"CPU","items":[{"label":"Load","value":"12%"}]}[[/kira-ui]]""")
            append("\n\nFinal closing paragraph.")
        }

        val expected = renderFullFinalized("eq-1", sample, darkTheme)

        // Chunk-by-chunk (7 chars per delta)
        val chunkSession = IncrementalStreamingSession("eq-1", darkTheme)
        var offset = 0
        while (offset < sample.length) {
            offset = (offset + 7).coerceAtMost(sample.length)
            chunkSession.update(sample.substring(0, offset), darkTheme)
        }
        val chunkFinished = chunkSession.finish(sample, darkTheme)
        assertEquals(expected.allBlocks(), chunkFinished.allBlocks())
        assertEquals(expected.hasSaveableScript, chunkFinished.hasSaveableScript)

        // Character-by-character streaming (exercises split markers & closing delimiters)
        val charSession = IncrementalStreamingSession("eq-1", darkTheme)
        for (len in 1..sample.length) {
            charSession.update(sample.substring(0, len), darkTheme)
        }
        val charFinished = charSession.finish(sample, darkTheme)
        assertEquals(expected.allBlocks(), charFinished.allBlocks())
    }

    @Test fun streamingNeverEvictsFinalizedConversationCaches() {
        val cache = AssistantMessageCache()

        // Populate 100 finalized messages in Tier 1.
        for (i in 0 until 100) {
            cache.finalizeAndCache("final-$i", "Finalized message #$i with `inline` and **bold**.", darkTheme)
            cache.blocks("legacy-$i", "Legacy finalized #$i", streaming = false)
        }
        assertEquals(100, cache.finalizedDocCountForTest())

        // Stream 300 ticks of a live message through Tier 2.
        val builder = StringBuilder()
        for (tick in 1..300) {
            builder.append("token$tick ")
            if (tick % 20 == 0) builder.append("\n\n")
            val snapshot = builder.toString()
            cache.updateStreamingOffMain("live-stream", snapshot, darkTheme)
            cache.blocks("live-legacy", snapshot, streaming = true)
        }

        // All 100 finalized messages MUST remain cached in Tier 1 (zero evictions!).
        assertEquals(100, cache.finalizedDocCountForTest())
        for (i in 0 until 100) {
            assertTrue(cache.hasFinalizedDocForTest("final-$i"), "final-$i was evicted by streaming!")
            assertNotNull(
                cache.getFinalizedSync("final-$i", "Finalized message #$i with `inline` and **bold**.", darkTheme),
            )
        }

        // Finalizing the live message removes its Tier-2 session and caches it in Tier 1.
        assertEquals(1, cache.activeSessionCountForTest())
        val done = cache.finalizeAndCache("live-stream", builder.toString(), darkTheme)
        assertEquals(0, cache.activeSessionCountForTest())
        assertSame(done, cache.getFinalizedSync("live-stream", builder.toString(), darkTheme))
    }

    @Test fun codeCacheKeyIncludesFullThemeColorFingerprint() {
        val cache = AssistantMessageCache()
        val code = "val x = 1"
        val first = cache.highlightedCode(code, darkTheme)
        val same = cache.highlightedCode(code, darkTheme)
        val differentPalette = cache.highlightedCode(code, altDarkTheme)
        assertSame(first, same)
        assertNotEquals(darkTheme.fingerprint, altDarkTheme.fingerprint)
        assertNotEquals(first, differentPalette)
    }

    @Test fun unmatchedQuoteInsideMalformedRichCardDoesNotSwallowFollowingProse() {
        val malformed = "Before [[kira-ui]]{\"type\":\"summary\",\"body\":\"unclosed quote\n[[/kira-ui]] After"
        val parts = parseRichChatUi(malformed, streaming = false)
        assertEquals(3, parts.size)
        assertEquals(RichPart.Markdown("Before "), parts[0])
        assertEquals(RichPart.Unavailable, parts[1])
        assertEquals(RichPart.Markdown(" After"), parts[2])
    }
}
