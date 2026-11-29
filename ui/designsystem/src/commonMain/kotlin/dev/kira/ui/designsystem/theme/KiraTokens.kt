package dev.kira.ui.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Kira color roles — Obsidian Aurora (Dark) & Porcelain Iridescent (Light).
 * Text roles meet WCAG AA (4.5:1) on both surfaces and `onSurface` meets AAA (7:1);
 * `outline` meets the 3:1 non-text minimum. [KiraContrastTest] enforces this for both palettes.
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
    val surfaceElevated: Color = if (isDark) Color(0xFF171B28) else Color(0xFFFFFFFF),
    val borderSubtle: Color = outline.copy(alpha = if (isDark) 0.22f else 0.14f),
    val glowPrimary: Color = if (isDark) Color(0xFF7B61FF) else Color(0xFF8B7BFF),
    val glowSecondary: Color = if (isDark) Color(0xFF34D399) else Color(0xFF60B8FF),
    val glowTertiary: Color = if (isDark) Color(0xFF38BDF8) else Color(0xFFD896FF),
    val ctaSurface: Color = if (isDark) Color(0xFFFFFFFF) else Color(0xFF11131C),
    val onCtaSurface: Color = if (isDark) Color(0xFF090A10) else Color(0xFFFFFFFF),
) {
    companion object {
        val Light = KiraColors(
            surface = Color(0xFFF6F7FC),
            surfaceVariant = Color(0xFFFFFFFF),
            onSurface = Color(0xFF0F1221),
            onSurfaceVariant = Color(0xFF4F566B),
            primary = Color(0xFF5B45E8),
            onPrimary = Color(0xFFFFFFFF),
            accent = Color(0xFF0D7A64),
            success = Color(0xFF147A40),
            warning = Color(0xFF9A4A06),
            danger = Color(0xFFC22030),
            outline = Color(0xFF697288),
            scrim = Color(0x99000000),
            isDark = false,
            surfaceElevated = Color(0xFFFFFFFF),
            borderSubtle = Color(0xFF14182E).copy(alpha = 0.08f),
            glowPrimary = Color(0xFF8B7BFF),
            glowSecondary = Color(0xFF60B8FF),
            glowTertiary = Color(0xFFD998FF),
            ctaSurface = Color(0xFF11131C),
            onCtaSurface = Color(0xFFFFFFFF),
        )
        val Dark = KiraColors(
            surface = Color(0xFF07080D),
            surfaceVariant = Color(0xFF10131C),
            onSurface = Color(0xFFF6F7FB),
            onSurfaceVariant = Color(0xFFA0A8BE),
            primary = Color(0xFF9B8CFF),
            onPrimary = Color(0xFF0D0A24),
            accent = Color(0xFF5EE8A8),
            success = Color(0xFF52E59B),
            warning = Color(0xFFFCC84B),
            danger = Color(0xFFFF7A85),
            outline = Color(0xFF6F7890),
            scrim = Color(0xB3000000),
            isDark = true,
            surfaceElevated = Color(0xFF171B28),
            borderSubtle = Color(0xFFFFFFFF).copy(alpha = 0.09f),
            glowPrimary = Color(0xFF7B61FF),
            glowSecondary = Color(0xFF34D399),
            glowTertiary = Color(0xFF38BDF8),
            ctaSurface = Color(0xFFFFFFFF),
            onCtaSurface = Color(0xFF090A10),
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

/** Corner radius scale 8/14/22/28. */
object KiraRadius {
    val s: Dp = 8.dp
    val m: Dp = 14.dp
    val l: Dp = 22.dp
    val xl: Dp = 28.dp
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
