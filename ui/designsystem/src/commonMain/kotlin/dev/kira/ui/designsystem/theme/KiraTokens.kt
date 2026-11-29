package dev.kira.ui.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Kira color system — Neutral Obsidian Charcoal (Dark) & Warm Alabaster Paper (Light)
 * with a single cohesive warm-amber brand accent and strict semantic state roles.
 *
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
    val surfaceElevated: Color = if (isDark) Color(0xFF212126) else Color(0xFFFFFFFF),
    val borderSubtle: Color = if (isDark) Color(0xFFFFFFFF).copy(alpha = 0.08f) else Color(0xFF141416).copy(alpha = 0.08f),
    val ctaSurface: Color = if (isDark) Color(0xFFF4F4F5) else Color(0xFF141416),
    val onCtaSurface: Color = if (isDark) Color(0xFF0E0E10) else Color(0xFFFAF9F7),
) {
    companion object {
        val Light = KiraColors(
            surface = Color(0xFFFAF9F7),
            surfaceVariant = Color(0xFFF1EFEA),
            onSurface = Color(0xFF141416),
            onSurfaceVariant = Color(0xFF5A5A64),
            primary = Color(0xFFB35216),
            onPrimary = Color(0xFFFFFFFF),
            accent = Color(0xFF8A4A1C),
            success = Color(0xFF1A7A44),
            warning = Color(0xFF945208),
            danger = Color(0xFFBE2A2A),
            outline = Color(0xFF70707A),
            scrim = Color(0x88000000),
            isDark = false,
            surfaceElevated = Color(0xFFFFFFFF),
            borderSubtle = Color(0xFF141416).copy(alpha = 0.08f),
            ctaSurface = Color(0xFF141416),
            onCtaSurface = Color(0xFFFAF9F7),
        )
        val Dark = KiraColors(
            surface = Color(0xFF0E0E10),
            surfaceVariant = Color(0xFF17171A),
            onSurface = Color(0xFFF4F4F5),
            onSurfaceVariant = Color(0xFF9E9EA8),
            primary = Color(0xFFF0A458),
            onPrimary = Color(0xFF1A1108),
            accent = Color(0xFFDEB67C),
            success = Color(0xFF56C987),
            warning = Color(0xFFF0B850),
            danger = Color(0xFFF27272),
            outline = Color(0xFF6F6F7A),
            scrim = Color(0xAD000000),
            isDark = true,
            surfaceElevated = Color(0xFF212126),
            borderSubtle = Color(0xFFFFFFFF).copy(alpha = 0.08f),
            ctaSurface = Color(0xFFF4F4F5),
            onCtaSurface = Color(0xFF0E0E10),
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

/** Restrained corner radius scale 6/10/14/20. */
object KiraRadius {
    val s: Dp = 6.dp
    val m: Dp = 10.dp
    val l: Dp = 14.dp
    val xl: Dp = 20.dp
}

/** Motion durations in milliseconds. With reduced motion, movement becomes a fade of [SHORT_MS]. */
object KiraMotion {
    const val SHORT_MS: Int = 120
    const val MEDIUM_MS: Int = 200
    const val LONG_MS: Int = 320
}

/** WCAG 2.x relative luminance and contrast ratio, enforced by [KiraContrastTest]. */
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
