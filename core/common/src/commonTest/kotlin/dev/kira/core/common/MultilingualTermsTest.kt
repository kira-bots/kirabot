package dev.kira.core.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MultilingualTermsTest {
    private fun indexed(text: String) = ArabicNormalizer.normalizeText(text) + " " + MultilingualTerms.indexText(text)

    @Test fun aQuestionInAnotherDialectMeetsTheMemoryThroughItsConcept() {
        val memory = indexed("I work as a pharmacist at a hospital.")
        for (question in listOf("شنو خدمتي؟", "ana bashta8al eh?", "ما هي وظيفتي؟", "What do I do for work?")) {
            assertEquals(1.0, MultilingualTerms.coverage(MultilingualTerms.queryGroups(question), memory), question)
        }
    }

    @Test fun aProfessionMakesAMemoryAboutWorkButNeverWidensAQuestion() {
        assertEquals(1.0, MultilingualTerms.coverage(MultilingualTerms.queryGroups("my job?"), indexed("I am an architect.")))
        assertEquals(1.0, MultilingualTerms.coverage(MultilingualTerms.queryGroups("شغلتي ايه؟"), indexed("هو مهندسًا")))
        // "pharmacist" in a question stays "pharmacist": it does not pull in every memory about work.
        assertFalse("work" in MultilingualTerms.queryTerms("who is the pharmacist"))
    }

    @Test fun oneSharedWordWithALongQuestionIsNotAnAnswer() {
        val cases = mapOf(
            "ازاي أعمل مكرونة بشاميل؟" to "أعمل مهندسًا معماريًا.",
            "ما هو أكبر كوكب في المجموعة الشمسية؟" to "درست في جامعة عين شمس.",
            "list three primary colours" to "My favourite colour is green.",
        )
        for ((question, memory) in cases) {
            val coverage = MultilingualTerms.coverage(MultilingualTerms.queryGroups(question), indexed(memory))
            assertTrue(coverage < 0.5, "$question → $memory: $coverage")
        }
    }

    @Test fun francoAndDialectSpellingsMeetTheArabicWordThroughItsConsonants() {
        val memory = indexed("خالتي بتشتغل مدرسة في مدرسة خاصة")
        assertEquals(1.0, MultilingualTerms.coverage(MultilingualTerms.queryGroups("5alty betshta8al eh?"), memory))
        // A Maghrebi verb and an Egyptian noun of the same root share the skeleton فتر.
        assertEquals(1.0, MultilingualTerms.coverage(MultilingualTerms.queryGroups("شنو كنفطر؟"), indexed("فطاري عادة فول وعيش")))
        assertTrue("sk" + "خلت" in MultilingualTerms.skeletons("5alty", franco = true))
        assertTrue("sk" + "خلت" in MultilingualTerms.skeletons("خالتي", franco = false))
    }

    @Test fun englishIsNeverReadAsFrancoAndSkeletonsAreNeverPrefixes() {
        assertTrue(MultilingualTerms.queryTerms("What watch do I wear?").none { MultilingualTerms.isSkeleton(it) })
        assertTrue(MultilingualTerms.queryTerms("my brother شغلته ايه؟").none { it.startsWith("sk") && it.drop(2).all { c -> c in 'a'..'z' } })
        // "ma3" (مع) must not reach "معلمة" through a prefix.
        val coverage = MultilingualTerms.coverage(MultilingualTerms.queryGroups("ana ba7eb al3ab eh ma3 sa7aby?"), indexed("عمتي سعاد تعمل معلمة لغة عربية"))
        assertTrue(coverage < 0.5, "$coverage")
    }

    @Test fun questionWordsAreNotContent() {
        assertEquals(1, MultilingualTerms.queryGroups("Is there anything I don't eat?").size)
        assertEquals(1, MultilingualTerms.queryGroups("أنا بشتغل ايه؟").size)
    }

    @Test fun compoundQuestionsMatchEachSubQuestionWithoutWideningSinglePhrases() {
        val compound = "Also from my memories, what is my profession and which programming language do I prefer?"
        val clauses = MultilingualTerms.queryClauses(compound)
        assertEquals(2, clauses.size, "compound question splits into two independent clauses")
        val jobMem = indexed("Works as a backend systems engineer in Cairo.")
        val langMem = indexed("Prefers Kotlin over Java for programming.")
        assertEquals(1.0, MultilingualTerms.maxClauseCoverage(clauses, jobMem))
        assertTrue(MultilingualTerms.maxClauseCoverage(clauses, langMem) >= 0.5)

        val singlePhrase = "how do I make pasta and cheese?"
        assertEquals(1, MultilingualTerms.queryClauses(singlePhrase).size, "ordinary 'and' noun phrase stays single clause")
        assertTrue(MultilingualTerms.maxClauseCoverage(MultilingualTerms.queryClauses(singlePhrase), indexed("I make coffee every morning.")) < 0.5)
    }
}
