package dev.kira.domain.orchestrator

import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.common.SelfReference
import dev.kira.core.common.SimpleLock
import dev.kira.core.model.ChatId
import dev.kira.core.model.MessageId
import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.model.RouteId
import dev.kira.domain.conversations.TurnComplexity
import dev.kira.domain.providers.BackgroundCall
import dev.kira.domain.providers.BackgroundUsageSink
import dev.kira.domain.providers.DecisionProfile
import dev.kira.domain.providers.DecisionProfiles
import dev.kira.domain.providers.DialectPortResolver
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.PlannerReasoningControl
import dev.kira.domain.providers.ResolvedRoute
import dev.kira.domain.providers.ResponseSchema
import dev.kira.domain.providers.RouteResolver
import dev.kira.domain.providers.SlowRoutePolicy
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.TokenUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** T0 deterministic pre-router outcome (architecture §6.2, zero model calls). */
sealed interface T0Decision {
    data object CancelActiveTurn : T0Decision
    data class SlashCommand(val command: String, val args: String) : T0Decision
    data class PureMath(val expression: String) : T0Decision
    /**
     * [needsPlanner]: T0's plan is likely wrong without T1. [plannerUseful]: T1 may still find context T0 misses
     * (anything but short small talk), so it is worth calling when the space has memories to find.
     * [memoryFromEntities]: the turn names someone or something the space has memories about, a signal T1 never
     * overrides. T0's other memory signal, a word such as "my", gives way to T1's decision when T1 answers.
     */
    data class ProceedToModel(
        val needsPlanner: Boolean,
        val heuristicPlan: RetrievalPlan,
        val plannerUseful: Boolean = needsPlanner,
        val memoryFromEntities: Boolean = false,
        val isSimpleChitChat: Boolean = false,
    ) : T0Decision
}

@Serializable
data class RetrievalPlan(
    val retrieveMemory: Boolean = false,
    val retrieveHistory: Boolean = false,
    val memoryQueries: List<String> = emptyList(),
    val historyQueries: List<String> = emptyList(),
    val t3Machines: List<String> = emptyList(),
    val mcpServers: List<String> = emptyList(),
    val enableWeb: Boolean = false,
    val enableCalendar: Boolean = false,
    val enableDaemon: Boolean = false,
    val enableBrowser: Boolean = false,
    val retrieveSpaceDocs: Boolean = true,
    val retrieveLifeHub: Boolean = true,
    val routingHint: String? = null,
    @kotlinx.serialization.Transient
    val spawnThread: Boolean = false,
    @kotlinx.serialization.Transient
    val suggestedThreadTitle: String? = null,
    @kotlinx.serialization.Transient
    val complexity: TurnComplexity = TurnComplexity.COMPLEX_MAIN,
)

/**
 * T0 deterministic router + heuristic retrieval gate (T-R1-ORCH-02, memory plan §5 & §8).
 * Runs in < 1 ms with zero model calls.
 */
object DeterministicRouter {
    private val STOP_WORDS = setOf("stop", "cancel", "cancel that", "nevermind", "توقف", "قف", "الغاء", "الغي")
    private val MATH_ONLY = Regex("""^\s*[-+]?[\d.]+(\s*[-+*/^%]\s*[-+]?[\d.()]+\s*)+$""")
    private val MEMORY_SIGNALS = listOf(
        "my ", "i prefer", "i like", "i told you", "remember", "remind me", "what do i", "who is my",
        "do i ", "did i ", "have i ", " am i ",
        "عندي", "افضل", "احب", "تتذكر", "قلت لك", "قلتلي", "مفضل", "فكرني", "ذكرني",
    )

    /**
     * Arabic says "my" with a suffix: the people, places and things a user most often asks about. Matched as whole
     * words, since short forms like "امي" also occur inside other words.
     */
    private val ARABIC_MY_WORDS = setOf(
        "اختي", "اخويا", "اخوي", "امي", "ابويا", "ابوي", "مراتي", "زوجتي", "جوزي", "زوجي", "ابني", "بنتي",
        "صاحبي", "صاحبتي", "مديري", "دكتوري", "عربيتي", "سيارتي", "شغلي", "بيتي", "ميلادي",
    )
    private val WORD_SPLIT = Regex("""[\s\p{Punct}؟،]+""")

    /**
     * "my" in front of something Kira itself holds (notes, calendar, reminders, T3 agents and threads, reviews) is
     * answered by that thing's tool, not by stored memories.
     */
    private val MY_APP_OBJECT = Regex(
        """\bmy (next |first |last |upcoming |coding )?(notes?|lists?|checklists?|calendar|schedule|meetings?|appointments?|events?|reminders?|agents?|approval|review|threads?|machines?|t3)\b""",
    )

    /** Asking for a reminder ("remind me to …", "فكرني بكره …") is a request, not a recall question. */
    private val REMINDER_REQUEST = Regex(
        """\b(remind me (to|in|at|on|tomorrow|tonight|every|about)\b|set (a |an )?reminder|ping me\b)|(فكرني|ذكرني).*(بكره|الساعه|بعد|يوم|النهارده|كل)|حط تذكير""",
    )
    private val REMINDER_WORDS = setOf("remind me", "فكرني", "ذكرني")

    /**
     * A calculation whose numbers or date the message itself gives ("how many days until my birthday on October 9?",
     * "my rent is 9,500 a month; what is that for a year?"): its "my" names no stored fact, so it needs no memory.
     * Matters most when T1 times out and T0's plan is used as is (routing-dev2 run 47518120930: 18 fallbacks, 8 of 44
     * turns retrieved memory with nothing needed).
     */
    private val SELF_CONTAINED_CALCULATION = Regex(
        """how many (days|weeks|months|years|hours)|how long (until|till|before)|days (until|till|left)|""" +
            """what day (of the week )?(is|was|will)|day of the week|weekday|what('s| is) (that|it|this) (for|in|per|over)|""" +
            """\btotal\b|per (year|month|week|day)|in a year|percent|%|\bsum\b|add up|""" +
            """كام يوم|فاضل كام|باقي كم|كم يوم|يوم ايه|اي يوم|المجموع|في السنه|في الشهر|بالسنه|بالشهر|نسبه|كام في الميه""",
    )
    private val DIGIT = Regex("[0-9٠-٩]")

    /** An explicit request to save something is handled by `memory_save`; the words alone do not need a search. */
    private val SAVE_REQUEST = Regex("""^(please |can you |could you )?(remember|keep in mind|save (this|that) to memory|note to memory|افتكر|احفظ في الذاكره)""")

    /**
     * Social turns: thanks, praise, greetings, goodbyes, acknowledgements and how the user feels, in English, Arabic,
     * Egyptian Arabic and Franco-Arabic. A turn made of these, with no question and no other signal, is small talk
     * however many words it has (AT-ORCH-01: one plain model call). Matched as whole words or phrases. The routing
     * development set showed the need ("thank you so much", "great, thanks a lot" were sent to T1 once T1 saw every
     * turn in a space with memories); the held-out set had the same finding.
     */
    private val SOCIAL_PHRASES = listOf(
        "thanks", "thank you", "thx", "ty", "appreciate it", "appreciated", "cheers", "great", "awesome", "perfect",
        "cool", "nice", "lovely", "amazing", "you re the best", "you are the best", "you rock", "good job", "well done",
        "love it", "hi", "hello", "hey", "good morning", "good afternoon", "good evening", "good night", "morning",
        "bye", "goodbye", "see you", "see ya", "take care", "ok", "okay", "sure", "got it", "sounds good",
        "no worries", "all good", "lol", "haha", "long day", "rough day", "tired", "exhausted",
        "good mood", "bad mood", "great mood",
        "that helped", "that helps", "helped a lot", "very helpful", "so helpful", "super helpful",
        "شكرا", "متشكر", "متشكره", "تسلم", "تسلمي", "مرسي", "ميرسي", "الف شكر", "جزاك الله خير", "مرحبا", "اهلا",
        "اهلين", "السلام عليكم", "صباح الخير", "صباح النور", "مساء الخير", "مساء النور", "تصبح على خير",
        "تصبحي على خير", "مع السلامه", "باي", "سلام", "تمام", "ماشي", "اوك", "حلو", "جميل", "رائع", "ممتاز", "برافو",
        "تعبان", "تعبانه", "مرهق", "زهقان", "يوم طويل",
        "shokran", "merci", "tamam", "7elw", "gamed", "salam", "mashy",
    ).map(::socialWords)

    private fun socialWords(text: String): String =
        ArabicNormalizer.normalizeText(text).lowercase().split(WORD_SPLIT).filter { it.isNotEmpty() }.joinToString(" ")

    /** A turn of at most five words that holds a social phrase (see [SOCIAL_PHRASES]). */
    /**
     * Greetings asked as questions ("how are you?", "you there?", "ازيك؟"). A turn that is only one of these, with an
     * optional name or greeting word, is small talk even though it is a question (routing dev set 46885828512: once
     * short questions went to T1, four of these took three planner calls each).
     */
    private val SOCIAL_QUESTIONS = listOf(
        "how are you", "how r u", "how are you doing", "how s it going", "how is it going", "what s up", "whats up",
        "sup", "you there", "are you there", "anyone there", "how have you been",
        "ازيك", "ازيكم", "عامل ايه", "عامله ايه", "اخبارك ايه", "اخبارك", "كيفك", "كيف حالك", "كيف الحال", "انت فين",
        "شو اخبارك", "شو الاخبار", "شلونك",
        "ezayak", "ezayek", "3amel eh", "3amla eh",
    ).map(::socialWords).toSet()
    private val SOCIAL_FILLERS = setOf("kira", "كيرا", "hey", "hi", "hello", "يا", "اهلا", "مرحبا", "so", "and", "today")

    private fun isSocialQuestion(norm: String): Boolean {
        val words = socialWords(norm).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > 6) return false
        val core = words.filter { it !in SOCIAL_FILLERS }.joinToString(" ")
        return core in SOCIAL_QUESTIONS
    }

    private fun isSocial(norm: String): Boolean {
        val words = socialWords(norm)
        // Six words: "thank you, that helped a lot" (routing-dev2 d2-41) is still only thanks.
        if (words.isEmpty() || words.split(' ').size > 6) return false
        return SOCIAL_PHRASES.any { " $words ".contains(" $it ") } || isSocialForm(words.split(' '))
    }

    /**
     * Social turns no phrase list can hold, recognised by their form (routing-dev3.tsv, AT-ORCH-01): greeting
     * formulas whose second word is open ("صباح القشطة", "مساء الورد", "happy weekend"; Egyptian Arabic coins new ones
     * freely), laughter however long ("ههههه", "hahaha", "lmao") and interjections. Up to five words; the caller has
     * already ruled out questions and every other signal.
     */
    private fun isSocialForm(words: List<String>): Boolean {
        if (words.isEmpty() || words.size > 5) return false
        val opener = words.firstOrNull { it !in SOCIAL_FILLERS } ?: return true
        if (opener in GREETING_OPENERS) return true
        if (words.size <= 2 && opener in GREETING_ADJECTIVES) return true
        fun light(w: String) = LAUGHTER.matches(w) || w in INTERJECTIONS
        return words.all { light(it) || it in SOCIAL_FILLERS } || (words.size <= 3 && words.any(::light))
    }

    /** First words of greeting formulas: "صباح <anything>", "مساء <anything>", "نهارك سعيد", "sabah el kheir". */
    private val GREETING_OPENERS = setOf(
        "صباح", "صباحك", "صباحكم", "مساء", "مساك", "مساءك", "مسا", "نهارك", "نهاركم", "ليلتك", "يسعد",
        "sabah", "saba7", "masa", "masa2", "nharak",
    ).map(::socialWords).toSet()

    /** "happy weekend", "good luck": two words at most, so "good deal on flights" is not one. */
    private val GREETING_ADJECTIVES = setOf("happy", "good")

    private val LAUGHTER = Regex("""^(ه{3,}|(ha){2,}h*|h{3,}|(he){2,}|l+o+l+|lmao+|lmfao|rofl|xd+|خخخ+)$""")
    private val INTERJECTIONS = setOf(
        "ugh", "wow", "omg", "yay", "oops", "phew", "meh", "yikes", "ouch", "aww", "brb", "gn", "nite", "oh", "ah",
        "واو", "اوف", "اه",
    ).map(::socialWords).toSet()

    /** A turn with no letter or digit in any script: emoji, symbols or punctuation only. */
    private fun hasNoLetters(text: String): Boolean = text.isNotBlank() && text.none { it.isLetterOrDigit() }

    /**
     * Words that ask Kira to do something or say what the user wants: a short statement with one is a request, not
     * small talk, and keeps T1 where the space has memories ("اقترح عليا أكلة للغدا" needs the user's diet).
     */
    private val REQUEST_WORDS = setOf(
        "write", "add", "remind", "set", "make", "send", "tell", "show", "find", "search", "convert", "calculate",
        "translate", "create", "book", "check", "give", "list", "read", "save", "note", "open", "play", "call", "help",
        "suggest", "recommend", "plan", "explain", "need", "want", "wanna", "please", "can", "could", "would", "let",
        "fix", "debug", "refactor", "review", "summarize", "analyze", "compare", "build", "implement", "deploy",
        "browse", "research", "audit", "test", "optimize", "design", "draft", "edit", "delete", "update",
        "اكتب", "اكتبلي", "ضيف", "ضيفلي", "فكرني", "ذكرني", "حط", "حطلي", "اعمل", "اعملي", "ابعت", "ابعتلي", "قول",
        "قولي", "قوللي", "وريني", "دور", "احسب", "ترجم", "ترجملي", "حول", "احفظ", "افتكر", "شوف", "هات",
        "اقترح", "اقترحي", "رشح", "رشحلي", "ساعدني", "اشرح", "اشرحلي", "فهمني", "جهز", "جهزلي", "نظم", "رتب",
        "صلح", "راجع", "لخص", "حلل", "قارن", "ابني", "افتح", "تصفح", "ابحث",
        "عايز", "عايزه", "عاوز", "عاوزه", "محتاج", "محتاجه", "ابغى", "ابي", "اريد", "بدي", "ممكن", "لو",
        "ekteb", "fakarny", "fakarni", "e7seb", "zawed", "3ayez", "3ayza", "3awez", "me7tag", "momken",
    ).map(::socialWords).toSet()

    /**
     * Calendar words that name the calendar itself. A bare day or time word ("ugh, Tuesdays", "sleepy today") is how
     * people talk, not a calendar request, so a short statement needs one of these to count as one.
     */
    private val CALENDAR_NOUNS = listOf(
        "calendar", "schedule", "meeting", "appointment", "event", "free", "busy", "booked",
        "تقويم", "اجتماع", "مواعيد", "موعد", "ميعاد", "فاضي", "مشغول",
    )

    /** First-person questions that a calendar answers when the turn is about the calendar ("do I have a meeting"). */
    private val SELF_QUESTION_WORDS = setOf("do i ", " am i ", "انا ")
    private val QUESTION_STARTS = listOf(
        "what", "which", "who", "whom", "whose", "when", "where", "why", "how", "do ", "does ", "did ", "is ",
        "are ", "can ", "could ", "remind me", "tell me",
        "ما ", "ماذا", "من ", "متى", "اين", "كيف", "هل ", "لماذا", "ليه", "امتى", "فين",
    )
    private val HISTORY_SIGNALS = listOf(
        "last time", "earlier", "previously", "you said", "we discussed", "as before",
        "المره الماضيه", "قبل كده", "سبق", "ناقشنا", "قلت لي",
    )
    private val T3_SIGNALS = listOf("t3", "agent", "thread", "machine", "pr ", "worktree", "الجهاز", "وكيل")
    private val MCP_SIGNALS = listOf(
        "mcp", "github", "gitlab", "linear", "jira", "slack", "notion", "postgres", "sql", "database",
        "pull request", "repo", "repository", "commit", "diff", "issue", "مستودع", "تقرير", "جيتهب",
    )
    private val CALENDAR_SIGNALS = listOf(
        "calendar", "schedule", "meeting", "appointment", "event", "today", "tomorrow", "this week", "next week",
        "am i free", "am i busy", "booked",
        "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        "تقويم", "اجتماع", "مواعيد", "موعد", "النهارده", "بكره", "الاسبوع", "فاضي", "مشغول",
        "السبت", "الاحد", "الاثنين", "الاتنين", "الثلاثاء", "التلات", "الاربعاء", "الاربع", "الخميس", "الجمعه",
    )
    private val BROWSER_WEB_SIGNALS = listOf(
        "https://", "http://", "www.",
        "browse", "browser", "open the browser", "open browser",
        "open website", "open the website", "open the site",
        "go to website", "live browser", "fill out the form", "fill the form",
        "tweet", "tweets", "retweet", "twitter", "x.com", "post a tweet", "delete tweet",
        "direct message", "dm ", "dms", "instagram", "facebook", "linkedin", "reddit", "youtube",
        "take control", "webpage", "website",
        "تصفح", "افتح موقع", "افتح الموقع", "المتصفح", "متصفح", "براوزر", "البراوزر",
        "تويت", "تويتات", "تويتين", "تغريد", "تغريدة", "تغريدات",
        "اكس", "تويتر", "اكونت", "الاكونت", "حساب", "حسابي", "الحساب",
        "بوست", "بوستات", "منشور", "منشورات", "رسايل", "رسائل", "الرسايل", "الرسائل",
        "خش على", "خش علي", "ادخل على", "ادخل علي", "افتح", "نزل تويت", "نزل اربع",
        "امسح التويت", "امسح البوست", "صفحه", "موقع", "لينك", "رابط", "اكسيس على براوزر", "اكسيس علي براوزر",
    )
    private val SOCIAL_HANDLE_REGEX = Regex("""(?<![A-Za-z0-9._%+-])@[A-Za-z0-9_]{2,30}\b""")
    private val DOMAIN_MENTION_REGEX = Regex("""\b[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.(?:com|org|net|io|dev|ai|app|co|me|eg|uk)\b""", RegexOption.IGNORE_CASE)
    private val DAEMON_SIGNALS = listOf(
        "daemon", "vps", "server", "workspace", "schedule", "cron", "routine", "background",
        "notify me", "notification", "terminal", "shell", "command", "ssh", "every day", "every hour",
        "in 1 minute", "in 2 minutes", "in 3 minutes", "in 5 minutes", "in 10 minutes",
        "ديمون", "سيرفر", "السيرفر", "ورك سبيس", "سجدجوال", "جدول", "جدوله", "جدولة",
        "روتين", "خلفية", "خلفيه", "اشعار", "إشعار", "نتوفكيشن", "نوتفيكيشن", "تنبيه",
        "ترمينال", "تيرمينال", "شغل امر", "شغل أمر", "كمان دقيقه", "كمان دقيقتين", "كمان تلت دقايق", "كمان ثلاث دقائق", "كل يوم",
    )

    /** Whether [rawMessage] is a question: a question mark, or a question word at its start (as [route] reads it). */
    fun isQuestion(rawMessage: String): Boolean {
        val trimmed = rawMessage.trim()
        val norm = ArabicNormalizer.normalizeText(trimmed)
        return '?' in trimmed || '؟' in trimmed || QUESTION_STARTS.any { norm.startsWith(it) }
    }

    fun route(
        rawMessage: String,
        knownEntities: Set<String> = emptySet(),
        chatBoundToT3: Boolean = false,
        /** T3 machine and project names: naming one brings in the T3 tools (memory plan §5). */
        knownT3Names: Set<String> = emptySet(),
    ): T0Decision {
        val trimmed = rawMessage.trim()
        val norm = ArabicNormalizer.normalizeText(trimmed)
        if (norm in STOP_WORDS) return T0Decision.CancelActiveTurn
        if (trimmed.startsWith("/")) {
            val spaceIdx = trimmed.indexOf(' ')
            val cmd = if (spaceIdx == -1) trimmed.substring(1).lowercase() else trimmed.substring(1, spaceIdx).lowercase()
            val args = if (spaceIdx == -1) "" else trimmed.substring(spaceIdx + 1).trim()
            return T0Decision.SlashCommand(cmd, args)
        }
        if (MATH_ONLY.matches(trimmed)) return T0Decision.PureMath(trimmed)

        val entityHits = knownEntities.filter { e -> e.isNotBlank() && ArabicNormalizer.normalizeText(e) in norm }
        val wantsHistory = HISTORY_SIGNALS.any { it in norm }
        val t3NameHit = knownT3Names.any { n -> n.isNotBlank() && ArabicNormalizer.normalizeText(n) in norm }
        val wantsT3 = chatBoundToT3 || t3NameHit || T3_SIGNALS.any { it in norm }
        val wantsMcp = MCP_SIGNALS.any { it in norm }
        val wantsCalendar = CALENDAR_SIGNALS.any { it in norm }
        val wantsBrowserWeb = BROWSER_WEB_SIGNALS.any { it in norm } ||
            SOCIAL_HANDLE_REGEX.containsMatchIn(trimmed) ||
            DOMAIN_MENTION_REGEX.containsMatchIn(trimmed)
        val wantsDaemon = DAEMON_SIGNALS.any { it in norm }
        // Memory words, without the ones this turn uses for something else (routing eval, AT-ORCH-02: a search
        // that finds nothing the turn needs still costs prompt tokens and can mislead the model).
        val memoryText = " " + MY_APP_OBJECT.replace(norm, " ").replace("how do i ", " ") + " "
        val calculation = DIGIT.containsMatchIn(norm) && SELF_CONTAINED_CALCULATION.containsMatchIn(norm)
        val ignored = buildSet {
            if (REMINDER_REQUEST.containsMatchIn(norm)) addAll(REMINDER_WORDS)
            if (wantsCalendar) addAll(SELF_QUESTION_WORDS)
            if (calculation) { addAll(MEMORY_SIGNALS); add("my"); add("انا ") }
        }
        val words = norm.split(WORD_SPLIT)
        val wordSignals = MEMORY_SIGNALS.filter { it in memoryText } +
            listOfNotNull("انا ".takeIf { norm.startsWith(it) }, "my".takeIf { words.any { w -> w in ARABIC_MY_WORDS } })
        val isQuestion = '?' in trimmed || '؟' in trimmed || QUESTION_STARTS.any { norm.startsWith(it) }
        // A question about the user in Arabic or Franco-Arabic says "my" and "I" with affixes no word list covers
        // ("شنو خدمتي؟", "وش أشتغل؟", "ana saken fein?"): the memory retrieval eval's product path searched no memory
        // for 360 of 672 dev questions, nearly all Gulf, Levantine, Maghrebi and Franco ones. Questions that belong
        // to a tool (calendar, past chats, T3, reminders) keep their tool.
        val asksAboutSelf = isQuestion && !wantsCalendar && !wantsHistory && !wantsT3 && !calculation &&
            !REMINDER_REQUEST.containsMatchIn(norm) && SelfReference.refersToSelf(trimmed)
        val wantsMemory = (!SAVE_REQUEST.containsMatchIn(norm) && (wordSignals.any { it !in ignored } || asksAboutSelf)) ||
            entityHits.isNotEmpty()

        val wordCount = norm.split(' ').count { it.isNotBlank() }
        // A calendar word in a social turn ("good night", "long day today") is not a calendar request.
        val isSocialTurn = !wantsMemory && !wantsHistory && !wantsT3 && !wantsMcp && !wantsBrowserWeb && !wantsDaemon &&
            ((!isQuestion && (isSocial(norm) || hasNoLetters(trimmed))) || isSocialQuestion(norm))
        // A short question is not small talk: Arabic says "my" with a suffix T0 has no list for ("ما هي وظيفتي؟",
        // "أين يعيش أخي؟" are three words), so T1 must see it (memory eval 46876784713 sent both straight to the model).
        // A short statement with no request word and no calendar noun is (routing-dev3.tsv: "such a long week" and
        // "ugh, Tuesdays" each sent T1 a turn it could only answer with "nothing to retrieve").
        val asksSomething = words.any { socialWords(it) in REQUEST_WORDS }
        val namesCalendar = CALENDAR_NOUNS.any { it in norm }
        val isShortChitChat = (
            wordCount <= 4 && !isQuestion && !asksSomething && !wantsMemory && !wantsHistory && !wantsT3 && !wantsMcp && !namesCalendar && !wantsBrowserWeb && !wantsDaemon
            ) || isSocialTurn
        val signalKinds = listOf(wantsMemory, wantsHistory, wantsT3 || wantsMcp, wantsCalendar, wantsBrowserWeb, wantsDaemon).count { it }
        val simpleShortcut = isShortChitChat && signalKinds == 0
        val plan = RetrievalPlan(
            retrieveMemory = wantsMemory,
            retrieveHistory = wantsHistory,
            memoryQueries = if (wantsMemory) listOf(trimmed) else emptyList(),
            historyQueries = if (wantsHistory) listOf(trimmed) else emptyList(),
            t3Machines = if (wantsT3) listOf("*") else emptyList(),
            mcpServers = if (wantsMcp) listOf("*") else emptyList(),
            enableWeb = wantsBrowserWeb,
            // Small talk that mentions a day ("ugh, Tuesdays") offers no calendar tool the model might call; one that
            // names the calendar ("good night, any meetings tomorrow") still does.
            enableCalendar = wantsCalendar && (namesCalendar || !isShortChitChat),
            enableDaemon = wantsDaemon,
            enableBrowser = wantsBrowserWeb,
            complexity = if (simpleShortcut) TurnComplexity.SIMPLE_FAST else TurnComplexity.COMPLEX_MAIN,
        )
        // T1 is only worth its latency where T0's plan is likely wrong (AT-ORCH-01/06): a recall question, whose raw
        // words are a poor keyword query for the stored memory ("my diet" vs "vegetarian"); a generic T3 word with
        // no machine named or bound ("agent", "thread"); or several kinds of context at once. Anything else (small
        // talk, a plain request, a statement that mentions "my", a named machine) keeps T0's plan with no model call.
        val needsPlanner = when {
            isShortChitChat || signalKinds == 0 -> false
            signalKinds >= 2 -> true
            wantsT3 && !chatBoundToT3 && !t3NameHit -> true
            (wantsMemory || wantsHistory) && isQuestion -> true
            else -> false
        }
        // T0 misses most personal turns it has no keyword for (Arabic and Egyptian Arabic recall 0/7 each on the planner
        // development set), so where the space has memories T1 also sees every turn but short small talk.
        return T0Decision.ProceedToModel(
            needsPlanner = needsPlanner,
            heuristicPlan = plan,
            plannerUseful = needsPlanner || !isShortChitChat,
            memoryFromEntities = entityHits.isNotEmpty(),
            isSimpleChitChat = simpleShortcut,
        )
    }
}

/** 3-turn topic hash cache avoiding redundant retrieval calls on follow-ups (T-R1-ORCH-02, memory plan §5). */
class TopicHashCache(private val maxTurnsValid: Int = 3) {
    private data class Entry(val topicHash: String, val plan: RetrievalPlan, var turnsRemaining: Int)

    private val lock = SimpleLock()
    private val entries = mutableMapOf<ChatId, Entry>()

    fun lookup(chatId: ChatId, normalizedText: String): RetrievalPlan? = lock.withLock {
        val hash = topicHash(normalizedText)
        val existing = entries[chatId]
        if (existing != null && existing.topicHash == hash && existing.turnsRemaining > 0) {
            existing.turnsRemaining--
            existing.plan
        } else {
            null
        }
    }

    fun put(chatId: ChatId, normalizedText: String, plan: RetrievalPlan) = lock.withLock {
        entries[chatId] = Entry(topicHash(normalizedText), plan, maxTurnsValid)
    }

    private fun topicHash(normalized: String): String =
        normalized.split(' ').filter { it.length > 3 }.sorted().distinct().take(6).joinToString("|")
}

/**
 * Computes a cache-stable 2-tier tool-scope set for a turn (T-R1-ORCH-02, Forensic Audit P1):
 * - **Tier-1 Core (always stable per Space):** `BASE`, `MEMORY`, `CALENDAR`, plus `WEB` when web is enabled
 *   in the space. Keeping `CALENDAR` permanently in Tier-1 eliminates mid-chat single-tool prefix cache busts.
 * - **Tier-2 On-Demand + Sticky:** `T3`, `MCP`, `DAEMON`, and `BROWSER` are activated only when the turn's
 *   plan (T0/DecisionTurnClassifier/T1) or an active browser session requests them, or when already activated
 *   earlier in the same thread (`stickyScopes`). Monotonic per-thread stickiness prevents Tier-1 <-> Tier-2
 *   oscillation across multi-turn tool workflows.
 */
object ToolSubsetter {
    val TIER_2_SCOPES: Set<ToolScope> = setOf(
        ToolScope.T3,
        ToolScope.MCP,
        ToolScope.DAEMON,
        ToolScope.DAEMON_ADMIN,
        ToolScope.BROWSER,
        ToolScope.DEBUG_DIAGNOSTICS,
    )

    fun scopesFor(
        plan: RetrievalPlan,
        webEnabledInSpace: Boolean,
        hasMcpServers: Boolean,
        hasT3Machines: Boolean,
        browserSupported: Boolean = false,
        activeBrowserSession: Boolean = false,
        hasDaemons: Boolean = false,
        stickyScopes: Set<ToolScope> = emptySet(),
    ): Set<ToolScope> = buildSet {
        // Tier-1 Core: stable across all turns in the space.
        add(ToolScope.BASE)
        add(ToolScope.MEMORY)
        add(ToolScope.CALENDAR)
        if (webEnabledInSpace) add(ToolScope.WEB)

        // Tier-2 On-Demand (monotonically sticky once activated in a thread).
        val needT3 = plan.t3Machines.isNotEmpty() || ToolScope.T3 in stickyScopes
        val needMcp = plan.mcpServers.isNotEmpty() || plan.t3Machines.isNotEmpty() || ToolScope.MCP in stickyScopes
        val needDaemon = plan.enableDaemon || ToolScope.DAEMON in stickyScopes || ToolScope.DAEMON_ADMIN in stickyScopes
        val needDaemonAdmin = ToolScope.DAEMON_ADMIN in stickyScopes
        val needBrowser = activeBrowserSession || plan.enableBrowser || ToolScope.BROWSER in stickyScopes

        if (hasT3Machines && needT3) add(ToolScope.T3)
        if (hasMcpServers && needMcp) add(ToolScope.MCP)
        if (hasDaemons && needDaemon) add(ToolScope.DAEMON)
        if (hasDaemons && needDaemonAdmin) add(ToolScope.DAEMON_ADMIN)
        if (browserSupported && webEnabledInSpace && needBrowser) add(ToolScope.BROWSER)
    }
}

/** Diagnostic reason emitted whenever [ContextPlanner] falls back to the heuristic plan (Issue #34). */
enum class PlannerFallbackReason {
    DISABLED,
    NO_FAST_ROUTE,
    NO_DIALECT_PORT,
    STREAM_FAILED,
    TRUNCATED_MAX_TOKENS,
    EMPTY_OUTPUT,
    INVALID_JSON,

    /** T1 did not answer within its latency budget ([ContextPlanner.DEFAULT_BUDGET_MILLIS], AT-ORCH-06). */
    TIMEOUT,

    /**
     * T1 was not called: its route missed the budget on [ContextPlanner.SLOW_ROUTE_TIMEOUTS] of its last
     * [ContextPlanner.SLOW_ROUTE_WINDOW] calls, so the
     * next [ContextPlanner.SLOW_ROUTE_SKIPS] eligible turns keep T0's plan without waiting, then T1 is tried again.
     */
    SLOW_ROUTE,
}

data class PlannerFallbackEvent(
    val chatId: ChatId,
    val routeId: RouteId?,
    val modelId: String?,
    val reason: PlannerFallbackReason,
    val detail: String? = null,
)

/**
 * T1 Context Planner: calls the Fast route with a strict JSON schema (no tools) to decide
 * what retrieval should run.
 * - Bounded by [budgetMillis] (600 ms, AT-ORCH-06). On timeout, failure or bad output the turn uses T0's heuristic
 *   plan. A plan T1 does return is merged with T0's: T1 can add memory queries, the T3 tools or the calendar, but
 *   never drops what T0's deterministic signals asked for, with one exception. T0 asks for memory whenever a turn
 *   says "my" (or an Arabic "my" word), which is right without T1 but made 27% of turns search memory for nothing
 *   (routing-dev2 run 46876105863: "remind me to renew my passport", "what's on my calendar"). When the caller
 *   says that was T0's only memory signal (no named entity), T1's answer decides memory. Neither
 *   path grants anything: tool approvals, space isolation and memory visibility are enforced where tools run and
 *   memories are read, not here.
 * - On reasoning Fast routes (`gpt-5*`, `o1*`, `o3*`, `o4*`, etc.), uses minimal/low reasoning effort,
 *   skips reasoning summaries, and raises `maxOutputTokens` to 1,024 so internal reasoning does not
 *   exhaust the cap before JSON output (Issue #34).
 * - Records every fallback with a typed [PlannerFallbackReason] for diagnostics and usage visibility.
 */
class ContextPlanner(
    private val routeSelector: RouteResolver,
    private val dialects: DialectPortResolver,
    private val topicCache: TopicHashCache = TopicHashCache(),
    private val onFallback: ((PlannerFallbackEvent) -> Unit)? = null,
    /** Records each planner call's token usage, so planning is counted like the turn it serves. */
    private val usageSink: BackgroundUsageSink? = null,
    /** Overrides the provider profile's latency budget when non-null. Null uses `port.decisionProfile.budgetMillis`. */
    private val budgetMillis: Long? = null,
    /** Identical planner calls sent at once; the first valid plan wins. Null uses `port.decisionProfile.hedgeFor(modelId)`. */
    private val hedge: Int? = null,
) : dev.kira.domain.conversations.MemoryQueryRewriter {
    init {
        require(budgetMillis == null || budgetMillis > 0) { "budgetMillis must be positive" }
        require(hedge == null || hedge >= 1) { "hedge must be at least 1" }
    }

    /**
     * Hard cases only (Arabic memory option 2): the conversation engine asks this when a turn needs memory and its
     * first search found none. One call on the planner's route and model turns the question into keyword queries in
     * English and Modern Standard Arabic, the languages memories are indexed in. It sees only the user's text, never a
     * memory, gets no tools, and is not subject to T1's 600 ms budget or slow-route pause: the engine bounds it.
     */
    override suspend fun rewrite(chatId: ChatId, userText: String): List<String> =
        rewriteForTurn(chatId, userText, null)

    override suspend fun rewriteForTurn(chatId: ChatId, userText: String, triggerMessageId: MessageId?): List<String> {
        // Forensic Audit P3: prefer Gemini 3.5 Flash-Lite (thinking_level=minimal, ~350-500ms) over slow
        // OpenCode hy4-flash (~2.2s) for memory-miss query rewrites whenever a Gemini account is configured.
        val preferredGemini = (routeSelector.selectChain(ModelRole.FAST) + routeSelector.selectChain(ModelRole.MAIN))
            .firstOrNull { it.account.dialect == dev.kira.domain.providers.Dialect.GEMINI }
            ?.let { routeSelector.withModel(it, "gemini-3.5-flash-lite") }
        val fastRoute = preferredGemini
            ?: when (val res = routeSelector.select(ModelRole.FAST)) {
                is Outcome.Success -> res.value
                is Outcome.Failure -> return emptyList()
            }
        val port = (dialects.requirePort(fastRoute.account.dialect) as? Outcome.Success)?.value ?: return emptyList()
        val profile = port.decisionProfile
        val resolved = if (preferredGemini != null) fastRoute else plannerRoute(fastRoute, profile)
        val req = buildRequest(
            route = resolved.route,
            account = resolved.account,
            userMessage = userText,
            capabilitiesReasoning = resolved.capabilities.reasoning || resolved.route.modelId.contains("flash-lite", ignoreCase = true),
            systemPrompt = REWRITE_SYSTEM_PROMPT,
            responseSchema = ResponseSchema(name = "memory_queries", schema = REWRITE_SCHEMA, strict = true),
            profile = profile,
        )
        val attempt = attempt(port, req, resolved, chatId, REWRITE_PURPOSE, triggerMessageId)
        if (attempt.failure != null || attempt.text.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<RewrittenQueries>(attempt.text.trim()).queries }.getOrDefault(emptyList())
    }

    @kotlinx.serialization.Serializable
    private class RewrittenQueries(val queries: List<String> = emptyList())

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Per Fast route: whether each of its last [SLOW_ROUTE_WINDOW] calls missed the budget, and turns left to skip T1
     * (see [PlannerFallbackReason.SLOW_ROUTE]).
     */
    private class RouteSpeed(val recentMisses: ArrayDeque<Boolean> = ArrayDeque(), var skipsLeft: Int = 0)

    private val speeds = mutableMapOf<String, RouteSpeed>()

    /** (account id, model) pairs whose substituted planner model the provider refused; guarded by [speedLock]. */
    private val refusedPlannerModels = mutableSetOf<Pair<String, String>>()
    private val speedLock = Mutex()

    private val fallbackLock = SimpleLock()
    private var lastFallbackValue: PlannerFallbackEvent? = null

    /** Most recent fallback recorded by [plan], or null if the last call succeeded or hit cache. */
    val lastFallback: PlannerFallbackEvent?
        get() = fallbackLock.withLock { lastFallbackValue }

    private fun clearLastFallback() {
        fallbackLock.withLock { lastFallbackValue = null }
    }

    private fun recordFallback(
        chatId: ChatId,
        routeId: RouteId?,
        modelId: String?,
        reason: PlannerFallbackReason,
        detail: String? = null,
    ): RetrievalPlan? {
        val event = PlannerFallbackEvent(chatId, routeId, modelId, reason, detail)
        fallbackLock.withLock { lastFallbackValue = event }
        onFallback?.invoke(event)
        return null
    }

    suspend fun plan(
        chatId: ChatId,
        userMessage: String,
        fallback: RetrievalPlan,
        plannerEnabled: Boolean = true,
        /** False when [fallback]'s memory search rests only on a word such as "my": then T1's answer decides it. */
        fallbackMemoryBinding: Boolean = true,
        triggerMessageId: MessageId? = null,
    ): RetrievalPlan {
        // T0's memory signal binds unless the caller says it rests only on a word such as "my"; then T1 decides, and
        // when T1 does search, T0's raw-text query still joins T1's keywords.
        fun merge(planned: RetrievalPlan): RetrievalPlan = mergeWithHeuristic(
            planned,
            if (fallbackMemoryBinding || planned.retrieveMemory) fallback
            else fallback.copy(retrieveMemory = false, memoryQueries = emptyList()),
        )
        if (!plannerEnabled) {
            recordFallback(chatId, null, null, PlannerFallbackReason.DISABLED)
            return fallback
        }
        val norm = ArabicNormalizer.normalizeText(userMessage)
        topicCache.lookup(chatId, norm)?.let {
            clearLastFallback()
            return merge(it)
        }

        val fastRoute = when (val r = routeSelector.select(ModelRole.FAST)) {
            is Outcome.Failure -> {
                recordFallback(chatId, null, null, PlannerFallbackReason.NO_FAST_ROUTE, r.error.detail)
                return fallback
            }
            is Outcome.Success -> r.value
        }
        val port = when (val p = dialects.requirePort(fastRoute.account.dialect)) {
            is Outcome.Failure -> {
                recordFallback(chatId, fastRoute.route.id, fastRoute.route.modelId, PlannerFallbackReason.NO_DIALECT_PORT, p.error.detail)
                return fallback
            }
            is Outcome.Success -> p.value
        }
        val profile = port.decisionProfile
        val resolved = plannerRoute(fastRoute, profile)
        val modelId = resolved.route.modelId
        val effectiveBudget = budgetMillis ?: profile.budgetMillis
        val effectiveHedge = hedge ?: profile.hedgeFor(modelId)
        val slowPolicy = profile.slowRoutePolicy
        val speedKey = "${resolved.route.id.value}:$modelId"
        val skipped = speedLock.withLock {
            val speed = speeds.getOrPut(speedKey) { RouteSpeed() }
            if (speed.skipsLeft > 0) {
                speed.skipsLeft -= 1
                speed.skipsLeft
            } else {
                null
            }
        }
        if (skipped != null) {
            recordFallback(chatId, resolved.route.id, modelId, PlannerFallbackReason.SLOW_ROUTE, "$skipped more turn(s) before T1 is tried again")
            return fallback
        }
        val req = buildRequest(
            route = resolved.route,
            account = resolved.account,
            userMessage = userMessage,
            capabilitiesReasoning = resolved.capabilities.reasoning,
            profile = profile,
        )
        // [effectiveHedge] identical calls run at once and the first valid plan wins: one slow response no longer costs
        // the turn its plan (the live bench's within-budget rate rose from 67% to 92% with two). Each call runs on the
        // caller's dispatcher in its own job, so the turn waits only up to the budget; a call still running then is
        // cancelled, finishes unwinding, and records its usage without holding the turn.
        // Detached SupervisorJob keeps the optional late-cache keeper from blocking the caller's coroutineScope,
        // while every exit path cancels [scope] deterministically so no hedged calls ever leak.
        val scope = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob())
        val calls = List(effectiveHedge) { scope.async { attempt(port, req, resolved, chatId, PLANNER_PURPOSE, triggerMessageId) } }
        val outcome = try {
            withTimeoutOrNull(effectiveBudget) {
                val pending = calls.toMutableList()
                var first: Attempt? = null
                var plan: RetrievalPlan? = null
                while (plan == null && pending.isNotEmpty()) {
                    val (done, result) = select<Pair<Deferred<Attempt>, Attempt>> { pending.forEach { d -> d.onAwait { d to it } } }
                    pending.remove(done)
                    if (first == null) first = result
                    plan = result.plan(json)
                }
                plan to first!!
            }
        } catch (cancelled: CancellationException) {
            scope.cancel()
            throw cancelled
        }
        val finished = outcome != null
        val lateGrace = profile.lateCacheGraceMillis
        if (!finished && lateGrace > 0L) {
            // Keep one surviving hedged call briefly so a valid plan arriving just past the budget populates the
            // topic cache for follow-up turns on the same topic without adding any wait to this turn.
            val keeper = calls.firstOrNull { !it.isCompleted }
            calls.forEach { if (it !== keeper) it.cancel() }
            if (keeper != null) {
                scope.launch {
                    val latePlan = try {
                        withTimeoutOrNull(lateGrace) { keeper.await().plan(json) }
                    } finally {
                        keeper.cancel()
                        scope.cancel()
                    }
                    if (latePlan != null) {
                        topicCache.put(chatId, norm, latePlan)
                    }
                }
            } else {
                scope.cancel()
            }
        } else {
            scope.cancel()
        }
        speedLock.withLock {
            val speed = speeds.getOrPut(speedKey) { RouteSpeed() }
            speed.recentMisses.addLast(!finished)
            if (speed.recentMisses.size > slowPolicy.window) speed.recentMisses.removeFirst()
            if (speed.recentMisses.count { it } >= slowPolicy.timeouts) {
                speed.skipsLeft = slowPolicy.skips
                speed.recentMisses.clear()
            }
        }
        if (outcome == null) {
            recordFallback(chatId, resolved.route.id, modelId, PlannerFallbackReason.TIMEOUT, "$effectiveBudget ms")
            return fallback
        }
        val (parsed, first) = outcome
        if (parsed == null) {
            // A planner model Kira chose in place of the route's own that the provider refuses (not offered to this
            // key, retired) is not tried again: later turns plan with the route's model.
            if (first.failure != null && modelId != fastRoute.route.modelId) {
                speedLock.withLock { refusedPlannerModels += fastRoute.account.id.value to modelId }
            }
            val (reason, detail) = when {
                first.failure != null -> PlannerFallbackReason.STREAM_FAILED to first.failure
                first.text.isBlank() && first.stopReason == StopReason.MAX_TOKENS -> PlannerFallbackReason.TRUNCATED_MAX_TOKENS to first.stopReason.name
                first.text.isBlank() -> PlannerFallbackReason.EMPTY_OUTPUT to first.stopReason?.name
                else -> PlannerFallbackReason.INVALID_JSON to first.stopReason?.name
            }
            recordFallback(chatId, resolved.route.id, modelId, reason, detail)
            return fallback
        }
        clearLastFallback()
        topicCache.put(chatId, norm, parsed)
        return merge(parsed)
    }

    /** One planner call's result. */
    private class Attempt(val text: String, val failure: String?, val stopReason: StopReason?) {
        fun plan(json: Json): RetrievalPlan? =
            if (failure != null || text.isBlank()) null else runCatching { json.decodeFromString<RetrievalPlan>(text.trim()) }.getOrNull()
    }

    private suspend fun attempt(
        port: InferencePort,
        req: InferenceRequest,
        route: ResolvedRoute,
        chatId: ChatId,
        purpose: String,
        triggerMessageId: MessageId? = null,
    ): Attempt {
        val out = StringBuilder()
        var failure: String? = null
        var stopReason: StopReason? = null
        var usage: TokenUsage? = null
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        try {
            port.stream(req).collect { ev ->
                when (ev) {
                    is InferenceEvent.TextDelta -> out.append(ev.text)
                    is InferenceEvent.Failed -> failure = ev.error.detail ?: ev.error::class.simpleName ?: "failed"
                    is InferenceEvent.Completed -> stopReason = ev.stopReason
                    is InferenceEvent.Usage -> usage = ev.usage
                    else -> Unit
                }
            }
        } finally {
            // A cancelled or late call was still sent; without a usage event the ledger marks it estimated.
            // Ignore post-close store errors if the runtime shut down while a background call unwound.
            val latencyMs = started.elapsedNow().inWholeMilliseconds
            withContext(NonCancellable) {
                runCatching {
                    usageSink?.record(
                        BackgroundCall(
                            purpose = purpose,
                            route = route,
                            usage = usage,
                            chatId = chatId,
                            triggerMessageId = triggerMessageId,
                            latencyMs = latencyMs,
                        ),
                    )
                }
            }
        }
        return Attempt(out.toString(), failure, stopReason)
    }

    /**
     * The route T1 calls. A route the user gave the Fast role is used as it is. Otherwise the Fast role fell back to
     * another chat route, often a large model that cannot plan within the budget, so T1 uses the provider's
     * [DecisionProfile.plannerModel] instead, unless none is declared or the provider refused it earlier.
     */
    private suspend fun plannerRoute(fast: ResolvedRoute, profile: DecisionProfile): ResolvedRoute {
        if (fast.route.role == ModelRole.FAST) return fast
        val model = profile.plannerModel ?: return fast
        if (model == fast.route.modelId) return fast
        val refused = speedLock.withLock { (fast.account.id.value to model) in refusedPlannerModels }
        return if (refused) fast else routeSelector.withModel(fast, model)
    }

    companion object {
        const val PLANNER_PURPOSE: String = "context_planner"

        /** Usage-ledger purpose of the hard-case memory query rewrite ([rewrite]). */
        const val REWRITE_PURPOSE: String = "memory_query_rewrite"

        /** AT-ORCH-06: T1 adds at most this much to a turn's time to first token. */
        const val DEFAULT_BUDGET_MILLIS: Long = DecisionProfile.DEFAULT_BUDGET_MILLIS

        const val SLOW_ROUTE_TIMEOUTS: Int = SlowRoutePolicy.DEFAULT_TIMEOUTS
        const val SLOW_ROUTE_WINDOW: Int = SlowRoutePolicy.DEFAULT_WINDOW
        const val SLOW_ROUTE_SKIPS: Int = SlowRoutePolicy.DEFAULT_SKIPS

        /** Two hedged calls (planner-bench run 46794046103: 92% within budget against 67% for one call). */
        const val DEFAULT_HEDGE: Int = DecisionProfile.DEFAULT_HEDGE

        /** How many identical calls T1 sends to [modelId] according to the bundled [DecisionProfiles]. */
        fun hedgeFor(modelId: String): Int = DecisionProfiles.hedgeFor(modelId)

        /** T1's plan, widened by everything T0's deterministic [heuristic] plan asked for. */
        fun mergeWithHeuristic(planned: RetrievalPlan, heuristic: RetrievalPlan): RetrievalPlan = RetrievalPlan(
            retrieveMemory = planned.retrieveMemory || heuristic.retrieveMemory,
            retrieveHistory = planned.retrieveHistory || heuristic.retrieveHistory,
            memoryQueries = (
                (if (planned.retrieveMemory) planned.memoryQueries else emptyList()) +
                    (if (heuristic.retrieveMemory) heuristic.memoryQueries else emptyList())
                ).map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            historyQueries = (planned.historyQueries + heuristic.historyQueries).distinct(),
            t3Machines = (planned.t3Machines + heuristic.t3Machines).distinct(),
            mcpServers = (planned.mcpServers + heuristic.mcpServers).distinct(),
            enableWeb = planned.enableWeb || heuristic.enableWeb,
            enableCalendar = planned.enableCalendar || heuristic.enableCalendar,
            enableDaemon = planned.enableDaemon || heuristic.enableDaemon,
            enableBrowser = planned.enableBrowser || heuristic.enableBrowser,
            retrieveSpaceDocs = planned.retrieveSpaceDocs,
            retrieveLifeHub = planned.retrieveLifeHub,
            routingHint = planned.routingHint ?: heuristic.routingHint,
            spawnThread = planned.spawnThread || heuristic.spawnThread,
            suggestedThreadTitle = planned.suggestedThreadTitle ?: heuristic.suggestedThreadTitle,
            complexity = if (
                heuristic.complexity == TurnComplexity.SIMPLE_FAST &&
                !planned.retrieveMemory &&
                !planned.retrieveHistory &&
                !planned.enableWeb &&
                !planned.enableCalendar &&
                planned.t3Machines.isEmpty() &&
                planned.mcpServers.isEmpty() &&
                !planned.spawnThread
            ) {
                TurnComplexity.SIMPLE_FAST
            } else {
                planned.complexity
            },
        )

        /** Request option the Gemini adapter reads as `thinkingConfig.thinkingLevel` (GeminiAdapter.THINKING_LEVEL). */
        const val GEMINI_THINKING_LEVEL_OPTION: String = DecisionProfile.GEMINI_THINKING_LEVEL_OPTION
        const val GEMINI_PLANNER_THINKING_LEVEL: String = DecisionProfile.GEMINI_PLANNER_THINKING_LEVEL
        const val STANDARD_PLANNER_MAX_TOKENS: Int = 300
        const val REASONING_PLANNER_MAX_TOKENS: Int = 1_024

        /** Builds the exact [InferenceRequest] used by [ContextPlanner] (shared by live smoke probes, Issue #34). */
        fun buildRequest(
            route: dev.kira.domain.providers.ProviderRoute,
            account: dev.kira.domain.providers.ProviderAccount,
            userMessage: String,
            capabilitiesReasoning: Boolean = false,
            systemPrompt: String = PLANNER_SYSTEM_PROMPT,
            responseSchema: ResponseSchema = ResponseSchema(name = "retrieval_plan", schema = PLANNER_SCHEMA, strict = true),
            profile: DecisionProfile = DecisionProfiles.defaultFor(account.dialect),
        ): InferenceRequest {
            val isReasoning = capabilitiesReasoning || isReasoningModelId(route.modelId)
            val plannerOptions = if (isReasoning) profile.reasoningOptionsFor(route.modelId) else JsonObject(emptyMap())
            return InferenceRequest(
                route = route,
                account = account,
                systemPrompt = systemPrompt,
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text(userMessage)))),
                tools = emptyList(), // Planner NEVER gets tools (T-R1-ORCH-02 security rule)
                maxOutputTokens = if (isReasoning) REASONING_PLANNER_MAX_TOKENS else STANDARD_PLANNER_MAX_TOKENS,
                temperature = if (isReasoning) null else 0.0,
                responseSchema = responseSchema.takeIf { profile.supportsStructuredOutput },
                options = plannerOptions,
                promptCacheKey = "kira-planner-${account.id.value}",
            )
        }

        /**
         * The lowest reasoning effort the model accepts under the default [PlannerReasoningControl.ReasoningEffort]
         * rules: GPT-5.1 and later take "none", GPT-5 and its mini and nano "minimal", other reasoning models "low".
         */
        internal fun plannerReasoningEffort(modelId: String): String =
            PlannerReasoningControl.ReasoningEffort().effortFor(modelId)

        internal fun isReasoningModelId(modelId: String): Boolean {
            val id = modelId.lowercase()
            return id.startsWith("o1") ||
                id.startsWith("o3") ||
                id.startsWith("o4") ||
                id.startsWith("gpt-5") ||
                id.startsWith("gpt-6") ||
                id.startsWith("hy4") ||
                id.contains("deepseek-r1") ||
                id.contains("deepseek-v4") ||
                id.contains("qwq") ||
                id.contains("thinking")
        }

        // Only the fields the app acts on, so the reply is short and arrives fast (AT-ORCH-06). Memory search is by
        // keyword over memories that are mostly stored in English, and the turn also searches with the user's own
        // words, so the planner's queries are short English keyword phrases. Tuned on planner-dev.tsv only.
        // Tool-handled requests (routing-dev2): reminders, notes, lists, chat history, dates and arithmetic need no memory.
        // The calendar is not on that list: a recurring meeting the user told Kira about is a stored fact the calendar
        // tool cannot answer (memory eval 46882394250, "متى اجتماع فريقي؟").
        /**
         * The hard-case rewrite: no example from any evaluation set. Memories are indexed in English and Modern
         * Standard Arabic with light stems, so the queries name the fact in both, in plain everyday words.
         */
        internal const val REWRITE_SYSTEM_PROMPT =
            "The user asked a personal assistant about something they told it before, in any language or dialect, " +
                "Arabic dialects and Franco-Arabic (Arabic in Latin letters and digits) included. A search of their saved " +
                "facts with their own words found nothing. Write 3 to 6 short keyword queries (1 to 4 words each) that name " +
                "the fact being asked about: who or what it is about and the attribute, e.g. \"wedding venue\", \"favourite " +
                "museum\", \"مكان حفل الزفاف\". Give half in English and half in Modern Standard Arabic. No question words, no " +
                "answers, no guesses. Return JSON matching the schema only."

        val REWRITE_SCHEMA = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put(
                "properties",
                buildJsonObject {
                    put("queries", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
                },
            )
            put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("queries")) })
        }

        internal const val PLANNER_SYSTEM_PROMPT =
            "You plan context for a personal assistant. Set retrieveMemory to true when a good answer depends on " +
                "something personal about the user: their preferences, diet, health, family, friends, pets, home, " +
                "work, car, devices, hobbies, plans or what they told you before. That includes requests, not only " +
                "questions (\"suggest a lunch that suits me\", \"my dog is sick, where do I take him?\"), and any " +
                "language, Arabic included. Set it to false for general knowledge, writing, translation, math and " +
                "small talk, and for requests a tool fully handles (set a reminder, take a note, edit a list, " +
                "search past chats, dates, arithmetic) even when they say \"my\", unless the answer " +
                "needs a stored fact about the user. memoryQueries: 1-3 short English keyword phrases naming the fact " +
                "to look up, e.g. \"diet food\", \"sister birthday\", \"dog vet clinic\". t3Machines: [\"*\"] only for coding " +
                "agents on the user's machines. enableCalendar: only for the user's schedule, meetings or free time. " +
                "Return JSON matching the schema only."

        val PLANNER_SCHEMA = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put(
                "properties",
                buildJsonObject {
                    put("retrieveMemory", buildJsonObject { put("type", "boolean") })
                    put("memoryQueries", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
                    put("t3Machines", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
                    put("enableCalendar", buildJsonObject { put("type", "boolean") })
                },
            )
            // OpenAI strict structured outputs require every property in `required` (Issue #19).
            put(
                "required",
                buildJsonArray {
                    add(kotlinx.serialization.json.JsonPrimitive("retrieveMemory"))
                    add(kotlinx.serialization.json.JsonPrimitive("memoryQueries"))
                    add(kotlinx.serialization.json.JsonPrimitive("t3Machines"))
                    add(kotlinx.serialization.json.JsonPrimitive("enableCalendar"))
                },
            )
        }
    }
}
