package dev.kira.core.common

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArabicNormalizerTest {
    private val alphabet = "abcXYZ 09.,éاأإآٱىةهيمحد" +
        "ًَُِّْٰـۖ😀"

    private fun randomText(random: Random) = buildString {
        repeat(random.nextInt(0, 40)) { append(alphabet[random.nextInt(alphabet.length)]) }
    }

    @Test fun normalizesArabicAndCase() {
        assertEquals("محمد يكتب", ArabicNormalizer.normalizeText("مُحَمَّد يكتب"))
        assertEquals("احمد في المدرسه", ArabicNormalizer.normalizeText("أحمد في المدرسة"))
        assertEquals("café ok", ArabicNormalizer.normalizeText("Café OK"))
    }

    @Test fun isIdempotent() {
        val random = Random(306)
        repeat(1_000) {
            val once = ArabicNormalizer.normalizeText(randomText(random))
            assertEquals(once, ArabicNormalizer.normalizeText(once))
        }
    }

    /** Every normalized character maps back to the original character it came from, in order. */
    @Test fun offsetsMapBackToTheSource() {
        val random = Random(5_6)
        repeat(1_000) {
            val source = randomText(random)
            val n = ArabicNormalizer.normalize(source)
            var previous = -1
            for (i in n.text.indices) {
                val at = n.originalStart(i)
                assertTrue(at > previous, "offsets increase")
                previous = at
                assertEquals(n.text[i].toString(), ArabicNormalizer.normalizeText(source[at].toString()))
            }
            assertEquals(if (n.text.isEmpty()) 0 else source.length, n.originalEnd(n.text.length))
        }
    }

    @Test fun rangesCoverDiacriticsInsideAWord() {
        val source = "قال مُحَمَّدٌ شيئا"
        val n = ArabicNormalizer.normalize(source)
        val start = n.text.indexOf("محمد")
        val original = source.substring(n.originalStart(start), n.originalEnd(start + 4))
        assertEquals("مُحَمَّدٌ", original)
    }
}
