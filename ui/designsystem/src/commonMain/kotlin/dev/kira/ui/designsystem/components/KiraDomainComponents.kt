package dev.kira.ui.designsystem.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraRadius
import dev.kira.ui.designsystem.theme.KiraSpacing

/** Elevated glassmorphic Kira card with generous corners and luminous hairline border. */
@Composable
fun KiraCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = if (Kira.colors.isDark) Kira.colors.surfaceVariant.copy(alpha = 0.88f) else Kira.colors.surfaceElevated,
    borderColor: Color = Kira.colors.borderSubtle,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(KiraRadius.l)
    val clickMod = if (onClick != null) Modifier.clip(shape).clickable(onClick = onClick) else Modifier
    Surface(
        modifier = modifier.fillMaxWidth().then(clickMod),
        shape = shape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(KiraSpacing.s),
            content = content,
        )
    }
}

enum class KiraPillTone { NEUTRAL, ACCENT, SUCCESS, WARNING, DANGER }

/** Compact floating pill badge with optional live indicator dot and WCAG-AA contrast roles. */
@Composable
fun KiraStatusPill(
    text: String,
    tone: KiraPillTone = KiraPillTone.NEUTRAL,
    showDot: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val fg = when (tone) {
        KiraPillTone.NEUTRAL -> Kira.colors.onSurfaceVariant
        KiraPillTone.ACCENT -> Kira.colors.accent
        KiraPillTone.SUCCESS -> Kira.colors.success
        KiraPillTone.WARNING -> Kira.colors.warning
        KiraPillTone.DANGER -> Kira.colors.danger
    }
    val bg = when (tone) {
        KiraPillTone.NEUTRAL -> if (Kira.colors.isDark) Kira.colors.surfaceElevated.copy(alpha = 0.85f) else Kira.colors.surface
        else -> fg.copy(alpha = if (Kira.colors.isDark) 0.14f else 0.11f)
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.dp, if (tone == KiraPillTone.NEUTRAL) Kira.colors.borderSubtle else fg.copy(alpha = 0.28f), RoundedCornerShape(999.dp))
            .padding(horizontal = 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showDot) {
            Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(fg))
        }
        Text(
            text = text,
            style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Interactive capsule chip for filters, quick modes, and toggles. */
@Composable
fun KiraChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: KiraIconKind? = null,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(999.dp)
    val bg = if (selected) {
        Kira.colors.primary.copy(alpha = if (Kira.colors.isDark) 0.22f else 0.12f)
    } else {
        if (Kira.colors.isDark) Kira.colors.surfaceElevated.copy(alpha = 0.72f) else Kira.colors.surface
    }
    val fg = if (selected) Kira.colors.primary else Kira.colors.onSurfaceVariant
    val border = if (selected) Kira.colors.primary.copy(alpha = 0.45f) else Kira.colors.borderSubtle
    Row(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .clickable(onClick = onClick)
            .semantics { role = Role.Button; contentDescription = label }
            .padding(horizontal = 13.dp, vertical = 7.dp),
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
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Smooth pill segmented switcher for workspaces, languages, or policies. */
@Composable
fun KiraSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    optionTagPrefix: String? = null,
) {
    val outerShape = RoundedCornerShape(999.dp)
    val innerShape = RoundedCornerShape(999.dp)
    Row(
        modifier = modifier
            .clip(outerShape)
            .background(if (Kira.colors.isDark) Kira.colors.surface.copy(alpha = 0.85f) else Kira.colors.surface)
            .border(1.dp, Kira.colors.borderSubtle, outerShape)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            val tagMod = if (optionTagPrefix != null) Modifier.testTag("$optionTagPrefix.$label") else Modifier
            Box(
                modifier = Modifier
                    .weight(1f)
                    .then(tagMod)
                    .clip(innerShape)
                    .background(if (selected) Kira.colors.surfaceElevated else Color.Transparent)
                    .then(
                        if (selected) Modifier.border(1.dp, Kira.colors.borderSubtle, innerShape) else Modifier,
                    )
                    .clickable { onSelect(idx) }
                    .semantics { role = Role.Button; contentDescription = label }
                    .padding(vertical = 8.dp, horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = Kira.typography.caption.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                    color = if (selected) Kira.colors.onSurface else Kira.colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Desktop sidebar navigation item with glowing active capsule and crisp vector icon. */
@Composable
fun KiraNavItem(
    label: String,
    icon: KiraIconKind,
    selected: Boolean,
    onClick: () -> Unit,
    badge: String? = null,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    val bg = if (selected) Kira.colors.primary.copy(alpha = if (Kira.colors.isDark) 0.18f else 0.11f) else Color.Transparent
    val fg = if (selected) Kira.colors.onSurface else Kira.colors.onSurfaceVariant
    val iconTint = if (selected) Kira.colors.primary else Kira.colors.onSurfaceVariant
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .then(
                if (selected) Modifier.border(1.dp, Kira.colors.primary.copy(alpha = 0.25f), shape) else Modifier,
            )
            .clickable(onClick = onClick)
            .semantics { role = Role.Button; contentDescription = label }
            .padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        KiraVectorIcon(kind = icon, tint = iconTint, size = 18.dp)
        Text(
            text = label,
            style = Kira.typography.label.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!badge.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Kira.colors.primary.copy(alpha = 0.22f))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            ) {
                Text(badge, style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.primary)
            }
        }
    }
}

/** Mobile floating bottom navigation item with soft active capsule glow (Images 4 & 5). */
@Composable
fun KiraBottomNavItem(
    label: String,
    icon: KiraIconKind,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(16.dp)
    val iconTint = if (selected) Kira.colors.primary else Kira.colors.onSurfaceVariant
    val bg = if (selected) {
        Kira.colors.primary.copy(alpha = if (Kira.colors.isDark) 0.18f else 0.11f)
    } else {
        Color.Transparent
    }
    Column(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .clickable(onClick = onClick)
            .semantics { role = Role.Button; contentDescription = label }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        KiraVectorIcon(kind = icon, tint = iconTint, size = 19.dp)
        Text(
            text = label,
            style = Kira.typography.caption.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
            color = if (selected) Kira.colors.primary else Kira.colors.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** Circular glass icon button for header actions, voice triggers, and composer controls. */
@Composable
fun KiraCircleIconButton(
    icon: KiraIconKind,
    contentDescriptionText: String,
    onClick: () -> Unit,
    active: Boolean = false,
    filledPrimary: Boolean = false,
    filledDanger: Boolean = false,
    gradientGlow: Boolean = false,
    enabled: Boolean = true,
    sizeDp: Int = 38,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val solidBg = when {
        filledDanger -> colors.danger
        filledPrimary && enabled -> colors.ctaSurface
        filledPrimary && !enabled -> colors.outline.copy(alpha = 0.22f)
        active -> colors.primary.copy(alpha = 0.18f)
        else -> if (colors.isDark) colors.surfaceElevated.copy(alpha = 0.85f) else colors.surfaceElevated
    }
    val tint = when {
        gradientGlow -> Color.White
        filledDanger -> colors.surface
        filledPrimary && enabled -> colors.onCtaSurface
        filledPrimary && !enabled -> colors.onSurfaceVariant.copy(alpha = 0.55f)
        active -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val bgModifier = if (gradientGlow) {
        Modifier.background(
            Brush.linearGradient(listOf(colors.glowPrimary, colors.glowSecondary)),
        )
    } else {
        Modifier.background(solidBg)
    }
    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .then(bgModifier)
            .then(
                if (!filledPrimary && !filledDanger && !gradientGlow) {
                    Modifier.border(1.dp, colors.borderSubtle, CircleShape)
                } else {
                    Modifier
                },
            )
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { role = Role.Button; contentDescription = contentDescriptionText },
        contentAlignment = Alignment.Center,
    ) {
        KiraVectorIcon(kind = icon, tint = tint, size = (sizeDp * 0.45f).dp)
    }
}

/** Floating capsule search/input field with hairline border (Images 4 & 6). */
@Composable
fun KiraTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    leadingIcon: KiraIconKind? = null,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else 6,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(if (singleLine) 999.dp else KiraRadius.l)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (Kira.colors.isDark) Kira.colors.surfaceElevated.copy(alpha = 0.90f) else Kira.colors.surfaceElevated)
            .border(1.dp, Kira.colors.borderSubtle, shape)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (leadingIcon != null) {
            KiraVectorIcon(kind = leadingIcon, tint = Kira.colors.onSurfaceVariant, size = 18.dp)
        }
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(placeholder, style = Kira.typography.body, color = Kira.colors.onSurfaceVariant)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = singleLine,
                maxLines = maxLines,
                textStyle = Kira.typography.body.copy(color = Kira.colors.onSurface),
                cursorBrush = SolidColor(Kira.colors.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Floating luminous capsule composer inspired by Images 1, 2, 3, 4 & 6:
 * spacious borderless input on top, crisp left attach + Web toggle pills, and right luminous gradient
 * Voice mic button + high-contrast circular Send (↑) / Stop button.
 */
@Composable
fun KiraComposerBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    sendLabel: String,
    stopLabel: String,
    attachLabel: String,
    webSearchEnabled: Boolean,
    onToggleWebSearch: () -> Unit,
    onOpenVoice: () -> Unit,
    onAttach: () -> Unit,
    streaming: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(KiraRadius.xl)
    val borderColor = if (value.isNotBlank()) {
        Kira.colors.primary.copy(alpha = 0.50f)
    } else {
        Kira.colors.borderSubtle
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = if (Kira.colors.isDark) Kira.colors.surfaceElevated.copy(alpha = 0.94f) else Kira.colors.surfaceElevated,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 30.dp, max = 140.dp)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = Kira.typography.body,
                        color = Kira.colors.onSurfaceVariant.copy(alpha = 0.85f),
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    textStyle = Kira.typography.body.copy(color = Kira.colors.onSurface),
                    cursorBrush = SolidColor(Kira.colors.primary),
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth().testTag("chat.composer.input"),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KiraCircleIconButton(
                        icon = KiraIconKind.ATTACH,
                        contentDescriptionText = attachLabel,
                        onClick = onAttach,
                        sizeDp = 36,
                        modifier = Modifier.testTag("chat.composer.attach"),
                    )
                    KiraChip(
                        label = "Web",
                        selected = webSearchEnabled,
                        onClick = onToggleWebSearch,
                        icon = KiraIconKind.GLOBE,
                        modifier = Modifier.testTag("chat.composer.web"),
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KiraCircleIconButton(
                        icon = KiraIconKind.MIC,
                        contentDescriptionText = "Live voice",
                        onClick = onOpenVoice,
                        gradientGlow = value.isBlank() && !streaming,
                        sizeDp = 38,
                        modifier = Modifier.testTag("chat.composer.voice"),
                    )
                    if (streaming) {
                        KiraCircleIconButton(
                            icon = KiraIconKind.STOP,
                            contentDescriptionText = stopLabel,
                            onClick = onStop,
                            filledDanger = true,
                            sizeDp = 38,
                            modifier = Modifier.testTag("chat.composer.stop"),
                        )
                    } else if (value.isNotBlank()) {
                        KiraCircleIconButton(
                            icon = KiraIconKind.ARROW_UP,
                            contentDescriptionText = sendLabel,
                            onClick = onSend,
                            filledPrimary = true,
                            enabled = true,
                            sizeDp = 38,
                            modifier = Modifier.testTag("chat.composer.send"),
                        )
                    } else {
                        KiraCircleIconButton(
                            icon = KiraIconKind.ARROW_UP,
                            contentDescriptionText = sendLabel,
                            onClick = onSend,
                            filledPrimary = true,
                            enabled = false,
                            sizeDp = 38,
                            modifier = Modifier.testTag("chat.composer.send"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun KiraSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: KiraIconKind? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(Kira.colors.primary.copy(alpha = if (Kira.colors.isDark) 0.16f else 0.11f))
                    .border(1.dp, Kira.colors.primary.copy(alpha = 0.25f), RoundedCornerShape(13.dp)),
                contentAlignment = Alignment.Center,
            ) {
                KiraVectorIcon(kind = icon, tint = Kira.colors.primary, size = 20.dp)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Kira.typography.title.copy(fontWeight = FontWeight.Bold), color = Kira.colors.onSurface)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun KiraEmptyState(
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    icon: KiraIconKind = KiraIconKind.SPARKLES,
    modifier: Modifier = Modifier,
) {
    KiraCard(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = KiraSpacing.l, horizontal = KiraSpacing.s),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Kira.colors.primary.copy(alpha = if (Kira.colors.isDark) 0.16f else 0.11f))
                    .border(1.dp, Kira.colors.primary.copy(alpha = 0.28f), RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center,
            ) {
                KiraVectorIcon(kind = icon, tint = Kira.colors.primary, size = 24.dp)
            }
            Text(title, style = Kira.typography.title, color = Kira.colors.onSurface)
            Text(subtitle, style = Kira.typography.body, color = Kira.colors.onSurfaceVariant)
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(4.dp))
                KiraHeroPillButton(actionLabel, onClick = onAction)
            }
        }
    }
}

@Composable
fun KiraErrorBanner(
    message: String,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    KiraCard(
        modifier = modifier,
        containerColor = Kira.colors.danger.copy(alpha = if (Kira.colors.isDark) 0.14f else 0.08f),
        borderColor = Kira.colors.danger.copy(alpha = 0.35f),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(message, style = Kira.typography.label, color = Kira.colors.danger, modifier = Modifier.weight(1f))
            if (retryLabel != null && onRetry != null) {
                Spacer(Modifier.width(KiraSpacing.s))
                KiraButton(retryLabel, onClick = onRetry, style = KiraButtonStyle.Secondary)
            }
        }
    }
}

@Composable
fun KiraSkeletonLine(modifier: Modifier = Modifier, heightDp: Int = 14) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(heightDp.dp)
            .clip(RoundedCornerShape(KiraRadius.s))
            .background(Kira.colors.outline.copy(alpha = 0.18f)),
    )
}

/**
 * Editorial chat message layout (Images 3 & 6):
 * - User: right-aligned soft tinted rounded pill bubble.
 * - Assistant: mini glowing [KiraAuraOrb] avatar + clean reading typography + styled dark code card
 *   whenever triple-backtick code fences appear + citation chips.
 */
@Composable
fun KiraMessageBubble(
    roleLabel: String,
    text: String,
    isUser: Boolean,
    stateLabel: String? = null,
    citations: List<String> = emptyList(),
    modifier: Modifier = Modifier,
) {
    if (isUser) {
        Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Surface(
                modifier = Modifier.widthIn(max = 560.dp),
                shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 6.dp),
                color = Kira.colors.primary.copy(alpha = if (Kira.colors.isDark) 0.24f else 0.12f),
                border = BorderStroke(1.dp, Kira.colors.primary.copy(alpha = 0.30f)),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(text, style = Kira.typography.body, color = Kira.colors.onSurface)
                    if (!stateLabel.isNullOrBlank()) {
                        Row(modifier = Modifier.align(Alignment.End)) {
                            KiraStatusPill(
                                text = stateLabel,
                                tone = when (stateLabel.lowercase()) {
                                    "failed", "interrupted" -> KiraPillTone.DANGER
                                    "queued", "stopped" -> KiraPillTone.WARNING
                                    else -> KiraPillTone.NEUTRAL
                                },
                            )
                        }
                    }
                }
            }
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            KiraAuraOrb(
                size = 26.dp,
                active = stateLabel.equals("streaming", ignoreCase = true),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(roleLabel, style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.onSurface)
                    if (!stateLabel.isNullOrBlank()) {
                        val tone = when (stateLabel.lowercase()) {
                            "streaming" -> KiraPillTone.ACCENT
                            "failed", "interrupted" -> KiraPillTone.DANGER
                            "stopped", "queued" -> KiraPillTone.WARNING
                            else -> KiraPillTone.NEUTRAL
                        }
                        KiraStatusPill(stateLabel, tone = tone, showDot = stateLabel.equals("streaming", ignoreCase = true))
                    }
                }
                FormattedMessageBody(text = text)
                if (citations.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        citations.take(4).forEach { cite ->
                            KiraStatusPill(cite, tone = KiraPillTone.ACCENT)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FormattedMessageBody(text: String) {
    if ("```" !in text) {
        Text(text, style = Kira.typography.body, color = Kira.colors.onSurface)
        return
    }
    val segments = text.split("```")
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        segments.forEachIndexed { idx, raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return@forEachIndexed
            if (idx % 2 == 1) {
                val firstNl = trimmed.indexOf('\n')
                val lang = if (firstNl in 1..20 && !trimmed.substring(0, firstNl).contains(' ')) {
                    trimmed.substring(0, firstNl).uppercase()
                } else {
                    "CODE"
                }
                val code = if (firstNl in 1..20 && !trimmed.substring(0, firstNl).contains(' ')) {
                    trimmed.substring(firstNl + 1)
                } else {
                    trimmed
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = if (Kira.colors.isDark) Color(0xFF0C0F18) else Color(0xFF141826),
                    border = BorderStroke(1.dp, Kira.colors.borderSubtle),
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color.White.copy(alpha = 0.06f))
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = lang,
                                style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = Color(0xFFA0A8BE),
                            )
                            Text(
                                text = "Code block",
                                style = Kira.typography.caption,
                                color = Color(0xFF9B8CFF),
                            )
                        }
                        Text(
                            text = code,
                            style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                            color = Color(0xFFF2F4FA),
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            } else {
                Text(trimmed, style = Kira.typography.body, color = Kira.colors.onSurface)
            }
        }
    }
}

/**
 * Approval card for consequential external writes (T-R1-UI-06, ADR-013, AT-ORCH-03):
 * shows human summary, taint warning when applicable, toggleable raw canonical CEO JSON,
 * disables standing-rule creation when tainted, and guards against double-taps.
 */
@Composable
fun KiraApprovalCard(
    effectId: String,
    kind: String,
    target: String,
    ceoJson: String,
    tainted: Boolean,
    expired: Boolean,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onApproveAlways: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var decided by remember(effectId) { mutableStateOf(false) }
    var showRaw by remember(effectId) { mutableStateOf(false) }
    val canAct = !decided && !expired

    KiraCard(
        modifier = modifier.testTag("approval.card.$effectId"),
        containerColor = Kira.colors.surfaceElevated,
        borderColor = if (tainted) Kira.colors.warning.copy(alpha = 0.48f) else Kira.colors.primary.copy(alpha = 0.38f),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KiraVectorIcon(
                    kind = KiraIconKind.SHIELD,
                    tint = if (tainted) Kira.colors.warning else Kira.colors.primary,
                    size = 18.dp,
                )
                Text("Approve action: $kind", style = Kira.typography.title, color = Kira.colors.onSurface)
            }
            if (tainted) {
                KiraStatusPill("Untrusted context", tone = KiraPillTone.WARNING, showDot = true)
            } else if (expired) {
                KiraStatusPill("Expired", tone = KiraPillTone.DANGER)
            }
        }
        Text("Target: $target", style = Kira.typography.body, color = Kira.colors.onSurfaceVariant)
        if (tainted) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(KiraRadius.m))
                    .background(Kira.colors.warning.copy(alpha = 0.12f))
                    .border(1.dp, Kira.colors.warning.copy(alpha = 0.30f), RoundedCornerShape(KiraRadius.m))
                    .padding(12.dp),
            ) {
                Text(
                    "This run read external content. Standing rules are disabled; review the exact payload carefully.",
                    style = Kira.typography.caption,
                    color = Kira.colors.warning,
                )
            }
        }
        KiraButton(
            text = if (showRaw) "Hide canonical JSON" else "Inspect canonical JSON",
            onClick = { showRaw = !showRaw },
            style = KiraButtonStyle.Secondary,
            modifier = Modifier.testTag("approval.raw.$effectId"),
        )
        if (showRaw) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(KiraRadius.m))
                    .background(Kira.colors.surface)
                    .border(1.dp, Kira.colors.borderSubtle, RoundedCornerShape(KiraRadius.m))
                    .padding(12.dp),
            ) {
                Text(
                    ceoJson,
                    style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                    color = Kira.colors.onSurface,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
            KiraButton(
                text = "Approve",
                onClick = { decided = true; onApprove() },
                enabled = canAct,
                modifier = Modifier.testTag("approval.approve.$effectId"),
            )
            if (!tainted && onApproveAlways != null) {
                KiraButton(
                    text = "Always allow",
                    onClick = { decided = true; onApproveAlways() },
                    enabled = canAct,
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("approval.always.$effectId"),
                )
            }
            KiraButton(
                text = "Deny",
                onClick = { decided = true; onDeny() },
                enabled = canAct,
                style = KiraButtonStyle.Destructive,
                modifier = Modifier.testTag("approval.deny.$effectId"),
            )
        }
    }
}
