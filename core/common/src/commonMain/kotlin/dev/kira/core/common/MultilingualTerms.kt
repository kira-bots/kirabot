package dev.kira.core.common

/**
 * Multilingual search terms for memory retrieval (Arabic memory option 2, approved 2026-12-05).
 *
 * A memory is stored in one language and asked about in another: "I work as a pharmacist" is asked as "أنا بشتغل
 * ايه؟", "شنو خدمتي؟" or "ana bashta8al eh?". Full-text search alone matches none of these. At index time a memory's
 * text gains the light stems of its words and the words of every everyday concept it mentions, in English, Modern
 * Standard Arabic, Egyptian, Gulf, Levantine and Maghrebi Arabic and Franco-Arabic; at query time the question gets
 * the same treatment and loses its question words. Both sides then share terms, with no model call on the reply
 * path. The extractor adds its own search terms for each memory on top of these (see the memory extraction schema).
 *
 * The concept lexicon covers broad areas of a person's life. It is deliberately generic: it must help on memories and
 * questions nobody has seen, so it is not tuned to any evaluation set's wording.
 */
object MultilingualTerms {
    /** One everyday concept and the words people use for it, in every supported language and dialect. */
    private val CONCEPTS: List<List<String>> = listOf(
        // Work
        listOf(
            "job", "jobs", "work", "works", "working", "career", "profession", "occupation", "employed", "position",
            "وظيفه", "وظيفتي", "وظايف", "عمل", "اعمل", "يعمل", "تعمل", "عملي", "مهنه", "مهنتي", "شغل", "شغلي", "شغال", "شغاله",
            "اشتغل", "بشتغل", "تشتغل", "بتشتغل", "يشتغل", "بيشتغل", "شغلانه", "شغلانتي", "شغلته", "خدمه", "خدمتي", "نخدم",
            "كنخدم", "تخدم", "يخدم", "دوام", "دوامي",
            "sho8l", "shoghl", "sho3'l", "sha8al", "shaghal", "shaghala", "bashta8al", "beshta8al", "bteshta8al", "btshta8al",
            "beyshta8al", "ashta8al", "wazifa", "wazeefa", "khedma", "5edma",
        ),
        listOf(
            "company", "employer", "firm", "workplace", "office", "organisation", "organization",
            "شركه", "شركتي", "مؤسسه", "المكتب", "مكتبي", "مكان العمل",
            "sherka", "shrka", "sharika",
        ),
        listOf(
            "manager", "boss", "supervisor", "team lead", "line manager",
            "مدير", "مديري", "المدير", "مديرتي", "رئيسي", "رئيس", "الريس", "ريسي", "مسؤولي",
            "modeer", "mudir", "modiry", "el modir",
        ),
        listOf(
            "colleague", "colleagues", "coworker", "coworkers",
            "زميل", "زميلي", "زميلتي", "زملائي", "زمايلي",
            "zemily", "zameel",
        ),
        // Home and origin
        listOf(
            "live", "lives", "living", "reside", "residence", "home", "house", "address", "neighbourhood", "neighborhood",
            "ساكن", "ساكنه", "اسكن", "يسكن", "تسكن", "سكن", "سكني", "بسكن", "كنسكن", "نسكن", "عايش", "عايشه", "اعيش",
            "بعيش", "بيت", "بيتي", "منزل", "منزلي", "دار", "داري", "منطقه",
            "sakn", "saken", "sakin", "sakna", "3ayesh", "3ayish", "beit", "bet", "bety", "manti2a",
        ),
        listOf(
            "city", "town", "country", "village",
            "مدينه", "مدينتي", "بلد", "بلدي", "دوله", "قريه", "بلده",
            "madina", "balad", "balady",
        ),
        listOf(
            "hometown", "grew", "origin", "originally", "born",
            "اصلي", "اصلا", "اصل", "منين", "مولود", "مولوده", "اتولدت", "ولدت", "تربيت", "اتربيت", "مسقط", "راسي",
            "asly", "aslan", "mnin", "menin", "mawlood", "et3allemt",
        ),
        listOf(
            "apartment", "flat", "floor", "storey", "building",
            "شقه", "شقتي", "دور", "طابق", "الدور", "عماره", "عمارتي", "بنايه",
            "sha2a", "sha2ty", "dor", "3emara",
        ),
        // Family and people
        listOf("sister", "sisters", "sis", "اخت", "اختي", "اخواتي", "خيتي", "o5ty", "okhty", "ukhti", "ekhty", "o5ti"),
        listOf("brother", "brothers", "bro", "اخي", "اخويا", "اخوي", "خويا", "اخوتي", "a5oya", "akhoya", "akhuya", "5oya"),
        listOf(
            "mother", "mom", "mum", "mama", "mommy",
            "امي", "ماما", "والدتي", "الوالده", "يما", "يمه", "امك",
            "ommy", "omy", "mamty",
        ),
        listOf(
            "father", "dad", "daddy", "papa",
            "ابي", "ابويا", "ابوي", "بابا", "والدي", "الوالد", "بويا",
            "abuya", "aboya", "baba", "walidi",
        ),
        listOf(
            "wife", "husband", "spouse", "partner", "married",
            "زوجتي", "زوجي", "مراتي", "جوزي", "مرتي", "زوجه", "زوج", "متزوج", "متجوز", "متجوزه", "اتجوزت", "تزوجت",
            "mraty", "merati", "gozy", "goozy", "zawgy", "zogy", "metgawez",
        ),
        listOf(
            "son", "daughter", "kid", "kids", "child", "children", "baby",
            "ابني", "بنتي", "ابنتي", "ولادي", "اولادي", "عيالي", "اطفالي", "ولدي", "ابنائي", "طفلي", "بناتي",
            "ebny", "ibni", "benty", "bnty", "welady", "3eyaly",
        ),
        listOf(
            "friend", "friends", "buddy", "best friend",
            "صاحبي", "صاحبتي", "صديقي", "صديقتي", "صحابي", "اصدقائي", "رفيقي", "رفيقتي", "صاحب", "صديق",
            "sa7by", "sahby", "sa7bty", "sadiqi", "sadi2y",
        ),
        listOf(
            "name", "named", "called", "nickname", "nicknamed",
            "اسمي", "اسمه", "اسمها", "اسمك", "لقب", "لقبي", "دلع", "دلعي", "بيدلعوني", "ينادوني", "بينادوني",
            "esm", "esmy", "ismi", "esmo", "esmaha", "dala3",
        ),
        // Dates and age
        listOf(
            "birthday", "birth", "born", "birthdate",
            "ميلاد", "ميلادي", "عيد", "مواليد", "اتولد", "اتولدت",
            "milad", "milady", "3eed", "3id",
        ),
        listOf(
            "age", "years old", "how old",
            "عمري", "عمره", "عمرها", "سني",
            "3omr", "3omry", "omry", "sen",
        ),
        listOf(
            "anniversary", "wedding", "engagement",
            "ذكرى", "فرح", "فرحي", "عرس", "زفاف", "خطوبه", "كتب الكتاب",
            "zekra", "fara7", "farah", "3ors",
        ),
        // Education
        listOf(
            "school", "university", "college", "studied", "study", "degree", "major", "graduated", "faculty",
            "مدرسه", "مدرستي", "جامعه", "جامعتي", "كليه", "كليتي", "درست", "دراسه", "دراستي", "تخصص", "تخصصي",
            "اتخرجت", "تخرجت", "خريج", "بدرس",
            "madrasa", "game3a", "gam3a", "jam3a", "koleya", "kolleya", "darast",
        ),
        // Health
        listOf(
            "doctor", "physician", "clinic", "hospital", "dentist", "dental",
            "دكتور", "دكتوري", "الدكتور", "دكتوره", "طبيب", "طبيبي", "عياده", "مستشفى", "اسنان", "دكتور الاسنان",
            "doktor", "doctory", "3eyada", "mostashfa",
        ),
        listOf(
            "allergy", "allergic", "allergies",
            "حساسيه", "عندي حساسيه",
            "7asaseya", "hasasia",
        ),
        // Food and drink
        listOf(
            "food", "eat", "eating", "dish", "meal", "cuisine",
            "اكل", "اكلي", "اكله", "اكلتي", "طعام", "وجبه", "باكل", "ناكل", "اكلات", "بحب اكل",
            "akl", "akla", "bakol",
        ),
        listOf(
            "diet", "vegetarian", "vegan", "gluten",
            "دايت", "رجيم", "نباتي", "نباتيه", "حميه",
            "dayet", "regeem", "nabaty",
        ),
        listOf(
            "drink", "drinks", "coffee", "tea", "beverage",
            "قهوه", "قهوتي", "شاي", "مشروب", "مشروبي", "بشرب", "اشرب", "نشرب", "تشرب",
            "ahwa", "2ahwa", "qahwa", "shay", "shai", "bashrab",
        ),
        listOf(
            "dessert", "sweet", "sweets", "cake",
            "حلويات", "حلى", "تحليه", "كيكه",
            "7elw", "helw", "7alawiyat",
        ),
        listOf("restaurant", "cafe", "مطعم", "مطعمي", "كافيه", "مطاعم", "mat3am", "kafeh"),
        // Pets and things
        listOf(
            "pet", "pets", "cat", "cats", "kitten", "dog", "dogs", "puppy",
            "قطه", "قطتي", "قط", "بسه", "بستي", "قطوه", "كلب", "كلبي", "حيوان", "اليف",
            "otta", "2otta", "otty", "kalb", "kalby",
        ),
        listOf(
            "car", "vehicle", "drive", "drives",
            "عربيه", "عربيتي", "سياره", "سيارتي", "موتر", "موتري", "طوموبيل", "طونوبيل", "كرهبه",
            "3arabeya", "3arabeyty", "sayara", "tomobil",
        ),
        listOf(
            "phone", "mobile", "smartphone", "cellphone",
            "تليفون", "تليفوني", "موبايل", "موبايلي", "جوال", "جوالي", "هاتف", "هاتفي", "تلفون",
            "telephone", "mobily", "gawal",
        ),
        listOf(
            "laptop", "computer", "pc",
            "لابتوب", "لاب", "كمبيوتر", "حاسوب", "جهازي",
            "labtop",
        ),
        listOf(
            "internet", "wifi", "broadband",
            "نت", "انترنت", "واي", "فاي", "الراوتر",
            "net",
        ),
        listOf(
            "shoe", "shoes", "size", "clothes",
            "مقاس", "مقاسي", "جزمه", "حذاء", "صباط", "كوتشي", "هدوم",
            "ma2as", "gazma",
        ),
        // Leisure
        listOf(
            "sport", "sports", "gym", "exercise", "workout", "football", "soccer", "basketball", "tennis",
            "swimming", "running", "team", "club",
            "رياضه", "رياضتي", "جيم", "تمرين", "بتمرن", "نادي", "كوره", "فريق", "فريقي", "سباحه", "جري",
            "ryada", "riyada", "kora", "nady", "fari2",
        ),
        listOf(
            "music", "song", "songs", "singer", "band", "artist",
            "مزيكا", "موسيقى", "اغاني", "اغنيه", "مغني", "مطرب", "مطربي", "مغنيه", "فنان",
            "mazzika", "mazika", "aghany", "moghany", "motreb",
        ),
        listOf(
            "instrument", "guitar", "piano", "oud", "violin", "drums",
            "عود", "جيتار", "بيانو", "طبله",
            "3od", "3oud", "gitar",
        ),
        listOf(
            "hobby", "hobbies", "free time", "pastime",
            "هوايه", "هوايتي", "هوايات", "فراغ", "وقت الفراغ", "بحب اعمل",
            "hewaya", "hiwaya", "fa2a",
        ),
        listOf(
            "weekend", "saturday", "friday", "holiday",
            "ويكند", "الويكند", "اجازه", "اجازتي", "عطله", "الجمعه", "السبت",
            "agaza", "3otla",
        ),
        listOf(
            "movie", "movies", "film", "films", "series",
            "فيلم", "افلام", "مسلسل", "مسلسلات",
            "aflam", "mosalsal",
        ),
        listOf(
            "book", "books", "read", "reading", "novel", "author",
            "كتاب", "كتب", "روايه", "قرايه", "قراءه", "بقرا", "كاتب",
            "ketab", "kotob", "rewaya",
        ),
        listOf(
            "travel", "trip", "vacation", "flight", "journey",
            "سفر", "سفري", "رحله", "رحلتي", "مسافر", "هسافر", "حسافر", "بسافر", "ساسافر", "زياره",
            "safar", "re7la", "rihla", "msafer", "hasafer",
        ),
        listOf(
            "language", "languages", "speak", "speaks", "fluent",
            "لغه", "لغات", "لغتي", "بتكلم", "اتكلم", "اتحدث", "بحكي",
            "logha", "loghat", "batkalem",
        ),
        listOf("colour", "color", "favourite colour", "لون", "لوني", "الوان", "loon", "lon"),
        // Routine
        listOf(
            "wake", "wakes", "morning", "alarm", "sleep", "bedtime",
            "صحيان", "بصحى", "اصحى", "صحيت", "استيقظ", "نوم", "انام", "بنام", "الصبح", "نوض", "كننوض",
            "bas7a", "sa7ya", "nom", "banam",
        ),
        listOf(
            "commute", "transport", "metro", "subway", "bus", "train", "taxi",
            "مواصلات", "مترو", "اتوبيس", "باص", "قطر", "قطار", "تاكسي", "بروح الشغل",
            "mowaslat", "otobees",
        ),
        // Money
        listOf(
            "bank", "salary", "income", "savings",
            "بنك", "بنكي", "مرتب", "مرتبي", "راتب", "راتبي", "فلوس", "حساب",
            "mortab", "rateb", "flous",
        ),
    )

    /** Question and filler words: "what", "ايه", "وش", "شنو", "eh"... A question without them keeps its content words. */
    private val QUERY_STOPWORDS: Set<String> = setOf(
        "what", "whats", "which", "who", "whom", "whose", "where", "when", "how", "why", "is", "are", "am", "was", "were",
        "do", "does", "did", "my", "me", "mine", "i", "im", "the", "a", "an", "of", "to", "in", "on", "at", "for", "and",
        "or", "you", "your", "remember", "know", "tell", "about", "can", "could", "would", "please", "again", "now",
        "currently", "still", "that", "this", "it", "its", "with", "from", "be", "have", "has", "had", "any", "some",
        "kind", "type", "ever", "told", "say", "said", "mentioned",
        "ما", "ماذا", "ماهو", "ماهي", "هو", "هي", "ايه", "ايش", "وش", "شو", "شنو", "شنهو", "اش", "واش", "فين", "وين", "اين",
        "منين", "امتى", "متى", "كم", "كام", "قديش", "هل", "انا", "انت", "انتي", "لي", "ليا", "عن", "في", "من", "على", "علي",
        "اللي", "الذي", "التي", "دي", "ده", "هذا", "هذه", "يا", "تعرف", "تعرفي", "فاكر", "فاكره", "تفتكر", "عارف", "تتذكر",
        "تذكر", "قلتلك", "قولتلك", "قولي", "قلي", "قل", "اخبرني", "بتاعي", "بتاعتي", "تبعي", "ديالي", "متاعي", "حالي",
        "حاليا", "دلوقتي", "الان", "هلق", "هلا", "توا", "كان", "كانت", "عندي", "عندك", "بقى", "طيب", "بس",
        "eh", "ah", "ana", "enta", "enty", "fein", "feen", "fen", "emta", "kam", "howa", "heya", "el", "ely", "elly",
        "da", "di", "dah", "deh", "eih", "esh", "shu", "shou", "sho", "shno", "wesh", "wach", "fin", "wein", "mnein",
        "bta3y", "beta3y", "ta3y", "dyali", "3andy", "3ndy", "momken", "ya", "ba2a",
    )

    private val ARABIC_CLITIC_PREFIXES = listOf("وبال", "وال", "فال", "بال", "كال", "لل", "ال", "و", "ف", "ب", "ل", "ك")
    private val ARABIC_VERB_PREFIXES = listOf("بت", "بي", "بن", "با", "هت", "هي", "هن", "ها", "حت", "حي", "حن", "كن", "كت", "كي", "ب", "ه", "ح", "ت", "ي", "ن", "ا")
    private val ARABIC_SUFFIXES = listOf("هما", "كما", "تها", "تهم", "تنا", "تكم", "كم", "هم", "هن", "نا", "ها", "ني", "ين", "ون", "ات", "وا", "يه", "تي", "ته", "ه", "ي", "ك", "ت")
    private val ENGLISH_SUFFIXES = listOf("ings", "ing", "ied", "ies", "ed", "es", "s")

    /** Concept index: every stem of every word (and each multi-word phrase as written) points at its concepts. */
    private val conceptsByForm: Map<String, Set<Int>> by lazy {
        val map = mutableMapOf<String, MutableSet<Int>>()
        CONCEPTS.forEachIndexed { index, words ->
            for (word in words) {
                val tokens = tokens(word)
                if (tokens.size == 1) {
                    forms(tokens.single()).forEach { map.getOrPut(it) { mutableSetOf() }.add(index) }
                } else if (tokens.isNotEmpty()) {
                    map.getOrPut(tokens.joinToString(" ")) { mutableSetOf() }.add(index)
                }
            }
        }
        map
    }

    /** The normalized words of every concept, ready to add to a document or a query. */
    private val conceptTerms: List<Set<String>> by lazy {
        CONCEPTS.map { words -> words.flatMap(::tokens).filter { it.length >= 2 }.toSet() }
    }

    /** Normalized letter-and-digit tokens, Arabic forms unified ("أ" → "ا", "ة" → "ه", "ى" → "ي"), lowercase. */
    fun tokens(text: String): List<String> {
        val normalized = ArabicNormalizer.normalizeText(text)
        val out = mutableListOf<String>()
        val current = StringBuilder()
        for (ch in normalized) {
            if (ch.isLetterOrDigit()) {
                current.append(ch)
            } else if (current.isNotEmpty()) {
                out += current.toString()
                current.clear()
            }
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    /**
     * A token and its light stems: Arabic clitics ("وال", "بال", "ب"...), Egyptian, Levantine and Maghrebi verb prefixes
     * ("بت", "ه", "كن"...), possessive and plural suffixes ("ي", "ها", "ات"...), and English inflections. Each stem keeps
     * at least three letters, so short words are left whole.
     */
    fun forms(token: String): Set<String> {
        val out = linkedSetOf(token)
        if (token.any { it in '؀'..'ۿ' }) {
            val noClitic = stripPrefix(token, ARABIC_CLITIC_PREFIXES)
            val bases = linkedSetOf(token, noClitic)
            for (base in bases.toList()) {
                val noSuffix = stripSuffix(base, ARABIC_SUFFIXES)
                bases += noSuffix
                val verb = stripPrefix(base, ARABIC_VERB_PREFIXES)
                bases += verb
                bases += stripSuffix(verb, ARABIC_SUFFIXES)
            }
            out += bases
        } else if (token.all { it in 'a'..'z' } && token.length > 4) {
            out += stripSuffix(token.removeSuffix("'s"), ENGLISH_SUFFIXES)
        }
        return out.filter { it.length >= MIN_STEM }.toSet().ifEmpty { setOf(token) }
    }

    private fun stripPrefix(token: String, prefixes: List<String>): String {
        val p = prefixes.firstOrNull { token.startsWith(it) && token.length - it.length >= MIN_STEM } ?: return token
        return token.removePrefix(p)
    }

    private fun stripSuffix(token: String, suffixes: List<String>): String {
        val s = suffixes.firstOrNull { token.endsWith(it) && token.length - it.length >= MIN_STEM } ?: return token
        return token.removeSuffix(s)
    }

    /** The concepts [tokens] mention, by single words and by two-word phrases. */
    private fun conceptsOf(tokens: List<String>): Set<Int> {
        val found = mutableSetOf<Int>()
        tokens.forEach { t -> forms(t).forEach { f -> conceptsByForm[f]?.let(found::addAll) } }
        tokens.zipWithNext { a, b -> conceptsByForm["$a $b"]?.let(found::addAll) }
        return found
    }

    /**
     * The extra searchable text for a memory: the stems of its words and of [extraTerms] (the extractor's own
     * multilingual terms), and the words of every concept it mentions. Normalized, space separated, no duplicates.
     */
    fun indexText(text: String, extraTerms: List<String> = emptyList()): String {
        val base = tokens(text) + extraTerms.flatMap(::tokens)
        val terms = linkedSetOf<String>()
        base.forEach { terms += forms(it) }
        conceptsOf(base).forEach { terms += conceptTerms[it] }
        return terms.joinToString(" ")
    }

    /**
     * The search terms for a question: its content words (question words and fillers removed, unless nothing else is
     * left), their stems, and the words of every concept it mentions.
     */
    fun queryTerms(query: String): List<String> {
        val all = tokens(query)
        val content = all.filter { it !in QUERY_STOPWORDS }.ifEmpty { all }
        val terms = linkedSetOf<String>()
        content.forEach { terms += forms(it) }
        conceptsOf(content).forEach { terms += conceptTerms[it] }
        return terms.toList()
    }

    private const val MIN_STEM = 3
}
