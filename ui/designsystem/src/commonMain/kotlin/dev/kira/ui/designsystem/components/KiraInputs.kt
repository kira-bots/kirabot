package dev.kira.ui.designsystem.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.kit.components.TextFieldSync
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraMotion
import dev.kira.ui.kit.theme.KiraRadius
import dev.kira.ui.markdown.firstStrongDirectionRtlOrNull

private val SingleLineFieldShape = RoundedCornerShape(16.dp)
private val MultiLineFieldShape = RoundedCornerShape(KiraRadius.l)
private val ComposerShape = RoundedCornerShape(20.dp)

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
    val shape = if (singleLine) SingleLineFieldShape else MultiLineFieldShape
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
    var attachMenuOpen by remember { mutableStateOf(false) }
    val hasText = value.text.isNotBlank()
    val borderColor by animateColorAsState(
        targetValue = if (hasText) colors.navPill.copy(alpha = 0.55f) else KiraLayers.line,
        animationSpec = tween(KiraMotion.SHORT_MS, easing = KiraMotion.EasingStandard),
        label = "composer-border",
    )
    val borderWidth = if (hasText) 1.dp else 0.5.dp
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(ComposerShape)
            .background(KiraLayers.raised)
            .border(borderWidth, borderColor, ComposerShape)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        // Keep a usable text column when three independently tappable controls would squeeze it.
        val stacked = LocalDensity.current.fontScale >= 1.5f && maxWidth < 380.dp
        if (stacked) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                ComposerInputField(
                    value = value,
                    onValueChange = onValueChange,
                    placeholder = placeholder,
                    maxLines = 2,
                    inputModifier = inputModifier,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    ComposerAttachButton(
                        attachLabel = attachLabel,
                        attachMenuItems = attachMenuItems,
                        onAttach = onAttach,
                        attachMenuOpen = attachMenuOpen,
                        onOpenMenu = { attachMenuOpen = true },
                        onDismissMenu = { attachMenuOpen = false },
                    )
                    Spacer(Modifier.weight(1f))
                    ComposerActionButtons(
                        streaming = streaming,
                        hasText = hasText,
                        canSend = canSend,
                        sendLabel = sendLabel,
                        stopLabel = stopLabel,
                        voiceLabel = voiceLabel,
                        recordLabel = recordLabel,
                        onSend = onSend,
                        onStop = onStop,
                        onRecord = onRecord,
                        onOpenVoice = onOpenVoice,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                ComposerAttachButton(
                    attachLabel = attachLabel,
                    attachMenuItems = attachMenuItems,
                    onAttach = onAttach,
                    attachMenuOpen = attachMenuOpen,
                    onOpenMenu = { attachMenuOpen = true },
                    onDismissMenu = { attachMenuOpen = false },
                )
                ComposerInputField(
                    value = value,
                    onValueChange = onValueChange,
                    placeholder = placeholder,
                    maxLines = 5,
                    inputModifier = inputModifier,
                    modifier = Modifier.weight(1f),
                )
                ComposerActionButtons(
                    streaming = streaming,
                    hasText = hasText,
                    canSend = canSend,
                    sendLabel = sendLabel,
                    stopLabel = stopLabel,
                    voiceLabel = voiceLabel,
                    recordLabel = recordLabel,
                    onSend = onSend,
                    onStop = onStop,
                    onRecord = onRecord,
                    onOpenVoice = onOpenVoice,
                )
            }
        }
    }
}

@Composable
private fun ComposerAttachButton(
    attachLabel: String,
    attachMenuItems: List<KiraMenuItem>,
    onAttach: (() -> Unit)?,
    attachMenuOpen: Boolean,
    onOpenMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        attachMenuItems.size > 1 -> Box(
            modifier = modifier.heightIn(min = 44.dp),
            contentAlignment = Alignment.Center,
        ) {
            KiraCircleIconButton(
                icon = KiraIconKind.PLUS,
                contentDescriptionText = attachLabel,
                onClick = onOpenMenu,
                sizeDp = 36,
                compact = true,
                modifier = Modifier.testTag("chat.composer.attach"),
            )
            KiraMenu(
                expanded = attachMenuOpen,
                onDismiss = onDismissMenu,
                items = attachMenuItems,
            )
        }
        attachMenuItems.size == 1 -> Box(
            modifier = modifier.heightIn(min = 44.dp),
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
            modifier = modifier.heightIn(min = 44.dp),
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

@Composable
private fun ComposerInputField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    placeholder: String,
    maxLines: Int,
    inputModifier: Modifier,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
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
        maxLines = maxLines,
        modifier = modifier
            .then(inputModifier)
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

@Composable
private fun ComposerActionButtons(
    streaming: Boolean,
    hasText: Boolean,
    canSend: Boolean,
    sendLabel: String,
    stopLabel: String,
    voiceLabel: String,
    recordLabel: String,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onRecord: (() -> Unit)?,
    onOpenVoice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.heightIn(min = 44.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            streaming -> Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (hasText) {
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
            hasText || canSend -> KiraCircleIconButton(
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
