package dev.kira.ui.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Kira color roles (UI plan §2). Text roles meet
 * WCAG AA (4.5:1) on both surfaces and `onSurface` meets AAA (7:1); `outline` meets the 3:1 non-text minimum.
 * [KiraContrastTest] enforces this for both palettes.
 */
@Immutable
data class KiraColors(
    val surface: Color,
    val surfaceVariant: Color,
    val onSurface: Color,
    val onSurfaceVariant: Color,
    val primary: Color,
    val onPrimary: Color,
    val accent: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val outline: Color,
    val scrim: Color,
    val isDark: Boolean,
    val surfaceElevated: Color = if (isDark) Color(0xFF1B1F2C) else Color(0xFFFFFFFF),
    val borderSubtle: Color = outline.copy(alpha = if (isDark) 0.22f else 0.18f),
) {
    companion object {
        val Light = KiraColors(
            surface = Color(0xFFF9FAFB),
            surfaceVariant = Color(0xFFF1F3F7),
            onSurface = Color(0xFF111318),
            onSurfaceVariant = Color(0xFF4B5262),
            primary = Color(0xFF4338CA),
            onPrimary = Color(0xFFFFFFFF),
            accent = Color(0xFF0F766E),
            success = Color(0xFF15803D),
            warning = Color(0xFF92400E),
            danger = Color(0xFFB91C1C),
            outline = Color(0xFF6B7280),
            scrim = Color(0x99000000),
            isDark = false,
            surfaceElevated = Color(0xFFFFFFFF),
            borderSubtle = Color(0xFF111318).copy(alpha = 0.09f),
        )
        val Dark = KiraColors(
            surface = Color(0xFF0B0D12),
            surfaceVariant = Color(0xFF141720),
            onSurface = Color(0xFFF2F4F8),
            onSurfaceVariant = Color(0xFF9CA3B5),
            primary = Color(0xFF8B9AFF),
            onPrimary = Color(0xFF0D154A),
            accent = Color(0xFF38D9C0),
            success = Color(0xFF4ADE80),
            warning = Color(0xFFFBBF24),
            danger = Color(0xFFF87171),
            outline = Color(0xFF6E768A),
            scrim = Color(0xB3000000),
            isDark = true,
            surfaceElevated = Color(0xFF1B1F2C),
            borderSubtle = Color(0xFFFFFFFF).copy(alpha = 0.09f),
        )
    }
}

/** Spacing scale 4/8/12/16/24/32. */
object KiraSpacing {
    val xs: Dp = 4.dp
    val s: Dp = 8.dp
    val m: Dp = 12.dp
    val l: Dp = 16.dp
    val xl: Dp = 24.dp
    val xxl: Dp = 32.dp
}

/** Corner radius scale 6/10/16/24. */
object KiraRadius {
    val s: Dp = 6.dp
    val m: Dp = 10.dp
    val l: Dp = 16.dp
    val xl: Dp = 24.dp
}

/** Motion durations in milliseconds. With reduced motion, movement becomes a fade of [short]. */
object KiraMotion {
    const val SHORT_MS: Int = 120
    const val MEDIUM_MS: Int = 200
    const val LONG_MS: Int = 320
}

/** WCAG 2.x relative luminance and contrast ratio, used by the token tests and by runtime checks on custom colors. */
object KiraContrast {
    fun luminance(color: Color): Double {
        fun channel(c: Float): Double = if (c <= 0.04045f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    fun ratio(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }
}
