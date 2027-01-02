@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.kira.ui.designsystem.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.approval_hide_details
import dev.kira.ui.designsystem.resources.chat_automation_active_pill_fmt
import dev.kira.ui.designsystem.resources.chat_automation_stop_short
import dev.kira.ui.designsystem.resources.rich_details
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraMotion
import dev.kira.ui.kit.theme.KiraRadius
import dev.kira.ui.kit.theme.KiraSpacing
import org.jetbrains.compose.resources.stringResource

private val CardShape = RoundedCornerShape(19.dp)
private val ChipShape = RoundedCornerShape(12.dp)
private val SegmentedOuterShape = RoundedCornerShape(KiraRadius.m)
private val SegmentedInnerShape = RoundedCornerShape(8.dp)
private val NavItemShape = RoundedCornerShape(10.dp)
private val PillBadgeShape = RoundedCornerShape(999.dp)
private val EmptyStateShape = RoundedCornerShape(KiraRadius.l)
private val ErrorBannerShape = RoundedCornerShape(KiraRadius.m)

private val LocalSelectionColors = staticCompositionLocalOf<SelectionColors?> { null }

@Composable
fun KiraSelectionSurface(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSelectionColors provides selectionColors(), content = content)
}

/** App-owned surface roles above the native kit's semantic foreground colors. */
object KiraLayers {
    val canvas: Color @Composable get() = LocalSelectionColors.current?.paper ?: if (Kira.colors.isDark) Color(0xFF090D15) else Color(0xFFF3F5FA)
    val card: Color @Composable get() = LocalSelectionColors.current?.card ?: if (Kira.colors.isDark) Color(0xFF131A27) else Color.White
    val raised: Color @Composable get() = LocalSelectionColors.current?.track ?: if (Kira.colors.isDark) Color(0xFF1C2637) else Color.White
    val line: Color @Composable get() = LocalSelectionColors.current?.line ?: Kira.colors.onSurface.copy(alpha = if (Kira.colors.isDark) 0.105f else 0.115f)
}

/**
 * Inset surface with a hairline.
 */
@Composable
fun KiraCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = KiraLayers.card,
    borderColor: Color = KiraLayers.line,
    content: @Composable ColumnScope.() -> Unit,
) {
    val clickMod = if (onClick != null) {
        Modifier.kiraClickable(shape = CardShape, role = Role.Button, onClick = onClick)
    } else {
        Modifier
    }
    Surface(
        modifier = modifier.fillMaxWidth().then(clickMod),
        shape = CardShape,
        color = containerColor,
        shadowElevation = 0.dp,
        border = if (borderColor == Color.Transparent) null else BorderStroke(0.5.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 15.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

enum class KiraPillTone { NEUTRAL, ACCENT, SUCCESS, WARNING, DANGER }

/** Compact semantic status label with optional dot (borderless subtle tint). */
@Composable
fun KiraStatusPill(
    text: String,
    tone: KiraPillTone = KiraPillTone.NEUTRAL,
    showDot: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
    modifier: Modifier = Modifier,
    textDirection: TextDirection = TextDirection.Unspecified,
) {
    val fg = when (tone) {
        KiraPillTone.NEUTRAL -> Kira.colors.onSurfaceVariant
        KiraPillTone.ACCENT -> Kira.colors.primary
        KiraPillTone.SUCCESS -> Kira.colors.success
        KiraPillTone.WARNING -> Kira.colors.warning
        KiraPillTone.DANGER -> Kira.colors.danger
    }
    val bg = when (tone) {
        KiraPillTone.NEUTRAL -> Kira.colors.onSurface.copy(alpha = 0.065f)
        else -> fg.copy(alpha = if (Kira.colors.isDark) 0.14f else 0.10f)
    }
    // Preserve the semantic dot and tint when small text needs stronger contrast.
    val foreground = fg.luminance()
    val backdrop = bg.compositeOver(Kira.colors.surfaceVariant).luminance()
    val contrast = (maxOf(foreground, backdrop) + 0.05f) / (minOf(foreground, backdrop) + 0.05f)
    val labelColor = if (contrast >= 4.5f) fg else Kira.colors.onSurface
    Row(
        modifier = modifier
            .background(bg, CircleShape)
            .padding(horizontal = 9.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (showDot) {
            Box(modifier = Modifier.size(6.dp).background(fg, CircleShape))
        }
        Text(
            text = text,
            style = Kira.typography.caption.copy(
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                textDirection = textDirection,
            ),
            color = labelColor,
            maxLines = maxLines,
            overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
        )
    }
}

/** Lightweight filter/shortcut chip backed by NativeCmpKit [kiraClickable]. */
@Composable
fun KiraChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: KiraIconKind? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalSelectionColors.current
    val bg by animateColorAsState(
        targetValue = if (selected) {
            palette?.accentBg ?: Kira.colors.navPill
        } else {
            KiraLayers.card
        },
        animationSpec = tween(KiraMotion.SHORT_MS, easing = KiraMotion.EasingStandard),
        label = "chip-bg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) palette?.onAccent ?: Kira.colors.onNavPill else palette?.muted ?: Kira.colors.onSurfaceVariant,
        animationSpec = tween(KiraMotion.SHORT_MS, easing = KiraMotion.EasingStandard),
        label = "chip-fg",
    )
    val chipBorder = if (!selected) {
        Modifier.border(0.5.dp, KiraLayers.line, ChipShape)
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .kiraActionSemantics(label, Role.Button, selectedState = selected, onClick = onClick)
            .kiraClickable(
                shape = ChipShape,
                role = Role.Button,
                onClick = onClick,
            )
            .heightIn(min = 48.dp)
            .padding(vertical = 5.dp)
            .background(bg, ChipShape)
            .then(chipBorder)
            .padding(horizontal = 11.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) {
            KiraVectorIcon(kind = icon, tint = fg, size = 14.dp)
        }
        Text(
            text = label,
            style = Kira.typography.caption.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = fg,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

/**
 * Unified obsidian-navy (Dark) & cool-porcelain (Light) selection palette anchored by Kira Blue,
 * keeping `Choose a model`, `Thinking effort`, and segmented controls visually cohesive with
 * the rest of Kira (no clashing pitch-black/zinc or blinding white active blocks).
 */
@Immutable
class SelectionColors internal constructor(dark: Boolean) {
    val paper = if (dark) Color(0xFF0B0F19) else Color(0xFFF7F8FB)
    val card = if (dark) Color(0xFF131A27) else Color.White
    val track = if (dark) Color(0xFF1A2233) else Color(0xFFECEFF5)
    val line = if (dark) Color(0xFFFFFFFF).copy(alpha = 0.11f) else Color(0xFF111318).copy(alpha = 0.12f)
    val ink = if (dark) Color(0xFFF3F5F8) else Color(0xFF111318)
    val muted = if (dark) Color(0xFF9AA3B5) else Color(0xFF555B6B)
    val accentBg = if (dark) Color(0xFF2563EB) else Color(0xFF165DFC)
    val onAccent = Color.White
    val accentBorder = if (dark) Color(0xFF3B82F6) else Color(0xFF165DFC)
    val selectedCard = if (dark) Color(0xFF16243D) else Color(0xFFEEF4FF)
    val badgeBg = if (dark) Color(0xFF1E293B) else Color(0xFFEDF1F7)
    val badgeInk = if (dark) Color(0xFFCBD5E1) else Color(0xFF334155)
}

@Composable
fun selectionColors(): SelectionColors {
    val dark = Kira.colors.isDark
    return remember(dark) { SelectionColors(dark) }
}

/** Flat, low-profile segmented switcher backed by NativeCmpKit [kiraClickable]. */
@Composable
fun KiraSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    optionTagPrefix: String? = null,
    enabled: Boolean = true,
) {
    if (options.isEmpty()) return
    val measurer = rememberTextMeasurer()
    val caption = Kira.typography.caption.copy(fontWeight = FontWeight.Bold)
    val density = LocalDensity.current
    val naturalWidths = remember(options, density, measurer, caption) {
        options.map { label ->
            with(density) { maxOf(48.dp, measurer.measure(label, style = caption, softWrap = false).size.width.toDp() + 17.dp) }
        }
    }
    val palette = selectionColors()
    BoxWithConstraints(
        modifier
            .background(palette.track.copy(alpha = if (enabled) 1f else 0.55f), SegmentedOuterShape)
            .border(1.dp, palette.line.copy(alpha = if (enabled) 1f else 0.55f), SegmentedOuterShape)
            .padding(3.dp),
    ) {
        val available = maxWidth - 3.dp * (options.size - 1)
        val total = naturalWidths.fold(0.dp) { sum, width -> sum + width }
        if (total > available) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                options.indices.forEach { idx ->
                    SegmentedOptionCell(
                        label = options[idx],
                        selected = idx == selectedIndex,
                        palette = palette,
                        tag = optionTagPrefix?.let { "$it.$idx" },
                        enabled = enabled,
                        onClick = { onSelect(idx) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        } else {
            val equalWidth = available / options.size
            val extra = (available - total) / options.size
            val equalSegments = naturalWidths.all { it <= equalWidth }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                options.indices.forEach { idx ->
                    val weight = if (equalSegments) 1f else (naturalWidths[idx] + extra).value
                    SegmentedOptionCell(
                        label = options[idx],
                        selected = idx == selectedIndex,
                        palette = palette,
                        tag = optionTagPrefix?.let { "$it.$idx" },
                        enabled = enabled,
                        onClick = { onSelect(idx) },
                        modifier = Modifier.weight(weight),
                    )
                }
            }
        }
    }
}

@Composable
private fun SegmentedOptionCell(
    label: String,
    selected: Boolean,
    palette: SelectionColors,
    tag: String?,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tagMod = if (tag != null) Modifier.testTag(tag) else Modifier
    val textColor = (if (selected) palette.onAccent else palette.muted).copy(alpha = if (enabled) 1f else 0.55f)
    Box(
        modifier = modifier
            .then(tagMod)
            .kiraActionSemantics(label, Role.Tab, selectedState = selected, enabled = enabled, onClick = onClick)
            .kiraClickable(
                shape = SegmentedInnerShape,
                role = Role.Tab,
                enabled = enabled,
                onClick = onClick,
            )
            .heightIn(min = 48.dp)
            .then(
                if (selected) {
                    Modifier
                        .background(palette.accentBg.copy(alpha = if (enabled) 1f else 0.55f), SegmentedInnerShape)
                        .border(0.75.dp, palette.accentBorder.copy(alpha = if (enabled) 1f else 0.50f), SegmentedInnerShape)
                } else {
                    Modifier
                },
            )
            .padding(vertical = 7.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = Kira.typography.caption.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = textColor,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
        )
    }
}

/**
 * Slim desktop sidebar navigation row featuring the signature Cobalt active treatment.
 */
@Composable
fun KiraNavItem(
    label: String,
    icon: KiraIconKind,
    selected: Boolean,
    onClick: () -> Unit,
    badge: String? = null,
    modifier: Modifier = Modifier,
) {
    val bg by animateColorAsState(
        targetValue = if (selected) Kira.colors.navPill else Color.Transparent,
        animationSpec = tween(KiraMotion.SHORT_MS, easing = KiraMotion.EasingStandard),
        label = "nav-item-bg",
    )
    val fg = if (selected) Kira.colors.onNavPill else Kira.colors.onSurfaceVariant
    Row(
        modifier = modifier
            .fillMaxWidth()
            .kiraClickable(
                shape = NavItemShape,
                role = Role.Tab,
                contentDescriptionText = label,
                selectedState = selected,
                onClick = onClick,
            )
            .background(bg)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        KiraVectorIcon(kind = icon, tint = fg, size = 17.dp)
        Text(
            text = label,
            style = Kira.typography.label.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = fg,
            modifier = Modifier.weight(1f).clearAndSetSemantics {},
        )
        if (!badge.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .clip(PillBadgeShape)
                    .background(if (selected) Color.White.copy(alpha = 0.22f) else Kira.colors.navPill.copy(alpha = 0.16f))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            ) {
                Text(
                    text = badge,
                    style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = if (selected) Color.White else Kira.colors.primary,
                )
            }
        }
    }
}

@Immutable
data class KiraNavDestination(
    val testTag: String,
    val label: String,
    val icon: KiraIconKind,
    val selected: Boolean,
    val badgeDot: Boolean = false,
    val onClick: () -> Unit,
)

/** Clean circular icon button built on NativeCmpKit [KiraIconButton] / [AdaptiveIconButton]. */
@Composable
fun KiraCircleIconButton(
    icon: KiraIconKind,
    contentDescriptionText: String,
    onClick: () -> Unit,
    active: Boolean = false,
    filledPrimary: Boolean = false,
    filledDanger: Boolean = false,
    enabled: Boolean = true,
    sizeDp: Int = 36,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val bg = when {
        filledDanger -> colors.danger
        filledPrimary && enabled -> colors.navPill
        filledPrimary && !enabled -> colors.surfaceVariant
        active -> colors.navPill.copy(alpha = if (colors.isDark) 0.22f else 0.12f)
        else -> Color.Transparent
    }
    val tint = when {
        filledDanger -> colors.surface
        filledPrimary && enabled -> colors.onNavPill
        filledPrimary && !enabled -> colors.onSurface.copy(alpha = if (colors.isDark) 0.64f else 0.58f)
        active -> colors.primary
        else -> colors.onSurfaceVariant
    }

    val outerSize = if (compact) sizeDp.dp else maxOf(48, sizeDp).dp
    val iconScale = if (compact) 0.62f else 0.50f
    KiraPlainIconButton(
        contentDescription = contentDescriptionText,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(outerSize),
    ) {
        Box(
            modifier = Modifier.size(sizeDp.dp).background(bg, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            KiraVectorIcon(kind = icon, tint = tint, size = (sizeDp * iconScale).dp)
        }
    }
}

/** Clean editorial section header without heavy icon badges. */
@Composable
fun KiraSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: KiraIconKind? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s),
        ) {
            if (icon != null) {
                KiraVectorIcon(kind = icon, tint = Kira.colors.primary, size = 18.dp)
            }
            Text(
                text = title,
                modifier = Modifier.weight(1f).semantics { heading() },
                style = Kira.typography.title.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
                color = Kira.colors.onSurface,
            )
        }
        if (!subtitle.isNullOrBlank()) {
            Text(subtitle, modifier = Modifier.fillMaxWidth(), style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
        }
    }
}

/** Compact, calm, purposeful empty state (no giant boxed container or repeated orb). */
@Composable
fun KiraEmptyState(
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    icon: KiraIconKind = KiraIconKind.SPARKLES,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(EmptyStateShape)
            .background(Kira.colors.surfaceVariant.copy(alpha = 0.55f))
            .padding(horizontal = 20.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(Kira.colors.surfaceElevated),
            contentAlignment = Alignment.Center,
        ) {
            KiraVectorIcon(kind = icon, tint = Kira.colors.primary, size = 17.dp)
        }
        Text(
            text = title,
            style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
            color = Kira.colors.onSurface,
            textAlign = TextAlign.Center,
        )
        Text(
            text = subtitle,
            style = Kira.typography.caption,
            color = Kira.colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 320.dp),
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(4.dp))
            KiraPrimaryPillButton(text = actionLabel, onClick = onAction)
        }
    }
}

/** Compact semantic error banner with genuine retry/recovery action. */
@Composable
fun KiraErrorBanner(
    message: String,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** Test tag for the action, so UI workflows can press it without matching translated text. */
    retryTestTag: String? = null,
    detail: String? = null,
) {
    var showDetail by remember(message, detail) { mutableStateOf(false) }
    val isDark = Kira.colors.isDark
    val bannerSurface = Kira.colors.danger.copy(alpha = if (isDark) 0.09f else 0.06f).compositeOver(KiraLayers.card)
    val bannerBorder = Kira.colors.danger.copy(alpha = 0.17f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(ErrorBannerShape)
            .background(bannerSurface)
            .border(0.5.dp, bannerBorder, ErrorBannerShape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(18.dp).background(Kira.colors.danger.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
            Text("!", color = Kira.colors.danger, style = Kira.typography.caption.copy(fontWeight = FontWeight.Bold))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = message,
                style = Kira.typography.caption.copy(lineHeight = 18.sp, textDirection = TextDirection.Content),
                color = Kira.colors.onSurface,
            )
            if (!detail.isNullOrBlank()) {
                Row(
                    Modifier.kiraClickable(shape = ErrorBannerShape) { showDetail = !showDetail }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        stringResource(if (showDetail) Res.string.approval_hide_details else Res.string.rich_details),
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
                    KiraVectorIcon(
                        kind = if (showDetail) KiraIconKind.CHEVRON_UP else KiraIconKind.CHEVRON_DOWN,
                        tint = Kira.colors.onSurfaceVariant,
                        size = 11.dp,
                    )
                }
                if (showDetail) SelectionContainer {
                    Text(detail, style = Kira.typography.caption.copy(textDirection = TextDirection.Content), color = Kira.colors.onSurfaceVariant)
                }
            }
        }
        if (retryLabel != null && onRetry != null) {
            Text(
                text = retryLabel,
                style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = Kira.colors.danger,
                modifier = Modifier
                    .let { if (retryTestTag != null) it.testTag(retryTestTag) else it }
                    .background(Kira.colors.danger.copy(alpha = 0.10f), CircleShape)
                    .kiraClickable(shape = CircleShape, onClick = onRetry)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

val RoutineMessageGap = 16.dp

@Composable
fun KiraActiveRoutinePill(
    autoTitle: String,
    intervalLabel: String,
    onOpenAutomations: (() -> Unit)? = null,
    onStopChatAutomation: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .testTag("chat.active-automation-pill"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .let { m ->
                    if (onOpenAutomations != null) {
                        m.kiraClickable(shape = PillBadgeShape, role = Role.Button, onClick = onOpenAutomations)
                    } else {
                        m
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(colors.success, CircleShape),
            )
            Text(
                text = stringResource(
                    Res.string.chat_automation_active_pill_fmt,
                    autoTitle,
                    intervalLabel,
                ),
                style = Kira.typography.caption.copy(
                    fontWeight = FontWeight.Medium,
                    textDirection = TextDirection.Content,
                ),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onStopChatAutomation != null) {
            Text(
                text = stringResource(Res.string.chat_automation_stop_short),
                style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = colors.danger,
                modifier = Modifier
                    .background(colors.danger.copy(alpha = 0.075f), PillBadgeShape)
                    .kiraClickable(
                        shape = PillBadgeShape,
                        role = Role.Button,
                        onClick = onStopChatAutomation,
                    )
                    .padding(horizontal = 8.dp, vertical = 3.dp)
                    .testTag("chat.active-automation-pill.stop"),
            )
        }
    }
}
