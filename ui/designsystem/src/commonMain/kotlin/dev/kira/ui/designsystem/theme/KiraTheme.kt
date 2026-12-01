package dev.kira.ui.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Proportional editorial type scale tuned for both English and Arabic readability:
 * display 22, title 17, body 15/22, label 13.5, caption 12.
 */
@Immutable
data class KiraTypography(
    val display: TextStyle = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp),
    val title: TextStyle = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    val body: TextStyle = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
    val label: TextStyle = TextStyle(fontSize = 13.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
    val caption: TextStyle = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal),
)

val LocalKiraColors = staticCompositionLocalOf { KiraColors.Dark }
val LocalKiraTypography = staticCompositionLocalOf { KiraTypography() }

/** Accessors for the current theme, in the style of `MaterialTheme`. */
object Kira {
    val colors: KiraColors
        @Composable @ReadOnlyComposable get() = LocalKiraColors.current
    val typography: KiraTypography
        @Composable @ReadOnlyComposable get() = LocalKiraTypography.current
}

/**
 * The Kira theme. Provides Kira design tokens and maps them cleanly onto Material 3 for NativeCmpKit actuals.
 */
@Composable
fun KiraTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors = if (dark) KiraColors.Dark else KiraColors.Light
    val typography = remember { KiraTypography() }
    val scheme = remember(colors) { colors.toMaterial() }
    val material = remember(typography) {
        Typography(
            headlineSmall = typography.display,
            titleLarge = typography.title,
            titleMedium = typography.title.copy(fontSize = 15.5.sp),
            bodyLarge = typography.body,
            bodyMedium = typography.body.copy(fontSize = 14.sp),
            labelLarge = typography.label,
            labelMedium = typography.caption,
            bodySmall = typography.caption,
        )
    }
    val reducedMotion = systemReducesMotion()
    CompositionLocalProvider(
        LocalKiraColors provides colors,
        LocalKiraTypography provides typography,
        LocalKiraReducedMotion provides reducedMotion,
    ) {
        MaterialTheme(colorScheme = scheme, typography = material, content = content)
    }
}

private fun KiraColors.toMaterial() = if (isDark) {
    darkColorScheme(
        primary = primary, onPrimary = onPrimary, secondary = accent, tertiary = accent,
        background = surface, onBackground = onSurface, surface = surface, onSurface = onSurface,
        surfaceVariant = surfaceVariant, onSurfaceVariant = onSurfaceVariant, error = danger,
        outline = outline, scrim = scrim, surfaceContainer = surfaceVariant, surfaceContainerHigh = surfaceElevated,
    )
} else {
    lightColorScheme(
        primary = primary, onPrimary = onPrimary, secondary = accent, tertiary = accent,
        background = surface, onBackground = onSurface, surface = surface, onSurface = onSurface,
        surfaceVariant = surfaceVariant, onSurfaceVariant = onSurfaceVariant, error = danger,
        outline = outline, scrim = scrim, surfaceContainer = surfaceVariant, surfaceContainerHigh = surfaceElevated,
    )
}
