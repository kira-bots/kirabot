package dev.kira.core.common

/**
 * Whether a message talks about the user themself, in English, Arabic (MSA and the Egyptian, Gulf, Levantine and
 * Maghrebi dialects) or Franco-Arabic. Deterministic, with no model call.
 *
 * Arabic rarely says "my" or "I" as a separate word: "my job" is "شغلي", "خدمتي" or "sho8li"; "I work" is "بشتغل",
 * "أشتغل", "كنخدم" or "bashta8al"; Maghrebi says "my" as "ديالي". The router asks this so a personal question in any
 * of these forms searches memory (memory retrieval eval, product path on the dev set: 360 of 672 personal questions,
 * nearly all Gulf, Levantine, Maghrebi and Franco ones, searched no memory at all).
 *
 * It looks only at forms and is deliberately broad; the memory search's own relevance threshold drops what does not
 * match, so a false positive costs one local search.
 */
object SelfReference {
    /** Separate first-person words. English is left to the router's own signals, which know its tool phrases. */
    private val WORDS = setOf(
        "انا", "اني", "احنا", "نحنا", "نحن", "ديالي", "ديالنا", "بتاعي", "بتاعتي", "بتوعي", "تبعي", "تبعتي", "حقي", "حقتي",
        "عندي", "عندنا", "لي", "ليا", "نفسي",
        // "my" on a short kinship word, which the length rule below skips
        "اخي", "ختي", "خيي", "امي", "ابي", "بوي", "خويا", "اخويا", "ابويا", "اختي",
        // Family words that mean "my …" with no suffix, or carry it on a short stem: a question about one is personal.
        "جدي", "جدو", "جدتي", "تيته", "ستي", "يدتي", "عمي", "عمو", "عمتي", "خالي", "خالو", "خالتي", "ماما", "بابا",
        "ana", "e7na", "ehna", "a7na", "diali", "dyali", "dialna", "beta3y", "beta3i", "beta3ty", "ta3i", "3andy", "3andi",
        "liya", "nafsy", "nafsi", "a5oya", "akhoya", "5oya", "abouya", "aboya",
        "gedo", "geddo", "geddy", "teta", "tetah", "setty", "sitti", "3amy", "3ammy", "3amo", "5aly", "5alo", "5alty", "mama", "baba",
    )

    /** Words that end like a possessive or a first-person verb but are neither. */
    private val NOT_SELF = setOf(
        "في", "علي", "الي", "اللي", "يعني", "شوي", "حالي", "ثاني", "تاني", "عادي", "كرسي", "بالي", "اي", "ايه", "شي",
        "دي", "هي", "معني", "دلوقتي", "دلوقت", "هلق", "هلا", "توا", "دابا",
        // An imperative with "to me" asks for a task, not about the user.
        "اشرحلي", "اكتبلي", "ابعتلي", "ابعثلي", "اعطيلي", "اديلي", "قولي", "قلي", "احكيلي", "اعمللي", "اقترحلي", "ارسللي",
        "هاتلي", "جيبلي", "لخصلي", "ترجملي", "اختارلي", "وريني", "خليني", "ساعدني", "علمني", "فهمني", "عرفني", "الذي", "التي", "كي", "متي", "حتي", "الي", "اليوم", "بعدين", "بكره", "بكرا", "بس", "بزاف", "برضو",
        "بردو", "بدي", "كنت", "انت", "انتي", "بنت", "بيت", "وقت", "صوت", "تحت", "ست", "سبت", "انترنت", "زيت", "ليت",
        "اسمه", "اسمها", "اسمو", "اسم", "احد", "اكتر", "اكثر", "اقل", "اول", "اخر", "امبارح", "امس", "الان", "امتي", "امتا",
        "ايمتي", "ازاي", "ازيك", "اكبر", "اصغر", "اطول", "اقصر", "احسن", "اسوا", "اسرع", "ابطا", "اعلي", "اغلي", "ارخص",
        "اقرب", "ابعد", "اجمل", "اهم", "اشهر", "افضل", "انواع", "اسباب", "اسعار", "اخبار", "افكار", "امثله", "ابريل", "اغسطس",
        "why", "any", "many", "every", "they", "only", "very", "may", "day", "today", "city", "country", "story",
        "family", "party", "money", "body", "key", "way", "say", "buy", "try", "fly", "by", "hi", "wifi", "taxi",
    )

    /** Arabic words for things Kira itself holds; "my notes" is answered by the notes tool, not by memory. */
    private val APP_OBJECTS = setOf(
        "ملاحظاتي", "ملاحظتي", "نوتي", "تذكيراتي", "تذكيري", "قايمتي", "قوايمي", "قائمتي", "مواعيدي", "موعدي",
        "اجتماعاتي", "اجتماعي", "جدولي", "تقويمي", "محادثاتي", "رسايلي", "رسائلي",
    )

    private val FRANCO_QUESTION_WORDS = setOf(
        "eh", "eih", "ehh", "emta", "imta", "amta", "fein", "fen", "feen", "meen", "min", "ezay", "izay", "ezzay", "anhy",
        "anhi", "kam", "leh", "sho", "shu", "chou", "wesh", "wsh", "chno", "chnou", "shno", "chkoun", "shkoun", "fin",
        "fouqach", "fo9ach", "kifach", "keef", "kif", "esmo", "esmaha", "esmi", "no3o", "no3ha",
    )

    fun refersToSelf(text: String): Boolean {
        val tokens = MultilingualTerms.tokens(text)
        if (tokens.any { it in WORDS }) return true
        val franco = tokens.any { it in FRANCO_QUESTION_WORDS || isFrancoWord(it) }
        // A verb's person is read from a prefix or suffix that nouns also carry ("أسباب", "بحيرة", "انترنت"), so it
        // counts only in a short message, where a bare verb is most likely the whole question ("وش أشتغل؟").
        val short = tokens.size <= SHORT_MESSAGE
        // "How do I …" ("ازاي أعمل …", "ezay a2allel …") asks for instructions, as the router treats it in English;
        // a possessive in the same question ("كيف بحب قهوتي؟") still counts.
        val verbs = tokens.none { it in HOW_WORDS }
        // "… that I love / that I watched" (اللي بحبه، لي كنبغي، elly ba7ebo): the verb after a relative pronoun is
        // read as first person whatever the message's length.
        if (verbs && tokens.zipWithNext().any { (a, b) -> a in RELATIVE && b !in NOT_SELF && relativeSelf(b) }) return true
        return tokens.any { t ->
            t !in NOT_SELF && t !in APP_OBJECTS && (arabicSelf(t, short, verbs) || (franco && francoSelf(t, short, verbs)))
        }
    }

    private const val SHORT_MESSAGE = 5
    private val RELATIVE = setOf("اللي", "الي", "لي", "يلي", "elly", "illi", "eli", "li")

    private fun relativeSelf(t: String): Boolean = if (isArabic(t)) {
        t.length >= 4 && !t.startsWith("ي") && ((t.startsWith("ب") && t[1] !in "يتن") || t.startsWith("كن") || PAST_WITH_OBJECT.any(t::endsWith))
    } else {
        t.length >= 4 && (t.startsWith("ba") || t.startsWith("kan") || t.startsWith("kn"))
    }

    /** A first-person past verb with an object: زرتها ("I visited it"), حبيته ("I loved him"). */
    private val PAST_WITH_OBJECT = listOf("تها", "ته", "تهم", "تو")

    /** Place names that start like a first-person verb (استراليا، امريكا، اوروبا). */
    private val COUNTRY_ENDINGS = listOf("يا", "كا", "با")
    private val HOW_WORDS = setOf("ازاي", "كيف", "ازاى", "كيفاش", "شلون", "ezay", "izay", "ezzay", "kif", "keef", "kifach", "shlon")

    private fun isArabic(t: String) = t.isNotEmpty() && t.all { it in '؀'..'ۿ' }

    /** Latin letters mixed with the digits Franco-Arabic uses for Arabic sounds (3, 5, 7, 8, 2, 9). */
    private fun isFrancoWord(t: String) = t.any { it.isLetter() && it < '\u0080' } && t.any { it in "235789" }

    private fun arabicSelf(t: String, short: Boolean, verbs: Boolean): Boolean {
        // A third-person verb (يساوي، بيشتغل) or a word with "your" (اخبارك) is not about the user.
        if (!isArabic(t) || t.length < 4 || t.startsWith("ال") || t.startsWith("ي") || t.endsWith("ك")) return false
        val verb = verbs && (
            (t.startsWith("كن") && t.length >= 5) || // Maghrebi first-person present (كنخدم، كنبغي، كنفيق)
                (short && t.startsWith("ب") && t[1] !in "يتنا") || // Egyptian/Levantine first person (بشتغل، بروح)
                (short && t.startsWith("ا") && COUNTRY_ENDINGS.none(t::endsWith)) || // first-person imperfect (اشتغل، اروح)
                (short && t.endsWith("ت") && t.length <= 6) || // first-person past (تربيت، درست، قريت، ربيت)
                (short && t.length in 5..7 && PAST_WITH_OBJECT.any(t::endsWith)) // with an object (زرتها، حبيته)
            )
        return verb ||
            t.endsWith("ي") || // possessive "my" (شغلي، خدمتي، اختي) and first-person object
            t.endsWith("نا") // "our" (زواجنا، جوازنا)
    }

    private fun francoSelf(t: String, short: Boolean, verbs: Boolean): Boolean {
        if (t.length < 4 || t.all { it.isDigit() } || t in FRANCO_QUESTION_WORDS) return false
        val verb = verbs && (
            (short && t.startsWith("ba") && t.length >= 5 && t[2] !in "aeiou") || // first person (bashta8al, barou7)
                (t.startsWith("kan") && t.length >= 5) || (t.startsWith("kn") && t.length >= 4) // Maghrebi (kankhdem)
            )
        return verb ||
            t.endsWith("y") || t.endsWith("i") || // possessive (milady, hewayty, sho8li, modiry, merati)
            t.endsWith("na") // "our" (gawazna)
    }
}
