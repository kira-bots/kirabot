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

    @Test fun questionWordsAreNotContent() {
        assertEquals(1, MultilingualTerms.queryGroups("Is there anything I don't eat?").size)
        assertEquals(1, MultilingualTerms.queryGroups("أنا بشتغل ايه؟").size)
    }
}
