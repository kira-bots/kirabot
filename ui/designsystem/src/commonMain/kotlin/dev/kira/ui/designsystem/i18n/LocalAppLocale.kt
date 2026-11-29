package dev.kira.ui.designsystem.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidedValue

/**
 * The locale compose string resources resolve against. Resources follow the platform locale, so Kira's in-app
 * language setting sets it here (the in-app language pattern from the Compose Multiplatform resources docs).
 */
expect object LocalAppLocale {
    val current: String @Composable get

    @Composable
    infix fun provides(value: String?): ProvidedValue<*>
}
