@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.kira.ui.designsystem.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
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
import dev.kira.ui.designsystem.resources.artifact_preview_title
import dev.kira.ui.designsystem.resources.chat_handoff_from_fmt
import dev.kira.ui.designsystem.resources.chat_schedule_badge
import dev.kira.ui.designsystem.resources.chat_schedule_failed_badge
import dev.kira.ui.designsystem.resources.chat_schedule_hide_raw
import dev.kira.ui.designsystem.resources.chat_schedule_show_raw
import dev.kira.ui.designsystem.resources.code_copied
import dev.kira.ui.designsystem.resources.code_copy
import dev.kira.ui.designsystem.resources.code_preview
import dev.kira.ui.designsystem.resources.dismiss
import dev.kira.ui.designsystem.resources.tools_running_fmt
import dev.kira.ui.designsystem.resources.tools_untrusted_hint
import dev.kira.ui.designsystem.resources.tools_used_one_fmt
import dev.kira.ui.designsystem.resources.tools_used_summary_fmt
import dev.kira.ui.designsystem.resources.worklog_thinking
import dev.kira.ui.designsystem.resources.worklog_thought
import dev.kira.ui.designsystem.resources.worklog_tool_failed
import dev.kira.ui.designsystem.resources.worklog_tool_running
import dev.kira.ui.designsystem.resources.worklog_tool_waiting
import dev.kira.ui.designsystem.resources.worklog_tools_count
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraMotion
import dev.kira.ui.designsystem.theme.KiraRadius
import dev.kira.ui.designsystem.theme.KiraSpacing
import kotlinx.coroutines.delay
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
            modifier = Modifier.padding(12.dp),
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
        KiraPillTone.NEUTRAL -> Kira.colors.surfaceVariant
        else -> fg.copy(alpha = if (Kira.colors.isDark) 0.14f else 0.10f)
    }
    Row(
        modifier = modifier
            .background(bg, RoundedCornerShape(12.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (showDot) {
            Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(fg))
        }
        Text(
            text = text,
            style = Kira.typography.caption.copy(
                fontWeight = FontWeight.Medium,
                textDirection = textDirection,
            ),
            color = fg,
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
    val shape = RoundedCornerShape(14.dp)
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
    val chipBorder = if (!selected) {
        Modifier.border(1.dp, Kira.colors.outline.copy(alpha = if (Kira.colors.isDark) 0.26f else 0.25f), shape)
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .kiraActionSemantics(label, Role.Button, selectedState = selected, onClick = onClick)
            .kiraClickable(
                shape = shape,
                role = Role.Button,
                onClick = onClick,
            )
            .heightIn(min = 48.dp)
            .padding(vertical = 5.dp)
            .background(bg, shape)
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

/** Flat, low-profile segmented switcher backed by NativeCmpKit [kiraClickable]. */
@Composable
fun KiraSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    optionTagPrefix: String? = null,
) {
    if (options.isEmpty()) return
    val outerShape = RoundedCornerShape(KiraRadius.m)
    val innerShape = RoundedCornerShape(8.dp)
    val measurer = rememberTextMeasurer()
    val caption = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold)
    val density = LocalDensity.current
    val naturalWidths = options.map { label ->
        with(density) { maxOf(48.dp, measurer.measure(label, style = caption, softWrap = false).size.width.toDp() + 17.dp) }
    }
    val trackColor = if (Kira.colors.isDark) Kira.colors.surface else Kira.colors.surfaceVariant
    val trackBorderColor = Kira.colors.outline.copy(alpha = if (Kira.colors.isDark) 0.26f else 0.16f)
    BoxWithConstraints(
        modifier
            .clip(outerShape)
            .background(trackColor)
            .border(1.dp, trackBorderColor, outerShape)
            .padding(3.dp),
    ) {
        val option: @Composable (Int, Modifier) -> Unit = { idx, slot ->
            val label = options[idx]
            val selected = idx == selectedIndex
            val tagMod = if (optionTagPrefix != null) Modifier.testTag("$optionTagPrefix.$idx") else Modifier
            val pillBg by animateColorAsState(
                targetValue = if (selected) Kira.colors.surfaceElevated else Color.Transparent,
                animationSpec = tween(KiraMotion.SHORT_MS),
                label = "seg-bg",
            )
            Box(
                modifier = Modifier
                    .then(slot)
                    .then(tagMod)
                    .kiraActionSemantics(label, Role.Tab, selectedState = selected, onClick = { onSelect(idx) })
                    .kiraClickable(
                        shape = innerShape,
                        role = Role.Tab,
                        onClick = { onSelect(idx) },
                    )
                    .heightIn(min = 48.dp)
                    .background(pillBg)
                    .padding(vertical = 7.dp, horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = Kira.typography.caption.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                    color = if (selected) Kira.colors.onSurface else Kira.colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
                )
            }
        }
        val available = maxWidth - 3.dp * (options.size - 1)
        val total = naturalWidths.fold(0.dp) { sum, width -> sum + width }
        if (total > available) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                options.indices.forEach { option(it, Modifier.fillMaxWidth()) }
            }
        } else {
            val equalWidth = available / options.size
            val extra = (available - total) / options.size
            val equalSegments = naturalWidths.all { it <= equalWidth }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                options.indices.forEach { idx ->
                    val weight = if (equalSegments) 1f else (naturalWidths[idx] + extra).value
                    option(idx, Modifier.weight(weight))
                }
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
            modifier = Modifier.weight(1f).clearAndSetSemantics {},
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
    val isNeutralLight = !colors.isDark && !filledPrimary && !filledDanger && !active
    val bg = when {
        filledDanger -> colors.danger
        filledPrimary && enabled -> colors.navPill
        filledPrimary && !enabled -> colors.surfaceVariant
        active -> colors.navPill.copy(alpha = if (colors.isDark) 0.22f else 0.12f)
        isNeutralLight -> colors.surfaceElevated.copy(alpha = 0.85f)
        else -> Color.Transparent
    }
    val tint = when {
        filledDanger -> colors.surface
        filledPrimary && enabled -> colors.onNavPill
        filledPrimary && !enabled -> colors.onSurface.copy(alpha = if (colors.isDark) 0.64f else 0.58f)
        active -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val lightBorder = if (isNeutralLight) {
        Modifier.border(1.dp, colors.outline.copy(alpha = 0.25f), CircleShape)
    } else {
        Modifier
    }
    val outerSize = if (compact) sizeDp.dp else maxOf(48, sizeDp).dp
    val iconScale = if (compact) 0.62f else 0.50f
    KiraIconButton(
        contentDescription = contentDescriptionText,
        onClick = onClick,
        enabled = enabled,
        contentColor = tint,
        modifier = modifier.size(outerSize),
    ) {
        Box(
            modifier = Modifier.size(sizeDp.dp).background(bg, CircleShape).then(lightBorder),
            contentAlignment = Alignment.Center,
        ) {
            KiraVectorIcon(kind = icon, tint = tint, size = (sizeDp * iconScale).dp)
        }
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
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else maxOf(6, minLines),
    enabled: Boolean = true,
    password: Boolean = false,
    inputModifier: Modifier = Modifier,
    textDirection: TextDirection = TextDirection.Content,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onImeAction: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(if (singleLine) 12.dp else KiraRadius.l)
    // A late echo of an earlier keystroke must not overwrite newer typing (see TextFieldSync).
    val sync = remember { TextFieldSync(value) }
    val shown = sync.shown(value)
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val effectiveKeyboardOptions = keyboardOptions.let { opts ->
        val typed = if (password) opts.copy(keyboardType = KeyboardType.Password) else opts
        if (singleLine && typed.imeAction == ImeAction.Default) typed.copy(imeAction = ImeAction.Done) else typed
    }
    val dismissKeyboard: () -> Unit = {
        focusManager.clearFocus()
        keyboardController?.hide()
    }
    val handleImeAction: () -> Unit = {
        if (onImeAction != null) {
            onImeAction()
        } else {
            dismissKeyboard()
        }
    }
    val isMultiLineEditor = !singleLine && minLines > 1
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Kira.colors.surfaceVariant)
            .padding(horizontal = 12.dp),
        verticalAlignment = if (isMultiLineEditor) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (leadingIcon != null) {
            KiraVectorIcon(
                kind = leadingIcon,
                tint = Kira.colors.onSurfaceVariant,
                size = 16.dp,
                modifier = if (isMultiLineEditor) Modifier.padding(top = 12.dp) else Modifier,
            )
        }
        val layoutIsRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val effectiveRtl = when (textDirection) {
            TextDirection.Rtl -> true
            TextDirection.Ltr -> false
            TextDirection.ContentOrRtl -> firstStrongDirectionRtlOrNull(shown) ?: true
            TextDirection.ContentOrLtr -> firstStrongDirectionRtlOrNull(shown) ?: false
            else -> firstStrongDirectionRtlOrNull(shown) ?: layoutIsRtl
        }
        val alignedWithLayout = effectiveRtl == layoutIsRtl
        val resolvedTextDirection = when (textDirection) {
            TextDirection.Ltr -> TextDirection.Ltr
            TextDirection.Rtl -> TextDirection.Rtl
            else -> if (effectiveRtl) TextDirection.Rtl else TextDirection.Ltr
        }
        val resolvedTextAlign = if (effectiveRtl) TextAlign.Right else TextAlign.Left
        BasicTextField(
            value = shown,
            onValueChange = {
                sync.edit(it)
                onValueChange(it)
            },
            enabled = enabled,
            singleLine = singleLine,
            minLines = if (singleLine) 1 else minLines,
            maxLines = maxLines,
            textStyle = Kira.typography.body.copy(
                color = Kira.colors.onSurface,
                textDirection = resolvedTextDirection,
                textAlign = resolvedTextAlign,
            ),
            cursorBrush = SolidColor(Kira.colors.primary),
            keyboardOptions = effectiveKeyboardOptions,
            keyboardActions = KeyboardActions(
                onDone = { handleImeAction() },
                onSearch = { handleImeAction() },
                onSend = { handleImeAction() },
            ),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = inputModifier.weight(1f).semantics { contentDescription = placeholder },
            // The vertical padding sits inside the field, so its whole height takes focus (WCAG 2.5.8).
            decorationBox = { input ->
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    contentAlignment = if (isMultiLineEditor) {
                        if (alignedWithLayout) Alignment.TopStart else Alignment.TopEnd
                    } else {
                        if (alignedWithLayout) Alignment.CenterStart else Alignment.CenterEnd
                    },
                    propagateMinConstraints = true,
                ) {
                    if (shown.isEmpty()) {
                        Text(
                            text = placeholder,
                            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
                            style = Kira.typography.body.copy(
                                textAlign = resolvedTextAlign,
                                textDirection = TextDirection.Content,
                            ),
                            color = Kira.colors.onSurfaceVariant,
                        )
                    }
                    input()
                }
            },
        )
        if (trailingAction != null) {
            Box(modifier = Modifier.padding(vertical = 8.dp)) { trailingAction() }
        }
    }
}

/** A compact composer with a full-width text field above its actions when type needs more space. */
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
    /** Native attachment menu entries (`Camera`, `Photos`, `Files`). When > 1 item, `+` opens [KiraMenu]; 1 item triggers directly. */
    attachMenuItems: List<KiraMenuItem> = emptyList(),
    recordLabel: String = "",
    /** Records a voice message (AT-VMSG-01); shown while nothing is typed. Null hides it. */
    onRecord: (() -> Unit)? = null,
) {
    val colors = Kira.colors
    val shape = RoundedCornerShape(24.dp)
    var attachMenuOpen by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = if (value.text.isNotBlank()) colors.navPill.copy(alpha = 0.55f) else colors.borderSubtle,
        animationSpec = tween(KiraMotion.SHORT_MS),
        label = "composer-border",
    )
    val borderWidth = if (value.text.isNotBlank()) 1.dp else 0.5.dp
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceElevated)
            .border(borderWidth, borderColor, shape)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        // Keep a usable text column when three independently tappable controls would squeeze it.
        val stacked = LocalDensity.current.fontScale >= 1.5f && maxWidth < 380.dp
        val attach: @Composable () -> Unit = {
            when {
                attachMenuItems.size > 1 -> Box(
                    modifier = Modifier.heightIn(min = 44.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    KiraCircleIconButton(
                        icon = KiraIconKind.PLUS,
                        contentDescriptionText = attachLabel,
                        onClick = { attachMenuOpen = true },
                        sizeDp = 36,
                        compact = true,
                        modifier = Modifier.testTag("chat.composer.attach"),
                    )
                    KiraMenu(
                        expanded = attachMenuOpen,
                        onDismiss = { attachMenuOpen = false },
                        items = attachMenuItems,
                    )
                }
                attachMenuItems.size == 1 -> Box(
                    modifier = Modifier.heightIn(min = 44.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    KiraCircleIconButton(
                        icon = KiraIconKind.PLUS,
                        contentDescriptionText = attachLabel,
                        onClick = attachMenuItems.single().onClick,
                        sizeDp = 36,
                        compact = true,
                        modifier = Modifier.testTag("chat.composer.attach"),
                    )
                }
                onAttach != null -> Box(
                    modifier = Modifier.heightIn(min = 44.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    KiraCircleIconButton(
                        icon = KiraIconKind.PLUS,
                        contentDescriptionText = attachLabel,
                        onClick = onAttach,
                        sizeDp = 36,
                        compact = true,
                        modifier = Modifier.testTag("chat.composer.attach"),
                    )
                }
            }
        }
        val field: @Composable (Modifier) -> Unit = { placement ->
            val layoutIsRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            val effectiveRtl = firstStrongDirectionRtlOrNull(value.text) ?: layoutIsRtl
            val alignedWithLayout = effectiveRtl == layoutIsRtl
            val resolvedTextAlign = if (effectiveRtl) TextAlign.Right else TextAlign.Left
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = Kira.typography.body.copy(
                    color = colors.onSurface,
                    textDirection = if (effectiveRtl) TextDirection.Rtl else TextDirection.Ltr,
                    textAlign = resolvedTextAlign,
                ),
                cursorBrush = SolidColor(colors.primary),
                maxLines = if (stacked) 2 else 5,
                modifier = placement.then(inputModifier)
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .testTag("chat.composer.input")
                    .semantics { contentDescription = placeholder },
                // The padding sits inside the field, so the whole composer row height takes focus (WCAG 2.5.8).
                decorationBox = { input ->
                    Box(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 6.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = if (alignedWithLayout) Alignment.CenterStart else Alignment.CenterEnd,
                            propagateMinConstraints = true,
                        ) {
                            if (value.text.isEmpty()) {
                                Text(
                                    text = placeholder,
                                    modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
                                    style = Kira.typography.body.copy(
                                        textAlign = resolvedTextAlign,
                                        textDirection = TextDirection.Content,
                                    ),
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            input()
                        }
                    }
                },
            )
        }
        val actions: @Composable () -> Unit = {
            Box(
                modifier = Modifier.heightIn(min = 44.dp),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    streaming -> Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (value.text.isNotBlank()) {
                            KiraCircleIconButton(
                                icon = KiraIconKind.ARROW_UP,
                                contentDescriptionText = sendLabel,
                                onClick = onSend,
                                filledPrimary = true,
                                enabled = true,
                                sizeDp = 36,
                                compact = true,
                                modifier = Modifier.testTag("chat.composer.send"),
                            )
                        }
                        KiraCircleIconButton(
                            icon = KiraIconKind.STOP,
                            contentDescriptionText = stopLabel,
                            onClick = onStop,
                            filledDanger = true,
                            sizeDp = 36,
                            compact = true,
                            modifier = Modifier.testTag("chat.composer.stop"),
                        )
                    }
                    value.text.isNotBlank() || canSend -> KiraCircleIconButton(
                        icon = KiraIconKind.ARROW_UP,
                        contentDescriptionText = sendLabel,
                        onClick = onSend,
                        filledPrimary = true,
                        enabled = true,
                        sizeDp = 36,
                        compact = true,
                        modifier = Modifier.testTag("chat.composer.send"),
                    )
                    else -> Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (onRecord != null) {
                            KiraCircleIconButton(
                                icon = KiraIconKind.MIC,
                                contentDescriptionText = recordLabel,
                                onClick = onRecord,
                                sizeDp = 36,
                                compact = true,
                                modifier = Modifier.testTag("chat.composer.record"),
                            )
                        }
                        KiraCircleIconButton(
                            icon = KiraIconKind.VOICE,
                            contentDescriptionText = voiceLabel,
                            onClick = onOpenVoice,
                            filledPrimary = true,
                            enabled = true,
                            sizeDp = 36,
                            compact = true,
                            modifier = Modifier.testTag("chat.composer.voice"),
                        )
                    }
                }
            }
        }
        if (stacked) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                field(Modifier.fillMaxWidth().padding(horizontal = 6.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    attach()
                    Spacer(Modifier.weight(1f))
                    actions()
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                attach()
                field(Modifier.weight(1f))
                actions()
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
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (icon != null) {
                KiraVectorIcon(kind = icon, tint = Kira.colors.primary, size = 18.dp)
            }
            Text(title, modifier = Modifier.weight(1f), style = Kira.typography.title, color = Kira.colors.onSurface)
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
    val isDark = Kira.colors.isDark
    val bannerSurface = if (isDark) Color(0xFF341418) else Color(0xFFFDECEC)
    val bannerBorder = Kira.colors.danger.copy(alpha = if (isDark) 0.44f else 0.28f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bannerSurface)
            .border(1.dp, bannerBorder, shape)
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
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Bullet(val text: String, val indentLevel: Int = 0) : MarkdownBlock
    data class OrderedItem(val number: String, val text: String, val indentLevel: Int = 0) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data object HorizontalRule : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data class Code(val language: String, val content: String) : MarkdownBlock
}

private const val LRI = '\u2066' // Unicode Left-to-Right Isolate
private const val PDI = '\u2069' // Unicode Pop Directional Isolate
private const val NARROW_NBSP = '\u202F'

private fun isStrongRtlChar(c: Char): Boolean {
    val code = c.code
    return code in 0x0590..0x08FF ||
        code in 0xFB1D..0xFDFF ||
        code in 0xFE70..0xFEFF
}

private fun isStrongLtrChar(c: Char): Boolean = !isStrongRtlChar(c) && c.isLetter()

/**
 * Determines whether a markdown line/paragraph is naturally RTL.
 * Skips inline backtick code spans first so an Arabic sentence starting with `` `code` ``
 * is still laid out right-to-left instead of flipping to LTR.
 */
internal fun firstStrongDirectionRtlOrNull(text: String): Boolean? {
    fun scan(s: String): Boolean? {
        for (c in s) {
            if (isStrongRtlChar(c)) return true
            if (isStrongLtrChar(c)) return false
        }
        return null
    }
    val withoutInlineCode = buildString(text.length) {
        var i = 0
        while (i < text.length) {
            if (text[i] == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    i = end + 1
                    continue
                }
            }
            append(text[i])
            i++
        }
    }
    return scan(withoutInlineCode) ?: scan(text)
}

internal fun isFirstStrongRtl(text: String): Boolean = firstStrongDirectionRtlOrNull(text) ?: false

private fun leadingIndentLevel(line: String): Int {
    var spaces = 0
    for (c in line) {
        when (c) {
            ' ' -> spaces++
            '\t' -> spaces += 2
            else -> break
        }
    }
    return (spaces / 2).coerceIn(0, 3)
}

private val ORDERED_ITEM_REGEX = Regex("""^(\d{1,3})\.\s+(.*)$""")
private val HR_REGEX = Regex("""^([-*_])(\s*\1){2,}$""")
private val TABLE_SEP_REGEX = Regex("""^\|?(\s*:?-{3,}:?\s*\|)+\s*:?-{3,}:?\s*\|?$""")
private val PREVIEWABLE_LANGS = setOf("html", "htm", "svg", "mermaid", "markdown", "md", "json", "xml", "csv")
// Matches LTR numeric deltas/currencies/ratios inside Arabic RTL prose (e.g. +3,685 / -4,136, $44,788.24, -12.5%)
private val RTL_LTR_NUMERIC_SPAN_REGEX = Regex("""^[+\-$€£]\d[\d,./:%+\-\s]*(?:\d|%)""")
// Inline citation wire tokens (`[doc:Spec.pdf#p2]`, `[mem:ADR-020]`, `[m:12]`) stripped from prose outside fenced code blocks.
private val INLINE_CITATION_WIRE_REGEX = Regex("""[ \t]*\[(?:m|mem|doc):[^\]]+]""")
private val INLINE_MULTI_SPACE_REGEX = Regex("""[ \t]{2,}""")

private fun stripInlineCitationWireMarkers(text: String): String = text
    .lines()
    .joinToString("\n") { line ->
        line.replace(INLINE_CITATION_WIRE_REGEX, "")
            .replace(INLINE_MULTI_SPACE_REGEX, " ")
            .trimEnd()
    }
    .trim()

private fun splitTableRow(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split("|").map { stripInlineCitationWireMarkers(it.trim()) }

private fun parseMarkdownBlocks(raw: String): List<MarkdownBlock> {
    val blocks = mutableListOf<MarkdownBlock>()
    val lines = raw.lines()
    var i = 0
    val paraBuf = StringBuilder()

    fun flushPara() {
        val text = stripInlineCitationWireMarkers(paraBuf.toString())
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
        } else if (trimmed.startsWith("# ") || trimmed.startsWith("## ") || trimmed.startsWith("### ") || trimmed.startsWith("#### ")) {
            flushPara()
            val level = trimmed.takeWhile { it == '#' }.length.coerceIn(1, 4)
            val headingText = stripInlineCitationWireMarkers(trimmed.drop(level).trim())
            if (headingText.isNotEmpty()) blocks += MarkdownBlock.Heading(level, headingText)
            i++
        } else if (HR_REGEX.matches(trimmed)) {
            flushPara()
            blocks += MarkdownBlock.HorizontalRule
            i++
        } else if (trimmed.startsWith(">")) {
            flushPara()
            val quoteLines = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                quoteLines += stripInlineCitationWireMarkers(lines[i].trim().removePrefix(">").trimStart())
                i++
            }
            val quoteText = quoteLines.joinToString("\n").trim()
            if (quoteText.isNotEmpty()) blocks += MarkdownBlock.Quote(quoteText)
        } else if (trimmed.contains("|") && i + 1 < lines.size && TABLE_SEP_REGEX.matches(lines[i + 1].trim())) {
            flushPara()
            val headers = splitTableRow(trimmed)
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size && lines[i].trim().contains("|") && lines[i].trim().isNotEmpty()) {
                rows += splitTableRow(lines[i])
                i++
            }
            blocks += MarkdownBlock.Table(headers, rows)
        } else if (trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ")) {
            flushPara()
            val bulletText = stripInlineCitationWireMarkers(trimmed.drop(2).trim())
            if (bulletText.isNotEmpty()) blocks += MarkdownBlock.Bullet(bulletText, indentLevel = leadingIndentLevel(line))
            i++
        } else if (ORDERED_ITEM_REGEX.matches(trimmed)) {
            flushPara()
            val match = ORDERED_ITEM_REGEX.matchEntire(trimmed)!!
            val itemText = stripInlineCitationWireMarkers(match.groupValues[2].trim())
            if (itemText.isNotEmpty()) {
                blocks += MarkdownBlock.OrderedItem(
                    number = match.groupValues[1],
                    text = itemText,
                    indentLevel = leadingIndentLevel(line),
                )
            }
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

internal fun formatInlineMarkdown(
    text: String,
    codeBg: Color,
    codeFg: Color,
    linkColor: Color,
    paragraphIsRtl: Boolean = isFirstStrongRtl(text),
): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
                    append(formatInlineMarkdown(text.substring(i + 2, end), codeBg, codeFg, linkColor, paragraphIsRtl))
                    pop()
                    i = end + 2
                } else {
                    append('*')
                    i++
                }
            }
            text.startsWith("~~", i) -> {
                val end = text.indexOf("~~", i + 2)
                if (end > i + 2) {
                    pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                    append(formatInlineMarkdown(text.substring(i + 2, end), codeBg, codeFg, linkColor, paragraphIsRtl))
                    pop()
                    i = end + 2
                } else {
                    append('~')
                    i++
                }
            }
            text[i] == '*' && (i + 1 < text.length && !text[i + 1].isWhitespace()) -> {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1 && !text[end - 1].isWhitespace()) {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    append(formatInlineMarkdown(text.substring(i + 1, end), codeBg, codeFg, linkColor, paragraphIsRtl))
                    pop()
                    i = end + 1
                } else {
                    append('*')
                    i++
                }
            }
            text[i] == '[' -> {
                val closeBracket = text.indexOf(']', i + 1)
                if (closeBracket > i + 1 && closeBracket + 1 < text.length && text[closeBracket + 1] == '(') {
                    val closeParen = text.indexOf(')', closeBracket + 2)
                    if (closeParen > closeBracket + 2) {
                        val label = text.substring(i + 1, closeBracket)
                        val url = text.substring(closeBracket + 2, closeParen).trim()
                        if (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) {
                            withLink(
                                LinkAnnotation.Url(
                                    url = url,
                                    styles = TextLinkStyles(
                                        style = SpanStyle(
                                            color = linkColor,
                                            textDecoration = TextDecoration.Underline,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                    ),
                                ),
                            ) {
                                append(label)
                            }
                            i = closeParen + 1
                            continue
                        }
                    }
                }
                append('[')
                i++
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    val codeText = text.substring(i + 1, end)
                    // Isolate inline code as LTR so technical identifiers & symbols never scramble
                    // surrounding RTL (Arabic) prose or flip parentheses.
                    append(LRI)
                    pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.5.sp,
                            background = codeBg,
                            color = codeFg,
                        ),
                    )
                    append(NARROW_NBSP)
                    append(codeText)
                    append(NARROW_NBSP)
                    pop()
                    append(PDI)
                    i = end + 1
                } else {
                    append('`')
                    i++
                }
            }
            paragraphIsRtl && text[i] == '(' -> {
                val closeParen = text.indexOf(')', i + 1)
                if (closeParen > i + 1) {
                    val inner = text.substring(i + 1, closeParen)
                    val pureLtrInner = '\n' !in inner && '(' !in inner &&
                        (inner.any(::isStrongLtrChar) || inner.any(Char::isDigit)) && inner.none(::isStrongRtlChar)
                    if (pureLtrInner) {
                        append(LRI)
                        append('(')
                        append(formatInlineMarkdown(inner, codeBg, codeFg, linkColor, paragraphIsRtl = false))
                        append(')')
                        append(PDI)
                        i = closeParen + 1
                        continue
                    }
                }
                append('(')
                i++
            }
            paragraphIsRtl && (text[i] == '+' || text[i] == '-' || text[i] == '$' || text[i] == '€' || text[i] == '£') -> {
                val m = RTL_LTR_NUMERIC_SPAN_REGEX.find(text.substring(i))
                if (m != null && m.value.isNotEmpty()) {
                    append(LRI)
                    append(m.value)
                    append(PDI)
                    i += m.value.length
                } else {
                    append(text[i])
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

private val CODE_KEYWORDS = setOf(
    "fun", "val", "var", "class", "object", "interface", "return", "if", "else", "when", "for", "while",
    "suspend", "private", "public", "internal", "override", "import", "package", "data", "sealed", "enum",
    "const", "let", "function", "async", "await", "export", "default", "type", "from", "true", "false", "null",
    "def", "lambda", "with", "yield", "try", "catch", "except", "finally", "throw", "raise", "new", "struct",
    "fn", "pub", "mut", "match", "impl", "use", "SELECT", "FROM", "WHERE", "INSERT", "UPDATE", "DELETE",
)

private fun highlightCode(code: String, keywordColor: Color, stringColor: Color, commentColor: Color, numberColor: Color): AnnotatedString =
    buildAnnotatedString {
        var i = 0
        val n = code.length
        while (i < n) {
            when {
                code.startsWith("//", i) || (code[i] == '#' && (i == 0 || code[i - 1] == '\n' || code[i - 1] == ' ')) -> {
                    val end = code.indexOf('\n', i).let { if (it < 0) n else it }
                    pushStyle(SpanStyle(color = commentColor, fontStyle = FontStyle.Italic))
                    append(code.substring(i, end))
                    pop()
                    i = end
                }
                code[i] == '"' || code[i] == '\'' -> {
                    val quote = code[i]
                    var end = i + 1
                    while (end < n && code[end] != quote && code[end] != '\n') {
                        if (code[end] == '\\' && end + 1 < n) end++
                        end++
                    }
                    if (end < n && code[end] == quote) end++
                    pushStyle(SpanStyle(color = stringColor))
                    append(code.substring(i, end))
                    pop()
                    i = end
                }
                code[i].isDigit() && (i == 0 || (!code[i - 1].isLetterOrDigit() && code[i - 1] != '_')) -> {
                    var end = i
                    while (end < n && (code[end].isDigit() || code[end] == '.' || code[end] == '_')) end++
                    pushStyle(SpanStyle(color = numberColor))
                    append(code.substring(i, end))
                    pop()
                    i = end
                }
                code[i].isLetter() || code[i] == '_' -> {
                    var end = i
                    while (end < n && (code[end].isLetterOrDigit() || code[end] == '_')) end++
                    val word = code.substring(i, end)
                    if (word in CODE_KEYWORDS) {
                        pushStyle(SpanStyle(color = keywordColor, fontWeight = FontWeight.SemiBold))
                        append(word)
                        pop()
                    } else {
                        append(word)
                    }
                    i = end
                }
                else -> {
                    append(code[i])
                    i++
                }
            }
        }
    }

@Immutable
data class WorkLogToolItem(
    val id: String,
    val tool: String,
    val status: String,
    val durationMs: Long? = null,
    val tainted: Boolean = false,
    val argsPreview: String = "",
)

private fun formatCompactDurationMs(ms: Long): String = when {
    ms < 1_000L -> "${ms}ms"
    ms < 60_000L -> "${((ms + 50L) / 100L) / 10.0}s"
    else -> "${ms / 60_000L}m ${(ms % 60_000L) / 1_000L}s"
}

private fun friendlyToolIcon(tool: String): KiraIconKind = when {
    tool.startsWith("browser_") -> KiraIconKind.GLOBE
    tool == "web_search" || tool == "web_fetch" || tool == "url_read" -> KiraIconKind.SEARCH
    tool.startsWith("memory_") || tool.startsWith("note_") -> KiraIconKind.MEMORY
    tool.startsWith("t3_") || tool.startsWith("daemon_") -> KiraIconKind.TERMINAL
    tool.startsWith("calendar_") || tool.startsWith("reminder_") -> KiraIconKind.CLOCK
    else -> KiraIconKind.SPARKLES
}

private fun extractJsonPreviewField(raw: String, key: String): String? {
    val pattern = Regex(""""$key"\s*:\s*"([^"]{1,80})"""")
    return pattern.find(raw)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
}

private fun friendlyToolSummary(tool: String, argsPreview: String): String {
    val trimmedArgs = argsPreview.trim()
    return when (tool) {
        "web_search" -> extractJsonPreviewField(trimmedArgs, "query")?.let { "Searched · $it" } ?: "Searched web"
        "web_fetch", "url_read" -> extractJsonPreviewField(trimmedArgs, "url")
            ?.removePrefix("https://")?.removePrefix("http://")?.substringBefore('/')
            ?.let { "Read · $it" } ?: "Read webpage"
        "browser_open" -> extractJsonPreviewField(trimmedArgs, "url")
            ?.removePrefix("https://")?.removePrefix("http://")?.take(42)
            ?.let { "Opened $it" } ?: "Opened page"
        "browser_snapshot" -> extractJsonPreviewField(trimmedArgs, "query")
            ?.let { "Scanned page · $it" } ?: "Scanned page"
        "browser_interact", "browser_commit" -> {
            val action = extractJsonPreviewField(trimmedArgs, "action") ?: "action"
            val ref = extractJsonPreviewField(trimmedArgs, "ref")
            val label = extractJsonPreviewField(trimmedArgs, "element_label")
            val target = label ?: ref
            val verb = action.replace('_', ' ').replaceFirstChar { it.uppercase() }
            if (target != null) "$verb · $target" else "Browser · $verb"
        }
        "browser_fill_secret" -> extractJsonPreviewField(trimmedArgs, "secret_key")
            ?.let { "Filled encrypted secret · $it" } ?: "Filled encrypted secret"
        "browser_request_secret" -> extractJsonPreviewField(trimmedArgs, "secret_key")
            ?.let { "Requested secret · $it" } ?: "Requested secret"
        "browser_close" -> "Closed browser"
        "memory_search" -> extractJsonPreviewField(trimmedArgs, "query")?.let { "Memory · $it" } ?: "Searched memory"
        "history_search" -> extractJsonPreviewField(trimmedArgs, "query")?.let { "History · $it" } ?: "Searched history"
        else -> tool.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}

/**
 * Sleek collapsible reasoning + tool-execution work log card.
 * Collapsed by default into one compact summary pill (`Used N tools · X.Xs` or live running status);
 * expands to crisp 1-line human-readable rows that reveal raw JSON args only when individually tapped.
 */
@Composable
fun KiraWorkLogAccordion(
    messageId: String,
    reasoningSummary: String?,
    toolCalls: List<WorkLogToolItem>,
    streaming: Boolean,
    modifier: Modifier = Modifier,
) {
    if (reasoningSummary.isNullOrBlank() && toolCalls.isEmpty()) return
    var expanded by remember(messageId) { mutableStateOf(false) }
    var expandedToolIdx by remember(messageId) { mutableStateOf<Int?>(null) }
    val colors = Kira.colors
    val totalMs = toolCalls.mapNotNull { it.durationMs }.sum().takeIf { it > 0L }
    val runningTool = if (streaming) toolCalls.lastOrNull { it.status == "running" } ?: toolCalls.lastOrNull() else null
    val headerText = when {
        streaming && runningTool != null -> stringResource(
            Res.string.tools_running_fmt,
            friendlyToolSummary(runningTool.tool, runningTool.argsPreview),
        )
        toolCalls.isNotEmpty() -> {
            val durLabel = totalMs?.let(::formatCompactDurationMs)
            val rawToolsLabel = if (toolCalls.size == 1) {
                stringResource(Res.string.tools_used_one_fmt, durLabel ?: "")
            } else {
                stringResource(Res.string.tools_used_summary_fmt, toolCalls.size, durLabel ?: "")
            }
            val toolsLabel = if (durLabel == null) {
                rawToolsLabel.removeSuffix(" · ").trimEnd(' ', '·')
            } else {
                rawToolsLabel
            }
            if (!reasoningSummary.isNullOrBlank()) {
                "${stringResource(Res.string.worklog_thought)} · $toolsLabel"
            } else {
                toolsLabel
            }
        }
        else -> if (streaming) stringResource(Res.string.worklog_thinking) else stringResource(Res.string.worklog_thought)
    }
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceVariant.copy(alpha = 0.82f))
            .border(0.5.dp, colors.borderSubtle, shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("chat.msg.$messageId.worklog")
                .kiraActionSemantics(headerText, Role.Button, selectedState = expanded, onClick = { expanded = !expanded })
                .kiraClickable(shape = shape, role = Role.Button, onClick = { expanded = !expanded })
                .heightIn(min = 34.dp)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (streaming) {
                KiraProgress(modifier = Modifier.size(13.dp))
            } else {
                KiraVectorIcon(kind = KiraIconKind.SPARKLES, tint = colors.primary, size = 13.dp)
            }
            Text(
                text = headerText,
                style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clearAndSetSemantics {},
            )
            KiraVectorIcon(
                kind = if (expanded) KiraIconKind.CHEVRON_UP else KiraIconKind.CHEVRON_DOWN,
                tint = colors.onSurfaceVariant,
                size = 13.dp,
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                KiraDivider()
                if (!reasoningSummary.isNullOrBlank()) {
                    Text(
                        text = reasoningSummary.trim(),
                        style = Kira.typography.caption.copy(
                            fontStyle = FontStyle.Italic,
                            textDirection = TextDirection.Content,
                        ),
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 2.dp).testTag("chat.msg.$messageId.reasoning"),
                    )
                }
                val untrustedHint = stringResource(Res.string.tools_untrusted_hint)
                toolCalls.forEachIndexed { idx, tc ->
                    val statusColor = when (tc.status) {
                        "failed", "error" -> colors.danger
                        "running" -> colors.primary
                        "awaiting_approval" -> colors.warning
                        else -> colors.success
                    }
                    val statusBadge = when (tc.status) {
                        "running" -> stringResource(Res.string.worklog_tool_running)
                        "failed", "error" -> stringResource(Res.string.worklog_tool_failed)
                        "awaiting_approval" -> stringResource(Res.string.worklog_tool_waiting)
                        else -> tc.durationMs?.let(::formatCompactDurationMs)
                    }
                    val rowExpanded = expandedToolIdx == idx
                    val hasDetails = tc.argsPreview.isNotBlank()
                    val rowShape = RoundedCornerShape(8.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(rowShape)
                            .background(colors.surface.copy(alpha = if (rowExpanded) 0.85f else 0.55f))
                            .then(
                                if (hasDetails) {
                                    Modifier.kiraClickable(shape = rowShape, role = Role.Button) {
                                        expandedToolIdx = if (rowExpanded) null else idx
                                    }
                                } else {
                                    Modifier
                                },
                            )
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(statusColor))
                            KiraVectorIcon(
                                kind = friendlyToolIcon(tc.tool),
                                tint = colors.onSurfaceVariant,
                                size = 13.dp,
                            )
                            Text(
                                text = friendlyToolSummary(tc.tool, tc.argsPreview),
                                style = Kira.typography.caption.copy(
                                    fontWeight = FontWeight.Medium,
                                    textDirection = TextDirection.Content,
                                ),
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (tc.tainted) {
                                Box(modifier = Modifier.semantics { contentDescription = untrustedHint }) {
                                    KiraVectorIcon(
                                        kind = KiraIconKind.SHIELD,
                                        tint = colors.warning.copy(alpha = 0.85f),
                                        size = 12.dp,
                                    )
                                }
                            }
                            if (statusBadge != null) {
                                Text(
                                    text = statusBadge,
                                    style = Kira.typography.caption.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = statusColor,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                        if (rowExpanded && hasDetails) {
                            Text(
                                text = "${tc.tool} ${tc.argsPreview}",
                                style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(start = 13.dp, top = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class ScheduledDeliveryMeta(
    val daemon: String,
    val title: String,
    val failed: Boolean,
    val body: String,
    val rawDetails: String? = null,
)

private data class AgentHandoffMeta(
    val fromTitle: String,
    val body: String,
)

private fun parseStructuredMarker(raw: String, prefix: String): Pair<Map<String, String>, String>? {
    if (!raw.startsWith(prefix)) return null
    val closeIdx = raw.indexOf("]]")
    if (closeIdx < prefix.length) return null
    val header = raw.substring(prefix.length, closeIdx)
    val fields = header.split('|').mapNotNull { entry ->
        val eq = entry.indexOf('=')
        if (eq <= 0) null else entry.substring(0, eq) to entry.substring(eq + 1)
    }.toMap()
    val body = raw.substring(closeIdx + 2).trimStart('\n', '\r')
    return fields to body
}

private const val SCHEDULE_RAW_DELIMITER = "\n---kira-raw---\n"

private fun summarizeLegacyScheduleJson(rawBody: String): Pair<String, String?> {
    val trimmed = rawBody.trim()
    if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return rawBody to null
    val statusMatch = Regex(""""status"\s*:\s*"([^"]+)"""").find(trimmed)?.groupValues?.getOrNull(1)
    val repliedMatch = Regex(""""to_user"\s*:\s*"([^"]+)"""").findAll(trimmed).map { "@${it.groupValues[1]}" }.distinct().toList()
    val hasErrors = Regex(""""errors"\s*:\s*\[\s*\{""").containsMatchIn(trimmed)
    val summary = when {
        repliedMatch.isNotEmpty() -> "Replied to ${repliedMatch.take(3).joinToString(", ")}"
        hasErrors -> "Completed with errors — expand raw output for details."
        statusMatch == "no_new_replies" -> "Checked — no new replies."
        !statusMatch.isNullOrBlank() -> statusMatch.replace('_', ' ').replaceFirstChar { it.uppercase() }
        else -> return rawBody to null
    }
    return summary to trimmed
}

private fun parseScheduledDelivery(raw: String): ScheduledDeliveryMeta? {
    val (fields, body) = parseStructuredMarker(raw, "[[kira-schedule|") ?: return null
    val delimIdx = body.indexOf(SCHEDULE_RAW_DELIMITER)
    val (displayBody, rawDetails) = if (delimIdx >= 0) {
        body.substring(0, delimIdx).trim() to body.substring(delimIdx + SCHEDULE_RAW_DELIMITER.length).trim().takeIf { it.isNotEmpty() }
    } else {
        summarizeLegacyScheduleJson(body)
    }
    return ScheduledDeliveryMeta(
        daemon = fields["daemon"].orEmpty(),
        title = fields["title"].orEmpty().ifBlank { "Scheduled Task" },
        failed = fields["status"].equals("failed", ignoreCase = true),
        body = displayBody,
        rawDetails = rawDetails,
    )
}

private fun parseAgentHandoff(raw: String): AgentHandoffMeta? {
    val (fields, body) = parseStructuredMarker(raw, "[[kira-handoff|") ?: return null
    return AgentHandoffMeta(
        fromTitle = fields["from"].orEmpty().ifBlank { "Kira" },
        body = body,
    )
}

/**
 * Editorial chat message bubble with full Markdown (bold, italic, strikethrough, clickable links,
 * ordered lists, quotes, tables, syntax-highlighted code blocks with Copy & Preview),
 * collapsible reasoning/tool work log, selectable text, visual/document attachments, clickable citations,
 * structured Scheduled Delivery & Agent Handoff cards, and NativeCmpKit [KiraProgress] streaming indicator.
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
    messageId: String = "",
    reasoningSummary: String? = null,
    toolCalls: List<WorkLogToolItem> = emptyList(),
    timestampLabel: String? = null,
    attachmentsContent: (@Composable () -> Unit)? = null,
    onCitationClick: ((String) -> Unit)? = null,
    onPreviewArtifact: ((language: String, content: String) -> Unit)? = null,
) {
    val colors = Kira.colors
    val handoff = remember(text) { parseAgentHandoff(text) }
    val displayText = handoff?.body ?: text

    if (isUser) {
        Column(
            modifier = modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (handoff != null) {
                KiraStatusPill(
                    text = stringResource(Res.string.chat_handoff_from_fmt, handoff.fromTitle),
                    tone = KiraPillTone.ACCENT,
                    showDot = true,
                )
            }
            if (attachmentsContent != null) {
                attachmentsContent()
            } else if (attachments.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    attachments.forEach { att ->
                        KiraStatusPill(att, tone = KiraPillTone.NEUTRAL)
                    }
                }
            }
            if (displayText.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .widthIn(max = 560.dp)
                        .clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp))
                        .background(colors.navPill)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    SelectionContainer {
                        Text(
                            text = displayText,
                            style = Kira.typography.body.copy(textDirection = TextDirection.Content),
                            color = colors.onNavPill,
                        )
                    }
                }
            }
            if (!timestampLabel.isNullOrBlank()) {
                Text(
                    text = timestampLabel,
                    style = Kira.typography.caption.copy(fontSize = 11.sp),
                    color = colors.onSurfaceVariant.copy(alpha = 0.72f),
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    } else {
        val isStreaming = streaming
        val scheduled = remember(displayText) { parseScheduledDelivery(displayText) }
        val markdownText = scheduled?.body ?: displayText
        val blocks = remember(markdownText) { parseMarkdownBlocks(markdownText) }
        val inlineCodeBg = colors.onSurface.copy(alpha = if (colors.isDark) 0.11f else 0.07f)
        val inlineCodeFg = colors.onSurface.copy(alpha = 0.92f)
        val linkColor = colors.primary
        val assistantBodyStyle = Kira.typography.body.copy(lineHeight = 24.sp, textDirection = TextDirection.Content)
        @Suppress("DEPRECATION")
        val clipboard = LocalClipboardManager.current

        Column(
            modifier = modifier.fillMaxWidth().padding(vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(colors.primary.copy(alpha = if (colors.isDark) 0.18f else 0.12f))
                        .border(1.dp, colors.primary.copy(alpha = 0.28f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    KiraLogoMark(size = 15.dp)
                }
                Text(
                    text = roleLabel,
                    style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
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
                if (!timestampLabel.isNullOrBlank() && !isStreaming) {
                    Text(
                        text = timestampLabel,
                        style = Kira.typography.caption.copy(fontSize = 11.sp),
                        color = colors.onSurfaceVariant.copy(alpha = 0.72f),
                    )
                }
            }

            if (handoff != null) {
                KiraStatusPill(
                    text = stringResource(Res.string.chat_handoff_from_fmt, handoff.fromTitle),
                    tone = KiraPillTone.ACCENT,
                )
            }

            if (scheduled != null) {
                val accent = if (scheduled.failed) colors.danger else colors.primary
                val cardShape = RoundedCornerShape(KiraRadius.l)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                        .clip(cardShape)
                        .background(colors.surfaceElevated)
                        .border(0.5.dp, colors.borderSubtle, cardShape)
                        .testTag("chat.msg.$messageId.schedule-card"),
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .fillMaxHeight()
                            .background(accent.copy(alpha = 0.82f)),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            KiraStatusPill(
                                text = stringResource(if (scheduled.failed) Res.string.chat_schedule_failed_badge else Res.string.chat_schedule_badge),
                                tone = if (scheduled.failed) KiraPillTone.DANGER else KiraPillTone.ACCENT,
                                showDot = true,
                            )
                            if (scheduled.daemon.isNotBlank()) {
                                KiraStatusPill(text = scheduled.daemon, tone = KiraPillTone.NEUTRAL)
                            }
                        }
                        Text(
                            text = scheduled.title,
                            style = Kira.typography.label.copy(
                                fontWeight = FontWeight.SemiBold,
                                textDirection = TextDirection.Content,
                            ),
                            color = colors.onSurface,
                        )
                        val cleanedScheduledBody = stripInlineCitationWireMarkers(scheduled.body)
                        if (cleanedScheduledBody.isNotBlank()) {
                            val isRtl = isFirstStrongRtl(cleanedScheduledBody)
                            CompositionLocalProvider(LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                                SelectionContainer {
                                    Text(
                                        text = formatInlineMarkdown(cleanedScheduledBody, inlineCodeBg, inlineCodeFg, linkColor, isRtl),
                                        style = assistantBodyStyle.copy(
                                            textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                                        ),
                                        color = colors.onSurface,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                        if (!scheduled.rawDetails.isNullOrBlank()) {
                            var showRaw by remember(messageId, scheduled.rawDetails) { mutableStateOf(false) }
                            Text(
                                text = stringResource(if (showRaw) Res.string.chat_schedule_hide_raw else Res.string.chat_schedule_show_raw),
                                style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                color = colors.primary,
                                modifier = Modifier
                                    .kiraClickable(shape = RoundedCornerShape(6.dp)) { showRaw = !showRaw }
                                    .padding(vertical = 2.dp)
                                    .testTag("chat.msg.$messageId.schedule-raw-toggle"),
                            )
                            if (showRaw) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(KiraRadius.m))
                                        .background(colors.surface)
                                        .border(0.5.dp, colors.borderSubtle, RoundedCornerShape(KiraRadius.m))
                                        .padding(8.dp),
                                ) {
                                    SelectionContainer {
                                        Text(
                                            text = scheduled.rawDetails,
                                            style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                            color = colors.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                return
            }

            if (!reasoningSummary.isNullOrBlank() || toolCalls.isNotEmpty()) {
                KiraWorkLogAccordion(
                    messageId = messageId.ifBlank { roleLabel },
                    reasoningSummary = reasoningSummary,
                    toolCalls = toolCalls,
                    streaming = isStreaming,
                )
            }

            if (attachmentsContent != null) {
                attachmentsContent()
            } else if (attachments.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    attachments.forEach { att ->
                        KiraStatusPill(att, tone = KiraPillTone.NEUTRAL)
                    }
                }
            }

            SelectionContainer {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    blocks.forEachIndexed { idx, block ->
                        when (block) {
                            is MarkdownBlock.Heading -> {
                                val isRtl = isFirstStrongRtl(block.text)
                                CompositionLocalProvider(LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                                    Text(
                                        text = formatInlineMarkdown(block.text, inlineCodeBg, inlineCodeFg, linkColor, isRtl),
                                        style = Kira.typography.title.copy(
                                            fontSize = when (block.level) {
                                                1 -> 17.5.sp
                                                2 -> 16.sp
                                                else -> 15.sp
                                            },
                                            lineHeight = 24.sp,
                                            textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                                        ),
                                        color = colors.onSurface,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = if (idx > 0) 6.dp else 0.dp, bottom = 2.dp),
                                    )
                                }
                            }
                            is MarkdownBlock.Bullet -> {
                                val isRtl = isFirstStrongRtl(block.text)
                                CompositionLocalProvider(LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = (block.indentLevel * 16).dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        Text(
                                            text = if (block.indentLevel > 0) "◦" else "•",
                                            style = assistantBodyStyle.copy(
                                                textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                                            ),
                                            color = colors.primary,
                                        )
                                        Text(
                                            text = formatInlineMarkdown(block.text, inlineCodeBg, inlineCodeFg, linkColor, isRtl),
                                            style = assistantBodyStyle.copy(
                                                textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                                            ),
                                            color = colors.onSurface,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                            is MarkdownBlock.OrderedItem -> {
                                val isRtl = isFirstStrongRtl(block.text)
                                CompositionLocalProvider(LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = (block.indentLevel * 16).dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        Text(
                                            text = "${block.number}.",
                                            style = assistantBodyStyle.copy(
                                                fontWeight = FontWeight.Medium,
                                                textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                                            ),
                                            color = colors.primary,
                                        )
                                        Text(
                                            text = formatInlineMarkdown(block.text, inlineCodeBg, inlineCodeFg, linkColor, isRtl),
                                            style = assistantBodyStyle.copy(
                                                textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                                            ),
                                            color = colors.onSurface,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                            is MarkdownBlock.Quote -> {
                                val isRtl = isFirstStrongRtl(block.text)
                                CompositionLocalProvider(LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(colors.surfaceVariant.copy(alpha = 0.55f))
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(3.dp)
                                                .heightIn(min = 18.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(colors.primary.copy(alpha = 0.7f)),
                                        )
                                        Text(
                                            text = formatInlineMarkdown(block.text, inlineCodeBg, inlineCodeFg, linkColor, isRtl),
                                            style = assistantBodyStyle.copy(
                                                fontStyle = FontStyle.Italic,
                                                textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                                            ),
                                            color = colors.onSurfaceVariant,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                            MarkdownBlock.HorizontalRule -> KiraDivider(modifier = Modifier.padding(vertical = 2.dp))
                            is MarkdownBlock.Table -> {
                                val tableShape = RoundedCornerShape(KiraRadius.s)
                                val colCount = block.headers.size.coerceAtLeast(1)
                                val headerStyle = Kira.typography.caption.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    textDirection = TextDirection.Content,
                                )
                                val cellStyle = Kira.typography.caption.copy(
                                    textDirection = TextDirection.Content,
                                )
                                val measurer = rememberTextMeasurer()
                                val density = LocalDensity.current
                                val horizontalPad = 12.dp
                                val colGap = 12.dp
                                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                                    val availableWidth = maxWidth
                                    val totalChrome = horizontalPad * 2 + colGap * (colCount - 1)
                                    val usableWidth = (availableWidth - totalChrome).coerceAtLeast(104.dp)
                                    val naturalWidths = remember(block.headers, block.rows, density, headerStyle, cellStyle, inlineCodeBg, inlineCodeFg, linkColor) {
                                        List(colCount) { cIdx ->
                                            val headerRendered = formatInlineMarkdown(
                                                block.headers.getOrElse(cIdx) { "" },
                                                inlineCodeBg,
                                                inlineCodeFg,
                                                linkColor,
                                            ).text
                                            var maxPx = headerRendered.lineSequence().maxOfOrNull { line ->
                                                measurer.measure(line, style = headerStyle, softWrap = false).size.width
                                            } ?: 0
                                            block.rows.forEach { row ->
                                                val cellRendered = formatInlineMarkdown(
                                                    row.getOrElse(cIdx) { "" },
                                                    inlineCodeBg,
                                                    inlineCodeFg,
                                                    linkColor,
                                                ).text
                                                val w = cellRendered.lineSequence().maxOfOrNull { line ->
                                                    measurer.measure(line, style = cellStyle, softWrap = false).size.width
                                                } ?: 0
                                                if (w > maxPx) maxPx = w
                                            }
                                            with(density) { (maxPx.toDp() + 10.dp).coerceIn(72.dp, 160.dp) }
                                        }
                                    }
                                    val totalNatural = naturalWidths.fold(0.dp) { acc, w -> acc + w }
                                    val colWidths = when {
                                        totalNatural <= usableWidth -> {
                                            val extraPerCol = (usableWidth - totalNatural) / colCount
                                            naturalWidths.map { it + extraPerCol }
                                        }
                                        colCount <= 3 && usableWidth / colCount >= 92.dp -> {
                                            val scale = usableWidth.value / totalNatural.value
                                            val scaled = naturalWidths.map { (it.value * scale).dp.coerceAtLeast(80.dp) }
                                            val scaledSum = scaled.fold(0.dp) { acc, w -> acc + w }
                                            if (scaledSum <= usableWidth) {
                                                val rem = (usableWidth - scaledSum) / colCount
                                                scaled.map { it + rem }
                                            } else {
                                                scaled
                                            }
                                        }
                                        else -> {
                                            naturalWidths.map { it.coerceIn(104.dp, 160.dp) }
                                        }
                                    }
                                    val tableWidth = maxOf(availableWidth, colWidths.fold(totalChrome) { acc, w -> acc + w })
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(tableShape)
                                            .border(1.dp, colors.borderSubtle, tableShape)
                                            .horizontalScroll(rememberScrollState()),
                                    ) {
                                        Column(modifier = Modifier.width(tableWidth)) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(colors.surfaceElevated)
                                                    .padding(horizontal = horizontalPad, vertical = 7.dp),
                                                horizontalArrangement = Arrangement.spacedBy(colGap),
                                            ) {
                                                block.headers.forEachIndexed { cIdx, header ->
                                                    Text(
                                                        text = formatInlineMarkdown(header, inlineCodeBg, inlineCodeFg, linkColor),
                                                        style = headerStyle,
                                                        color = colors.onSurface,
                                                        modifier = Modifier.width(colWidths[cIdx]),
                                                    )
                                                }
                                            }
                                            block.rows.forEachIndexed { rIdx, row ->
                                                KiraDivider()
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .background(if (rIdx % 2 == 1) colors.surfaceVariant.copy(alpha = 0.4f) else Color.Transparent)
                                                        .padding(horizontal = horizontalPad, vertical = 7.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(colGap),
                                                ) {
                                                    block.headers.indices.forEach { cIdx ->
                                                        Text(
                                                            text = formatInlineMarkdown(row.getOrElse(cIdx) { "" }, inlineCodeBg, inlineCodeFg, linkColor),
                                                            style = cellStyle,
                                                            color = colors.onSurface,
                                                            modifier = Modifier.width(colWidths[cIdx]),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            is MarkdownBlock.Paragraph -> {
                                val isRtl = isFirstStrongRtl(block.text)
                                CompositionLocalProvider(LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                                    Text(
                                        text = formatInlineMarkdown(block.text, inlineCodeBg, inlineCodeFg, linkColor, isRtl),
                                        style = assistantBodyStyle.copy(
                                            textDirection = if (isRtl) TextDirection.Rtl else TextDirection.Ltr,
                                        ),
                                        color = colors.onSurface,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                            is MarkdownBlock.Code -> {
                                var copied by remember(block.content) { mutableStateOf(false) }
                                LaunchedEffect(copied) {
                                    if (copied) {
                                        delay(1_500)
                                        copied = false
                                    }
                                }
                                val highlighted = remember(block.content, colors.isDark) {
                                    highlightCode(
                                        code = block.content,
                                        keywordColor = colors.primary,
                                        stringColor = colors.success,
                                        commentColor = colors.onSurfaceVariant,
                                        numberColor = colors.warning,
                                    )
                                }
                                val copyLabel = stringResource(if (copied) Res.string.code_copied else Res.string.code_copy)
                                val previewLabel = stringResource(Res.string.code_preview)
                                val canPreview = onPreviewArtifact != null && block.language.lowercase() in PREVIEWABLE_LANGS
                                Column(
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
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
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
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            if (canPreview) {
                                                Row(
                                                    modifier = Modifier
                                                        .testTag("code.preview.$idx")
                                                        .kiraActionSemantics(previewLabel, Role.Button, onClick = {
                                                            onPreviewArtifact.invoke(block.language, block.content)
                                                        })
                                                        .kiraClickable(shape = RoundedCornerShape(6.dp), role = Role.Button, onClick = {
                                                            onPreviewArtifact.invoke(block.language, block.content)
                                                        })
                                                        .heightIn(min = 36.dp)
                                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                ) {
                                                    KiraVectorIcon(kind = KiraIconKind.EYE, tint = colors.primary, size = 13.dp)
                                                    Text(
                                                        text = previewLabel,
                                                        style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                                        color = colors.primary,
                                                        modifier = Modifier.clearAndSetSemantics {},
                                                    )
                                                }
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .testTag("code.copy.$idx")
                                                    .kiraActionSemantics(copyLabel, Role.Button, onClick = {
                                                        clipboard.setText(AnnotatedString(block.content))
                                                        copied = true
                                                    })
                                                    .kiraClickable(shape = RoundedCornerShape(6.dp), role = Role.Button, onClick = {
                                                        clipboard.setText(AnnotatedString(block.content))
                                                        copied = true
                                                    })
                                                    .heightIn(min = 36.dp)
                                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                KiraVectorIcon(
                                                    kind = if (copied) KiraIconKind.CHECK else KiraIconKind.COPY,
                                                    tint = if (copied) colors.success else colors.onSurfaceVariant,
                                                    size = 13.dp,
                                                )
                                                Text(
                                                    text = copyLabel,
                                                    style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                                    color = if (copied) colors.success else colors.onSurfaceVariant,
                                                    modifier = Modifier.clearAndSetSemantics {},
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = highlighted,
                                        style = Kira.typography.caption.copy(
                                            fontFamily = FontFamily.Monospace,
                                            textDirection = TextDirection.Ltr,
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
                    }

                    if (citations.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(end = 52.dp, bottom = 4.dp)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            citations.forEachIndexed { cIdx, cite ->
                                if (onCitationClick != null) {
                                    Box(
                                        modifier = Modifier
                                            .testTag("chat.citation.$cIdx")
                                            .kiraActionSemantics(cite, Role.Button, onClick = { onCitationClick(cite) })
                                            .kiraClickable(shape = RoundedCornerShape(12.dp), role = Role.Button, onClick = { onCitationClick(cite) })
                                            .heightIn(min = 28.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        KiraStatusPill(cite, tone = KiraPillTone.ACCENT)
                                    }
                                } else {
                                    KiraStatusPill(cite, tone = KiraPillTone.ACCENT)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Interactive preview sheet for HTML, SVG, Mermaid, Markdown, JSON, and CSV code artifacts. */
@Composable
fun KiraArtifactSheet(
    language: String,
    content: String,
    onDismiss: () -> Unit,
) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var copied by remember(content) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500)
            copied = false
        }
    }
    val colors = Kira.colors
    val isMarkdown = language.lowercase() in setOf("md", "markdown")
    KiraSheet(onDismiss = onDismiss, modifier = Modifier.testTag("artifact.sheet")) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(Res.string.artifact_preview_title, language),
                    style = Kira.typography.title,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                KiraButton(
                    text = stringResource(if (copied) Res.string.code_copied else Res.string.code_copy),
                    icon = if (copied) KiraIconKind.CHECK else KiraIconKind.COPY,
                    onClick = {
                        clipboard.setText(AnnotatedString(content))
                        copied = true
                    },
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("artifact.copy"),
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.dismiss),
                    onClick = close,
                    modifier = Modifier.testTag("artifact.close"),
                )
            }
            if (isMarkdown) {
                KiraMessageBubble(
                    roleLabel = language,
                    text = content,
                    isUser = false,
                )
            } else {
                SelectionContainer {
                    Text(
                        text = remember(content, colors.isDark) {
                            highlightCode(
                                code = content,
                                keywordColor = colors.primary,
                                stringColor = colors.success,
                                commentColor = colors.onSurfaceVariant,
                                numberColor = colors.warning,
                            )
                        },
                        style = Kira.typography.caption.copy(
                            fontFamily = FontFamily.Monospace,
                            textDirection = TextDirection.Ltr,
                            lineHeight = 18.sp,
                        ),
                        color = colors.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(KiraRadius.m))
                            .background(colors.surfaceVariant)
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp),
                    )
                }
            }
        }
    }
}

private val CEO_ARG_KV_REGEX = Regex(""""([a-zA-Z0-9_]{1,24})"\s*:\s*("([^"\\]{1,80})"|(-?\d+(?:\.\d+)?|true|false))""")
private val CEO_META_KEYS = setOf("kind", "tool", "target", "space_id", "run_id", "taint", "created_at", "expires_at")

private fun extractCeoPreviewPairs(ceoJson: String): List<Pair<String, String>> =
    CEO_ARG_KV_REGEX.findAll(ceoJson)
        .mapNotNull { m ->
            val key = m.groupValues[1]
            if (key in CEO_META_KEYS) return@mapNotNull null
            val rawVal = m.groupValues[3].ifEmpty { m.groupValues[4] }.trim()
            if (rawVal.isEmpty()) null else key to rawVal
        }
        .distinctBy { it.first }
        .take(4)
        .toList()

/**
 * EffectBroker approval card with semantic border, structured arg preview, plain-language warning,
 * and explicit consent buttons.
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
    val previewPairs = remember(ceoJson) { extractCeoPreviewPairs(ceoJson) }
    KiraCard(
        modifier = modifier.testTag("approval.$effectId"),
        containerColor = Kira.colors.surfaceElevated,
        borderColor = if (tainted) Kira.colors.danger.copy(alpha = 0.40f) else Kira.colors.warning.copy(alpha = 0.35f),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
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
        if (previewPairs.isNotEmpty() && !showRaw) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                previewPairs.forEach { (k, v) ->
                    KiraStatusPill("$k: $v", tone = KiraPillTone.NEUTRAL)
                }
            }
        }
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
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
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
