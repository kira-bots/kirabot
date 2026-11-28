package dev.kira.ui.onboarding

import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.stringsFor
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OnboardingStringsTest {
    @Test fun onboardingLanguagesSupportBothEnglishLtrAndArabicRtl() {
        val en = stringsFor(KiraLanguage.EN)
        val ar = stringsFor(KiraLanguage.AR)
        assertFalse(KiraLanguage.EN.isRtl)
        assertTrue(KiraLanguage.AR.isRtl)
        assertTrue(en.appName.isNotBlank())
        assertTrue(ar.appName.isNotBlank())
    }
}
