package dev.kira.ui.designsystem.components

import kotlin.test.*

class RichChatUiParserTest {
    @Test fun cacheReusesBlocksButChecksCollisionsAndStreamingState() {
        val cache = AssistantMessageCache()
        val first = cache.blocks("a", "Aa", false)
        assertSame(first, cache.blocks("a", "Aa", false))
        assertEquals("Aa".hashCode(), "BB".hashCode())
        assertNotEquals(first, cache.blocks("a", "BB", false))
        val partial = cache.blocks("b", "[[kira-ui]]", true)
        assertNotEquals(partial, cache.blocks("b", "[[kira-ui]]", false))
        // Long transcripts (>65,536 chars) must also be cached so scroll recycle never re-parses them.
        val longText = "line of long forensic output\n".repeat(3_000)
        assertTrue(longText.length > 65_536)
        val longFirst = cache.blocks("long", longText, false)
        assertSame(longFirst, cache.blocks("long", longText, false))
    }

    @Test fun hidesEveryIncompletePrefix() {
        for (name in listOf("kira-ui", "kira-bug-report")) {
            for ((start, end) in listOf("```$name\n" to "\n```", "[[$name]]" to "[[/$name]]")) {
                val text = start + """{"type":"summary","body":"secret"}""" + end
                for (length in 1 until text.length) {
                    val parts = parseRichChatUi("before" + text.take(length), true)
                    assertEquals(listOf("before"), parts.filterIsInstance<RichPart.Markdown>().map { it.text })
                    if (length >= start.length) assertEquals(RichPart.Preparing, parts.last())
                }
                assertIs<RichPart.Card>(parseRichChatUi(text, true).single())
            }
        }
    }

    @Test fun allFamiliesPreserveArabicAndSurroundingMarkdown() {
        for (type in "metrics summary key_value comparison checklist timeline tabs callout diff bars sparkline actions".split(" ")) {
            val parts = parseRichChatUi("""قبل[[kira-ui]]{"type":"$type","title":"أهلاً · Kira"}[[/kira-ui]]بعد""", false)
            assertEquals(RichPart.Markdown("قبل"), parts.first())
            val card = assertIs<RichPart.Card>(parts[1])
            assertEquals(type, card.type)
            assertEquals("أهلاً · Kira", card.data.field("title"))
            assertEquals(RichPart.Markdown("بعد"), parts.last())
        }
    }

    @Test fun invalidUnknownAndUnterminatedBlocksDoNotExposePayloads() {
        for (body in listOf("broken", "[]", """{"type":"unknown"}""", """{"type":"bug_report"}""", "[".repeat(500))) {
            assertEquals(RichPart.Unavailable, parseRichChatUi("[[kira-ui]]$body[[/kira-ui]]", false).single())
        }
        assertEquals(RichPart.Unavailable, parseRichChatUi("```kira-ui\n{", false).single())
    }

    @Test fun embeddedDelimitersAndOrdinaryCode() {
        val code = "```json\n{}\n```"
        assertEquals(RichPart.Markdown(code), parseRichChatUi(code, false).single())
        val card = parseRichChatUi("""[[kira-ui]]{"type":"tabs","body":"[[/kira-ui]]"}[[/kira-ui]]""", false)
        assertIs<RichPart.Card>(card.single())
    }

    @Test fun directoryPreviewHidesReportsAndPartialPayloads() {
        assertEquals("قبل", richChatPreview("قبل [[kira-ui]]{"))
        assertEquals("Done", richChatPreview("""[[kira-bug-report]]{"logSlice":"private"}[[/kira-bug-report]] Done"""))
        assertEquals("CPU", richChatPreview("""[[kira-ui]]{"type":"metrics","title":"CPU"}[[/kira-ui]]"""))
    }

    @Test fun rendersAdjacentBlocksAndPreservesActionPayloads() {
        val raw = """[[kira-ui]]{"type":"actions","items":[{"actionType":"prompt","payload":"اعرض النتيجة","label":"التالي"}]}[[/kira-ui]]"""
        val parts = parseRichChatUi(raw + raw, true)
        assertEquals(2, parts.size)
        for (part in parts) {
            val action = assertIs<RichPart.Card>(part).data.rows().single()
            assertEquals("prompt", action.field("actionType"))
            assertEquals("اعرض النتيجة", action.field("payload"))
        }
    }
}
