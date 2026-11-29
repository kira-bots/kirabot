package dev.kira.ui.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Kira color system — Refined Obsidian Charcoal (Dark) & Cool Porcelain (Light)
 * anchored by a cohesive Electric Cobalt Blue accent matching the floating navigation pill.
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
    val surfaceElevated: Color = if (isDark) Color(0xFF1E2129) else Color(0xFFFFFFFF),
    val borderSubtle: Color = if (isDark) Color(0xFFFFFFFF).copy(alpha = 0.08f) else Color(0xFF111318).copy(alpha = 0.08f),
    val navSurface: Color = if (isDark) Color(0xFF1C1E24) else Color(0xFFFFFFFF),
    val navPill: Color = Color(0xFF165DFC),
    val onNavPill: Color = Color(0xFFFFFFFF),
    val navInactive: Color = if (isDark) Color(0xFF8F94A3) else Color(0xFF6B7182),
    val ctaSurface: Color = Color(0xFF165DFC),
    val onCtaSurface: Color = Color(0xFFFFFFFF),
) {
    companion object {
        val Light = KiraColors(
            surface = Color(0xFFF7F8FB),
            surfaceVariant = Color(0xFFECEFF5),
            onSurface = Color(0xFF111318),
            onSurfaceVariant = Color(0xFF555B6B),
            primary = Color(0xFF165DFC),
            onPrimary = Color(0xFFFFFFFF),
            accent = Color(0xFF1B4FD8),
            success = Color(0xFF147843),
            warning = Color(0xFF9A5404),
            danger = Color(0xFFC42B2B),
            outline = Color(0xFF6C7282),
            scrim = Color(0x88000000),
            isDark = false,
            surfaceElevated = Color(0xFFFFFFFF),
            borderSubtle = Color(0xFF111318).copy(alpha = 0.08f),
            navSurface = Color(0xFFFFFFFF),
            navPill = Color(0xFF165DFC),
            onNavPill = Color(0xFFFFFFFF),
            navInactive = Color(0xFF6B7182),
            ctaSurface = Color(0xFF165DFC),
            onCtaSurface = Color(0xFFFFFFFF),
        )
        val Dark = KiraColors(
            surface = Color(0xFF0B0C0F),
            surfaceVariant = Color(0xFF15171C),
            onSurface = Color(0xFFF3F5F8),
            onSurfaceVariant = Color(0xFF989EAC),
            primary = Color(0xFF6AA3FF),
            onPrimary = Color(0xFF08142B),
            accent = Color(0xFF8AB7FF),
            success = Color(0xFF4FD18B),
            warning = Color(0xFFF2B94B),
            danger = Color(0xFFF27272),
            outline = Color(0xFF6F7585),
            scrim = Color(0xB3000000),
            isDark = true,
            surfaceElevated = Color(0xFF1E2129),
            borderSubtle = Color(0xFFFFFFFF).copy(alpha = 0.08f),
            navSurface = Color(0xFF1C1E24),
            navPill = Color(0xFF165DFC),
            onNavPill = Color(0xFFFFFFFF),
            navInactive = Color(0xFF8F94A3),
            ctaSurface = Color(0xFF165DFC),
            onCtaSurface = Color(0xFFFFFFFF),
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

/** Refined corner radius scale 6/10/14/22. */
object KiraRadius {
    val s: Dp = 6.dp
    val m: Dp = 10.dp
    val l: Dp = 14.dp
    val xl: Dp = 22.dp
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
