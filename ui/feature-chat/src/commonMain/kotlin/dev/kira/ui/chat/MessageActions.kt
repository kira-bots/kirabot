@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraMenu
import dev.kira.ui.designsystem.components.KiraMenuItem
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.chat_message_copied
import dev.kira.ui.designsystem.resources.chat_copy_message
import dev.kira.ui.designsystem.resources.chat_edit_message
import dev.kira.ui.designsystem.resources.chat_edit_message_help
import dev.kira.ui.designsystem.resources.chat_message_commands
import dev.kira.ui.designsystem.resources.chat_next_version
import dev.kira.ui.designsystem.resources.chat_previous_version
import dev.kira.ui.designsystem.resources.chat_regenerate
import dev.kira.ui.designsystem.resources.chat_send_edited_message
import dev.kira.ui.designsystem.resources.chat_version_count
import dev.kira.ui.designsystem.theme.Kira
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/** Older turns expose the same commands by long press and through accessibility actions. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageActionHost(
    message: ChatMessageUi,
    latest: Boolean,
    enabled: Boolean,
    onAction: () -> Unit,
    onSelectVersion: (String) -> Unit,
    content: @Composable () -> Unit,
) {
    var open by remember(message.id) { mutableStateOf(false) }
    var anchored by remember(message.id) { mutableStateOf(false) }
    val showMenu = { anchored = true; open = true }
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val copy = stringResource(Res.string.chat_copy_message)
    val action = when {
        message.isUser -> stringResource(Res.string.chat_edit_message)
        message.stateLabel == "failed" || message.stateLabel == "interrupted" -> LocalKiraStrings.current.retry
        else -> stringResource(Res.string.chat_regenerate)
    }
    val kind = if (message.isUser) "prompt" else "reply"
    val actionTag = if (message.isUser) "chat.message.edit" else "chat.message.regenerate"
    val actionIcon = if (message.isUser) EditGlyph else RegenerateGlyph
    var copied by remember(message.id) { mutableStateOf(false) }
    val copyText = {
        clipboard.setText(AnnotatedString(message.text))
        copied = true
    }
    LaunchedEffect(copied) { if (copied) { delay(2500); copied = false } }
    val index = message.versions.indexOf(message.id)
    val hasVersions = index >= 0 && message.versions.size > 1
    val previous = message.versions.getOrNull(index - 1)
    val next = if (hasVersions) message.versions.getOrNull(index + 1) else null
    val previousLabel = stringResource(Res.string.chat_previous_version)
    val nextLabel = stringResource(Res.string.chat_next_version)
    val items = buildList {
        if (message.text.isNotBlank()) add(KiraMenuItem(copy, onClick = copyText))
        if (enabled && message.canModify) add(KiraMenuItem(action, onClick = onAction))
        if (enabled && previous != null) add(KiraMenuItem(previousLabel) { onSelectVersion(previous) })
        if (enabled && next != null) add(KiraMenuItem(nextLabel) { onSelectVersion(next) })
    }
    val haptics = LocalHapticFeedback.current
    val menuLabel = stringResource(Res.string.chat_message_commands)
    Column(horizontalAlignment = if (message.isUser) Alignment.End else Alignment.Start) {
        Box(
            modifier = Modifier.fillMaxWidth().testTag("chat.message.${message.id}.actions").then(
                if (items.isEmpty()) Modifier else Modifier
                    .pointerInput(message.id) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            // Leaving touch slop, starting a scroll or lifting early cancels the menu gesture.
                            val held = awaitLongPressOrCancellation(down.id)
                            if (held != null) {
                                held.consume()
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                showMenu()
                            }
                        }
                    }
                    .semantics {
                        onLongClick(label = menuLabel) { showMenu(); true }
                        customActions = items.map { item -> CustomAccessibilityAction(item.title) { item.onClick(); true } }
                    },
            ),
        ) {
            content()
            // UIKit retains its menu presentation on the native anchor after consuming the open request.
            if (anchored) KiraMenu(expanded = open, onDismiss = { open = false }, items = items)
        }
        if (copied) {
            Text(
                text = stringResource(Res.string.chat_message_copied),
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
                modifier = Modifier.testTag("chat.message.copied").semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (latest && items.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(0.dp, if (message.isUser) Alignment.End else Alignment.Start),
                verticalArrangement = Arrangement.Center,
            ) {
                if (message.text.isNotBlank() && message.stateLabel != "streaming") {
                    ActionIcon(copy, CopyGlyph, "chat.message.$kind.copy", copyText)
                }
                if (enabled && message.canModify) ActionIcon(action, actionIcon, actionTag, onAction)
                if (hasVersions) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        KiraCircleIconButton(
                            icon = KiraIconKind.BACK,
                            contentDescriptionText = previousLabel,
                            onClick = { previous?.let(onSelectVersion) },
                            enabled = enabled && previous != null,
                            sizeDp = 48,
                            modifier = Modifier.testTag("chat.message.$kind.previous"),
                        )
                        Text(
                            text = stringResource(Res.string.chat_version_count, index + 1, message.versions.size),
                            style = Kira.typography.caption,
                            color = Kira.colors.onSurfaceVariant,
                            modifier = Modifier.testTag("chat.message.$kind.version"),
                        )
                        KiraCircleIconButton(
                            icon = KiraIconKind.CHEVRON_RIGHT,
                            contentDescriptionText = nextLabel,
                            onClick = { next?.let(onSelectVersion) },
                            enabled = enabled && next != null,
                            sizeDp = 48,
                            modifier = Modifier.testTag("chat.message.$kind.next"),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionIcon(label: String, glyph: ImageVector, tag: String, onClick: () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        modifier = Modifier.testTag(tag),
    ) {
        KiraIconButton(
            contentDescription = label,
            onClick = onClick,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(glyph, contentDescription = null, tint = Kira.colors.onSurfaceVariant, modifier = Modifier.size(17.dp))
        }
    }
}

private fun outlineGlyph(name: String, path: String): ImageVector =
    ImageVector.Builder(name, 20.dp, 20.dp, 20f, 20f).apply {
        addPath(
            pathData = PathParser().parsePathString(path).toNodes(),
            stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        )
    }.build()

private val CopyGlyph = outlineGlyph("Copy", "M7 6 H15 Q17 6 17 8 V16 Q17 18 15 18 H7 Q5 18 5 16 V8 Q5 6 7 6 Z M3 13 V4 Q3 2 5 2 H13")
private val EditGlyph = outlineGlyph("Edit", "M3 17 L4 12.5 L13.8 2.7 Q14.5 2 15.3 2.8 L17.2 4.7 Q18 5.5 17.3 6.2 L7.5 16 Z M12.4 4.2 L15.8 7.6")
private val RegenerateGlyph = outlineGlyph("Regenerate", "M16.5 7.5 A7 7 0 1 0 16.7 12 M16.5 3.3 V7.6 H12.2")

@Composable
internal fun EditMessageSheet(
    message: ChatMessageUi,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    var draft by rememberSaveable(message.id) { mutableStateOf(message.text) }
    val title = stringResource(Res.string.chat_edit_message)
    KiraSheet(onDismiss = onDismiss, modifier = Modifier.testTag("chat.message.edit_sheet")) { close ->
        Column(
            modifier = Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = Kira.typography.title, color = Kira.colors.onSurface)
            Text(
                stringResource(Res.string.chat_edit_message_help),
                style = Kira.typography.body,
                color = Kira.colors.onSurfaceVariant,
            )
            KiraTextField(
                value = draft,
                onValueChange = { draft = it },
                placeholder = title,
                inputModifier = Modifier.testTag("chat.message.edit_input"),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                KiraButton(
                    text = LocalKiraStrings.current.cancel,
                    onClick = close,
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("chat.message.edit_cancel"),
                )
                KiraButton(
                    text = stringResource(Res.string.chat_send_edited_message),
                    enabled = draft.isNotBlank() && draft.trim() != message.text,
                    onClick = { onSubmit(draft.trim()); close() },
                    modifier = Modifier.testTag("chat.message.edit_send"),
                )
            }
        }
    }
}
