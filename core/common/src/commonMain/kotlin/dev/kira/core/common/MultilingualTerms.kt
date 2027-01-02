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
            "اداوم", "بداوم", "يداوم", "ادوام",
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
            "grow", "grow up", "grew up", "raised", "upbringing", "نشات", "نشأت", "ترعرعت", "متربي", "متربيه", "ربيت", "اتربي",
            "asly", "aslan", "mnin", "menin", "mawlood", "metrabby", "metrabbi", "rabbet", "et3allemt",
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
            "العيال", "عيال", "دراري", "الدراري", "ولاد",
            "ebny", "ibni", "benty", "bnty", "welady", "3eyaly", "drari", "3eyal",
        ),
        listOf(
            "friend", "friends", "buddy", "best friend",
            "صاحبي", "صاحبتي", "صديقي", "صديقتي", "صحابي", "اصدقائي", "رفيقي", "رفيقتي", "صاحب", "صديق",
            "sa7by", "sahby", "sa7bty", "sadiqi", "sadi2y",
        ),
        listOf(
            "name", "named", "called", "nickname", "nicknamed",
            "اسمي", "اسمه", "اسمها", "اسمك", "لقب", "لقبي", "دلع", "دلعي", "بيدلعوني", "ينادوني", "بينادوني",
            "اسمو", "سميتو", "سميته", "سميتها", "smito",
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
            "زواج", "زواجنا", "جواز", "جوازنا", "gawaz", "gawazna", "zawag",
            "zekra", "fara7", "farah", "3ors",
        ),
        // Education
        listOf(
            "school", "university", "college", "studied", "study", "degree", "major", "graduated", "faculty",
            "مدرسه", "مدرستي", "جامعه", "جامعتي", "كليه", "كليتي", "درست", "دراسه", "دراستي", "تخصص", "تخصصي",
            "اتخرجت", "تخرجت", "خريج", "بدرس",
            "كنقرا", "يدرس", "بيدرس", "بيدرسوا",
            "madrasa", "game3a", "gam3a", "jam3a", "koleya", "kolleya", "darast",
        ),
        // Health
        listOf(
            "doctor", "physician", "clinic", "hospital", "dentist", "dental",
            "دكتور", "دكتوري", "الدكتور", "دكتوره", "طبيب", "طبيبي", "عياده", "مستشفى", "اسنان", "دكتور الاسنان",
            "سنان", "سناني", "اسناني", "teeth", "tooth",
            "doktor", "doctory", "3eyada", "mostashfa", "senan", "senany", "asnan",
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
            "meat", "لحمه", "لحم", "لحوم", "اللحوم", "باكلش", "مباكلش", "مبكلش", "ماكله", "الماكله",
            "akl", "akla", "aklety", "bakol", "la7ma", "lahma",
        ),
        listOf(
            "diet", "vegetarian", "vegan", "gluten",
            "دايت", "رجيم", "نباتي", "نباتيه", "حميه",
            "غذائي", "الغذائي", "نظام غذائي", "eat", "eating", "meat", "اكل", "باكل", "ناكل", "كناكل", "اكله", "لحمه", "لحم",
            "لحوم", "اللحوم", "مباكلش", "مبكلش", "باكلش", "كناكلش", "la7ma", "lahma", "bakol",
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
            "تيليفون", "تيليفوني", "التيليفون", "تلفوني",
            "telephone", "mobily", "mobaily", "mobayly", "gawal",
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
            "swimming", "running",
            "رياضه", "رياضتي", "جيم", "الجيم", "تمرين", "بتمرن", "كوره", "سباحه", "جري", "نادي", "النادي الرياضي",
            "work out", "works out", "fitness", "صاله", "الصاله", "صاله رياضيه",
            "ryada", "riyada", "kora",
        ),
        listOf(
            "support", "supporter", "fan", "club", "team", "football club",
            "اشجع", "بشجع", "يشجع", "مشجع", "نادي", "فريق", "فريقي", "كنشجع",
            "bashagga3", "bashaga3", "ashagga3", "nady", "fari2",
        ),
        listOf(
            "music", "song", "songs", "singer", "band", "artist",
            "مزيكا", "موسيقى", "اغاني", "اغنيه", "مغني", "مطرب", "مطربي", "مغنيه", "فنان",
            "listen", "listening", "اسمع", "بسمع", "سمع", "نسمع", "كنسمع", "مطربتي", "مغنيتي", "مطربه",
            "mazzika", "mazika", "aghany", "moghany", "motreb", "asma3", "basma3", "esma3",
        ),
        listOf(
            "instrument", "guitar", "piano", "oud", "violin", "drums",
            "عود", "جيتار", "بيانو", "طبله",
            "3od", "3oud", "gitar",
        ),
        listOf(
            "hobby", "hobbies", "free time", "pastime",
            "هوايه", "هوايتي", "هوايات", "فراغ", "وقت الفراغ", "بحب اعمل",
            "hewaya", "hiwaya", "hewayty", "hewayti", "hiwayti", "hewayat", "fa2a",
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
            "بتكلمها", "كنهضر", "نهضر", "بحكيها",
            "logha", "loghat", "lo8a", "lo8at", "lugha", "lughat", "batkalem", "batkallem", "bakallem",
        ),
        listOf("colour", "color", "favourite colour", "لون", "لوني", "الوان", "loon", "lon"),
        // Routine
        listOf(
            "wake", "wakes", "morning", "alarm", "sleep", "bedtime",
            "صحيان", "بصحى", "اصحى", "صحيت", "استيقظ", "نوم", "انام", "بنام", "الصبح", "نوض", "كننوض",
            "get up", "gets up", "wake up", "اقوم", "بقوم", "قومي", "افيق", "بفيق", "كنفيق", "نفيق", "فيق", "الصباح", "صباحا",
            "استيقاظ", "استيقظ",
            "bas7a", "sa7ya", "nom", "banam", "ba2oom", "ba2om", "bafi2",
        ),
        listOf(
            "commute", "transport", "metro", "subway", "bus", "train", "taxi",
            "مواصلات", "مترو", "اتوبيس", "باص", "قطر", "قطار", "تاكسي", "بروح الشغل",
            "اذهب الى العمل", "بروح عالشغل", "حافله", "بالحافله", "اوبر", "بالاوبر", "uber", "careem",
            "mowaslat", "otobees",
        ),
        // Money
        listOf(
            "bank", "salary", "income", "savings",
            "بنك", "بنكي", "مرتب", "مرتبي", "راتب", "راتبي", "فلوس", "حساب",
            "mortab", "rateb", "flous",
        ),
    )

    /**
     * Words that name a concept without being one of the words people ask with. A memory that says "I am a
     * pharmacist" is about work, so it gains the work words; but a question about a doctor or a latte is not a
     * question about work or coffee in general, so these never expand a question. Keyed by a word of the concept.
     */
    private val INDEX_ONLY: Map<String, List<String>> = mapOf(
        "job" to listOf(
            "engineer", "teacher", "pharmacist", "accountant", "lawyer", "nurse", "programmer", "developer",
            "designer", "officer", "architect", "consultant", "analyst", "student", "professor",
            "researcher", "journalist", "pilot", "chef", "driver", "freelancer", "retired",
            "مهندس", "مهندسه", "مدرس", "معلم", "معلمه", "صيدلي", "صيدلانيه",
            "محاسب", "محاسبه", "محامي", "محاميه", "ممرض", "ممرضه", "مبرمج", "مبرمجه", "مطور", "مصمم", "مصممه", "ظابط",
            "ضابط", "معماري", "مستشار", "محلل", "طالب", "طالبه", "استاذ", "باحث", "صحفي", "طيار", "شيف", "سواق", "سائق",
            "فريلانسر", "متقاعد", "موظف", "موظفه",
            "mohandes", "modares", "saydaly", "mo7aseb", "mo7amy", "mobarmeg", "zabet",
        ),
        "coffee" to listOf(
            "flat white", "latte", "espresso", "cappuccino", "americano", "mocha", "macchiato", "cortado",
            "هيل", "بالهيل", "سكر", "اسبريسو", "لاتيه", "كابتشينو", "نسكافيه",
        ),
    )

    /** Question and filler words: "what", "ايه", "وش", "شنو", "eh"... A question without them keeps its content words. */
    private val QUERY_STOPWORDS: Set<String> = setOf(
        "what", "whats", "which", "who", "whom", "whose", "where", "when", "how", "why", "is", "are", "am", "was", "were",
        "do", "does", "did", "my", "me", "mine", "i", "im", "the", "a", "an", "of", "to", "in", "on", "at", "for", "and",
        "or", "you", "your", "remember", "know", "tell", "about", "can", "could", "would", "please", "again", "now",
        "currently", "still", "that", "this", "it", "its", "with", "from", "be", "have", "has", "had", "any", "some",
        "kind", "type", "ever", "told", "say", "said", "mentioned", "anything", "something", "don", "dont", "t", "s",
        "up", "there", "not", "no", "exactly", "usually", "every", "best", "way", "follow", "particular", "specific",
        "special", "really", "actually", "certain", "much", "many", "should", "will", "going",
        "also", "memory", "memories", "saved", "stored", "recall", "remembered",
        "ما", "ماذا", "ماهو", "ماهي", "هو", "هي", "ايه", "ايش", "وش", "شو", "شنو", "شنهو", "اش", "واش", "فين", "وين", "اين",
        "منين", "امتي", "متي", "كم", "كام", "قديش", "هل", "انا", "انت", "انتي", "لي", "ليا", "عن", "في", "من", "علي",
        "اللي", "الذي", "التي", "دي", "ده", "هذا", "هذه", "يا", "تعرف", "تعرفي", "فاكر", "فاكره", "تفتكر", "عارف", "تتذكر",
        "تذكر", "قلتلك", "قولتلك", "قولي", "قلي", "قل", "اخبرني", "بتاعي", "بتاعتي", "تبعي", "ديالي", "متاعي", "حالي",
        "حاليا", "دلوقتي", "الان", "هلق", "هلا", "توا", "كان", "كانت", "عندي", "عندك", "بقي", "طيب", "بس",
        "كمان", "ايضا", "ذاكره", "ذاكرتي", "الذاكره", "ذكرياتي", "محفوظه",
        "ازاي", "كيف", "كيفاش", "شلون", "ولا", "لا", "مش", "بالظبط", "بالضبط", "بالزبط", "ايمتي", "فوقاش",
        "وقتاش", "انهي", "اي", "مين", "منو", "شكون", "اشمن", "شمن", "بزاف", "اوي", "خالص", "فشمن", "باي",
        "نوع", "نوعو", "نوعه", "نوعها", "مما", "اعاني", "بعاني", "يعاني", "ايام", "يوم", "وقت", "الساعه", "ساعه",
        "اروح", "بروح", "روح", "ذهابي", "اذهب", "كنمشي", "بمشي", "امشي", "بتوعي", "بحب", "احب", "حب",
        "eh", "ah", "ana", "enta", "enty", "fein", "feen", "fen", "emta", "kam", "howa", "heya", "el", "ely", "elly",
        "da", "di", "dah", "deh", "eih", "esh", "shu", "shou", "sho", "shno", "wesh", "wach", "fin", "wein", "mnein",
        "bta3y", "beta3y", "ta3y", "dyali", "3andy", "3ndy", "momken", "ya", "ba2a", "ezay", "ezzay", "walla", "la2",
        "anhy", "meen", "min", "bezabt", "no3", "no3o", "no3aha", "ba7eb", "ba7ib", "days", "day", "time", "get",
        "go", "goes", "going", "like", "likes", "favourite", "favorite",
    ).mapTo(hashSetOf(), ArabicNormalizer::normalizeText)

    private val ARABIC_CLITIC_PREFIXES = listOf("وبال", "وال", "فال", "بال", "كال", "عال", "لل", "ال", "و", "ف", "ب", "ل", "ك")
    private val ARABIC_VERB_PREFIXES = listOf("بت", "بي", "بن", "با", "هت", "هي", "هن", "ها", "حت", "حي", "حن", "كن", "كت", "كي", "ب", "ه", "ح", "ت", "ي", "ن", "ا")
    private val ARABIC_SUFFIXES = listOf("هما", "كما", "تها", "تهم", "تنا", "تكم", "كم", "هم", "هن", "نا", "ها", "ني", "ين", "ون", "ات", "وا", "يه", "تي", "ته", "ه", "ي", "ك", "ت", "ا")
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

    /** Index-only triggers: every form of every trigger word (or a phrase as written) points at its concept. */
    private val indexOnlyByForm: Map<String, Set<Int>> by lazy {
        val map = mutableMapOf<String, MutableSet<Int>>()
        INDEX_ONLY.forEach { (anchor, words) ->
            val concepts = conceptsByForm[tokens(anchor).single()] ?: error("no concept has the word $anchor")
            for (word in words) {
                val tokens = tokens(word)
                if (tokens.size == 1) {
                    forms(tokens.single()).forEach { map.getOrPut(it) { mutableSetOf() }.addAll(concepts) }
                } else if (tokens.isNotEmpty()) {
                    map.getOrPut(tokens.joinToString(" ")) { mutableSetOf() }.addAll(concepts)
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
    private fun conceptsOf(tokens: List<String>, indexing: Boolean = false): Set<Int> {
        val found = mutableSetOf<Int>()
        val maps = if (indexing) listOf(conceptsByForm, indexOnlyByForm) else listOf(conceptsByForm)
        for (map in maps) {
            tokens.forEach { t -> forms(t).forEach { f -> map[f]?.let(found::addAll) } }
            tokens.zipWithNext { a, b -> map["$a $b"]?.let(found::addAll) }
        }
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
        base.forEach { terms += skeletons(it, franco = hasFrancoDigit(it)) }
        conceptsOf(base, indexing = true).forEach { terms += conceptTerms[it] }
        return terms.joinToString(" ")
    }

    /**
     * The search terms for a question: its content words (question words and fillers removed, unless nothing else is
     * left), their stems, and the words of every concept it mentions.
     */
    fun queryTerms(query: String): List<String> {
        val all = tokens(query)
        val content = all.filter { it !in QUERY_STOPWORDS }.ifEmpty { all }
        val franco = isFrancoQuestion(all)
        val terms = linkedSetOf<String>()
        content.forEach { terms += forms(it) }
        content.forEach { terms += skeletons(it, franco) }
        conceptsOf(content).forEach { terms += conceptTerms[it] }
        return terms.toList()
    }

    /**
     * The question's content words, each with every term that would match it: its own stems and the words of the
     * concepts it names. A two-word phrase that names a concept ("years old") counts for both its words.
     */
    fun queryGroups(query: String): List<Set<String>> {
        val all = tokens(query)
        val content = all.filter { it !in QUERY_STOPWORDS }.ifEmpty { all }
        val franco = isFrancoQuestion(all)
        val groups = content.map { t ->
            (forms(t) + skeletons(t, franco) + conceptsOf(listOf(t)).flatMap { conceptTerms[it] }).toMutableSet()
        }
        content.zipWithNext().forEachIndexed { i, (a, b) ->
            conceptsByForm["$a $b"]?.forEach { c -> groups[i] += conceptTerms[c]; groups[i + 1] += conceptTerms[c] }
        }
        return groups
    }

    /**
     * Splits compound multi-question queries ("what is my profession and which programming language do I prefer?",
     * "Where do I live? What is my job?") into independent clause groups so each sub-question's memory is scored
     * against its own clause rather than diluted by the other sub-question's words. Only splits on `?`/`؟` or on
     * coordinating conjunctions followed by a new question cue ("and what/which/who/where/when/how/my", "وما/وايه/..."),
     * leaving single-topic phrases like "pasta and cheese" unsplit.
     */
    fun queryClauses(query: String): List<List<Set<String>>> {
        val rawSegments = query.split('?', '\u061F').map { it.trim() }.filter { it.isNotEmpty() }
        val clauses = mutableListOf<String>()
        for (segment in rawSegments) {
            clauses += splitCompoundQuestion(segment)
        }
        val grouped = clauses.map(::queryGroups).filter { it.isNotEmpty() }
        return grouped.ifEmpty { listOfNotNull(queryGroups(query).takeIf { it.isNotEmpty() }) }
    }

    private fun splitCompoundQuestion(segment: String): List<String> {
        val all = tokens(segment).toMutableList()
        if (all.size < 4) return listOf(segment)
        val out = mutableListOf<List<String>>()
        var start = 0
        var i = 1
        while (i < all.size) {
            val tok = all[i]
            val next = all.getOrNull(i + 1)
            val isSplitAnd = (tok == "and" || tok == "و") && next != null && next in CLAUSE_QUESTION_CUES
            val isArabicAttachedCue = tok.startsWith("و") && tok.length >= 3 && tok.removePrefix("و") in CLAUSE_QUESTION_CUES
            if (isSplitAnd && i > start && i + 1 < all.size) {
                val left = all.subList(start, i)
                val right = all.subList(i + 1, all.size)
                if (left.any { it !in QUERY_STOPWORDS } && right.any { it !in QUERY_STOPWORDS }) {
                    out += left.toList()
                    start = i + 1
                }
            } else if (isArabicAttachedCue && i > start) {
                val left = all.subList(start, i)
                val stripped = tok.removePrefix("و")
                val right = listOf(stripped) + all.subList(i + 1, all.size)
                if (left.any { it !in QUERY_STOPWORDS } && right.any { it !in QUERY_STOPWORDS }) {
                    out += left.toList()
                    all[i] = stripped
                    start = i
                }
            }
            i++
        }
        out += all.subList(start, all.size).toList()
        return out.map { it.joinToString(" ") }
    }

    private val CLAUSE_QUESTION_CUES: Set<String> = setOf(
        "what", "whats", "which", "who", "whom", "whose", "where", "when", "how", "why", "my",
        "ما", "ماذا", "ماهو", "ماهي", "ايه", "ايش", "وش", "شو", "شنو", "فين", "وين", "اين", "متي", "امتي", "كيف", "ازاي", "من", "هل",
    ).mapTo(hashSetOf(), ArabicNormalizer::normalizeText)

    /** Best coverage across [clauses] (equivalent to [coverage] when there is a single clause). */
    fun maxClauseCoverage(clauses: List<List<Set<String>>>, indexedText: String): Double {
        if (clauses.isEmpty()) return 0.0
        return clauses.maxOf { coverage(it, indexedText) }
    }

    /**
     * The share of a question's content words that a memory's indexed text answers, from 0 to 1. A memory that
     * shares one word with a long question ("make" in "how do I make béchamel pasta") is not about it; full-text
     * rank alone cannot tell, because rank orders matches and does not say whether any is good. A term of four
     * letters or more also matches the longer words it starts, as the full-text query does.
     */
    fun coverage(groups: List<Set<String>>, indexedText: String): Double {
        if (groups.isEmpty()) return 0.0
        val words = tokens(indexedText).toSet()
        val matched = groups.count { group ->
            group.any { term ->
                if (' ' in term) {
                    term in indexedText
                } else {
                    term in words || (term.length >= MIN_PREFIX && !isSkeleton(term) && words.any { it.startsWith(term) })
                }
            }
        }
        return matched.toDouble() / groups.size
    }

    /**
     * Consonant skeletons of a word, tagged so they only ever meet other skeletons. Arabic writes few vowels and the
     * dialects spell the same word many ways (فطار، فطور، كنفطر); Franco-Arabic writes it in Latin letters and digits
     * ("5alty" for "خالتي", "betshta8al" for "بتشتغل"). Both sides drop vowels and long vowels and fold letters that
     * the dialects and Franco spellings confuse (س ص ث, ت ط, د ض, ذ ز ظ, ه ح, ق غ), so "5alty" and "خالتي" both give
     * "خلت". An Arabic word's skeletons come from its light stems; a Franco word is read only when [franco] says the
     * text is Franco, so English words are never read as Arabic. Skeletons shorter than two letters are dropped.
     * (Final memory set 2, run 47541170747: 57 of 60 Franco questions and 20 of 60 Maghrebi ones found nothing.)
     */
    fun skeletons(token: String, franco: Boolean): Set<String> {
        val raw = when {
            token.any { it in '؀'..'ۿ' } -> forms(token).map(::arabicSkeleton)
            franco && token.any { it in 'a'..'z' } -> francoStems(token).map(::francoSkeleton)
            else -> emptyList()
        }
        return raw.filter { it.length >= MIN_SKELETON }.map { SKELETON_TAG + it }.toSet()
    }

    /** Whether [term] is a consonant skeleton from [skeletons]. */
    fun isSkeleton(term: String): Boolean = term.startsWith(SKELETON_TAG) && term.drop(SKELETON_TAG.length).any { it in '؀'..'ۿ' }

    /** A message is Franco-Arabic when a word mixes Latin letters with the digits Franco uses, or uses its common words. */
    fun isFrancoQuestion(tokens: List<String>): Boolean =
        tokens.any { hasFrancoDigit(it) } || tokens.count { it in FRANCO_MARKERS } >= 1 && tokens.none { it in ENGLISH_MARKERS }

    private fun hasFrancoDigit(token: String) = token.any { it in 'a'..'z' } && token.any { it in "2356789" }

    private fun arabicSkeleton(word: String): String {
        val body = word.removeSuffix("ه")
        return buildString { for (ch in body) foldArabic(ch)?.let(::append) }
    }

    private fun foldArabic(ch: Char): Char? = when (ch) {
        'ا', 'و', 'ي', 'ى', 'ء', 'ئ', 'ؤ', 'أ', 'إ', 'آ', 'ة' -> null
        'ص', 'ث' -> 'س'
        'ط' -> 'ت'
        'ض' -> 'د'
        'ذ', 'ظ' -> 'ز'
        'ه' -> 'ح'
        'غ' -> 'ق'
        else -> ch
    }

    /** The word and, for a verb, the word without the dialect prefix ("betshta8al" → "shta8al", "kankhdem" → "khdem"). */
    private fun francoStems(token: String): List<String> {
        val out = mutableListOf(token)
        FRANCO_PREFIXES.firstOrNull { token.startsWith(it) && token.length - it.length >= 3 }?.let { out += token.removePrefix(it) }
        return out
    }

    private fun francoSkeleton(word: String): String = buildString {
        var i = 0
        while (i < word.length) {
            val pair = if (i + 1 < word.length) word.substring(i, i + 2) else ""
            val digraph = FRANCO_DIGRAPHS[pair]
            if (digraph != null) {
                foldArabic(digraph)?.let(::append)
                i += 2
                continue
            }
            FRANCO_LETTERS[word[i]]?.let { foldArabic(it)?.let(::append) }
            i++
        }
    }

    private const val SKELETON_TAG = "sk"
    private const val MIN_SKELETON = 2
    private val FRANCO_DIGRAPHS = mapOf(
        "sh" to 'ش', "ch" to 'ش', "kh" to 'خ', "gh" to 'غ', "th" to 'ث', "dh" to 'ذ',
    )
    /** Latin letters and Franco digits as Arabic consonants; vowels, w and y (long vowels in Arabic) and 2 (hamza) drop. */
    private val FRANCO_LETTERS = mapOf(
        'b' to 'ب', 'p' to 'ب', 't' to 'ت', 'g' to 'ج', 'j' to 'ج', 'd' to 'د', 'r' to 'ر', 'z' to 'ز', 's' to 'س',
        'c' to 'ك', 'k' to 'ك', 'q' to 'ق', 'f' to 'ف', 'v' to 'ف', 'l' to 'ل', 'm' to 'م', 'n' to 'ن', 'h' to 'ه',
        'x' to 'ك', '3' to 'ع', '5' to 'خ', '6' to 'ط', '7' to 'ح', '8' to 'غ', '9' to 'ق',
    )
    private val FRANCO_PREFIXES = listOf("bet", "bit", "bey", "bt", "by", "ba", "be", "bi", "kan", "kat", "kay", "kn", "ha", "he", "hat", "h", "b", "el", "al")
    private val FRANCO_MARKERS = setOf(
        "ana", "enta", "enty", "elly", "ely", "eh", "eih", "ezay", "izay", "fein", "feen", "emta", "imta", "meen", "anhy",
        "mnein", "3andy", "beta3y", "bta3y", "dyali", "diali", "fel", "ma3", "wala", "keda", "kda", "shu", "sho", "shno",
        "wesh", "chno", "kifach", "fin", "lih", "leh", "3ala", "3la",
    )
    private val ENGLISH_MARKERS = setOf("the", "what", "which", "who", "where", "when", "how", "is", "are", "do", "does", "my", "your")

    private const val MIN_STEM = 3
    private const val MIN_PREFIX = 4
}
