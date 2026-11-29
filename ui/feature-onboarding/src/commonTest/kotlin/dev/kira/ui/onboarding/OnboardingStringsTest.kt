package dev.kira.ui.onboarding

import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.KiraStrings
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OnboardingStringsTest {
    @Test fun onboardingLanguagesSupportBothEnglishLtrAndArabicRtl() {
        val en = KiraStrings.forLanguage(KiraLanguage.EN)
        val ar = KiraStrings.forLanguage(KiraLanguage.AR)
        assertFalse(KiraLanguage.EN.isRtl)
        assertTrue(KiraLanguage.AR.isRtl)
        assertTrue(en.appName.isNotBlank())
        assertTrue(ar.appName.isNotBlank())
    }
}
