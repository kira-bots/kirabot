package dev.kira.ui.designsystem.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.approval_always_allow
import dev.kira.ui.designsystem.resources.approval_approve_once
import dev.kira.ui.designsystem.resources.approval_deny
import dev.kira.ui.designsystem.resources.approval_expired
import dev.kira.ui.designsystem.resources.approval_hide_details
import dev.kira.ui.designsystem.resources.approval_required
import dev.kira.ui.designsystem.resources.approval_untrusted
import dev.kira.ui.designsystem.resources.approval_view_details
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraMotion
import dev.kira.ui.designsystem.theme.KiraRadius
import dev.kira.ui.designsystem.theme.KiraSpacing
import org.jetbrains.compose.resources.stringResource

/**
 * Restrained tonal surface group (borderless by default — surface step provides clean separation).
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
    val clickMod = if (onClick != null) {
        Modifier.kiraClickable(shape = shape, role = Role.Button, onClick = onClick)
    } else {
        Modifier
    }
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

/** Lightweight filter/shortcut chip backed by NativeCmpKit [kiraClickable]. */
@Composable
fun KiraChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: KiraIconKind? = null,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(999.dp)
    val bg by animateColorAsState(
        targetValue = if (selected) {
            Kira.colors.navPill
        } else {
            Kira.colors.surfaceVariant
        },
        animationSpec = tween(KiraMotion.SHORT_MS),
        label = "chip-bg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) Kira.colors.onNavPill else Kira.colors.onSurfaceVariant,
        animationSpec = tween(KiraMotion.SHORT_MS),
        label = "chip-fg",
    )
    Row(
        modifier = modifier
            .kiraClickable(
                shape = shape,
                role = Role.Button,
                contentDescriptionText = label,
                selectedState = selected,
                onClick = onClick,
            )
            .background(bg)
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

/** Flat, low-profile segmented switcher backed by NativeCmpKit [kiraClickable]. */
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
            val pillBg by animateColorAsState(
                targetValue = if (selected) Kira.colors.surfaceElevated else Color.Transparent,
                animationSpec = tween(KiraMotion.SHORT_MS),
                label = "seg-bg",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .then(tagMod)
                    .kiraClickable(
                        shape = innerShape,
                        role = Role.Tab,
                        contentDescriptionText = label,
                        selectedState = selected,
                        onClick = { onSelect(idx) },
                    )
                    .background(pillBg)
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
    val shape = RoundedCornerShape(10.dp)
    val bg by animateColorAsState(
        targetValue = if (selected) Kira.colors.navPill else Color.Transparent,
        animationSpec = tween(KiraMotion.SHORT_MS),
        label = "nav-item-bg",
    )
    val fg = if (selected) Kira.colors.onNavPill else Kira.colors.onSurfaceVariant
    Row(
        modifier = modifier
            .fillMaxWidth()
            .kiraClickable(
                shape = shape,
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
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!badge.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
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

/** The floating tab group uses NativeCmpKit press feedback with a width-animated cobalt selection. */
@Composable
fun KiraFloatingNavBar(
    destinations: List<KiraNavDestination>,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val outerShape = RoundedCornerShape(percent = 50)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 332.dp).fillMaxWidth(),
            shape = outerShape,
            color = colors.navSurface,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.09f)),
            shadowElevation = if (colors.isDark) 6.dp else 4.dp,
        ) {
            BoxWithConstraints(Modifier.padding(5.dp)) {
                val gap = 4.dp
                val slotWidth = maxWidth - gap * (destinations.size - 1)
                // Limit the selected slot's share so the inactive slots keep 48 dp where space permits.
                val selectedWeight = (slotWidth.value / 48f - (destinations.size - 1)).coerceIn(1f, 1.85f)
                Row(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    destinations.forEach { destination ->
                        val weight by animateFloatAsState(
                            targetValue = if (destination.selected) selectedWeight else 1f,
                            animationSpec = tween(durationMillis = KiraMotion.MEDIUM_MS),
                            label = "float-nav-width",
                        )
                        KiraFloatingNavTab(destination, Modifier.weight(weight))
                    }
                }
            }
        }
    }
}

@Composable
private fun KiraFloatingNavTab(destination: KiraNavDestination, modifier: Modifier) {
    val colors = Kira.colors
    val pillColor by animateColorAsState(
        targetValue = if (destination.selected) colors.navPill else Color.Transparent,
        animationSpec = tween(durationMillis = KiraMotion.MEDIUM_MS),
        label = "float-nav-pill",
    )
    val contentTint by animateColorAsState(
        targetValue = if (destination.selected) colors.onNavPill else colors.navInactive,
        animationSpec = tween(durationMillis = KiraMotion.MEDIUM_MS),
        label = "float-nav-tint",
    )
    Row(
        modifier = modifier
            .testTag(destination.testTag)
            .height(48.dp)
            .kiraClickable(
                shape = RoundedCornerShape(percent = 50),
                role = Role.Tab,
                contentDescriptionText = destination.label,
                selectedState = destination.selected,
                onClick = destination.onClick,
            )
            .background(pillColor)
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            KiraVectorIcon(kind = destination.icon, tint = contentTint, size = 20.dp)
            if (destination.badgeDot && !destination.selected) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(colors.navPill))
            }
        }
        AnimatedVisibility(
            visible = destination.selected,
            enter = fadeIn(tween(KiraMotion.SHORT_MS)) + expandHorizontally(
                animationSpec = tween(KiraMotion.MEDIUM_MS),
                expandFrom = Alignment.Start,
            ),
            exit = fadeOut(tween(80)) + shrinkHorizontally(
                animationSpec = tween(KiraMotion.SHORT_MS),
                shrinkTowards = Alignment.Start,
            ),
        ) {
            Text(
                text = destination.label,
                style = Kira.typography.label.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                color = contentTint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 7.dp).clearAndSetSemantics {},
            )
        }
    }
}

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
    sizeDp: Int = 34,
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
        filledPrimary && !enabled -> colors.onSurfaceVariant.copy(alpha = 0.45f)
        active -> colors.primary
        else -> colors.onSurfaceVariant
    }
    KiraIconButton(
        contentDescription = contentDescriptionText,
        onClick = onClick,
        enabled = enabled,
        containerColor = bg,
        contentColor = tint,
        modifier = modifier.size(sizeDp.dp),
    ) {
        KiraVectorIcon(kind = icon, tint = tint, size = (sizeDp * 0.50f).dp)
    }
}

/** Compact, integrated text / search input field. */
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
    password: Boolean = false,
    inputModifier: Modifier = Modifier,
    textDirection: TextDirection = TextDirection.Content,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    val shape = RoundedCornerShape(if (singleLine) 12.dp else KiraRadius.l)
    // A late echo of an earlier keystroke must not overwrite newer typing (see TextFieldSync).
    val sync = remember { TextFieldSync(value) }
    val shown = sync.shown(value)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Kira.colors.surfaceVariant)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (leadingIcon != null) {
            KiraVectorIcon(kind = leadingIcon, tint = Kira.colors.onSurfaceVariant, size = 16.dp)
        }
        BasicTextField(
            value = shown,
            onValueChange = {
                sync.edit(it)
                onValueChange(it)
            },
            enabled = enabled,
            singleLine = singleLine,
            maxLines = maxLines,
            textStyle = Kira.typography.body.copy(color = Kira.colors.onSurface, textDirection = textDirection),
            cursorBrush = SolidColor(Kira.colors.primary),
            keyboardOptions = if (password) keyboardOptions.copy(keyboardType = KeyboardType.Password) else keyboardOptions,
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = inputModifier.weight(1f).semantics { contentDescription = placeholder },
            // The vertical padding sits inside the field, so its whole height takes focus (WCAG 2.5.8).
            decorationBox = { input ->
                Box(modifier = Modifier.padding(vertical = 10.dp), contentAlignment = Alignment.CenterStart) {
                    if (shown.isEmpty()) {
                        Text(
                            text = placeholder,
                            modifier = Modifier.clearAndSetSemantics {},
                            style = Kira.typography.body,
                            color = Kira.colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    input()
                }
            },
        )
        if (trailingAction != null) {
            Box(modifier = Modifier.padding(vertical = 10.dp)) { trailingAction() }
        }
    }
}

/**
 * Compact, single-row adaptive chat composer (~48.dp at rest, grows smoothly up to 5 lines):
 * `[+] [Web]  Message Kira  [Voice | Send | Stop]`
 */
@Composable
fun KiraComposerBox(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    placeholder: String,
    sendLabel: String,
    stopLabel: String,
    voiceLabel: String,
    onOpenVoice: () -> Unit,
    streaming: Boolean,
    onSend: () -> Unit,
    /** True when there is something to send besides the typed text, such as attached files. */
    canSend: Boolean = false,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    inputModifier: Modifier = Modifier,
    attachLabel: String = "",
    onAttach: (() -> Unit)? = null,
    recordLabel: String = "",
    /** Records a voice message (AT-VMSG-01); shown while nothing is typed. Null hides it. */
    onRecord: (() -> Unit)? = null,
) {
    val colors = Kira.colors
    val shape = RoundedCornerShape(24.dp)
    val borderColor by animateColorAsState(
        targetValue = if (value.text.isNotBlank()) colors.navPill.copy(alpha = 0.55f) else colors.borderSubtle,
        animationSpec = tween(KiraMotion.SHORT_MS),
        label = "composer-border",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceElevated)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (onAttach != null) {
            KiraCircleIconButton(
                icon = KiraIconKind.PLUS,
                contentDescriptionText = attachLabel,
                onClick = onAttach,
                sizeDp = 34,
                modifier = Modifier.testTag("chat.composer.attach"),
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = Kira.typography.body.copy(color = colors.onSurface, textDirection = TextDirection.Content),
            cursorBrush = SolidColor(colors.primary),
            maxLines = 5,
            modifier = inputModifier
                .weight(1f)
                .heightIn(min = 34.dp, max = 128.dp)
                .testTag("chat.composer.input")
                .semantics { contentDescription = placeholder },
            // The padding sits inside the field, so the whole composer row height takes focus (WCAG 2.5.8).
            decorationBox = { input ->
                Box(modifier = Modifier.padding(horizontal = 7.dp, vertical = 7.dp), contentAlignment = Alignment.CenterStart) {
                    if (value.text.isEmpty()) {
                        Text(
                            text = placeholder,
                            modifier = Modifier.clearAndSetSemantics {},
                            style = Kira.typography.body,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    input()
                }
            },
        )
        when {
            streaming -> KiraCircleIconButton(
                icon = KiraIconKind.STOP,
                contentDescriptionText = stopLabel,
                onClick = onStop,
                filledDanger = true,
                sizeDp = 34,
                modifier = Modifier.testTag("chat.composer.stop"),
            )
            value.text.isNotBlank() || canSend -> KiraCircleIconButton(
                icon = KiraIconKind.ARROW_UP,
                contentDescriptionText = sendLabel,
                onClick = onSend,
                filledPrimary = true,
                enabled = true,
                sizeDp = 34,
                modifier = Modifier.testTag("chat.composer.send"),
            )
            else -> Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (onRecord != null) {
                    KiraCircleIconButton(
                        icon = KiraIconKind.MIC,
                        contentDescriptionText = recordLabel,
                        onClick = onRecord,
                        sizeDp = 34,
                        modifier = Modifier.testTag("chat.composer.record"),
                    )
                }
                KiraCircleIconButton(
                    icon = KiraIconKind.VOICE,
                    contentDescriptionText = voiceLabel,
                    onClick = onOpenVoice,
                    filledPrimary = true,
                    enabled = true,
                    sizeDp = 34,
                    modifier = Modifier.testTag("chat.composer.voice"),
                )
            }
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
            .clip(RoundedCornerShape(KiraRadius.l))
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
) {
    val shape = RoundedCornerShape(KiraRadius.m)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Kira.colors.danger.copy(alpha = if (Kira.colors.isDark) 0.14f else 0.08f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
            color = Kira.colors.danger,
            modifier = Modifier.weight(1f),
        )
        if (retryLabel != null && onRetry != null) {
            Text(
                text = retryLabel,
                style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = Kira.colors.danger,
                modifier = Modifier
                    .let { if (retryTestTag != null) it.testTag(retryTestTag) else it }
                    .kiraClickable(shape = RoundedCornerShape(6.dp), onClick = onRetry)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

private sealed interface MarkdownBlock {
    data class Paragraph(val text: String) : MarkdownBlock
    data class Heading(val text: String) : MarkdownBlock
    data class Bullet(val text: String) : MarkdownBlock
    data class Code(val language: String, val content: String) : MarkdownBlock
}

private fun parseMarkdownBlocks(raw: String): List<MarkdownBlock> {
    val blocks = mutableListOf<MarkdownBlock>()
    val lines = raw.lines()
    var i = 0
    val paraBuf = StringBuilder()

    fun flushPara() {
        val text = paraBuf.toString().trim()
        if (text.isNotEmpty()) blocks += MarkdownBlock.Paragraph(text)
        paraBuf.clear()
    }

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        if (trimmed.startsWith("```")) {
            flushPara()
            val lang = trimmed.removePrefix("```").trim()
            val codeBuf = StringBuilder()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                if (codeBuf.isNotEmpty()) codeBuf.append('\n')
                codeBuf.append(lines[i])
                i++
            }
            blocks += MarkdownBlock.Code(lang.ifBlank { "code" }, codeBuf.toString())
            if (i < lines.size) i++
        } else if (trimmed.startsWith("### ") || trimmed.startsWith("## ") || trimmed.startsWith("# ")) {
            flushPara()
            blocks += MarkdownBlock.Heading(trimmed.trimStart('#').trim())
            i++
        } else if (trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ")) {
            flushPara()
            blocks += MarkdownBlock.Bullet(trimmed.drop(2).trim())
            i++
        } else if (trimmed.isEmpty()) {
            flushPara()
            i++
        } else {
            if (paraBuf.isNotEmpty()) paraBuf.append('\n')
            paraBuf.append(line)
            i++
        }
    }
    flushPara()
    return blocks
}

private fun formatInlineMarkdown(text: String, codeBg: Color, codeFg: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
                    append(text.substring(i + 2, end))
                    pop()
                    i = end + 2
                } else {
                    append('*')
                    i++
                }
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = codeBg,
                            color = codeFg,
                        ),
                    )
                    append(" ${text.substring(i + 1, end)} ")
                    pop()
                    i = end + 1
                } else {
                    append('`')
                    i++
                }
            }
            else -> {
                append(text[i])
                i++
            }
        }
    }
}

/**
 * Editorial chat message bubble with real Markdown, fenced code blocks, attachments, citations,
 * and NativeCmpKit [KiraProgress] streaming indicator.
 */
@Composable
fun KiraMessageBubble(
    roleLabel: String,
    text: String,
    isUser: Boolean,
    /** The reply's state, already localized, shown as a pill; null for a complete message. */
    stateLabel: String? = null,
    citations: List<String> = emptyList(),
    attachments: List<String> = emptyList(),
    modifier: Modifier = Modifier,
    /** True while the reply streams: shows the progress indicator and an accent pill. */
    streaming: Boolean = false,
) {
    val colors = Kira.colors
    if (isUser) {
        Column(
            modifier = modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (attachments.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    attachments.forEach { att ->
                        KiraStatusPill(att, tone = KiraPillTone.NEUTRAL)
                    }
                }
            }
            Box(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp))
                    .background(colors.navPill)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(
                    text = text,
                    style = Kira.typography.body,
                    color = colors.onNavPill,
                )
            }
        }
    } else {
        val isStreaming = streaming
        val blocks = remember(text) { parseMarkdownBlocks(text) }
        val inlineCodeBg = colors.surfaceVariant
        val inlineCodeFg = colors.primary

        Column(
            modifier = modifier.fillMaxWidth().padding(vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KiraLogoMark(size = 20.dp)
                Text(
                    text = roleLabel,
                    style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                )
                if (isStreaming) {
                    KiraProgress(modifier = Modifier.size(13.dp))
                }
                if (!stateLabel.isNullOrBlank()) {
                    KiraStatusPill(
                        text = stateLabel,
                        tone = if (isStreaming) KiraPillTone.ACCENT else KiraPillTone.NEUTRAL,
                        showDot = isStreaming,
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                blocks.forEach { block ->
                    when (block) {
                        is MarkdownBlock.Heading -> Text(
                            text = block.text,
                            style = Kira.typography.title.copy(fontSize = 15.5.sp),
                            color = colors.onSurface,
                        )
                        is MarkdownBlock.Bullet -> Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text("•", style = Kira.typography.body, color = colors.primary)
                            Text(
                                text = formatInlineMarkdown(block.text, inlineCodeBg, inlineCodeFg),
                                style = Kira.typography.body,
                                color = colors.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        is MarkdownBlock.Paragraph -> Text(
                            text = formatInlineMarkdown(block.text, inlineCodeBg, inlineCodeFg),
                            style = Kira.typography.body,
                            color = colors.onSurface,
                        )
                        is MarkdownBlock.Code -> Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(KiraRadius.m))
                                .background(colors.surfaceVariant)
                                .border(1.dp, colors.borderSubtle, RoundedCornerShape(KiraRadius.m)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.surfaceElevated)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = block.language,
                                    style = Kira.typography.caption.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = block.content,
                                style = Kira.typography.caption.copy(
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 18.sp,
                                ),
                                color = colors.onSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(12.dp),
                            )
                        }
                    }
                }

                if (citations.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        citations.forEach { cite ->
                            KiraStatusPill(cite, tone = KiraPillTone.ACCENT)
                        }
                    }
                }
            }
        }
    }
}

/**
 * EffectBroker approval card with semantic border, plain-language warning, and explicit consent buttons.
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
    var showRaw by remember(effectId) { mutableStateOf(false) }
    KiraCard(
        modifier = modifier.testTag("approval.$effectId"),
        containerColor = Kira.colors.surfaceElevated,
        borderColor = if (tainted) Kira.colors.danger.copy(alpha = 0.40f) else Kira.colors.warning.copy(alpha = 0.35f),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(kind, style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.onSurface)
            if (tainted) {
                KiraStatusPill(stringResource(Res.string.approval_untrusted), tone = KiraPillTone.DANGER, showDot = true)
            } else if (expired) {
                KiraStatusPill(stringResource(Res.string.approval_expired), tone = KiraPillTone.WARNING, showDot = true)
            } else {
                KiraStatusPill(stringResource(Res.string.approval_required), tone = KiraPillTone.WARNING, showDot = true)
            }
        }
        Text(target, style = Kira.typography.body, color = Kira.colors.onSurfaceVariant)
        if (showRaw) {
            Text(
                text = ceoJson,
                style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                color = Kira.colors.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(KiraRadius.s))
                    .background(Kira.colors.surface)
                    .padding(10.dp),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
            KiraButton(
                text = stringResource(Res.string.approval_approve_once),
                onClick = onApprove,
                enabled = !expired,
                modifier = Modifier.testTag("approval.$effectId.approve"),
            )
            if (!tainted && onApproveAlways != null) {
                KiraButton(
                    text = stringResource(Res.string.approval_always_allow),
                    onClick = onApproveAlways,
                    enabled = !expired,
                    style = KiraButtonStyle.Secondary,
                )
            }
            KiraButton(
                text = stringResource(Res.string.approval_deny),
                onClick = onDeny,
                style = KiraButtonStyle.Destructive,
                modifier = Modifier.testTag("approval.$effectId.deny"),
            )
        }
        Text(
            text = if (showRaw) stringResource(Res.string.approval_hide_details) else stringResource(Res.string.approval_view_details),
            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
            color = Kira.colors.primary,
            modifier = Modifier
                .kiraClickable(shape = RoundedCornerShape(6.dp), onClick = { showRaw = !showRaw })
                .padding(vertical = 2.dp),
        )
    }
}
