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
) {
    companion object {
        val Light = KiraColors(
            surface = Color(0xFFF8F9FC),
            surfaceVariant = Color(0xFFECEEF4),
            onSurface = Color(0xFF1A1C20),
            onSurfaceVariant = Color(0xFF44474F),
            primary = Color(0xFF3446C9),
            onPrimary = Color(0xFFFFFFFF),
            accent = Color(0xFF00696E),
            success = Color(0xFF1E6B35),
            warning = Color(0xFF7A5900),
            danger = Color(0xFFB3261E),
            outline = Color(0xFF74777F),
            scrim = Color(0x99000000),
            isDark = false,
        )
        val Dark = KiraColors(
            surface = Color(0xFF111318),
            surfaceVariant = Color(0xFF1D2027),
            onSurface = Color(0xFFE3E5EB),
            onSurfaceVariant = Color(0xFFC4C6D0),
            primary = Color(0xFFB9C3FF),
            onPrimary = Color(0xFF142283),
            accent = Color(0xFF4FD8DE),
            success = Color(0xFF7DDA94),
            warning = Color(0xFFF2C14E),
            danger = Color(0xFFF2B8B5),
            outline = Color(0xFF8E9099),
            scrim = Color(0x99000000),
            isDark = true,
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
