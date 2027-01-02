package dev.kira.core.common

/**
 * Search normalization with an offset map (T-R1-DATA-03, architecture §5.6).
 *
 * Applies the [SearchText] Arabic rules (harakat, Quranic marks and tatweel removed; alef forms, alef maqsura
 * and taa marbuta unified) and lowercases each character. Every output character comes from exactly one
 * input character, so [Normalized.originalStart] and [Normalized.originalEnd] map a match in the normalized
 * text back to the original text for snippets and highlighting.
 */
object ArabicNormalizer {
    class Normalized internal constructor(val text: String, private val origin: IntArray, private val sourceLength: Int) {
        /** Index in the original text of normalized character [index]. */
        fun originalStart(index: Int): Int = when {
            text.isEmpty() || index < 0 -> 0
            index >= origin.size -> sourceLength
            else -> origin[index]
        }

        /** Exclusive end in the original text for a normalized range ending (exclusive) at [index]. */
        fun originalEnd(index: Int): Int = when {
            index <= 0 -> 0
            index >= origin.size -> sourceLength
            else -> origin[index]
        }
    }

    fun normalize(text: String): Normalized {
        val len = text.length
        val out = StringBuilder(len)
        val origin = IntArray(len)
        var n = 0
        for (i in 0 until len) {
            val mapped = SearchText.map(text[i]) ?: continue
            out.append(mapped.lowercaseChar())
            origin[n++] = i
        }
        return Normalized(out.toString(), origin.copyOf(n), len)
    }

    /** The normalized text only (fast path avoids IntArray and StringBuilder allocations when unchanged). */
    fun normalizeText(text: String): String {
        val len = text.length
        var firstChange = -1
        for (i in 0 until len) {
            val ch = text[i]
            val mapped = SearchText.map(ch)
            if (mapped == null || mapped.lowercaseChar() != ch) {
                firstChange = i
                break
            }
        }
        if (firstChange < 0) return text
        val out = StringBuilder(len)
        if (firstChange > 0) out.append(text, 0, firstChange)
        for (i in firstChange until len) {
            val mapped = SearchText.map(text[i]) ?: continue
            out.append(mapped.lowercaseChar())
        }
        return out.toString()
    }
}
