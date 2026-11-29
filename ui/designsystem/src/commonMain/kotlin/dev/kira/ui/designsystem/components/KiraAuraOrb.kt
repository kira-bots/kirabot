package dev.kira.ui.designsystem.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import kotlin.math.sin

/** Ultra-subtle 1.dp hairline divider replacing repeated boxed card outlines. */
@Composable
fun KiraDivider(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth().height(1.dp).background(Kira.colors.borderSubtle))
}

/**
 * Refined warm-amber Voice Visualizer used selectively for Live Voice (never repeated on empty states).
 * - Idle: calm, understated matte sphere with subtle amber rim.
 * - Active (Connecting / Listening / Thinking / Speaking): warm luminous core, restrained concentric
 *   pulse rings, and crisp animated equalizer bars.
 */
@Composable
fun KiraVoiceVisualizer(
    active: Boolean,
    speaking: Boolean = false,
    size: Dp = 104.dp,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val infinite = rememberInfiniteTransition(label = "kira-voice")
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (active) 1300 else 3600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "voice-pulse",
    )
    val wavePhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (speaking) 750 else 1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "voice-wave",
    )

    val outerSize = size * 1.55f
    Box(modifier = modifier.size(outerSize), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = this.size.width / 2f
            val cy = this.size.height / 2f
            val center = Offset(cx, cy)
            val baseR = size.toPx() / 2f
            val coreR = baseR * (1f + if (active) pulse * 0.05f else 0f)

            if (active) {
                // Restrained warm ambient halo & two subtle acoustic rings
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(colors.primary.copy(alpha = 0.28f), Color.Transparent),
                        center = center,
                        radius = coreR * 1.55f,
                    ),
                    radius = coreR * 1.55f,
                    center = center,
                )
                listOf(1.22f, 1.44f).forEachIndexed { idx, scale ->
                    drawCircle(
                        color = colors.primary.copy(alpha = 0.22f - idx * 0.08f),
                        radius = coreR * scale,
                        center = center,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
                // Warm luminous core inspired by Reference Image 3's amber orb
                val coreColors = if (colors.isDark) {
                    listOf(Color(0xFFFFD8A8), colors.primary, Color(0xFFB35216))
                } else {
                    listOf(Color(0xFFFFCF91), Color(0xFFE88635), colors.primary)
                }
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = coreColors,
                        center = Offset(cx - coreR * 0.22f, cy - coreR * 0.22f),
                        radius = coreR * 1.35f,
                    ),
                    radius = coreR,
                    center = center,
                )
            } else {
                // Calm resting ring when idle — communicates "not started yet" honestly
                drawCircle(
                    color = colors.surfaceVariant,
                    radius = coreR,
                    center = center,
                )
                drawCircle(
                    color = colors.borderSubtle,
                    radius = coreR * 1.18f,
                    center = center,
                    style = Stroke(width = 1.dp.toPx()),
                )
                drawCircle(
                    color = colors.primary.copy(alpha = 0.45f),
                    radius = coreR,
                    center = center,
                    style = Stroke(width = 1.5.dp.toPx()),
                )
            }

            // Centered minimalist equalizer bars
            val barCount = 7
            val span = coreR * 0.96f
            val step = span / (barCount - 1)
            val startX = cx - span / 2f
            val profile = listOf(0.22f, 0.42f, 0.68f, 0.90f, 0.64f, 0.40f, 0.22f)
            val strokeW = (coreR * 0.072f).coerceIn(2.dp.toPx(), 3.6.dp.toPx())
            val barColor = if (active) Color.White else colors.primary

            for (i in 0 until barCount) {
                val x = startX + i * step
                val amp = if (active) {
                    0.50f + 0.50f * ((sin(wavePhase + i * 0.85f) + 1f) / 2f)
                } else {
                    0.35f
                }
                val halfH = (coreR * 0.44f * profile[i] * amp).coerceAtLeast(2.5.dp.toPx())
                drawLine(
                    color = barColor.copy(alpha = if (active) 0.96f else 0.78f),
                    start = Offset(x, cy - halfH),
                    end = Offset(x, cy + halfH),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

/**
 * Clean borderless list row used across Chats, Search, Memory, Agents, Inbox, and Settings.
 * Relies on typography, alignment, and subtle hover/press structure instead of heavy card borders.
 */
@Composable
fun KiraListRow(
    title: String,
    subtitle: String? = null,
    leadingIcon: KiraIconKind? = null,
    iconTint: Color = Kira.colors.onSurfaceVariant,
    trailingText: String? = null,
    showChevron: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val clickMod = if (onClick != null) {
        Modifier
            .clip(RoundedCornerShape(KiraRadius.m))
            .clickable(onClick = onClick)
            .semantics { role = Role.Button; contentDescription = title }
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(clickMod)
            .padding(horizontal = 4.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (leadingIcon != null) {
            KiraVectorIcon(kind = leadingIcon, tint = iconTint, size = 18.dp)
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                color = Kira.colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = Kira.typography.caption,
                    color = Kira.colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!trailingText.isNullOrBlank()) {
            Text(
                text = trailingText,
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
                maxLines = 1,
            )
        }
        if (showChevron) {
            KiraVectorIcon(kind = KiraIconKind.CHEVRON_RIGHT, tint = Kira.colors.onSurfaceVariant, size = 15.dp)
        }
    }
}

/**
 * Semantic inline action strip (e.g. warning when no model route is configured, tapping straight to setup).
 * Never pretends an unconfigured state is a green success badge.
 */
@Composable
fun KiraActionBanner(
    text: String,
    actionLabel: String,
    tone: KiraPillTone = KiraPillTone.WARNING,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = when (tone) {
        KiraPillTone.WARNING -> Kira.colors.warning
        KiraPillTone.DANGER -> Kira.colors.danger
        KiraPillTone.SUCCESS -> Kira.colors.success
        KiraPillTone.ACCENT -> Kira.colors.primary
        KiraPillTone.NEUTRAL -> Kira.colors.onSurfaceVariant
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(KiraRadius.m))
            .background(accent.copy(alpha = if (Kira.colors.isDark) 0.12f else 0.09f))
            .clickable(onClick = onClick)
            .semantics { role = Role.Button; contentDescription = "$text $actionLabel" }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
            color = Kira.colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = actionLabel,
                style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = accent,
            )
            KiraVectorIcon(kind = KiraIconKind.CHEVRON_RIGHT, tint = accent, size = 13.dp)
        }
    }
}

/**
 * High-contrast primary pill button used sparingly for key actions (Onboarding CTA, Start Voice, Pair).
 */
@Composable
fun KiraPrimaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: KiraIconKind? = null,
    enabled: Boolean = true,
) {
    val bg = if (enabled) Kira.colors.ctaSurface else Kira.colors.surfaceElevated
    val fg = if (enabled) Kira.colors.onCtaSurface else Kira.colors.onSurfaceVariant
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { role = Role.Button; contentDescription = text }
            .padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) {
            KiraVectorIcon(kind = icon, tint = fg, size = 15.dp)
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
