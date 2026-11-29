package dev.kira.ui.onboarding

import dev.kira.ui.designsystem.i18n.KiraLanguage
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OnboardingStringsTest {
    @Test fun onboardingLanguagesSupportBothEnglishLtrAndArabicRtl() {
        assertFalse(KiraLanguage.EN.isRtl)
        assertTrue(KiraLanguage.AR.isRtl)
        assertTrue(KiraLanguage.entries.all { it.tag.isNotBlank() })
    }
}
