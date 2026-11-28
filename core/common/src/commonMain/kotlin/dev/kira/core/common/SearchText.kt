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
        for (ch in text) {
            when (ch) {
                in 'ً'..'ٟ', 'ٰ', in 'ۖ'..'ۭ', 'ـ' -> Unit
                'آ', 'أ', 'إ', 'ٱ' -> out.append('ا')
                'ى' -> out.append('ي')
                'ة' -> out.append('ه')
                else -> out.append(ch)
            }
        }
        return out.toString()
    }
}
