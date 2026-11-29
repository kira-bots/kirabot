package dev.kira.ui.designsystem.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraRadius
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Full-bleed atmospheric backdrop with subtle dual-source aurora radial glow on top of [Kira.colors.surface].
 * - Dark mode: deep obsidian carbon-night with subtle luminous emerald-mint & indigo-violet top aura.
 * - Light mode: airy porcelain mist with soft pastel lavender & sky-blue iridescent top wash.
 */
@Composable
fun KiraAtmosphericCanvas(
    modifier: Modifier = Modifier,
    topGlowAlpha: Float = 1f,
    centerGlow: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = Kira.colors
    Box(modifier = modifier.fillMaxSize().background(colors.surface)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val baseAlpha = (if (colors.isDark) 0.22f else 0.18f) * topGlowAlpha
            val secondaryAlpha = (if (colors.isDark) 0.16f else 0.15f) * topGlowAlpha

            if (centerGlow) {
                // Centered halo for Voice & Hero screens
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(colors.glowPrimary.copy(alpha = baseAlpha * 1.25f), Color.Transparent),
                        center = Offset(w * 0.50f, h * 0.36f),
                        radius = w.coerceAtLeast(h) * 0.62f,
                    ),
                    radius = w.coerceAtLeast(h) * 0.62f,
                    center = Offset(w * 0.50f, h * 0.36f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(colors.glowSecondary.copy(alpha = secondaryAlpha), Color.Transparent),
                        center = Offset(w * 0.62f, h * 0.44f),
                        radius = w.coerceAtLeast(h) * 0.45f,
                    ),
                    radius = w.coerceAtLeast(h) * 0.45f,
                    center = Offset(w * 0.62f, h * 0.44f),
                )
            } else {
                // Soft top-left & top-right aurora wash
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(colors.glowSecondary.copy(alpha = baseAlpha), Color.Transparent),
                        center = Offset(w * 0.18f, h * 0.04f),
                        radius = w * 0.85f,
                    ),
                    radius = w * 0.85f,
                    center = Offset(w * 0.18f, h * 0.04f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(colors.glowPrimary.copy(alpha = secondaryAlpha), Color.Transparent),
                        center = Offset(w * 0.86f, h * 0.08f),
                        radius = w * 0.78f,
                    ),
                    radius = w * 0.78f,
                    center = Offset(w * 0.86f, h * 0.08f),
                )
                if (!colors.isDark) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(colors.glowTertiary.copy(alpha = secondaryAlpha * 0.85f), Color.Transparent),
                            center = Offset(w * 0.50f, h * 0.0f),
                            radius = w * 0.65f,
                        ),
                        radius = w * 0.65f,
                        center = Offset(w * 0.50f, h * 0.0f),
                    )
                }
            }
        }
        content()
    }
}

/**
 * Signature 3D luminous iridescent Kira AI Orb:
 * multi-layer radial glow, glossy specular highlight, optional concentric sonar rings + orbiting micro-dots,
 * and optional crisp centered equalizer waveform bars for Live Voice.
 */
@Composable
fun KiraAuraOrb(
    size: Dp = 88.dp,
    active: Boolean = false,
    showWaveform: Boolean = false,
    showRings: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val infinite = rememberInfiniteTransition(label = "kira-orb")
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (active) 1400 else 3200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "orb-pulse",
    )
    val wavePhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (active) 900 else 2800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "orb-wave",
    )

    val outerSize = if (showRings) size * 1.85f else size * 1.25f

    Box(modifier = modifier.size(outerSize), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = this.size.width / 2f
            val cy = this.size.height / 2f
            val center = Offset(cx, cy)
            val coreR = (size.toPx() / 2f) * (1f + pulse * (if (active) 0.045f else 0.02f))

            // Ambient soft halo around the sphere
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        colors.glowPrimary.copy(alpha = if (active) 0.42f else 0.28f),
                        colors.glowSecondary.copy(alpha = if (active) 0.22f else 0.12f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = coreR * (if (showRings) 1.72f else 1.32f),
                ),
                radius = coreR * (if (showRings) 1.72f else 1.32f),
                center = center,
            )

            // Concentric sonar rings & orbiting accent dots (Voice mode)
            if (showRings) {
                val ringColor = if (colors.isDark) colors.primary else colors.glowPrimary
                listOf(1.24f, 1.48f, 1.72f).forEachIndexed { idx, scale ->
                    val r = coreR * scale
                    val alpha = (if (active) 0.28f else 0.16f) * (1f - idx * 0.25f)
                    drawCircle(
                        color = ringColor.copy(alpha = alpha),
                        radius = r,
                        center = center,
                        style = Stroke(width = 1.2.dp.toPx()),
                    )
                }
                // Three subtle orbiting light beads on outer rings
                listOf(
                    Triple(1.48f, -0.75f, colors.glowSecondary),
                    Triple(1.72f, 0.55f, colors.glowPrimary),
                    Triple(1.48f, 2.55f, colors.glowTertiary),
                ).forEach { (ringScale, angleOffset, dotColor) ->
                    val angle = angleOffset + wavePhase * (if (active) 0.35f else 0.08f)
                    val dx = cx + cos(angle) * coreR * ringScale
                    val dy = cy + sin(angle) * coreR * ringScale
                    drawCircle(
                        color = dotColor.copy(alpha = 0.72f),
                        radius = 3.dp.toPx(),
                        center = Offset(dx, dy),
                    )
                }
            }

            // Main 3D iridescent gradient sphere
            val sphereColors = if (colors.isDark) {
                listOf(
                    Color(0xFFE0ECFF),
                    colors.glowTertiary,
                    colors.glowPrimary,
                    Color(0xFF3E299E),
                )
            } else {
                listOf(
                    Color(0xFFFFFFFF),
                    colors.glowTertiary,
                    colors.glowPrimary,
                    colors.glowSecondary,
                )
            }
            drawCircle(
                brush = Brush.radialGradient(
                    colors = sphereColors,
                    center = Offset(cx - coreR * 0.28f, cy - coreR * 0.28f),
                    radius = coreR * 1.45f,
                ),
                radius = coreR,
                center = center,
            )

            // Secondary emerald/cyan inner luminescence at bottom-right
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        colors.glowSecondary.copy(alpha = if (colors.isDark) 0.72f else 0.55f),
                        Color.Transparent,
                    ),
                    center = Offset(cx + coreR * 0.36f, cy + coreR * 0.34f),
                    radius = coreR * 0.92f,
                ),
                radius = coreR,
                center = center,
            )

            // Crisp glossy rim + top-left specular highlight
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = if (colors.isDark) 0.52f else 0.75f),
                        Color.Transparent,
                    ),
                    center = Offset(cx - coreR * 0.34f, cy - coreR * 0.36f),
                    radius = coreR * 0.56f,
                ),
                radius = coreR,
                center = center,
            )
            drawCircle(
                color = Color.White.copy(alpha = if (colors.isDark) 0.28f else 0.65f),
                radius = coreR,
                center = center,
                style = Stroke(width = 1.2.dp.toPx()),
            )

            // Centered crisp equalizer waveform bars (for Voice Assistant orb)
            if (showWaveform) {
                val barCount = 9
                val totalSpan = coreR * 1.18f
                val step = totalSpan / (barCount - 1)
                val startX = cx - totalSpan / 2f
                val baseProfile = listOf(0.16f, 0.28f, 0.42f, 0.62f, 0.84f, 0.56f, 0.38f, 0.26f, 0.16f)
                val strokeW = (coreR * 0.065f).coerceIn(2.dp.toPx(), 4.dp.toPx())

                for (i in 0 until barCount) {
                    val x = startX + i * step
                    val mod = if (active) {
                        0.55f + 0.45f * sin(wavePhase + i * 0.72f).coerceIn(-1f, 1f) * 0.5f + 0.25f
                    } else {
                        0.85f + 0.15f * sin(wavePhase + i * 0.55f)
                    }
                    val halfH = (coreR * 0.52f * baseProfile[i] * mod).coerceAtLeast(3.dp.toPx())
                    drawLine(
                        color = Color.White.copy(alpha = 0.96f),
                        start = Offset(x, cy - halfH),
                        end = Offset(x, cy + halfH),
                        strokeWidth = strokeW,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}

/**
 * High-contrast flagship pill CTA button (crisp white pill in Dark mode, obsidian pill in Light mode).
 */
@Composable
fun KiraHeroPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: KiraIconKind? = null,
    enabled: Boolean = true,
) {
    val bg = if (enabled) Kira.colors.ctaSurface else Kira.colors.outline.copy(alpha = 0.25f)
    val fg = if (enabled) Kira.colors.onCtaSurface else Kira.colors.onSurfaceVariant
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { role = Role.Button; contentDescription = text },
        shape = RoundedCornerShape(999.dp),
        color = bg,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            if (icon != null) {
                KiraVectorIcon(kind = icon, tint = fg, size = 16.dp)
            }
            Text(
                text = text,
                style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 2x2 glassmorphic quick-action tile inspired by flagship dark & light AI dashboards.
 */
@Composable
fun KiraGlassTile(
    title: String,
    subtitle: String,
    icon: KiraIconKind,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(KiraRadius.l)
    val surfaceBg = if (Kira.colors.isDark) {
        Kira.colors.surfaceVariant.copy(alpha = 0.88f)
    } else {
        Kira.colors.surfaceElevated
    }
    Surface(
        modifier = modifier
            .clip(shape)
            .clickable(onClick = onClick)
            .semantics { role = Role.Button; contentDescription = title },
        shape = shape,
        color = surfaceBg,
        border = BorderStroke(1.dp, Kira.colors.borderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(accentColor.copy(alpha = if (Kira.colors.isDark) 0.16f else 0.12f))
                    .border(1.dp, accentColor.copy(alpha = 0.26f), RoundedCornerShape(11.dp)),
                contentAlignment = Alignment.Center,
            ) {
                KiraVectorIcon(kind = icon, tint = accentColor, size = 18.dp)
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = title,
                    style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                    color = Kira.colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = Kira.typography.caption,
                    color = Kira.colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Clean floating Explore-style list row with tinted icon badge, title + subtitle, and trailing arrow.
 */
@Composable
fun KiraExploreRow(
    title: String,
    subtitle: String,
    icon: KiraIconKind,
    accentColor: Color,
    onClick: () -> Unit,
    trailingBadge: String? = null,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(20.dp)
    val surfaceBg = if (Kira.colors.isDark) {
        Kira.colors.surfaceVariant.copy(alpha = 0.88f)
    } else {
        Kira.colors.surfaceElevated
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick)
            .semantics { role = Role.Button; contentDescription = title },
        shape = shape,
        color = surfaceBg,
        border = BorderStroke(1.dp, Kira.colors.borderSubtle),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(accentColor.copy(alpha = if (Kira.colors.isDark) 0.16f else 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                KiraVectorIcon(kind = icon, tint = accentColor, size = 19.dp)
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                    color = Kira.colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = Kira.typography.caption,
                    color = Kira.colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!trailingBadge.isNullOrBlank()) {
                KiraStatusPill(trailingBadge, tone = KiraPillTone.ACCENT)
            }
            KiraVectorIcon(
                kind = KiraIconKind.CHEVRON_RIGHT,
                tint = Kira.colors.onSurfaceVariant,
                size = 16.dp,
            )
        }
    }
}
