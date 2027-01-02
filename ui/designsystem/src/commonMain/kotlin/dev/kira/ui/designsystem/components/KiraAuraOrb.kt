package dev.kira.ui.designsystem.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraMotion
import dev.kira.ui.kit.theme.KiraRadius
import dev.kira.ui.kit.theme.LocalKiraReducedMotion
import kotlin.math.PI
import kotlin.math.sin

private val VoiceRingScales = floatArrayOf(1.22f, 1.42f)
private val VoiceBarProfile = floatArrayOf(0.22f, 0.42f, 0.68f, 0.90f, 0.64f, 0.40f, 0.22f)
private val OrbHighlightColor = Color(0xFF7CB2FF)
private val OrbDepthColor = Color(0xFF0E3EC2)
private val ListRowShape = RoundedCornerShape(KiraRadius.m)
private val ListRowIconShape = RoundedCornerShape(11.dp)

/** Ultra-subtle 0.5.dp hairline divider for clean Apple-style grouped rows. */
@Composable
fun KiraDivider(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth().height(0.5.dp).background(KiraLayers.line))
}

/**
 * Whether [KiraVoiceVisualizer] runs its infinite pulse and wave animation: only for an active session, and never
 * with reduced motion. The idle orb is drawn from constants, yet until 2026-12-02 it still ran the transition, so
 * the idle Voice screen produced a new frame forever (wasted battery, and on iOS a constantly invalidated
 * accessibility tree: AXe reads took 9 s or more in ui run 46813955260).
 */
internal fun voiceVisualizerAnimates(active: Boolean, reducedMotion: Boolean): Boolean = active && !reducedMotion

/**
 * Refined Cobalt-Blue Voice Visualizer used selectively for Live Voice (never repeated on empty states).
 * - Idle: calm matte sphere with subtle cobalt rim and static balanced bars.
 * - Active (Connecting / Listening / Thinking / Speaking): luminous electric-cobalt radial core,
 *   restrained acoustic pulse rings, and crisp animated equalizer bars.
 */
@Composable
fun KiraVoiceVisualizer(
    active: Boolean,
    speaking: Boolean = false,
    size: Dp = 104.dp,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    // With reduced motion (AT-UI-03) the orb is drawn still, at the middle of its pulse. Idle draws nothing that
    // moves, so it runs no animation either (see [voiceVisualizerAnimates]).
    // Hold State<Float> references without reading .value during composition so animation reads stay in the draw phase.
    val pulseState: State<Float>?
    val wavePhaseState: State<Float>?
    if (voiceVisualizerAnimates(active = active, reducedMotion = LocalKiraReducedMotion.current)) {
        val infinite = rememberInfiniteTransition(label = "kira-voice")
        pulseState = infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1300, easing = KiraMotion.EasingStandard),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "voice-pulse",
        )
        wavePhaseState = infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = if (speaking) 720 else 1350, easing = KiraMotion.EasingStandard),
                repeatMode = RepeatMode.Restart,
            ),
            label = "voice-wave",
        )
    } else {
        pulseState = null
        wavePhaseState = null
    }

    val outerSize = size * 1.50f
    Box(modifier = modifier.size(outerSize), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val minDim = this.size.minDimension
                    val cx = this.size.width / 2f
                    val cy = this.size.height / 2f
                    val center = Offset(cx, cy)
                    val baseR = size.toPx() / 2f
                    val haloBrush = Brush.radialGradient(
                        colors = listOf(colors.navPill.copy(alpha = 0.30f), Color.Transparent),
                        center = center,
                        radius = (baseR * 1.52f).coerceAtLeast(1f),
                    )
                    val coreBrush = Brush.radialGradient(
                        colors = listOf(OrbHighlightColor, colors.navPill, OrbDepthColor),
                        center = Offset(cx - baseR * 0.22f, cy - baseR * 0.22f),
                        radius = (baseR * 1.35f).coerceAtLeast(1f),
                    )
                    val ringStroke = Stroke(width = 1.dp.toPx())
                    val idleRimStroke = Stroke(width = 1.5.dp.toPx())
                    val ringColors = Array(VoiceRingScales.size) { idx ->
                        colors.primary.copy(alpha = 0.24f - idx * 0.09f)
                    }
                    val idleCoreColor = colors.surfaceVariant
                    val idleOuterRingColor = colors.borderSubtle
                    val idleRimColor = colors.navPill.copy(alpha = 0.45f)
                    val barColor = if (active) Color.White.copy(alpha = 0.96f) else colors.primary.copy(alpha = 0.82f)
                    val minStroke = 2.dp.toPx()
                    val maxStroke = 3.6.dp.toPx()
                    val minHalfH = 2.5.dp.toPx()

                    onDrawBehind {
                        if (minDim <= 0f) return@onDrawBehind
                        val pulse = pulseState?.value ?: 0.5f
                        val wavePhase = wavePhaseState?.value ?: 0f
                        val pulseScale = 1f + if (active) pulse * 0.05f else 0f
                        val coreR = baseR * pulseScale

                        if (active) {
                            scale(scale = pulseScale, pivot = center) {
                                drawCircle(
                                    brush = haloBrush,
                                    radius = baseR * 1.52f,
                                    center = center,
                                )
                                for (idx in VoiceRingScales.indices) {
                                    drawCircle(
                                        color = ringColors[idx],
                                        radius = baseR * VoiceRingScales[idx],
                                        center = center,
                                        style = ringStroke,
                                    )
                                }
                                drawCircle(
                                    brush = coreBrush,
                                    radius = baseR,
                                    center = center,
                                )
                            }
                        } else {
                            drawCircle(
                                color = idleCoreColor,
                                radius = coreR,
                                center = center,
                            )
                            drawCircle(
                                color = idleOuterRingColor,
                                radius = coreR * 1.16f,
                                center = center,
                                style = ringStroke,
                            )
                            drawCircle(
                                color = idleRimColor,
                                radius = coreR,
                                center = center,
                                style = idleRimStroke,
                            )
                        }

                        val barCount = VoiceBarProfile.size
                        val span = coreR * 0.96f
                        val step = span / (barCount - 1)
                        val startX = cx - span / 2f
                        val strokeW = (coreR * 0.072f).coerceIn(minStroke, maxStroke)

                        for (i in 0 until barCount) {
                            val x = startX + i * step
                            val amp = if (active) {
                                0.50f + 0.50f * ((sin(wavePhase + i * 0.85f) + 1f) / 2f)
                            } else {
                                0.36f
                            }
                            val halfH = (coreR * 0.44f * VoiceBarProfile[i] * amp).coerceAtLeast(minHalfH)
                            drawLine(
                                color = barColor,
                                start = Offset(x, cy - halfH),
                                end = Offset(x, cy + halfH),
                                strokeWidth = strokeW,
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                },
        )
    }
}

/**
 * Clean borderless list row powered by NativeCmpKit [kiraClickable].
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
    titleMaxLines: Int = Int.MAX_VALUE,
    subtitleMaxLines: Int = Int.MAX_VALUE,
    runningContext: String? = null,
) {
    val clickMod = if (onClick != null) {
        Modifier.kiraClickable(
            shape = ListRowShape,
            role = Role.Button,
            onClick = onClick,
        )
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(clickMod)
            .heightIn(min = 48.dp)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (leadingIcon != null) {
            Box(Modifier.size(34.dp).background(iconTint.copy(alpha = 0.10f), ListRowIconShape), contentAlignment = Alignment.Center) {
                KiraVectorIcon(kind = leadingIcon, tint = iconTint, size = 18.dp)
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = Kira.typography.body.copy(
                    fontWeight = FontWeight.Medium,
                    textDirection = TextDirection.Content,
                ),
                color = Kira.colors.onSurface,
                textAlign = TextAlign.Start,
                maxLines = titleMaxLines,
                overflow = if (titleMaxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                    color = Kira.colors.onSurfaceVariant,
                    textAlign = TextAlign.Start,
                    maxLines = subtitleMaxLines,
                    overflow = if (subtitleMaxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (runningContext != null) KiraRunningPill(runningContext)
            if (!trailingText.isNullOrBlank()) {
                Text(trailingText, style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
            }
        }
        if (showChevron) {
            KiraVectorIcon(kind = KiraIconKind.CHEVRON_RIGHT, tint = Kira.colors.onSurfaceVariant, size = 15.dp)
        }
    }
}

/**
 * Semantic inline action strip powered by NativeCmpKit [kiraClickable].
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
            .kiraClickable(
                shape = ListRowShape,
                role = Role.Button,
                onClick = onClick,
            )
            .heightIn(min = 48.dp)
            .background(accent.copy(alpha = if (Kira.colors.isDark) 0.12f else 0.09f))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
            color = Kira.colors.onSurface,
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
