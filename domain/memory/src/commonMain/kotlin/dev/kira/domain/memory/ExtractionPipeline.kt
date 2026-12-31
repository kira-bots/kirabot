package dev.kira.domain.memory

import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.database.KiraStore
import dev.kira.core.database.db.Memory_item
import dev.kira.core.model.ChatId
import dev.kira.core.model.KiraError
import dev.kira.core.model.MessageId
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.domain.providers.BackgroundCall
import dev.kira.domain.providers.BackgroundUsageSink
import dev.kira.domain.providers.DecisionProfile
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ResolvedRoute
import dev.kira.domain.providers.ResponseSchema
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.TokenUsage
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Deterministic blocker preventing credentials/secrets from ever entering personal memory (memory plan §4, Issue #14). */
object CredentialFilter {
    private val SECRET_PATTERNS = listOf(
        Regex("""\bsk-(?:ant-|proj-|or-v1-)?[A-Za-z0-9_-]{16,}\b"""),
        Regex("""\bAIza[0-9A-Za-z_-]{20,}\b"""),
        Regex("""\bya29\.[A-Za-z0-9._-]{16,}"""),
        Regex("""(?:^|(?<=[\s:=,"']))1//[A-Za-z0-9._-]{16,}"""),
        Regex("""\bgh[pousr]_[A-Za-z0-9]{16,}\b"""),
        Regex("""\bgsk_[A-Za-z0-9]{16,}\b"""),
        Regex("""\bxai-[A-Za-z0-9_-]{16,}\b"""),
        Regex("""\bhf_[A-Za-z0-9]{16,}\b"""),
        Regex("""\bxox[abprs]-[A-Za-z0-9-]{10,}\b"""),
        Regex("""\bAKIA[0-9A-Z]{16}\b"""),
        Regex("""\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\b"""),
        Regex("""(?i)\bbearer\s+[A-Za-z0-9._-]{16,}\b"""),
        Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----"""),
        Regex("""(?i)(?:password|passphrase|secret|api[_\s-]?key|access[_\s-]?token|refresh[_\s-]?token)\s*[:=]\s*\S{6,}"""),
    )

    private val URL_REGEX = Regex("""https?://[^\s"'<>\]}]+""", RegexOption.IGNORE_CASE)
    private val RELATIVE_ROUTE_ID_REGEX = Regex("""/(?:i/chat|messages|status|statuses|conversations|posts|tweets|p|t|thread|threads|items|orders)/[0-9]+(?:-[0-9]+)*""", RegexOption.IGNORE_CASE)
    private val CARD_CANDIDATE_REGEX = Regex("""(?<![A-Za-z0-9_/.-])(?:\d[ -]?){12,18}\d(?![A-Za-z0-9_/.-])""")

    fun containsCredential(text: String): Boolean {
        if (SECRET_PATTERNS.any { it.containsMatchIn(text) }) return true
        // Strip public URLs & relative numeric route paths before checking payment-card-shaped digit
        // sequences so numeric/Snowflake/DM route IDs (e.g. x.com/i/chat/<id>, /status/<id>) are never
        // misclassified as credit cards.
        val withoutUrls = RELATIVE_ROUTE_ID_REGEX.replace(URL_REGEX.replace(text, " "), " ")
        return containsValidPaymentCard(withoutUrls)
    }

    /**
     * Strict Luhn + IIN/BIN prefix + length + real card-grouping payment-card detector so ordinary
     * numeric identifiers (Snowflake IDs, X DM `<uid1>-<uid2>` conversation IDs, timestamps) are
     * never falsely blocked.
     */
    internal fun containsValidPaymentCard(text: String): Boolean {
        for (match in CARD_CANDIDATE_REGEX.findAll(text)) {
            val raw = match.value.trim()
            if (!hasPlausibleCardGrouping(raw)) continue
            val digits = raw.filter { it.isDigit() }
            if (isValidPaymentCardDigits(digits)) return true
        }
        return false
    }

    private fun hasPlausibleCardGrouping(raw: String): Boolean {
        if ('-' !in raw && ' ' !in raw) return true
        val groups = raw.split('-', ' ').filter { it.isNotEmpty() }
        if (groups.size < 3) return false
        // Accept standard 4-digit card chunks (4-4-4-4, 4-4-4-4-3) or Amex 4-6-5 / Diners 4-6-4;
        // reject asymmetric 2-part hyphenated IDs such as X DM `123456789-987654321`.
        if (groups.all { it.length == 4 } || (groups.dropLast(1).all { it.length == 4 } && groups.last().length in 1..4)) {
            return true
        }
        return groups.size == 3 && groups[0].length == 4 && groups[1].length == 6 && groups[2].length in 4..5
    }

    internal fun isValidPaymentCardDigits(digits: String): Boolean {
        val len = digits.length
        if (len !in 13..19) return false
        val validIin = when {
            digits.startsWith("4") -> len == 13 || len == 16 || len == 19 // Visa
            len == 16 && (digits.substring(0, 2).toIntOrNull() in 51..55 || digits.substring(0, 4).toIntOrNull() in 2221..2720) -> true // Mastercard
            len == 15 && (digits.startsWith("34") || digits.startsWith("37")) -> true // Amex
            (len == 16 || len == 19) && (digits.startsWith("6011") || digits.startsWith("65") || digits.substring(0, 3).toIntOrNull() in 644..649) -> true // Discover
            len in 16..19 && digits.substring(0, 4).toIntOrNull() in 3528..3589 -> true // JCB
            (len == 14 || len == 16) && (digits.substring(0, 3).toIntOrNull() in 300..305 || digits.startsWith("36") || digits.startsWith("38")) -> true // Diners
            len in 16..19 && digits.startsWith("62") -> true // UnionPay
            len in 13..19 && (digits.startsWith("50") || digits.substring(0, 2).toIntOrNull() in 56..69) -> true // Maestro
            else -> false
        }
        if (!validIin) return false
        return passesLuhn(digits)
    }

    private fun passesLuhn(digits: String): Boolean {
        var sum = 0
        var doubleNext = false
        for (i in digits.length - 1 downTo 0) {
            var d = digits[i] - '0'
            if (d !in 0..9) return false
            if (doubleNext) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            doubleNext = !doubleNext
        }
        return sum % 10 == 0
    }
}

/**
 * Independent local sensitivity classifier (EN + AR) that can ONLY escalate sensitivity from NORMAL
 * to SENSITIVE regardless of what the extraction model self-reported (Issue #14).
 * Covers health/medical, finance, religion, politics, sexuality, minors, precise address/GPS,
 * phone numbers, emails, and national IDs/SSNs.
 */
object SensitivityClassifier {
    private val KEYWORDS = listOf(
        // Health / medical (EN + AR)
        "asthma", "diabetes", "cancer", "depression", "anxiety", "adhd", "bipolar", "therapy", "therapist",
        "medication", "prescription", "diagnosis", "diagnosed", "surgery", "hospitalized", "hospitalised", "allergy", "allergic",
        "blood pressure", "pregnant", "pregnancy", "medical", "chronic", "insomnia",
        "ربو", "سكري", "سرطان", "اكتياب", "قلق", "علاج", "دواء", "تشخيص", "مرض", "عملية جراحية", "حساسية", "ضغط الدم",
        // Finance (EN + AR)
        "salary", "income", "net worth", "bank account", "iban", "routing number", "mortgage", "debt",
        "credit card", "tax return", "loan", "payroll",
        "راتب", "دخلي", "حساب بنكي", "قرض", "ديون", "مديون", "بطاقة ايتمان", "ضرايب",
        // Religion & politics (EN + AR)
        "muslim", "christian", "jewish", "hindu", "buddhist", "atheist", "catholic", "orthodox", "mosque", "church",
        "synagogue", "democrat", "republican", "political party", "voted for", "election",
        "مسلم", "مسيحي", "يهودي", "ملحد", "مسجد", "كنيسة", "سياسة", "انتخابات", "حزب",
        // Sexuality & minors (EN + AR)
        "gay", "lesbian", "bisexual", "transgender", "queer", "sexual orientation",
        "my child", "my kid", "my son", "my daughter", "my baby", "years old",
        "طفلي", "ابني", "ابنتي", "بنتي", "ولدي",
    )

    private val PII_PATTERNS = listOf(
        // Email
        Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"""),
        // Phone numbers (international or formatted)
        Regex("""(?<!\w)\+\d{1,3}[\s.-]?\(?\d{2,4}\)?[\s.-]?\d{3,4}[\s.-]?\d{3,4}(?!\w)"""),
        Regex("""(?<!\w)\(?\d{3}\)?[\s.-]\d{3}[\s.-]\d{4}(?!\w)"""),
        // SSN / National ID (9+ digits or XXX-XX-XXXX)
        Regex("""\b\d{3}-\d{2}-\d{4}\b"""),
        Regex("""(?i)\b(?:ssn|national\s*id|passport\s*(?:no|number)?|رقم\s*قومي)\b"""),
        // Street address (e.g. "123 Main St", "42 Nile Street, Apt 5") or GPS coordinates
        Regex("""(?i)\b\d{1,5}\s+[a-z0-9.'-]+\s+(?:st|street|ave|avenue|rd|road|blvd|boulevard|ln|lane|dr|drive|apt|suite)\b"""),
        Regex("""\b-?\d{1,2}\.\d{4,}\s*,\s*-?\d{1,3}\.\d{4,}\b"""),
    )

    /**
     * Keywords match whole words, with Arabic clitics before ("ال", "و", "ب"...) and inflections after ("ي", "ها",
     * "s"...). Plain substrings over-matched: "دين" (debt) inside "مدينة" (city) and "مرض" (illness) inside "ممرض"
     * (nurse) held "I live in the city of Assiut" for confirmation as sensitive (live memory eval 47506853726). A place
     * of work ("a hospital", "بنك مصر") is not itself health or finance information, so those words are not keywords.
     */
    fun isSensitive(subject: String, predicate: String, value: String, quote: String): Boolean {
        val raw = "$subject $predicate $value $quote"
        if (PII_PATTERNS.any { it.containsMatchIn(raw) }) return true
        val words = wordsOf(raw)
        return KEYWORD_WORDS.any { kw -> containsPhrase(words, kw) }
    }

    private val KEYWORD_WORDS: List<List<String>> by lazy { KEYWORDS.map(::wordsOf).filter { it.isNotEmpty() } }
    private val CLITICS = listOf("", "ال", "و", "ف", "ب", "ل", "ك", "وال", "بال", "فال", "لل", "كال")
    private val INFLECTIONS = listOf("", "ي", "ك", "ه", "ها", "هم", "نا", "ات", "ين", "ون", "s", "es", "ed")

    private fun wordsOf(text: String): List<String> {
        val out = mutableListOf<String>()
        val token = StringBuilder()
        for (c in ArabicNormalizer.normalizeText(text)) {
            if (c.isLetterOrDigit()) token.append(c) else if (token.isNotEmpty()) { out += token.toString(); token.setLength(0) }
        }
        if (token.isNotEmpty()) out += token.toString()
        return out
    }

    private fun sameWord(word: String, keyword: String): Boolean =
        CLITICS.any { c -> word.startsWith(c) && INFLECTIONS.any { i -> word == c + keyword + i } }

    private fun containsPhrase(words: List<String>, phrase: List<String>): Boolean =
        (0..words.size - phrase.size).any { start -> phrase.indices.all { k -> sameWord(words[start + k], phrase[k]) } }
}

/**
 * Whether what the user said is settled enough to keep as a fact (R1 memory qualification, 2026-12-01). The model's
 * own confidence is not enough: it saved "I might move abroad next year, not sure yet" as an active fact. The check
 * reads the quote and the sentence of the user's message it comes from, in English and Arabic (MSA and Egyptian).
 * Conditionals ("if I ask for code, use Kotlin") and Egyptian "ممكن" ("could you") are left out: users state firm
 * instructions and requests with them.
 */
object CommitmentClassifier {
    private val HEDGES = listOf(
        "might", "maybe", "perhaps", "possibly", "probably", "not sure", "unsure", "not certain", "uncertain",
        "undecided", "thinking about", "thinking of", "considering", "i may", "we may", "hopefully", "i guess",
        "يمكن", "ربما", "احتمال", "مش متأكد", "مش متأكدة", "مش اكيد", "مش عارف", "لست متأكدا", "لست متأكدة",
        "غير متأكد", "لسه مش", "بفكر", "أفكر",
    ).map(::comparable)

    /** Words that make a preference about this moment only: "today I just want coffee" is not a lasting taste. */
    private val MOMENTARY = listOf(
        "today", "tonight", "right now", "for now", "this time", "just this once", "at the moment",
        "النهارده", "النهاردة", "اليوم", "الليلة", "دلوقتي", "المرة دي", "هذه المرة",
    ).map(::comparable)

    /**
     * Requests for the assistant to schedule or write something: the reminder or note holds them, and a memory would
     * keep "call the bank tomorrow at 9" as a lasting fact after the reminder is done (live OpenAI qualification,
     * 2026-12-05). "Remember that…" is not here: that asks for a memory.
     */
    private val ASSISTANT_REQUESTS = listOf(
        "remind me", "set a reminder", "set reminder", "add a reminder", "create a reminder", "set an alarm",
        "set a timer", "make a note", "take a note", "create a note", "write a note", "add a note",
        "ذكرني", "فكرني", "نبهني", "اعمل تذكير", "اعملي تذكير", "حط تذكير", "ضيف تذكير", "اضف تذكير", "ضع تذكير",
        "انشئ تذكير", "اعمل ملاحظه", "اكتب ملاحظه", "ضيف ملاحظه",
    ).map(::comparable)
    private val POLITE_OPENERS = listOf(
        "please", "pls", "can you", "could you", "would you", "will you", "kira", "hey kira", "and", "also",
        "لو سمحت", "من فضلك", "ممكن", "ياريت", "كيرا", "و", "كمان",
    ).map(::comparable).sortedByDescending { it.length }

    /** The user's sentence holding the quote asks the assistant for a reminder or note ("remind me…", "ذكرني…"). */
    fun isAssistantRequest(quote: String, userText: String): Boolean {
        val q = comparable(quote)
        var sentence = userText.split('.', '!', '?', '؟', '\n').map(::comparable).firstOrNull { q.isNotEmpty() && q in it }
            ?: q
        var stripped = true
        while (stripped) {
            stripped = false
            for (opener in POLITE_OPENERS) {
                if (sentence.startsWith("$opener ")) {
                    sentence = sentence.removePrefix("$opener ")
                    stripped = true
                }
            }
        }
        return ASSISTANT_REQUESTS.any { sentence == it || sentence.startsWith("$it ") }
    }

    /** The quote, or the user's sentence that holds it, hedges: "might", "not sure", "يمكن", "مش متأكد". */
    fun isUncertain(quote: String, userText: String): Boolean = HEDGES.any { has(quote, userText, it) }

    /** A preference stated for now only ("today", "النهارده"). */
    fun isMomentary(quote: String, userText: String): Boolean = MOMENTARY.any { has(quote, userText, it) }

    private fun has(quote: String, userText: String, marker: String): Boolean {
        val q = comparable(quote)
        val sentence = userText.split('.', '!', '?', '؟', '\n').map(::comparable).firstOrNull { q.isNotEmpty() && q in it }
        return listOfNotNull(q, sentence).any { " $it ".contains(" $marker ") }
    }

    /** Normalized letters and digits separated by single spaces. */
    internal fun comparable(text: String): String =
        ArabicNormalizer.normalizeText(text).lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("")
            .split(' ').filter { it.isNotEmpty() }.joinToString(" ")
}

/**
 * Normalizes subjects and predicate aliases so paraphrases ("lives in" vs "home city",
 * "drink" vs "favorite drink") resolve to one canonical predicate for contradiction detection (Issue #14).
 */
object PredicateCanonicalizer {
    private val USER_ALIASES = setOf("user", "me", "i", "myself", "the user", "انا", "المستخدم")

    private val PREDICATE_GROUPS: Map<String, String> = mapOf(
        // Location
        "lives in" to "location",
        "live in" to "location",
        "home city" to "location",
        "city" to "location",
        "location" to "location",
        "resides in" to "location",
        "based in" to "location",
        "moved to" to "location",
        "relocated to" to "location",
        // Where someone grew up is not where they live: "I grew up in Beni Suef" must not replace "I live in Cairo"
        // (live memory eval 47508190179 held hometowns as conflicts with the current city).
        "from" to "origin",
        "hometown" to "origin",
        "grew up in" to "origin",
        "born in" to "origin",
        "origin" to "origin",
        "يسكن في" to "location",
        "يعيش في" to "location",
        "المدينة" to "location",
        // Drink
        "drink" to "drink",
        "favorite drink" to "drink",
        "preferred drink" to "drink",
        "beverage" to "drink",
        "coffee" to "drink",
        "tea" to "drink",
        "مشروب" to "drink",
        "المشروب المفضل" to "drink",
        // Work
        "works at" to "employer",
        "work at" to "employer",
        "employer" to "employer",
        "company" to "employer",
        "job" to "occupation",
        // The model's own phrasings of a job (memory eval 47538406528 filed "Works at Vodafone" under "works as" and
        // replaced the pharmacist job with it, since no rule knew "works as" was an occupation).
        "works as" to "occupation",
        "work as" to "occupation",
        "works as a" to "occupation",
        "works as an" to "occupation",
        "profession" to "occupation",
        "employment" to "occupation",
        "يعمل ك" to "occupation",
        "مهنة" to "occupation",
        "المهنة" to "occupation",
        "occupation" to "occupation",
        "role" to "occupation",
        "يعمل في" to "employer",
        "وظيفة" to "occupation",
        // Name / Language / Diet
        "name" to "name",
        "called" to "name",
        "nickname" to "nickname",
        "الاسم" to "name",
        "language" to "language",
        "preferred language" to "language",
        "speaks" to "language",
        "اللغة" to "language",
        // A favourite dish is not a diet: "my favourite food is mulukhiyya" must not replace "I don't eat meat"
        // (live memory eval 47508190179).
        "diet" to "diet",
        "dietary restriction" to "diet",
        "food" to "favorite food",
        "favorite food" to "favorite food",
        "favourite food" to "favorite food",
        "طعام" to "favorite food",
    )

    fun canonicalSubject(raw: String): String {
        val norm = ArabicNormalizer.normalizeText(raw).trim()
        return if (norm in USER_ALIASES) "user" else norm.ifEmpty { "user" }
    }

    /** Words of a relation that can hold many people at once, and words that only decorate it. */
    private val RELATIONS = setOf(
        "sibling", "siblings", "brother", "brothers", "sister", "sisters", "child", "children", "kid", "kids", "son", "sons",
        "daughter", "daughters", "friend", "friends", "cousin", "cousins", "uncle", "aunt", "relative", "relatives", "pet", "pets",
        "اخ", "اخي", "اخت", "اختي", "اخوات", "اخواتي", "اخوه", "اخوتي", "ابن", "ابني", "بنت", "بنتي", "ابناء", "اولاد", "اولادي",
        "صديق", "صديقي", "صديقه", "اصدقاء", "اصحاب", "قريب", "اقارب",
    )
    private val RELATION_FILLER = setOf(
        "has", "have", "is", "are", "named", "name", "names", "younger", "older", "elder", "little", "big", "eldest", "youngest",
        "my", "the", "of", "user", "users", "a", "an", "لدي", "عندي", "اسم", "الاكبر", "الاصغر", "الكبير", "الصغير",
    )

    /** A predicate that names only such a relation ("sibling", "younger sister", "has children"). */
    fun isMultiValued(canonPredicate: String): Boolean {
        val words = ArabicNormalizer.normalizeText(canonPredicate).lowercase().split(Regex("""[\s_'’]+""")).filter { it.isNotBlank() }
        val kept = words.filter { it !in RELATION_FILLER && it != "s" }
        return kept.isNotEmpty() && kept.all { it in RELATIONS }
    }

    /** A value that is itself a workplace ("بنك مصر", "Acme Company"). */
    private val WORKPLACE_VALUE = Regex("""\b(company|bank|corp|corporation|inc|ltd|group)\b|شركه|شركة|بنك|مصرف""", RegexOption.IGNORE_CASE)

    /** A sentence that says where, not what: "Works at Aramco", "يعمل في بنك مصر"; never "works as an accountant". */
    private val WORKS_AT = Regex(
        """^\s*(the\s+)?(user\s+)?(works|is employed|is working)\s+(at|for)\b|^\s*(المستخدم\s+)?(يعمل|تعمل|بيشتغل|بتشتغل|شغال|شغالة)\s+(في|لدى|لدي|عند)\s""",
        RegexOption.IGNORE_CASE,
    )

    /** A sentence about where someone comes from or grew up, not where they live now. */
    private val ORIGIN_CUE = Regex(
        """\b(is from|comes from|grew up|was raised|raised in|born in|hometown|originally)\b|متربي|اتربي|تربي|نشا|نشأ|ولد في|مواليد|اصله|أصله|اصلي|أصلي""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The model's predicate, made precise where it lumps two attributes together (memory evals 47532482842 and
     * 47534615257): an occupation that names a workplace is the employer ("Works at Aramco" beside "works as an
     * architect"), and a location the user comes from or grew up in is their origin ("User is from بني سويف" beside
     * "lives in الزقازيق"). Each was otherwise held as a conflict with the other attribute.
     */
    fun refinedPredicate(raw: String, value: String, displayText: String?): String {
        val display = displayText.orEmpty()
        return when (canonicalPredicate(raw)) {
            "occupation" -> if (WORKPLACE_VALUE.containsMatchIn(value) || WORKS_AT.containsMatchIn(display)) "employer" else raw
            "location" -> if (ORIGIN_CUE.containsMatchIn(display)) "origin" else raw
            else -> raw
        }
    }

    fun canonicalPredicate(raw: String): String {
        val norm = ArabicNormalizer.normalizeText(raw).trim().replace('_', ' ').replace(Regex("""\s+"""), " ")
        return PREDICATE_GROUPS[norm] ?: norm
    }
}

/** Deterministic pre-filter skipping trivial chit-chat, commands, or pure external trivia before calling the Fast extractor. */
object CandidateGate {
    private val FIRST_PERSON_OR_PREF = listOf(
        "i ", "i'm", "im ", "i've", "i'll", "i will", "my ", "we ", "we're", "our ", "prefer", "always", "never",
        "remember", "keep in mind", "note that", "fyi", "call me", "live in", "lives in", "work at", "work as",
        "works as", "working on", "allergic", "vegetarian", "vegan", "birthday", "from now on", "don't ever",
        "wife", "husband", "partner", "daughter", "son", "sister", "brother", "mom", "dad", "boss", "doctor",
        "project", "deadline", "flight", "trip", "born in", "grew up", "moved to", "years old",
        "انا", "عندي", "افضل", "بفضل", "احب", "بحب", "مبحبش", "اسمي", "تذكر", "افتكر", "خلي بالك",
        "اعمل", "اسكن", "دايما", "بلاش", "مشروعي", "شغلي", "عيد ميلاد", "حساسيه", "متزوج", "متجوز",
        // First-person verbs & Franco-Arabic personal cues
        "اتحدث", "بتكلم", "اشجع", "بشجع", "بروح", "اروح", "بصحى", "اصحى", "بشتغل", "اشتغل", "شغال", "ساكن", "بسكن", "متربي",
        "نشات", "كنبغي", "كنخدم", "كنسكن", "بدرس", "ادرس", "عايش", "هسافر", "مسافر", "اتخرجت",
        "ana ", "shaghal", "saken", "b7eb", "ba7eb", "3andi", "esmi", "bafadal",
    )

    // Arabic says "my" with a suffix: "لوني" (my colour), "مراتي" (my wife), "موبايلي" (my phone). A word of four letters
    // or more ending in it counts, except common words that end the same way.
    private val NOT_POSSESSIVE = setOf("في", "علي", "الي", "اللي", "يعني", "شوي", "حالي", "ثاني", "تاني", "عادي", "كرسي", "بالي")

    private fun hasArabicPossessive(words: List<String>): Boolean =
        words.map { raw -> raw.filter { it.isLetterOrDigit() } }.any { w -> w.length >= 4 && w.endsWith("ي") && w.any { it in '\u0600'..'\u06FF' } && w !in NOT_POSSESSIVE }

    fun shouldExtract(userMessages: List<String>, chatIncognito: Boolean, memoryPaused: Boolean): Boolean {
        if (chatIncognito || memoryPaused) return false
        val combined = userMessages.joinToString(" ").trim()
        if (combined.isEmpty()) return false
        if (combined.startsWith("/")) return false
        val norm = ArabicNormalizer.normalizeText(combined)
        val padded = " $norm "
        val words = norm.split(' ').filter { it.isNotBlank() }
        // Forensic Audit P5: require a personal/preference/fact/commitment signal (or Arabic possessive)
        // instead of blindly extracting every 4+ word external question or tool request (which was 91.3% empty).
        if (FIRST_PERSON_OR_PREF.any { cue -> cue in padded || cue in norm }) return true
        if (hasArabicPossessive(words)) return true
        // Multi-sentence declarative user notes (no trailing question mark) may contain third-person bio facts.
        val isPureQuestion = (combined.endsWith("?") || combined.endsWith("؟")) && words.size < 18
        return !isPureQuestion && words.size >= 18
    }
}

enum class ExtractionOp { ADD, UPDATE, SUPERSEDE, CONFIRM, ASK, NOOP }

@Serializable
data class ExtractionCandidate(
    val op: String,
    val type: String,
    val subject: String,
    val predicate: String,
    val value: String,
    val displayText: String? = null,
    val quote: String,
    val language: String = "en",
    val sensitivity: String = "normal",
    val confidence: Double = 0.0,
    val targetMemoryId: String? = null,
    val reason: String? = null,
    /**
     * Words and short phrases someone could later use to ask about this memory, across English, Arabic dialects and
     * Franco-Arabic (option 2). Indexed with the memory; never shown as its text. The extractor writes them as one
     * list per language variety ([SEARCH_TERM_VARIETIES]) and they are read back as one flat list.
     */
    @Serializable(with = SearchTermsSerializer::class)
    val searchTerms: List<String> = emptyList(),
)

/**
 * Reads search terms written either as one flat list or as one list per language variety. A flat list of 10 to 24
 * terms left Maghrebi and Franco-Arabic with few or none (memory eval 47559728002: Maghrebi recall@5 63.3%), so the
 * schema asks for a list per variety; a provider that ignores the schema and writes a flat list still works.
 */
internal object SearchTermsSerializer : KSerializer<List<String>> {
    private val flat = ListSerializer(String.serializer())
    override val descriptor: SerialDescriptor = flat.descriptor

    override fun serialize(encoder: Encoder, value: List<String>) = flat.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): List<String> {
        val element = (decoder as? JsonDecoder)?.decodeJsonElement() ?: return flat.deserialize(decoder)
        return strings(element).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    private fun strings(element: JsonElement): List<String> = when (element) {
        is JsonArray -> element.flatMap(::strings)
        is JsonObject -> element.values.flatMap(::strings)
        is JsonPrimitive -> listOfNotNull(element.contentOrNull.takeIf { element.isString })
    }
}

@Serializable
private data class ExtractionEnvelope(
    val candidates: List<ExtractionCandidate> = emptyList(),
)

data class ExtractionPolicy(
    val autoSaveEnabled: Boolean = true,
    val askBeforeSavingAnything: Boolean = false,
    val neverSaveSensitive: Boolean = false,
    val minConfidence: Double = 0.70,
)

data class UserTurnSample(
    val messageId: String,
    val text: String,
    val tainted: Boolean = false,
)

sealed interface ExtractionOutcome {
    data class Applied(val op: ExtractionOp, val memory: MemoryItem) : ExtractionOutcome
    data class Rejected(val reason: String, val candidate: ExtractionCandidate) : ExtractionOutcome
}

/**
 * Deterministic quote verifier + independent sensitivity classifier + contradiction decider
 * (T-R1-MEM-02, AT-AMEM-01/02/03, Issue #14).
 * Enforces:
 *   - Anti-invention: `quote` (>= 8 normalized chars) must appear in a non-tainted USER message AND
 *     ground the candidate's `value` tokens (blocks `"I live"` -> `"lives in Paris"` and `"yes"` -> anything).
 *   - Confidence >= 0.70.
 *   - Credentials pattern-blocked always.
 *   - Sensitivity = max(candidate self-report, local [SensitivityClassifier]); sensitive items NEVER auto-saved active.
 *   - Contradictions match both exact and canonicalized predicate aliases (`lives in` / `home city`).
 */
class MemoryExtractionProcessor(
    private val store: KiraStore,
    private val memoryService: MemoryService,
) {
    /** Verifies [quote] occurs inside one of the untainted [userTurns] with minimum length >= 8. */
    fun verifyQuote(quote: String, userTurns: List<UserTurnSample>): UserTurnSample? {
        val cleanQuote = ArabicNormalizer.normalizeText(quote).trim()
        if (cleanQuote.length < MIN_QUOTE_CHARS) return null
        return userTurns.firstOrNull { turn ->
            !turn.tainted && cleanQuote in ArabicNormalizer.normalizeText(turn.text)
        }
    }

    /**
     * Verifies [quote] occurs inside an untainted user turn AND grounds [value] so short filler quotes
     * ("I live", "yes") cannot smuggle invented facts (Issue #14).
     */
    fun verifyQuote(quote: String, value: String, userTurns: List<UserTurnSample>): UserTurnSample? {
        val matched = verifyQuote(quote, userTurns) ?: return null
        val cleanQuote = ArabicNormalizer.normalizeText(quote).trim()
        val valueTokens = meaningfulTokens(value)
        if (valueTokens.isEmpty()) return null
        // A number must appear as a whole number: "6" is grounded by "at 6 every morning", not by "16".
        val quoteNumbers = Regex("""\d+""").findAll(cleanQuote).map { it.value }.toSet()
        val overlap = valueTokens.count { token -> if (token.all(Char::isDigit)) token in quoteNumbers else token in cleanQuote }
        // Require at least half of meaningful value tokens (rounded up) to appear inside the exact quote
        val required = (valueTokens.size + 1) / 2
        if (overlap < required) return null
        return matched
    }

    fun processCandidates(
        spaceId: SpaceId,
        userTurns: List<UserTurnSample>,
        candidates: List<ExtractionCandidate>,
        policy: ExtractionPolicy = ExtractionPolicy(),
        extractedByRoute: String? = null,
    ): List<ExtractionOutcome> {
        if (!policy.autoSaveEnabled) return emptyList()
        val isolated = memoryService.isIsolated(spaceId)
        val scope = if (isolated) MemoryScopeKind.SPACE else MemoryScopeKind.PERSONAL
        val results = mutableListOf<ExtractionOutcome>()

        for (given in candidates) {
            // A yes/no value ("is vegetarian": "true", "شجع": "نعم") says nothing a quote can ground or a search can
            // find, so the fact's own sentence is its value; it is grounded against the quote like any value (memory
            // eval 47538406528 rejected "I am vegetarian." and "أنا بشجع الإسماعيلي." for those values).
            val c = if (ArabicNormalizer.normalizeText(given.value).trim().lowercase() in YES_VALUES) {
                given.copy(value = given.displayText?.takeIf { it.isNotBlank() } ?: given.predicate)
            } else {
                given
            }
            val op = runCatching { ExtractionOp.valueOf(c.op.uppercase()) }.getOrNull()
            if (op == ExtractionOp.NOOP) continue
            if (op == null) {
                results += ExtractionOutcome.Rejected("unknown_op", c)
                continue
            }

            if (c.confidence < policy.minConfidence) {
                results += ExtractionOutcome.Rejected("low_confidence", c)
                continue
            }
            if (CredentialFilter.containsCredential(c.value) || CredentialFilter.containsCredential(c.quote)) {
                results += ExtractionOutcome.Rejected("credential_blocked", c)
                continue
            }
            val matchedTurn = verifyQuote(c.quote, c.value, userTurns)
            if (matchedTurn == null) {
                results += ExtractionOutcome.Rejected("unverified_quote", c)
                continue
            }
            val type = MemoryType.entries.firstOrNull { it.wire == c.type.lowercase() } ?: MemoryType.FACT
            val selfSensitive = c.sensitivity.equals("sensitive", ignoreCase = true)
            val localSensitive = SensitivityClassifier.isSensitive(c.subject, c.predicate, c.value, c.quote)
            val sensitivity = if (selfSensitive || localSensitive) {
                MemorySensitivity.SENSITIVE
            } else {
                MemorySensitivity.NORMAL
            }
            if (sensitivity == MemorySensitivity.SENSITIVE && policy.neverSaveSensitive) {
                results += ExtractionOutcome.Rejected("sensitive_disabled", c)
                continue
            }
            // A preference for this moment only is not a memory, and must not replace a lasting one.
            if (type == MemoryType.PREFERENCE && CommitmentClassifier.isMomentary(c.quote, matchedTurn.text)) {
                results += ExtractionOutcome.Rejected("momentary", c)
                continue
            }
            // A request for a reminder or note is held by that reminder or note, not by memory.
            if (CommitmentClassifier.isAssistantRequest(c.quote, matchedTurn.text)) {
                results += ExtractionOutcome.Rejected("assistant_request", c)
                continue
            }
            // Something the user hedged is never kept as a fact: it waits for them to confirm it.
            val uncertain = CommitmentClassifier.isUncertain(c.quote, matchedTurn.text)
            val needsConfirmation = sensitivity == MemorySensitivity.SENSITIVE || policy.askBeforeSavingAnything ||
                op == ExtractionOp.ASK || uncertain
            val canonSubject = PredicateCanonicalizer.canonicalSubject(c.subject)
            val predicate = PredicateCanonicalizer.refinedPredicate(c.predicate.trim(), c.value, c.displayText)
            val canonPred = PredicateCanonicalizer.canonicalPredicate(predicate)
            val display = c.displayText?.takeIf { it.isNotBlank() } ?: "${c.subject} ${c.predicate}: ${c.value}"

            val matching = findMatchingActive(spaceId, c.targetMemoryId, c.subject.trim(), predicate, canonSubject, canonPred)
            // Someone has many siblings, children or friends: a second one is another memory, not a change to the first
            // (memory eval 47532482842 held "my brother Khaled is a dentist" against "my younger sister is Salma"). Only
            // the same value, or an explicit SUPERSEDE of a named memory, touches an existing one.
            val existing = if (PredicateCanonicalizer.isMultiValued(canonPred) && !(op == ExtractionOp.SUPERSEDE && c.targetMemoryId != null)) {
                findSameValue(spaceId, canonSubject, canonPred, c.value)
            } else {
                matching
            } ?: findNearDuplicateActive(spaceId, type, canonSubject, display, c.value)

            // The model's own memory_save copy of the statement may already be waiting (live Android run 46803336826:
            // "allergic to penicillin" waited once from the tool; extraction would have queued it a second time).
            val waiting = if (needsConfirmation) findWaitingCopy(spaceId, canonSubject, c.value, display) else null

            val isNearDuplicate = existing != null &&
                matching == null &&
                isNearDuplicateText(existing.display_text, existing.value_text, display, c.value)

            when {
                needsConfirmation && waiting != null &&
                    (waiting.sensitivity == MemorySensitivity.SENSITIVE.wire || sensitivity == MemorySensitivity.NORMAL) -> {
                    results += ExtractionOutcome.Applied(ExtractionOp.ASK, waiting.toDomain())
                }
                isNearDuplicate && existing != null -> {
                    // Merge near-identical memories (e.g. an explicit 100% memory_save and a slightly shorter 80%
                    // auto-extracted copy) instead of stacking duplicate cards.
                    val existingNormLen = comparableMemoryText(existing.display_text).length
                    val incomingNormLen = comparableMemoryText(display).length
                    val shouldUpgrade = incomingNormLen > existingNormLen + 4 && c.confidence >= existing.confidence
                    if (shouldUpgrade) {
                        val updated = store.memories.updateValue(
                            existing.id,
                            c.value.trim(),
                            display.trim(),
                            maxOf(existing.confidence, c.confidence),
                            byActor = "auto",
                            reason = c.reason ?: "merged_near_duplicate",
                        ).toDomain()
                        retireSettledPending(spaceId, updated, earlier = existing)
                        results += ExtractionOutcome.Applied(ExtractionOp.UPDATE, updated)
                    } else {
                        store.memories.touchUsed(existing.id)
                        results += ExtractionOutcome.Applied(ExtractionOp.CONFIRM, store.memories.get(existing.id)!!.toDomain())
                    }
                }
                needsConfirmation -> {
                    val pending = store.memories.create(
                        spaceId = spaceId.value,
                        scope = scope.wire,
                        type = type.wire,
                        subject = canonSubject,
                        predicate = predicate,
                        valueText = c.value.trim(),
                        displayText = display.trim(),
                        language = c.language,
                        confidence = c.confidence,
                        sensitivity = sensitivity.wire,
                        status = MemoryStatus.PENDING_CONFIRMATION.wire,
                        origin = MemoryOrigin.AUTO.wire,
                        sourceMessageId = matchedTurn.messageId,
                        quoteText = c.quote,
                        extractedByRoute = extractedByRoute,
                        searchTerms = c.searchTerms,
                        reason = if (uncertain) "uncertain_statement" else c.reason,
                        // A different value for a fact Kira already holds replaces it once confirmed (#96).
                        replacesId = existing?.takeIf {
                            ArabicNormalizer.normalizeText(it.value_text) != ArabicNormalizer.normalizeText(c.value)
                        }?.id,
                    ).toDomain()
                    // A waiting copy that is not marked sensitive gives way to this one, so the flag is never lost.
                    waiting?.let { store.memories.retirePending(it.id, pending.id, reason = "settled_by_newer_memory") }
                    results += ExtractionOutcome.Applied(ExtractionOp.ASK, pending)
                }
                op == ExtractionOp.SUPERSEDE && existing != null -> {
                    val replaced = store.memories.supersede(
                        oldId = existing.id,
                        newValueText = c.value.trim(),
                        newDisplayText = display.trim(),
                        confidence = c.confidence,
                        sourceMessageId = matchedTurn.messageId,
                        quoteText = c.quote,
                        extractedByRoute = extractedByRoute,
                        reason = c.reason ?: "user_preference_changed",
                        byActor = "auto",
                        searchTerms = c.searchTerms.ifEmpty { null },
                    ).toDomain()
                    retireSettledPending(spaceId, replaced, earlier = existing)
                    results += ExtractionOutcome.Applied(ExtractionOp.SUPERSEDE, replaced)
                }
                op == ExtractionOp.CONFIRM && existing != null -> {
                    store.memories.touchUsed(existing.id)
                    results += ExtractionOutcome.Applied(ExtractionOp.CONFIRM, store.memories.get(existing.id)!!.toDomain())
                }
                existing != null && ArabicNormalizer.normalizeText(existing.value_text) == ArabicNormalizer.normalizeText(c.value) -> {
                    store.memories.touchUsed(existing.id)
                    results += ExtractionOutcome.Applied(ExtractionOp.CONFIRM, store.memories.get(existing.id)!!.toDomain())
                }
                existing != null -> {
                    // Contradiction on same canonical (subject, predicate): never silently create duplicate or overwrite high-confidence memory
                    if (existing.confidence >= 0.85) {
                        val pending = store.memories.create(
                            spaceId = spaceId.value,
                            scope = scope.wire,
                            type = type.wire,
                            subject = canonSubject,
                            predicate = existing.predicate,
                            valueText = c.value.trim(),
                            displayText = display.trim(),
                            language = c.language,
                            confidence = c.confidence,
                            sensitivity = sensitivity.wire,
                            status = MemoryStatus.PENDING_CONFIRMATION.wire,
                            origin = MemoryOrigin.AUTO.wire,
                            sourceMessageId = matchedTurn.messageId,
                            quoteText = c.quote,
                            extractedByRoute = extractedByRoute,
                        searchTerms = c.searchTerms,
                            reason = "conflict_with_high_confidence_memory",
                            replacesId = existing.id,
                        ).toDomain()
                        results += ExtractionOutcome.Applied(ExtractionOp.ASK, pending)
                    } else {
                        val updated = store.memories.updateValue(existing.id, c.value.trim(), display.trim(), c.confidence, byActor = "auto", reason = c.reason).toDomain()
                        retireSettledPending(spaceId, updated, earlier = existing)
                        results += ExtractionOutcome.Applied(ExtractionOp.UPDATE, updated)
                    }
                }
                else -> {
                    val created = store.memories.create(
                        spaceId = spaceId.value,
                        scope = scope.wire,
                        type = type.wire,
                        subject = canonSubject,
                        predicate = predicate,
                        valueText = c.value.trim(),
                        displayText = display.trim(),
                        language = c.language,
                        confidence = c.confidence,
                        sensitivity = sensitivity.wire,
                        status = MemoryStatus.ACTIVE.wire,
                        origin = MemoryOrigin.AUTO.wire,
                        sourceMessageId = matchedTurn.messageId,
                        quoteText = c.quote,
                        extractedByRoute = extractedByRoute,
                        searchTerms = c.searchTerms,
                        reason = c.reason,
                    ).toDomain()
                    retireSettledPending(spaceId, created, earlier = null)
                    results += ExtractionOutcome.Applied(ExtractionOp.ADD, created)
                }
            }
        }
        return results
    }

    /**
     * A new active memory settles pending ones that say the same thing (often the model's own `memory_save` copy of
     * the statement, made during the turn) or that state what it just replaced ([earlier]). Left pending, the user
     * would be asked to confirm what they already said, or what they have since corrected (memory eval, 2026-12-01:
     * "User lives in Giza" stayed pending after "Actually, I moved to Alexandria").
     */
    private fun retireSettledPending(spaceId: SpaceId, kept: MemoryItem, earlier: Memory_item?) {
        fun subjectOf(s: String) = PredicateCanonicalizer.canonicalSubject(s.lowercase())
        val subject = subjectOf(kept.subject)
        val values = setOfNotNull(
            comparableMemoryText(kept.valueText).ifEmpty { null },
            earlier?.let { comparableMemoryText(it.value_text).ifEmpty { null } },
        )
        val displays = setOfNotNull(
            comparableMemoryText(kept.displayText).ifEmpty { null },
            earlier?.let { comparableMemoryText(it.display_text).ifEmpty { null } },
        )
        store.memories.listVisible(spaceId.value, memoryService.isIsolated(spaceId), MemoryStatus.PENDING_CONFIRMATION.wire)
            .filter { it.id != kept.id && it.origin == MemoryOrigin.AUTO.wire }
            .filter { row ->
                comparableMemoryText(row.display_text) in displays ||
                    (subjectOf(row.subject) == subject && comparableMemoryText(row.value_text) in values)
            }
            .forEach { store.memories.retirePending(it.id, kept.id, reason = "settled_by_newer_memory") }
    }

    /** A pending memory of this space that already says the same thing: same subject and value, or same sentence. */
    private fun findWaitingCopy(spaceId: SpaceId, canonSubject: String, value: String, display: String): Memory_item? {
        fun subjectOf(s: String) = PredicateCanonicalizer.canonicalSubject(s.lowercase())
        val subject = subjectOf(canonSubject)
        val comparableValue = comparableMemoryText(value)
        val comparableDisplay = comparableMemoryText(display)
        return store.memories.listVisible(spaceId.value, memoryService.isIsolated(spaceId), MemoryStatus.PENDING_CONFIRMATION.wire)
            .firstOrNull { row ->
                row.origin == MemoryOrigin.AUTO.wire && (
                    (comparableDisplay.isNotEmpty() && comparableMemoryText(row.display_text) == comparableDisplay) ||
                        (comparableValue.isNotEmpty() && subjectOf(row.subject) == subject && comparableMemoryText(row.value_text) == comparableValue)
                    )
            }
    }

    /** An active memory of this Space with the same subject, relation and value, among however many it holds. */
    private fun findSameValue(spaceId: SpaceId, canonSubject: String, canonPredicate: String, value: String): Memory_item? {
        val wanted = ArabicNormalizer.normalizeText(value)
        return store.memories.listVisible(spaceId.value, memoryService.isIsolated(spaceId), MemoryStatus.ACTIVE.wire).firstOrNull { row ->
            PredicateCanonicalizer.canonicalSubject(row.subject) == canonSubject &&
                PredicateCanonicalizer.canonicalPredicate(row.predicate) == canonPredicate &&
                ArabicNormalizer.normalizeText(row.value_text) == wanted
        }
    }

    /**
     * Detects an existing active memory that says essentially the same thing as [display]/[value]
     * (for instance an explicit 100% `memory_save` and a slightly shorter 80% auto-extracted summary
     * with a different predicate slug), preventing stacked near-duplicate cards in Memory.
     */
    private fun findNearDuplicateActive(
        spaceId: SpaceId,
        type: MemoryType,
        canonSubject: String,
        display: String,
        value: String,
    ): Memory_item? {
        val visible = store.memories.listVisible(spaceId.value, memoryService.isIsolated(spaceId), MemoryStatus.ACTIVE.wire)
        val newestFirst = visible.sortedByDescending { it.confidence }
        return newestFirst.firstOrNull { row ->
            val sameSubjectOrType =
                PredicateCanonicalizer.canonicalSubject(row.subject) == canonSubject ||
                    row.type.equals(type.wire, ignoreCase = true)
            sameSubjectOrType && isNearDuplicateText(row.display_text, row.value_text, display, value)
        }
    }

    internal fun isNearDuplicateText(
        existingDisplay: String,
        existingValue: String,
        incomingDisplay: String,
        incomingValue: String,
    ): Boolean = isNearDuplicateMemoryText(existingDisplay, existingValue, incomingDisplay, incomingValue)

    private fun findMatchingActive(
        spaceId: SpaceId,
        targetMemoryId: String?,
        rawSubject: String,
        rawPredicate: String,
        canonSubject: String,
        canonPredicate: String,
    ): Memory_item? {
        // Only memories this Space can see may be updated or replaced. In an isolated Space that excludes personal
        // memories: a match found outside it, or a target id the model named, must never be changed from here (#94).
        val visible = store.memories.listVisible(spaceId.value, memoryService.isIsolated(spaceId), MemoryStatus.ACTIVE.wire)
        val newestFirst = visible.sortedByDescending { it.updated_at }
        // A memory the model names counts only for the same subject and attribute: it named the pharmacist job as the
        // target of "Works at Vodafone" and replaced it (memory eval 47538406528).
        return targetMemoryId?.let { id ->
            visible.firstOrNull {
                it.id == id && PredicateCanonicalizer.canonicalSubject(it.subject) == canonSubject &&
                    PredicateCanonicalizer.canonicalPredicate(it.predicate) == canonPredicate
            }
        }
            ?: newestFirst.firstOrNull { it.subject == rawSubject && it.predicate == rawPredicate }
            ?: newestFirst.firstOrNull { it.subject == canonSubject && it.predicate == rawPredicate }
            ?: visible.firstOrNull { row ->
                PredicateCanonicalizer.canonicalSubject(row.subject) == canonSubject &&
                    PredicateCanonicalizer.canonicalPredicate(row.predicate) == canonPredicate
            }
    }

    private fun meaningfulTokens(text: String): List<String> {
        val norm = ArabicNormalizer.normalizeText(text)
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        for (ch in norm) {
            if (ch.isLetterOrDigit()) {
                cur.append(ch)
            } else if (cur.isNotEmpty()) {
                val tok = cur.toString()
                if (meaningful(tok)) out += tok
                cur.clear()
            }
        }
        if (cur.isNotEmpty()) {
            val tok = cur.toString()
            if (meaningful(tok)) out += tok
        }
        return out
    }

    // A one-digit number is meaningful ("wakes up at 6"); a time unit the model adds to it ("6 AM") is not, since the
    // user rarely says it (live memory eval 47530387823 rejected "I wake up at 6 every morning" for value "6 AM").
    private fun meaningful(tok: String) =
        (tok.length >= 2 || tok.all(Char::isDigit)) && tok !in STOPWORDS && tok !in TIME_UNITS

    private val TIME_UNITS = setOf("am", "pm", "oclock", "صباحا", "مساء", "مساءا")

    companion object {
        const val MIN_QUOTE_CHARS: Int = 8
        private val YES_VALUES = setOf("true", "yes", "y", "نعم", "ايوه", "ايوا", "اه", "صح", "اكيد")
        private val STOPWORDS = setOf(
            "the", "and", "for", "with", "that", "this", "from", "have", "has", "was", "were", "are",
            "user", "lives", "live", "likes", "like", "prefers", "prefer", "works", "work", "uses", "use", "is", "am",
            "المستخدم",
            "في", "من", "على", "الى", "عن", "انا", "هو", "هي", "كان", "مع",
        )
    }
}

internal fun isNearDuplicateMemoryText(
    existingDisplay: String,
    existingValue: String,
    incomingDisplay: String,
    incomingValue: String,
): Boolean {
    fun normComparable(s: String): String = ArabicNormalizer.normalizeText(s)
        .filter { it.isLetterOrDigit() || it.isWhitespace() }
        .replace(Regex("""\s+"""), " ")
        .trim()
    val stop = setOf(
        "the", "and", "for", "with", "that", "this", "from", "have", "has", "was", "were", "are",
        "user", "lives", "live", "likes", "like", "prefers", "prefer", "works", "work", "uses", "use", "is", "am",
        "المستخدم", "في", "من", "على", "الى", "عن", "انا", "هو", "هي", "كان", "مع",
    )
    fun toks(s: String): Set<String> = normComparable(s)
        .split(' ')
        .filter { it.length >= 2 && it !in stop }
        .toSet()

    val aDisp = normComparable(existingDisplay)
    val bDisp = normComparable(incomingDisplay)
    if (aDisp.isNotEmpty() && bDisp.isNotEmpty()) {
        if (aDisp == bDisp) return true
        if (minOf(aDisp.length, bDisp.length) >= 24 && (aDisp in bDisp || bDisp in aDisp)) return true
    }
    val aToks = toks("$existingDisplay $existingValue")
    val bToks = toks("$incomingDisplay $incomingValue")
    val minSize = minOf(aToks.size, bToks.size)
    if (minSize < 4) return false
    val shared = aToks.count { it in bToks }
    val containment = shared.toDouble() / minSize.toDouble()
    val dice = (2.0 * shared.toDouble()) / (aToks.size + bToks.size).toDouble()
    return containment >= 0.85 || dice >= 0.80
}

/**
 * Automatic post-turn memory extractor backed by [InferencePort] on a Fast route with strict JSON schema
 * output, feeding every produced candidate through [MemoryExtractionProcessor] (T-R1-MEM-02, Issue #14).
 */
class AutomaticMemoryExtractor(
    private val inference: InferencePort,
    private val processor: MemoryExtractionProcessor,
    private val memoryService: MemoryService,
    /** Records each extraction call's token usage in the ledger, like the turn it follows. */
    private val usageSink: BackgroundUsageSink? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun extractAfterTurn(
        spaceId: SpaceId,
        route: ResolvedRoute,
        userTurns: List<UserTurnSample>,
        chatIncognito: Boolean = false,
        memoryPaused: Boolean = false,
        policy: ExtractionPolicy = ExtractionPolicy(),
        chatId: ChatId? = null,
        triggerMessageId: MessageId? = null,
    ): Outcome<List<ExtractionOutcome>> {
        val cleanTurns = userTurns.filter { !it.tainted && it.text.isNotBlank() }
        if (!CandidateGate.shouldExtract(cleanTurns.map { it.text }, chatIncognito, memoryPaused)) {
            return Outcome.Success(emptyList())
        }
        val effectiveTrigger = triggerMessageId ?: cleanTurns.lastOrNull()?.messageId?.let(::MessageId)
        // A long unread window is read in slices so one reply never needs more than its output limit.
        val applied = mutableListOf<ExtractionOutcome>()
        for (slice in cleanTurns.chunked(TURNS_PER_CALL)) {
            when (val result = extractSlice(spaceId, route, slice, policy, chatId, effectiveTrigger)) {
                is Outcome.Failure -> return result
                is Outcome.Success -> applied += result.value
            }
        }
        return Outcome.Success(applied)
    }

    private suspend fun extractSlice(
        spaceId: SpaceId,
        route: ResolvedRoute,
        cleanTurns: List<UserTurnSample>,
        policy: ExtractionPolicy,
        chatId: ChatId?,
        triggerMessageId: MessageId?,
    ): Outcome<List<ExtractionOutcome>> {
        val existing = memoryService.listActive(spaceId)
        val existingSummary = if (existing.isEmpty()) "(none)" else existing.joinToString("\n") {
            "- id=${it.id} | subject=${it.subject} | predicate=${it.predicate} | value=${it.valueText}"
        }
        val userTranscript = cleanTurns.joinToString("\n") { "[${it.messageId}] ${it.text}" }
        val systemPrompt = buildString {
            appendLine("Extract durable personal facts, preferences, commitments, projects, or instructions explicitly stated by the user.")
            appendLine("Rules:")
            appendLine("1. Every candidate MUST include an exact verbatim quote (>= 8 chars) from the USER lines below containing the extracted value; quote the user's whole sentence when it fits.")
            appendLine("2. Never invent facts, never extract credentials/secrets, and mark health/finance/religion/politics/PII as sensitivity=\"sensitive\". PII means identifiers: ID or passport numbers, phone numbers, email addresses, exact street addresses, account or card numbers. A city, country, hometown, job, employer or school is not sensitive on its own.")
            appendLine("3. Use SUPERSEDE with targetMemoryId if the user explicitly changed an existing memory below; use NOOP/empty array if nothing durable was stated.")
            appendLine("4. displayText is one short, self-contained sentence in the user's language that states the fact with its key details (who, what, where, when), e.g. \"Planning a four-day trip to Lisbon in March with their partner\".")
            // Same (subject, predicate) with a new value is treated as a contradiction and held for confirmation, so a
            // fact that only adds to an existing one must not reuse its predicate (memory eval 46876784713, eg-k01).
            appendLine("5. predicate names a single attribute. Reuse an existing memory's predicate only when the new value replaces that memory's value; a fact that adds to an existing memory without contradicting it (e.g. \"runs half marathons\" beside \"runs every morning\") gets its own, more specific predicate.")
            appendLine("6. A request for the assistant to do something now (set a reminder, write a note, answer a question) is not a memory: the reminder or note keeps it. Extract only a lasting fact the request also states.")
            appendLine("7. searchTerms: short words or phrases (no sentences, no question words) someone could later use to ask about this memory, as one list per variety: en (English), msa (Modern Standard Arabic), egyptian, gulf, levantine, maghrebi (Moroccan, Algerian, Tunisian) and franco (Franco-Arabic, Arabizi with digits). Give 2 to 4 in each list, written the way a speaker of that variety says them: the attribute and its everyday words there, which often differ by country (job: en job, work; msa وظيفة, عمل; egyptian شغل, شغلانة; gulf دوام, شغل; levantine شغل; maghrebi خدمة, الخدمة; franco sho8l, 5edma), and the value (pharmacist: صيدلي, صيدلانية, فرمسيان, saydaly, pharmacien). Write every name in Arabic script and in Latin letters (Laila, ليلى) in the lists where it fits.")
        }
        // Forensic Audit P5: place mutable Existing active memories inside the USER message rather than
        // systemPrompt so the static extraction rules stay byte-stable across turns and hit provider KV cache.
        val userPayload = if (existing.isEmpty()) {
            userTranscript
        } else {
            buildString {
                appendLine("Existing active memories:")
                appendLine(existingSummary)
                appendLine()
                appendLine("User messages to inspect:")
                append(userTranscript)
            }
        }
        val isReasoning = route.capabilities.reasoning
        val extractionOptions = when {
            route.account.dialect == Dialect.GEMINI -> buildJsonObject {
                val lower = route.route.modelId.lowercase()
                when {
                    lower.startsWith("gemini-3") || lower.startsWith("gemini-4") ->
                        put(DecisionProfile.GEMINI_THINKING_LEVEL_OPTION, DecisionProfile.GEMINI_PLANNER_THINKING_LEVEL)
                    lower.startsWith("gemini-2.5") ->
                        put("thinking_budget", 0)
                }
            }
            isReasoning -> inference.decisionProfile.reasoningOptionsFor(route.route.modelId)
            else -> buildJsonObject {}
        }
        val request = InferenceRequest(
            route = route.route,
            account = route.account,
            systemPrompt = systemPrompt,
            messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text(userPayload)))),
            responseSchema = ResponseSchema(name = "memory_extraction", schema = EXTRACTION_SCHEMA, strict = true)
                .takeIf { inference.decisionProfile.supportsStructuredOutput },
            options = extractionOptions,
            temperature = if (isReasoning) null else 0.0,
            maxOutputTokens = MAX_OUTPUT_TOKENS,
            promptCacheKey = "kira-extract-${spaceId.value}",
        )
        val raw = StringBuilder()
        var streamError: dev.kira.core.model.KiraError? = null
        var usage: TokenUsage? = null
        var stop: StopReason? = null
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        inference.stream(request).collect { event ->
            when (event) {
                is InferenceEvent.TextDelta -> raw.append(event.text)
                is InferenceEvent.Failed -> streamError = event.error
                is InferenceEvent.Usage -> usage = event.usage
                is InferenceEvent.Completed -> stop = event.stopReason
                else -> Unit
            }
        }
        val latencyMs = started.elapsedNow().inWholeMilliseconds
        usageSink?.record(
            BackgroundCall(
                purpose = EXTRACTION_PURPOSE,
                route = route,
                usage = usage,
                chatId = chatId,
                spaceId = spaceId,
                triggerMessageId = triggerMessageId,
                latencyMs = latencyMs,
            ),
        )
        streamError?.let { return Outcome.Failure(it) }
        val text = raw.toString().trim()
        val cutOff = stop == StopReason.MAX_TOKENS
        if (text.isEmpty()) {
            return if (cutOff) Outcome.Failure(KiraError.Unknown("memory extraction hit its output limit before writing")) else Outcome.Success(emptyList())
        }
        // A reply cut off at the limit still keeps every candidate written in full; an unreadable reply
        // is a failure (retried once by the caller), never a silent "nothing to remember".
        val parsed = runCatching { json.decodeFromString<ExtractionEnvelope>(text).candidates }
        val candidates = parsed.getOrNull()
            ?: completeCandidates(text).takeIf { it.isNotEmpty() }
            ?: return Outcome.Failure(KiraError.Unknown(unreadableReason(cutOff, parsed.exceptionOrNull())))
        val applied = processor.processCandidates(
            spaceId = spaceId,
            userTurns = cleanTurns,
            candidates = candidates,
            policy = policy,
            extractedByRoute = route.route.id.value,
        )
        return Outcome.Success(applied)
    }

    /** Why a reply could not be read, without any of its text: the decoder's message stops before the input it quotes. */
    private fun unreadableReason(cutOff: Boolean, error: Throwable?): String {
        val what = if (cutOff) "memory extraction was cut off at its output limit" else "memory extraction reply was not valid JSON"
        val why = error?.let { (it.message ?: it::class.simpleName).orEmpty().substringBefore("JSON input").trim().take(160) }
        return if (why.isNullOrEmpty()) what else "$what: $why"
    }

    /** The candidates written in full before [text] was cut off, read with the same lenient decoder. */
    internal fun completeCandidates(text: String): List<ExtractionCandidate> {
        val start = text.indexOf('[').takeIf { it >= 0 } ?: return emptyList()
        val found = mutableListOf<ExtractionCandidate>()
        var depth = 0
        var objectStart = -1
        var inString = false
        var escaped = false
        for (i in start + 1 until text.length) {
            val ch = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> { if (depth == 0) objectStart = i; depth++ }
                '}' -> {
                    depth--
                    if (depth == 0 && objectStart >= 0) {
                        runCatching { json.decodeFromString<ExtractionCandidate>(text.substring(objectStart, i + 1)) }
                            .getOrNull()?.let { found += it }
                        objectStart = -1
                    }
                }
                ']' -> if (depth == 0) return found
            }
        }
        return found
    }

    companion object {
        const val EXTRACTION_PURPOSE: String = "memory_extraction"

        /** User turns read per extraction call, so a long unread window cannot overrun [MAX_OUTPUT_TOKENS]. */
        const val TURNS_PER_CALL: Int = 8

        /** Room for one slice's candidates; the bench's 20-turn window once filled 768 and lost every memory. */
        const val MAX_OUTPUT_TOKENS: Int = 3_072

        /** The language varieties the extractor writes search terms for, one list each. */
        val SEARCH_TERM_VARIETIES: List<String> = listOf("en", "msa", "egyptian", "gulf", "levantine", "maghrebi", "franco")

        // OpenAI's strict mode needs every property listed as required; optional ones are nullable instead. A
        // schema strict mode rejects is sent non-strict, and the live bench then saw candidates missing required
        // fields, which failed the slice twice and skipped the chat's memories.
        private val nullableString = buildJsonObject {
            put("type", JsonArray(listOf(JsonPrimitive("string"), JsonPrimitive("null"))))
        }

        private fun enumOf(values: List<String>) = buildJsonObject {
            put("type", "string")
            put("enum", JsonArray(values.map(::JsonPrimitive)))
        }

        val EXTRACTION_SCHEMA = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put("properties", buildJsonObject {
                put("candidates", buildJsonObject {
                    put("type", "array")
                    put("items", buildJsonObject {
                        put("type", "object")
                        put("additionalProperties", false)
                        put("properties", buildJsonObject {
                            put("op", enumOf(ExtractionOp.entries.map { it.name }))
                            put("type", enumOf(MemoryType.entries.map { it.wire }))
                            put("subject", buildJsonObject { put("type", "string") })
                            put("predicate", buildJsonObject { put("type", "string") })
                            put("value", buildJsonObject { put("type", "string") })
                            put("displayText", buildJsonObject { put("type", "string") })
                            put("quote", buildJsonObject { put("type", "string") })
                            put("language", buildJsonObject { put("type", "string") })
                            put("sensitivity", enumOf(listOf("normal", "sensitive")))
                            put("confidence", buildJsonObject { put("type", "number") })
                            put("targetMemoryId", nullableString)
                            put("reason", nullableString)
                            put("searchTerms", buildJsonObject {
                                put("type", "object")
                                put("additionalProperties", false)
                                put("properties", buildJsonObject {
                                    SEARCH_TERM_VARIETIES.forEach { variety ->
                                        put(variety, buildJsonObject {
                                            put("type", "array")
                                            put("items", buildJsonObject { put("type", "string") })
                                        })
                                    }
                                })
                                put("required", JsonArray(SEARCH_TERM_VARIETIES.map(::JsonPrimitive)))
                            })
                        })
                        put(
                            "required",
                            JsonArray(
                                listOf(
                                    "op", "type", "subject", "predicate", "value", "displayText", "quote", "language",
                                    "sensitivity", "confidence", "targetMemoryId", "reason", "searchTerms",
                                ).map(::JsonPrimitive),
                            ),
                        )
                    })
                })
            })
            put("required", JsonArray(listOf(JsonPrimitive("candidates"))))
        }
    }
}
