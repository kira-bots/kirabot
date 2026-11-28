package dev.kira.core.common

import kotlin.test.Test
import kotlin.test.assertEquals

class SearchTextTest {
    @Test fun stripsHarakatAndTatweel() {
        assertEquals("محمد", SearchText.normalize("مُحَمَّد"))
        assertEquals("جميل", SearchText.normalize("جـــميل"))
        assertEquals("بسم الله", SearchText.normalize("بِسْمِ اللَّهِ"))
    }

    @Test fun unifiesLetterForms() {
        assertEquals("احمد", SearchText.normalize("أحمد"))
        assertEquals("اسلام", SearchText.normalize("إسلام"))
        assertEquals("مستشفي", SearchText.normalize("مستشفى"))
        assertEquals("مدرسه", SearchText.normalize("مدرسة"))
    }

    @Test fun leavesOtherScriptsAlone() {
        assertEquals("Café 2026 — ok", SearchText.normalize("Café 2026 — ok"))
    }
}
