package dev.kira.core.common

/**
 * Text normalization applied to both indexed text and queries for full-text search.
 *
 * SQLite FTS5's `unicode61` tokenizer folds Latin diacritics but treats Arabic harakat as separators, so
 * `مُحَمَّد` would not match `محمد` (T-R1-DATA-01 finding). Kira therefore normalizes Arabic itself:
 * - removes harakat, Quranic annotation marks and the superscript alef;
 * - removes tatweel (kashida);
 * - unifies alef forms (أ إ آ ٱ -> ا), alef maqsura (ى -> ي) and taa marbuta (ة -> ه).
 *
 * The unification is a recall-for-precision trade common in Arabic search; the original text is always
 * stored and shown unchanged.
 */
object SearchText {
    fun normalize(text: String): String {
        val out = StringBuilder(text.length)
        for (ch in text) map(ch)?.let { out.append(it) }
        return out.toString()
    }

    /** The replacement for [ch], or null when it is removed. Shared with [ArabicNormalizer]. */
    internal fun map(ch: Char): Char? = when (ch) {
        in '\u064B'..'\u065F', '\u0670', in '\u06D6'..'\u06ED', '\u0640' -> null
        '\u0622', '\u0623', '\u0625', '\u0671' -> '\u0627'
        '\u0649' -> '\u064A'
        '\u0629' -> '\u0647'
        else -> ch
    }
}
