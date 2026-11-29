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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraRadius
import dev.kira.ui.designsystem.theme.KiraSpacing

/**
 * Restrained tonal surface group (borderless by default — surface step provides clean separation).
 * Pass a non-transparent [borderColor] only for elevated warnings or approval cards.
 */
@Composable
fun KiraCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = Kira.colors.surfaceVariant,
    borderColor: Color = Color.Transparent,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(KiraRadius.l)
    val clickMod = if (onClick != null) Modifier.clip(shape).clickable(onClick = onClick) else Modifier
    Surface(
        modifier = modifier.fillMaxWidth().then(clickMod),
        shape = shape,
        color = containerColor,
        border = if (borderColor == Color.Transparent) null else BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(KiraSpacing.s),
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
    modifier: Modifier = Modifier,
) {
    val fg = when (tone) {
        KiraPillTone.NEUTRAL -> Kira.colors.onSurfaceVariant
        KiraPillTone.ACCENT -> Kira.colors.primary
        KiraPillTone.SUCCESS -> Kira.colors.success
        KiraPillTone.WARNING -> Kira.colors.warning
        KiraPillTone.DANGER -> Kira.colors.danger
    }
    val bg = when (tone) {
        KiraPillTone.NEUTRAL -> Kira.colors.surfaceVariant
        else -> fg.copy(alpha = if (Kira.colors.isDark) 0.14f else 0.10f)
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (showDot) {
            Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(fg))
        }
        Text(
            text = text,
            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Lightweight filter/shortcut chip with restrained surface contrast and zero heavy framing. */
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
        Kira.colors.primary.copy(alpha = if (Kira.colors.isDark) 0.18f else 0.12f)
    } else {
        Kira.colors.surfaceVariant
    }
    val fg = if (selected) Kira.colors.primary else Kira.colors.onSurfaceVariant
    Row(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .clickable(onClick = onClick)
            .semantics { role = Role.Button; contentDescription = label }
            .padding(horizontal = 12.dp, vertical = 7.dp),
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

/** Flat, low-profile segmented switcher for spaces, sub-views, and language selection. */
@Composable
fun KiraSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    optionTagPrefix: String? = null,
) {
    val outerShape = RoundedCornerShape(KiraRadius.m)
    val innerShape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .clip(outerShape)
            .background(Kira.colors.surfaceVariant)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            val tagMod = if (optionTagPrefix != null) Modifier.testTag("$optionTagPrefix.$idx") else Modifier
            Box(
                modifier = Modifier
                    .weight(1f)
                    .then(tagMod)
                    .clip(innerShape)
                    .background(if (selected) Kira.colors.surfaceElevated else Color.Transparent)
                    .clickable { onSelect(idx) }
                    .semantics { role = Role.Button; contentDescription = label }
                    .padding(vertical = 7.dp, horizontal = 8.dp),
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

/** Slim desktop sidebar navigation row (Linear / Claude Desktop density). */
@Composable
fun KiraNavItem(
    label: String,
    icon: KiraIconKind,
    selected: Boolean,
    onClick: () -> Unit,
    badge: String? = null,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    val bg = if (selected) Kira.colors.surfaceElevated else Color.Transparent
    val fg = if (selected) Kira.colors.onSurface else Kira.colors.onSurfaceVariant
    val iconTint = if (selected) Kira.colors.primary else Kira.colors.onSurfaceVariant
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .clickable(onClick = onClick)
            .semantics { role = Role.Button; contentDescription = label }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        KiraVectorIcon(kind = icon, tint = iconTint, size = 16.dp)
        Text(
            text = label,
            style = Kira.typography.label.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!badge.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Kira.colors.primary.copy(alpha = 0.16f))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            ) {
                Text(badge, style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.primary)
            }
        }
    }
}

/**
 * Slim, compact mobile bottom navigation item (54.dp bar total height, crisp indicator, zero boxiness).
 */
@Composable
fun KiraBottomNavItem(
    label: String,
    icon: KiraIconKind,
    selected: Boolean,
    onClick: () -> Unit,
    badgeDot: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val tint = if (selected) Kira.colors.onSurface else Kira.colors.onSurfaceVariant
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .semantics { role = Role.Button; contentDescription = label }
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            KiraVectorIcon(
                kind = icon,
                tint = if (selected) Kira.colors.primary else tint,
                size = 19.dp,
            )
            if (badgeDot) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(Kira.colors.warning),
                )
            }
        }
        Text(
            text = label,
            style = Kira.typography.caption.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Clean, lightweight circular icon button (borderless by default unless filled). */
@Composable
fun KiraCircleIconButton(
    icon: KiraIconKind,
    contentDescriptionText: String,
    onClick: () -> Unit,
    active: Boolean = false,
    filledPrimary: Boolean = false,
    filledDanger: Boolean = false,
    enabled: Boolean = true,
    sizeDp: Int = 34,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val bg = when {
        filledDanger -> colors.danger
        filledPrimary && enabled -> colors.ctaSurface
        filledPrimary && !enabled -> colors.surfaceVariant
        active -> colors.primary.copy(alpha = if (colors.isDark) 0.18f else 0.12f)
        else -> Color.Transparent
    }
    val tint = when {
        filledDanger -> colors.surface
        filledPrimary && enabled -> colors.onCtaSurface
        filledPrimary && !enabled -> colors.onSurfaceVariant.copy(alpha = 0.45f)
        active -> colors.primary
        else -> colors.onSurfaceVariant
    }
    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { role = Role.Button; contentDescription = contentDescriptionText },
        contentAlignment = Alignment.Center,
    ) {
        KiraVectorIcon(kind = icon, tint = tint, size = (sizeDp * 0.50f).dp)
    }
}

/** Compact, integrated text / search input field (no disconnected external buttons). */
@Composable
fun KiraTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    leadingIcon: KiraIconKind? = null,
    trailingAction: (@Composable () -> Unit)? = null,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else 6,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(if (singleLine) 12.dp else KiraRadius.l)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Kira.colors.surfaceVariant)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (leadingIcon != null) {
            KiraVectorIcon(kind = leadingIcon, tint = Kira.colors.onSurfaceVariant, size = 16.dp)
        }
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(placeholder, style = Kira.typography.body, color = Kira.colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
        trailingAction?.invoke()
    }
}

/**
 * Compact, single-row adaptive chat composer (~48.dp at rest, grows smoothly up to 5 lines).
 * Eliminates oversized multi-row rectangular boxes and nested frames:
 * `[+] [Web]  Message Kira...  [Voice | Send | Stop]`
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
    val colors = Kira.colors
    val shape = RoundedCornerShape(24.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceElevated)
            .border(1.dp, if (value.isNotBlank()) colors.primary.copy(alpha = 0.35f) else colors.borderSubtle, shape)
            .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        KiraCircleIconButton(
            icon = KiraIconKind.PLUS,
            contentDescriptionText = attachLabel,
            onClick = onAttach,
            sizeDp = 34,
            modifier = Modifier.testTag("chat.composer.attach"),
        )
        KiraCircleIconButton(
            icon = KiraIconKind.GLOBE,
            contentDescriptionText = "Web search",
            onClick = onToggleWebSearch,
            active = webSearchEnabled,
            sizeDp = 34,
            modifier = Modifier.testTag("chat.composer.web"),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 34.dp, max = 120.dp)
                .padding(horizontal = 4.dp, vertical = 7.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = Kira.typography.body,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = Kira.typography.body.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                maxLines = 5,
                modifier = Modifier.fillMaxWidth().testTag("chat.composer.input"),
            )
        }
        when {
            streaming -> KiraCircleIconButton(
                icon = KiraIconKind.STOP,
                contentDescriptionText = stopLabel,
                onClick = onStop,
                filledDanger = true,
                sizeDp = 34,
                modifier = Modifier.testTag("chat.composer.stop"),
            )
            value.isNotBlank() -> KiraCircleIconButton(
                icon = KiraIconKind.ARROW_UP,
                contentDescriptionText = sendLabel,
                onClick = onSend,
                filledPrimary = true,
                enabled = true,
                sizeDp = 34,
                modifier = Modifier.testTag("chat.composer.send"),
            )
            else -> KiraCircleIconButton(
                icon = KiraIconKind.VOICE,
                contentDescriptionText = "Start voice",
                onClick = onOpenVoice,
                filledPrimary = true,
                enabled = true,
                sizeDp = 34,
                modifier = Modifier.testTag("chat.composer.voice"),
            )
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
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (icon != null) {
                KiraVectorIcon(kind = icon, tint = Kira.colors.primary, size = 18.dp)
            }
            Text(title, style = Kira.typography.title, color = Kira.colors.onSurface)
        }
        if (!subtitle.isNullOrBlank()) {
            Text(subtitle, style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
        }
    }
}

/** Compact, calm, borderless empty state (no giant rectangular box or repeated orb). */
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
            .padding(horizontal = 20.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Kira.colors.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            KiraVectorIcon(kind = icon, tint = Kira.colors.onSurfaceVariant, size = 18.dp)
        }
        Text(
            text = title,
            style = Kira.typography.title.copy(fontWeight = FontWeight.Medium),
            color = Kira.colors.onSurface,
            textAlign = TextAlign.Center,
        )
        Text(
            text = subtitle,
            style = Kira.typography.body,
            color = Kira.colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 360.dp),
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(6.dp))
            KiraPrimaryPillButton(actionLabel, onClick = onAction)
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
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(KiraRadius.m))
            .background(Kira.colors.danger.copy(alpha = if (Kira.colors.isDark) 0.14f else 0.08f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(message, style = Kira.typography.caption, color = Kira.colors.danger, modifier = Modifier.weight(1f))
        if (retryLabel != null && onRetry != null) {
            Spacer(Modifier.width(KiraSpacing.s))
            Text(
                text = retryLabel,
                style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = Kira.colors.danger,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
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
            .background(Kira.colors.surfaceVariant),
    )
}

/**
 * Clean editorial conversation message:
 * - User: right-aligned soft neutral bubble (no heavy colored border).
 * - Assistant: full-width clean reading block with minimal geometric brand mark & styled code blocks.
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
            Column(
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 4.dp))
                    .background(Kira.colors.surfaceElevated)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(text, style = Kira.typography.body, color = Kira.colors.onSurface)
                if (!stateLabel.isNullOrBlank()) {
                    Text(
                        text = stateLabel,
                        style = Kira.typography.caption,
                        color = when (stateLabel.lowercase()) {
                            "failed", "interrupted" -> Kira.colors.danger
                            "queued", "stopped" -> Kira.colors.warning
                            else -> Kira.colors.onSurfaceVariant
                        },
                        modifier = Modifier.align(Alignment.End),
                    )
                }
            }
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth().padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            KiraLogoMark(size = 24.dp)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!stateLabel.isNullOrBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(roleLabel, style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.onSurfaceVariant)
                        KiraStatusPill(
                            text = stateLabel,
                            tone = when (stateLabel.lowercase()) {
                                "streaming" -> KiraPillTone.ACCENT
                                "failed", "interrupted" -> KiraPillTone.DANGER
                                "stopped", "queued" -> KiraPillTone.WARNING
                                else -> KiraPillTone.NEUTRAL
                            },
                            showDot = stateLabel.equals("streaming", ignoreCase = true),
                        )
                    }
                }
                FormattedMessageBody(text = text)
                if (citations.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        citations.take(4).forEach { cite ->
                            KiraStatusPill(cite, tone = KiraPillTone.NEUTRAL)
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
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        segments.forEachIndexed { idx, raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return@forEachIndexed
            if (idx % 2 == 1) {
                val firstNl = trimmed.indexOf('\n')
                val hasLang = firstNl in 1..20 && !trimmed.substring(0, firstNl).contains(' ')
                val lang = if (hasLang) trimmed.substring(0, firstNl).lowercase() else "code"
                val code = if (hasLang) trimmed.substring(firstNl + 1) else trimmed
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(KiraRadius.m))
                        .background(if (Kira.colors.isDark) Color(0xFF141417) else Color(0xFF18181B)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color.White.copy(alpha = 0.05f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(lang, style = Kira.typography.caption, color = Color(0xFFA1A1AA))
                    }
                    Text(
                        text = code,
                        style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                        color = Color(0xFFF4F4F5),
                        modifier = Modifier.padding(12.dp),
                    )
                }
            } else {
                Text(trimmed, style = Kira.typography.body, color = Kira.colors.onSurface)
            }
        }
    }
}

/**
 * Approval card for consequential external writes (T-R1-UI-06, ADR-013, AT-ORCH-03).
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
        borderColor = if (tainted) Kira.colors.warning.copy(alpha = 0.45f) else Kira.colors.borderSubtle,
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
                    size = 16.dp,
                )
                Text("Approve $kind", style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.onSurface)
            }
            if (tainted) {
                KiraStatusPill("External data read", tone = KiraPillTone.WARNING, showDot = true)
            } else if (expired) {
                KiraStatusPill("Expired", tone = KiraPillTone.DANGER)
            }
        }
        Text(target, style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
        if (tainted) {
            Text(
                "This run read external content. Always-allow is disabled; check the details below before approving.",
                style = Kira.typography.caption,
                color = Kira.colors.warning,
            )
        }
        Text(
            text = if (showRaw) "Hide details" else "View request details",
            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
            color = Kira.colors.primary,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable { showRaw = !showRaw }
                .padding(vertical = 2.dp)
                .testTag("approval.raw.$effectId"),
        )
        if (showRaw) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(KiraRadius.s))
                    .background(Kira.colors.surface)
                    .padding(10.dp),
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
