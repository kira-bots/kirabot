@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.kira.ui.designsystem.components

import dev.kira.ui.markdown.stripInlineCitationWireMarkers

import dev.kira.ui.markdown.MarkdownBlock
import dev.kira.ui.markdown.PREVIEWABLE_CODE_LANGS
import dev.kira.ui.markdown.firstStrongDirectionRtlOrNull
import dev.kira.ui.markdown.formatInlineMarkdown
import dev.kira.ui.markdown.highlightCode
import dev.kira.ui.markdown.isFirstStrongRtl
import dev.kira.ui.markdown.parseMarkdownBlocks
import dev.kira.ui.kit.components.TextFieldSync
import dev.kira.ui.kit.components.kiraWindowSemantics

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.combinedClickable
import dev.kira.ui.designsystem.resources.worklog_collapse
import dev.kira.ui.designsystem.resources.worklog_pending
import dev.kira.ui.designsystem.resources.rich_details
import dev.kira.ui.designsystem.resources.worklog_warning
import dev.kira.ui.designsystem.resources.worklog_partial
import dev.kira.ui.designsystem.resources.inbox_status_denied
import dev.kira.ui.designsystem.resources.paused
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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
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
import dev.kira.ui.designsystem.resources.chat_automation_active_pill_fmt
import dev.kira.ui.designsystem.resources.chat_automation_stop_short
import dev.kira.ui.designsystem.resources.approval_approving
import dev.kira.ui.designsystem.resources.approval_resuming
import dev.kira.ui.designsystem.resources.approval_denying
import dev.kira.ui.designsystem.resources.approval_session
import dev.kira.ui.designsystem.resources.approval_autonomy
import dev.kira.ui.designsystem.resources.approval_workspace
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
import dev.kira.ui.designsystem.resources.schedule_card_runs_fmt
import dev.kira.ui.designsystem.resources.schedule_card_view_history
import dev.kira.ui.designsystem.resources.schedule_priority_high_short
import dev.kira.ui.designsystem.resources.schedule_priority_low_short
import dev.kira.ui.designsystem.resources.schedule_priority_medium_short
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
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.LocalKiraReducedMotion
import dev.kira.ui.kit.theme.KiraMotion
import dev.kira.ui.kit.theme.KiraRadius
import dev.kira.ui.kit.theme.KiraSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.jetbrains.compose.resources.stringResource

private val LocalSelectionColors = androidx.compose.runtime.staticCompositionLocalOf<SelectionColors?> { null }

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
    val shape = RoundedCornerShape(19.dp)
    val clickMod = if (onClick != null) {
        Modifier.kiraClickable(shape = shape, role = Role.Button, onClick = onClick)
    } else {
        Modifier
    }
    Surface(
        modifier = modifier.fillMaxWidth().then(clickMod),
        shape = shape,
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
                fontSize = 12.sp, lineHeight = 16.sp,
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
    val shape = RoundedCornerShape(12.dp)
    val palette = LocalSelectionColors.current
    val bg by animateColorAsState(
        targetValue = if (selected) {
            palette?.ink ?: Kira.colors.navPill
        } else {
            KiraLayers.card
        },
        animationSpec = tween(KiraMotion.SHORT_MS),
        label = "chip-bg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) palette?.paper ?: Kira.colors.onNavPill else palette?.muted ?: Kira.colors.onSurfaceVariant,
        animationSpec = tween(KiraMotion.SHORT_MS),
        label = "chip-fg",
    )
    val chipBorder = if (!selected) {
        Modifier.border(0.5.dp, KiraLayers.line, shape)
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

@Immutable
class SelectionColors internal constructor(dark: Boolean) {
    val paper = if (dark) Color(0xFF101011) else Color.White
    val card = if (dark) Color(0xFF1C1C1E) else Color(0xFFF7F7F8)
    val track = if (dark) Color(0xFF303033) else Color(0xFFE8E8EB)
    val line = if (dark) Color(0xFF49494D) else Color(0xFFD1D1D5)
    val ink = if (dark) Color(0xFFFAFAFA) else Color(0xFF18181B)
    val muted = if (dark) Color(0xFFD4D4D8) else Color(0xFF45454B)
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
) {
    if (options.isEmpty()) return
    val outerShape = RoundedCornerShape(KiraRadius.m)
    val innerShape = RoundedCornerShape(8.dp)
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
            .background(palette.track, outerShape)
            .border(1.dp, palette.line, outerShape)
            .padding(3.dp),
    ) {
        val option: @Composable (Int, Modifier) -> Unit = { idx, slot ->
            val label = options[idx]
            val selected = idx == selectedIndex
            val tagMod = if (optionTagPrefix != null) Modifier.testTag("$optionTagPrefix.$idx") else Modifier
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
                    .then(
                        if (selected) Modifier.background(palette.ink, innerShape)
                            .border(1.dp, palette.muted, innerShape)
                        else Modifier,
                    )
                    .padding(vertical = 7.dp, horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = Kira.typography.caption.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
                    color = if (selected) palette.paper else palette.muted,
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
    val shape = RoundedCornerShape(if (singleLine) 16.dp else KiraRadius.l)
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
            .background(KiraLayers.card, shape)
            .border(0.5.dp, KiraLayers.line, shape)
            .padding(horizontal = 14.dp),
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
    val shape = RoundedCornerShape(20.dp)
    var attachMenuOpen by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = if (value.text.isNotBlank()) colors.navPill.copy(alpha = 0.55f) else KiraLayers.line,
        animationSpec = tween(KiraMotion.SHORT_MS),
        label = "composer-border",
    )
    val borderWidth = if (value.text.isNotBlank()) 1.dp else 0.5.dp
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(KiraLayers.raised)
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
            Text(title, modifier = Modifier.weight(1f), style = Kira.typography.title.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold), color = Kira.colors.onSurface)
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
    detail: String? = null,
) {
    var showDetail by remember(message, detail) { mutableStateOf(false) }
    val shape = RoundedCornerShape(KiraRadius.m)
    val isDark = Kira.colors.isDark
    val bannerSurface = Kira.colors.danger.copy(alpha = if (isDark) 0.09f else 0.06f).compositeOver(KiraLayers.card)
    val bannerBorder = Kira.colors.danger.copy(alpha = 0.17f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bannerSurface)
            .border(0.5.dp, bannerBorder, shape)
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
                    Modifier.kiraClickable(shape = shape) { showDetail = !showDetail }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        stringResource(if (showDetail) Res.string.approval_hide_details else Res.string.rich_details),
                        style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant,
                    )
                    KiraVectorIcon(
                        kind = if (showDetail) KiraIconKind.CHEVRON_UP else KiraIconKind.CHEVRON_DOWN,
                        tint = Kira.colors.onSurfaceVariant, size = 11.dp,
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

internal fun workLogTone(status: String): KiraPillTone = when (status.trim().lowercase()) {
    "succeeded", "ok" -> KiraPillTone.SUCCESS
    "partial_failure", "warning", "paused", "awaiting_approval" -> KiraPillTone.WARNING
    "failed", "error", "denied" -> KiraPillTone.DANGER
    "running", "pending" -> KiraPillTone.ACCENT
    else -> KiraPillTone.NEUTRAL
}

@Composable
private fun WorkLogDot(tone: KiraPillTone, color: Color, modifier: Modifier) {
    val opacity = if (tone == KiraPillTone.ACCENT && !LocalKiraReducedMotion.current) {
        rememberInfiniteTransition(label = "tool").animateFloat(
            initialValue = 0.38f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(720), RepeatMode.Reverse),
            label = "tool activity",
        ).value
    } else 1f
    Box(modifier.size(7.dp).background(color.copy(alpha = opacity), CircleShape))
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
    onReasoningExpand: () -> Unit = {},
    onReasoningCollapse: () -> Unit = {},
) {
    if (reasoningSummary.isNullOrBlank() && toolCalls.isEmpty()) return
    val clipboard = LocalClipboardManager.current
    var expanded by remember(messageId) { mutableStateOf(false) }
    var expandedToolIdx by remember(messageId) { mutableStateOf<Int?>(null) }
    val colors = Kira.colors
    val toggle = {
        if (expanded) onReasoningCollapse() else onReasoningExpand()
        expanded = !expanded
    }
    val totalMs = toolCalls.mapNotNull { it.durationMs }.sum().takeIf { it > 0L }
    val runningTool = if (streaming) toolCalls.lastOrNull { workLogTone(it.status) == KiraPillTone.ACCENT } else null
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
    val shape = RoundedCornerShape(17.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(KiraLayers.card, shape)
            .border(0.5.dp, colors.borderSubtle, shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("chat.msg.$messageId.worklog")
                .kiraActionSemantics(headerText, Role.Button, selectedState = expanded, onClick = toggle)
                .kiraClickable(shape = shape, role = Role.Button, onClick = toggle)
                .heightIn(min = 40.dp)
                .padding(horizontal = 13.dp, vertical = 8.dp),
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
                    .padding(start = 12.dp, end = 12.dp, bottom = 5.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                KiraDivider()
                if (!reasoningSummary.isNullOrBlank()) {
                    var tall by remember(messageId) { mutableStateOf(false) }
                    Column(
                        Modifier.fillMaxWidth().testTag("chat.msg.$messageId.reasoning")
                            .combinedClickable(
                                onClick = toggle,
                                onLongClick = { clipboard.setText(AnnotatedString(reasoningSummary)) },
                            ).padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = reasoningSummary.trim(),
                            style = Kira.typography.body.copy(fontSize = 14.sp, lineHeight = 22.sp, textDirection = TextDirection.Content),
                            color = colors.onSurfaceVariant,
                            onTextLayout = { tall = it.lineCount >= 4 },
                        )
                        if (tall) Text(
                            stringResource(Res.string.worklog_collapse),
                            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                            color = colors.primary,
                        )
                    }
                }
                val untrustedHint = stringResource(Res.string.tools_untrusted_hint)
                toolCalls.forEachIndexed { idx, tc ->
                    if (idx > 0 || !reasoningSummary.isNullOrBlank()) KiraDivider()
                    val tone = workLogTone(tc.status)
                    val statusColor = when (tone) {
                        KiraPillTone.SUCCESS -> colors.success
                        KiraPillTone.DANGER -> colors.danger
                        KiraPillTone.ACCENT -> colors.primary
                        KiraPillTone.WARNING -> colors.warning
                        KiraPillTone.NEUTRAL -> colors.onSurfaceVariant
                    }
                    val statusBadge = when (tc.status.trim().lowercase()) {
                        "running" -> stringResource(Res.string.worklog_tool_running)
                        "pending" -> stringResource(Res.string.worklog_pending)
                        "failed", "error" -> stringResource(Res.string.worklog_tool_failed)
                        "denied" -> stringResource(Res.string.inbox_status_denied)
                        "paused" -> stringResource(Res.string.paused)
                        "partial_failure" -> stringResource(Res.string.worklog_partial)
                        "warning" -> stringResource(Res.string.worklog_warning)
                        "awaiting_approval" -> stringResource(Res.string.worklog_tool_waiting)
                        else -> tc.durationMs?.takeIf { it > 0 }?.let(::formatCompactDurationMs)
                    }
                    val rowExpanded = expandedToolIdx == idx
                    val hasDetails = tc.argsPreview.isNotBlank()
                    val rowShape = RoundedCornerShape(8.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (rowExpanded) Modifier.background(colors.primary.copy(alpha = 0.06f), rowShape) else Modifier)
                            .then(
                                if (hasDetails) {
                                    Modifier.kiraClickable(shape = rowShape, role = Role.Button) {
                                        expandedToolIdx = if (rowExpanded) null else idx
                                    }
                                } else {
                                    Modifier
                                },
                            )
                            .padding(horizontal = 3.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            WorkLogDot(tone, statusColor, Modifier.testTag("chat.msg.$messageId.tool.${tc.id}.dot"))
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
                                        fontFamily = if (tone == KiraPillTone.SUCCESS || tone == KiraPillTone.NEUTRAL) FontFamily.Monospace else FontFamily.Default,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = if (tone == KiraPillTone.SUCCESS) colors.onSurfaceVariant else statusColor,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            if (hasDetails) KiraVectorIcon(
                                kind = if (rowExpanded) KiraIconKind.CHEVRON_UP else KiraIconKind.CHEVRON_DOWN,
                                tint = colors.onSurfaceVariant, size = 12.dp,
                            ) else Spacer(Modifier.size(12.dp))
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
    val daemonId: String = "",
    val scheduleId: String = "",
    val title: String,
    val failed: Boolean,
    val priority: String = "medium",
    val runCount: Long = 1L,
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
        daemonId = fields["daemonId"].orEmpty(),
        scheduleId = fields["scheduleId"].orEmpty(),
        title = fields["title"].orEmpty().ifBlank { "Scheduled Task" },
        failed = fields["status"].equals("failed", ignoreCase = true),
        priority = fields["priority"]?.trim()?.lowercase()?.takeIf { it in setOf("high", "medium", "low") } ?: "medium",
        runCount = fields["runs"]?.toLongOrNull()?.coerceAtLeast(1L) ?: 1L,
        body = displayBody,
        rawDetails = rawDetails,
    )
}

/** One cache per open conversation. Immutable snapshots allow concurrent readers on every target. */
@Stable
class AssistantMessageCache {
    private data class Entry(val id: String, val hash: Int, val text: String, val streaming: Boolean, val blocks: List<AssistantBlock>)
    private val entries = MutableStateFlow<List<Entry>>(emptyList())

    internal fun blocks(id: String, text: String, streaming: Boolean): List<AssistantBlock> {
        val hash = text.hashCode()
        entries.value.firstOrNull {
            it.id == id && it.streaming == streaming && it.hash == hash && it.text.length == text.length && it.text == text
        }?.let { return it.blocks }
        val blocks = parseAssistantBlocks(text, streaming)
        // Replace prior streaming revisions and avoid retaining oversized transcripts.
        if (text.length <= 65_536) {
            val entry = Entry(id, hash, text, streaming, blocks)
            entries.update { previous -> listOf(entry) + previous.filterNot { it.id == id }.take(31) }
        }
        return blocks
    }
}

private fun parseAssistantBlocks(text: String, streaming: Boolean) =
    parseRichChatUi(text, streaming).flatMap { part ->
        if (part is RichPart.Markdown) parseMarkdownBlocks(part.text).map { AssistantBlock.Prose(it) }
        else listOf(AssistantBlock.Structured(part))
    }

@Immutable
internal sealed interface AssistantBlock {
    data class Prose(val block: MarkdownBlock) : AssistantBlock
    data class Structured(val part: RichPart) : AssistantBlock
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
    onRichUiAction: ((actionType: String, payload: String, label: String) -> Unit)? = null,
    onExportBugReportSlice: ((String) -> Unit)? = null,
    debugReportsEnabled: Boolean = false,
    onReasoningExpand: () -> Unit = {},
    onReasoningCollapse: () -> Unit = {},
    onOpenScheduleHistory: ((daemonId: String, scheduleId: String, title: String, daemonLabel: String) -> Unit)? = null,
    messageCache: AssistantMessageCache? = null,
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
                        .background(colors.navPill, RoundedCornerShape(21.dp, 21.dp, 7.dp, 21.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    SelectionContainer {
                        Text(
                            text = displayText,
                            style = Kira.typography.body.copy(lineHeight = 24.sp, textDirection = TextDirection.Content),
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
        // True 80ms cadence throttle during active token streaming (never a debounce that starves fast
        // streams!) to cut full-document Markdown parse/allocation CPU and thermal heat on iOS while
        // keeping live text smooth and updating synchronously when streaming ends or cards update in place.
        val latestMarkdown by androidx.compose.runtime.rememberUpdatedState(markdownText)
        var throttledMarkdownText by remember(messageId) { mutableStateOf(markdownText) }
        if (!isStreaming && throttledMarkdownText != markdownText) {
            throttledMarkdownText = markdownText
        }
        androidx.compose.runtime.LaunchedEffect(messageId, isStreaming) {
            if (!isStreaming) return@LaunchedEffect
            while (true) {
                val current = latestMarkdown
                if (throttledMarkdownText != current) {
                    throttledMarkdownText = current
                }
                kotlinx.coroutines.delay(80L)
            }
        }
        val effectiveMarkdown = if (isStreaming) throttledMarkdownText else markdownText
        val parts = remember(messageCache, messageId, effectiveMarkdown, isStreaming) {
            messageCache?.blocks(messageId, effectiveMarkdown, isStreaming)
                ?: parseAssistantBlocks(effectiveMarkdown, isStreaming)
        }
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
                        .background(colors.primary.copy(alpha = if (colors.isDark) 0.18f else 0.12f), CircleShape)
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
                val accent = when {
                    scheduled.failed -> colors.danger
                    scheduled.priority == "high" -> colors.warning
                    scheduled.priority == "low" -> colors.onSurfaceVariant
                    else -> colors.primary
                }
                val (priorityLabelRes, priorityTone) = when (scheduled.priority) {
                    "high" -> Res.string.schedule_priority_high_short to KiraPillTone.WARNING
                    "low" -> Res.string.schedule_priority_low_short to KiraPillTone.NEUTRAL
                    else -> Res.string.schedule_priority_medium_short to KiraPillTone.ACCENT
                }
                val canOpenHistory = onOpenScheduleHistory != null && scheduled.scheduleId.isNotBlank()
                val cardShape = RoundedCornerShape(18.dp)
                val openHistoryMod = if (canOpenHistory) {
                    Modifier.kiraClickable(shape = cardShape, role = Role.Button) {
                        onOpenScheduleHistory?.invoke(
                            scheduled.daemonId,
                            scheduled.scheduleId,
                            scheduled.title,
                            scheduled.daemon,
                        )
                    }
                } else {
                    Modifier
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                        .clip(cardShape)
                        .background(KiraLayers.raised)
                        .border(0.5.dp, colors.borderSubtle, cardShape)
                        .then(openHistoryMod)
                        .testTag("chat.msg.$messageId.schedule-card"),
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .fillMaxHeight()
                            .background(accent.copy(alpha = 0.85f)),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            KiraStatusPill(
                                text = stringResource(if (scheduled.failed) Res.string.chat_schedule_failed_badge else Res.string.chat_schedule_badge),
                                tone = if (scheduled.failed) KiraPillTone.DANGER else KiraPillTone.ACCENT,
                                showDot = true,
                            )
                            KiraStatusPill(
                                text = stringResource(priorityLabelRes),
                                tone = priorityTone,
                            )
                            if (scheduled.daemon.isNotBlank()) {
                                KiraStatusPill(text = scheduled.daemon, tone = KiraPillTone.NEUTRAL)
                            }
                            if (scheduled.runCount > 1L) {
                                KiraStatusPill(
                                    text = stringResource(Res.string.schedule_card_runs_fmt, scheduled.runCount.toInt()),
                                    tone = KiraPillTone.NEUTRAL,
                                )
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
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (canOpenHistory) {
                                Text(
                                    text = stringResource(Res.string.schedule_card_view_history),
                                    style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.primary,
                                    modifier = Modifier
                                        .kiraClickable(shape = RoundedCornerShape(6.dp)) {
                                            onOpenScheduleHistory?.invoke(
                                                scheduled.daemonId,
                                                scheduled.scheduleId,
                                                scheduled.title,
                                                scheduled.daemon,
                                            )
                                        }
                                        .padding(vertical = 2.dp)
                                        .testTag("chat.msg.$messageId.schedule-history-btn"),
                                )
                            }
                            if (!scheduled.rawDetails.isNullOrBlank()) {
                                var showRaw by remember(messageId, scheduled.rawDetails) { mutableStateOf(false) }
                                Text(
                                    text = stringResource(if (showRaw) Res.string.chat_schedule_hide_raw else Res.string.chat_schedule_show_raw),
                                    style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                    color = colors.onSurfaceVariant,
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
                }
                return
            }

            if (!reasoningSummary.isNullOrBlank() || toolCalls.isNotEmpty()) {
                KiraWorkLogAccordion(
                    messageId = messageId.ifBlank { roleLabel },
                    reasoningSummary = reasoningSummary,
                    toolCalls = toolCalls,
                    streaming = isStreaming,
                    onReasoningExpand = onReasoningExpand,
                    onReasoningCollapse = onReasoningCollapse,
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
                    parts.forEachIndexed { idx, part ->
                        if (part !is AssistantBlock.Prose) {
                            val card = (part as AssistantBlock.Structured).part
                            androidx.compose.runtime.key(messageId, idx, card) {
                                RichChatCard(card, debugReportsEnabled, onRichUiAction, onExportBugReportSlice)
                            }
                            return@forEachIndexed
                        }
                        val block = part.block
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
                                            .background(colors.surfaceVariant.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(3.dp)
                                                .heightIn(min = 18.dp)
                                                .background(colors.primary.copy(alpha = 0.7f), RoundedCornerShape(2.dp)),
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
                                                    .background(KiraLayers.raised)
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
                                val canPreview = onPreviewArtifact != null && block.language.lowercase() in PREVIEWABLE_CODE_LANGS
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(KiraRadius.m))
                                        .background(KiraLayers.card)
                                        .border(0.5.dp, KiraLayers.line, RoundedCornerShape(KiraRadius.m)),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(KiraLayers.raised)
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
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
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

val RoutineMessageGap = 16.dp

@Composable
fun KiraActiveRoutinePill(
    autoTitle: String,
    intervalLabel: String,
    onOpenAutomations: (() -> Unit)? = null,
    onStopChatAutomation: (() -> Unit)? = null,
) {
    val colors = Kira.colors
    Row(
        modifier = Modifier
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
                        m.kiraClickable(shape = RoundedCornerShape(999.dp), role = Role.Button, onClick = onOpenAutomations)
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
                    .background(colors.danger.copy(alpha = 0.075f), RoundedCornerShape(999.dp))
                    .kiraClickable(
                        shape = RoundedCornerShape(999.dp),
                        role = Role.Button,
                        onClick = onStopChatAutomation,
                    )
                    .padding(horizontal = 8.dp, vertical = 3.dp)
                    .testTag("chat.active-automation-pill.stop"),
            )
        }
    }
}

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
    isSubmitting: Boolean = false,
    submittingLabel: String? = null,
    errorMessage: String? = null,
    workspaceLabel: String? = null,
    onApproveSession: (() -> Unit)? = null,
    onEnableFullAutonomy: (() -> Unit)? = null,
) {
    val approving = stringResource(Res.string.approval_approving)
    val denying = stringResource(Res.string.approval_denying)
    val resuming = stringResource(Res.string.approval_resuming)
    // Read the mutable lock inside the click handler too, before recomposition disables siblings.
    var localLabel by remember(effectId, errorMessage, isSubmitting) { mutableStateOf<String?>(null) }
    val busy = isSubmitting || localLabel != null
    fun submit(label: String, action: () -> Unit) {
        if (isSubmitting || localLabel != null) return
        localLabel = label
        action()
    }
    var showRaw by remember(effectId) { mutableStateOf(false) }
    val previewPairs = remember(ceoJson) { extractCeoPreviewPairs(ceoJson) }
    KiraCard(
        modifier = modifier.testTag("approval.$effectId"),
        containerColor = KiraLayers.card,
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
        if (busy) {
            Row(
                Modifier.testTag("approval.$effectId.progress"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KiraProgress(Modifier.size(16.dp), color = Kira.colors.onSurface)
                Text(submittingLabel ?: localLabel ?: approving, style = Kira.typography.label, color = Kira.colors.onSurface)
            }
        } else if (errorMessage != null) {
            KiraErrorBanner(message = errorMessage)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            KiraButton(
                text = stringResource(Res.string.approval_approve_once),
                onClick = { submit(approving, onApprove) },
                enabled = !expired && !busy,
                modifier = Modifier.testTag("approval.$effectId.approve"),
            )
            if (!tainted && onApproveAlways != null) {
                KiraButton(
                    text = stringResource(Res.string.approval_always_allow),
                    onClick = { submit(resuming, onApproveAlways) },
                    enabled = !expired && !busy,
                    style = KiraButtonStyle.Secondary,
                )
            }
            KiraButton(
                text = stringResource(Res.string.approval_deny),
                onClick = { submit(denying, onDeny) },
                enabled = !busy,
                style = KiraButtonStyle.Destructive,
                modifier = Modifier.testTag("approval.$effectId.deny"),
            )
            if (!tainted && onApproveSession != null) {
                KiraButton(
                    text = stringResource(Res.string.approval_session),
                    onClick = { submit(resuming, onApproveSession) },
                    enabled = !expired && !busy,
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("approval.$effectId.session"),
                )
            }
            if (!tainted && onEnableFullAutonomy != null) {
                val workspace = workspaceLabel?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.approval_workspace)
                KiraButton(
                    text = stringResource(Res.string.approval_autonomy, workspace),
                    onClick = { submit(resuming, onEnableFullAutonomy) },
                    enabled = !expired && !busy,
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("approval.$effectId.autonomy"),
                )
            }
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
