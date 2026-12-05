package dev.kira.core.common

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** New phrasings, not taken from any evaluation set. */
class SelfReferenceTest {
    @Test fun arabicAndFrancoQuestionsAboutTheUserAreRecognized() {
        listOf(
            "شكون الصاحب ديالي لي كيسكن فالرباط؟", // Maghrebi "my" as a word
            "وش أحب أطبخ؟", // Gulf first-person verb
            "بقرا كتب ايه؟", // Egyptian first-person verb
            "مين دكتورتي؟", // possessive suffix
            "ما اسم مدرستنا؟", // "our"
            "kanskon fin?", // Maghrebi Franco verb
            "fein beyty?", // Franco possessive
            "ana mawloud emta?",
            "خالتي ساكنة فين؟", // a family word that carries "my"
            "teta bt7eb eh?",
            "شو الأغنية اللي بسمعها كل يوم؟", // a first-person verb after "that", in a longer question
            "وين السفرة اللي حجزتها؟", // a past verb with an object, after "that"
        ).forEach { assertTrue(SelfReference.refersToSelf(it), it) }
    }

    @Test fun generalQuestionsAndRequestsAreNot() {
        listOf(
            "ما عاصمة أستراليا؟", // a place name that starts like a first-person verb
            "ازاي اعمل كيكة؟", // "how do I make", as the router treats it in English
            "اشرحلي نظرية النسبية؟", // an imperative with "to me"
            "اخبارك ايه؟",
            "ايه هي اسباب الصداع؟",
            "ما هي أكبر دولة في العالم؟",
            "el gaw 3amel eh?",
            "what is the capital of egypt?",
        ).forEach { assertFalse(SelfReference.refersToSelf(it), it) }
    }
}
