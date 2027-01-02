@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.draw.clip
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
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPlainIconButton
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.chat_copy_message
import dev.kira.ui.designsystem.resources.chat_delete_exclude_context
import dev.kira.ui.designsystem.resources.chat_delete_exclude_context_subtitle
import dev.kira.ui.designsystem.resources.chat_delete_include_reply
import dev.kira.ui.designsystem.resources.chat_delete_message
import dev.kira.ui.designsystem.resources.chat_delete_permanently
import dev.kira.ui.designsystem.resources.chat_delete_permanently_subtitle
import dev.kira.ui.designsystem.resources.chat_delete_reinclude_context
import dev.kira.ui.designsystem.resources.chat_delete_reinclude_context_subtitle
import dev.kira.ui.designsystem.resources.chat_delete_sheet_title
import dev.kira.ui.designsystem.resources.chat_edit_message
import dev.kira.ui.designsystem.resources.chat_edit_message_help
import dev.kira.ui.designsystem.resources.chat_message_commands
import dev.kira.ui.designsystem.resources.chat_message_copied
import dev.kira.ui.designsystem.resources.chat_next_version
import dev.kira.ui.designsystem.resources.chat_previous_version
import dev.kira.ui.designsystem.resources.chat_read_aloud
import dev.kira.ui.designsystem.resources.chat_regenerate
import dev.kira.ui.designsystem.resources.chat_send_edited_message
import dev.kira.ui.designsystem.resources.chat_stop_reading
import dev.kira.ui.designsystem.resources.chat_version_count
import dev.kira.ui.kit.theme.Kira
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/** Older turns expose the same commands by long press and through accessibility actions. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageActionHost(
    message: ChatMessageUi,
    showActions: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    enabled: Boolean,
    onAction: () -> Unit,
    onSelectVersion: (String) -> Unit,
    readingAloud: Boolean = false,
    onReadAloud: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    /** When true (latest prompt/reply or expanded message), attaches unqualified legacy testTags for UI flows. */
    primaryActionTags: Boolean = true,
    content: @Composable () -> Unit,
) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val copy = stringResource(Res.string.chat_copy_message)
    val action = when {
        message.isUser -> stringResource(Res.string.chat_edit_message)
        message.stateLabel == "failed" || message.stateLabel == "interrupted" -> LocalKiraStrings.current.retry
        else -> stringResource(Res.string.chat_regenerate)
    }
    val kind = if (message.isUser) "prompt" else "reply"
    val copyTag = if (primaryActionTags) "chat.message.$kind.copy" else "chat.message.${message.id}.copy"
    val speakTag = if (primaryActionTags) "chat.message.$kind.speak" else "chat.message.${message.id}.speak"
    val actionTag = when {
        primaryActionTags -> if (message.isUser) "chat.message.edit" else "chat.message.regenerate"
        message.isUser -> "chat.message.${message.id}.edit"
        else -> "chat.message.${message.id}.regenerate"
    }
    val deleteTag = if (primaryActionTags) "chat.message.$kind.delete" else "chat.message.${message.id}.delete"
    val prevTag = if (primaryActionTags) "chat.message.$kind.previous" else "chat.message.${message.id}.previous"
    val versionTag = if (primaryActionTags) "chat.message.$kind.version" else "chat.message.${message.id}.version"
    val nextTag = if (primaryActionTags) "chat.message.$kind.next" else "chat.message.${message.id}.next"
    val actionIcon = if (message.isUser) KiraIconKind.EDIT else KiraIconKind.REFRESH
    var copied by remember(message.id) { mutableStateOf(false) }
    val copyText = {
        onExpandedChange(false)
        clipboard.setText(AnnotatedString(message.text))
        copied = true
    }
    LaunchedEffect(copied) { if (copied) { delay(2500); copied = false } }
    val modifyMessage = { onExpandedChange(false); onAction() }
    val selectVersion = { id: String -> onExpandedChange(false); onSelectVersion(id) }
    val index = message.versions.indexOf(message.id)
    val hasVersions = index >= 0 && message.versions.size > 1
    val previous = message.versions.getOrNull(index - 1)
    val next = if (hasVersions) message.versions.getOrNull(index + 1) else null
    val previousLabel = stringResource(Res.string.chat_previous_version)
    val nextLabel = stringResource(Res.string.chat_next_version)
    val isMessageStreaming = isStreamingMessageState(message.stateLabel)
    val canCopy = message.text.isNotBlank() && !isMessageStreaming
    val canReadAloud = !message.isUser && canCopy && onReadAloud != null
    val readAloudLabel = stringResource(if (readingAloud) Res.string.chat_stop_reading else Res.string.chat_read_aloud)
    val deleteLabel = stringResource(Res.string.chat_delete_message)
    val canModify = enabled && message.canModify
    val canDelete = enabled && onDelete != null && !isMessageStreaming
    val deleteMessage: () -> Unit = { onExpandedChange(false); onDelete?.invoke() }
    val accessibleActions = buildList {
        if (canCopy) add(CustomAccessibilityAction(copy) { copyText(); true })
        if (canReadAloud) add(CustomAccessibilityAction(readAloudLabel) { onReadAloud.invoke(); true })
        if (canModify) add(CustomAccessibilityAction(action) { modifyMessage(); true })
        if (canDelete) add(CustomAccessibilityAction(deleteLabel) { deleteMessage(); true })
        if (enabled && previous != null) add(CustomAccessibilityAction(previousLabel) { selectVersion(previous); true })
        if (enabled && next != null) add(CustomAccessibilityAction(nextLabel) { selectVersion(next); true })
    }
    val actionPosition = remember(message.id) { BringIntoViewRequester() }
    val haptics = LocalHapticFeedback.current
    val commandsLabel = stringResource(Res.string.chat_message_commands)
    Column(horizontalAlignment = if (message.isUser) Alignment.End else Alignment.Start) {
        Box(
            modifier = Modifier.fillMaxWidth().testTag("chat.message.${message.id}.actions").then(
                if (accessibleActions.isEmpty()) Modifier else Modifier
                    .pointerInput(message.id, expanded) {
                        awaitEachGesture {
                            // Let children such as the reasoning copy target own their long press.
                            val down = awaitFirstDown(requireUnconsumed = true)
                            // Leaving touch slop, starting a scroll or lifting early cancels the long press.
                            val held = awaitLongPressOrCancellation(down.id)
                            if (held != null) {
                                held.consume()
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onExpandedChange(!expanded)
                            }
                        }
                    }
                    .semantics {
                        onLongClick(label = commandsLabel) { onExpandedChange(!expanded); true }
                        customActions = accessibleActions
                    },
            ),
        ) {
            content()
        }
        if (showActions && accessibleActions.isNotEmpty()) {
            LaunchedEffect(expanded) { if (expanded) actionPosition.bringIntoView() }
            val versionShape = RoundedCornerShape(999.dp)
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp)
                    .bringIntoViewRequester(actionPosition)
                    .testTag("chat.message.${message.id}.toolbar"),
                horizontalArrangement = Arrangement.spacedBy(6.dp, if (message.isUser) Alignment.End else Alignment.Start),
                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (canCopy) {
                        ActionIcon(copy, KiraIconKind.COPY, copyTag, copyText)
                    }
                    if (canReadAloud) {
                        ActionIcon(
                            label = readAloudLabel,
                            icon = if (readingAloud) KiraIconKind.STOP else KiraIconKind.VOLUME,
                            tag = speakTag,
                            active = readingAloud,
                            onClick = { onReadAloud.invoke() },
                        )
                    }
                    if (canModify) {
                        ActionIcon(action, actionIcon, actionTag, modifyMessage)
                    }
                    if (canDelete) {
                        ActionIcon(deleteLabel, KiraIconKind.DELETE, deleteTag, deleteMessage)
                    }
                }
                if (hasVersions) {
                    Row(
                        modifier = Modifier
                            .clip(versionShape)
                            .background(Kira.colors.surfaceVariant.copy(alpha = 0.72f))
                            .border(0.75.dp, Kira.colors.borderSubtle, versionShape)
                            .padding(horizontal = 1.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val prevEnabled = enabled && previous != null
                        KiraPlainIconButton(
                            contentDescription = previousLabel,
                            onClick = { previous?.let(selectVersion) },
                            enabled = prevEnabled,
                            modifier = Modifier.width(26.dp).height(26.dp).testTag(prevTag),
                        ) {
                            KiraVectorIcon(
                                kind = KiraIconKind.BACK,
                                tint = if (prevEnabled) Kira.colors.onSurfaceVariant else Kira.colors.onSurfaceVariant.copy(alpha = 0.35f),
                                size = 12.dp,
                            )
                        }
                        Text(
                            text = stringResource(Res.string.chat_version_count, index + 1, message.versions.size),
                            style = Kira.typography.caption,
                            color = Kira.colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 2.dp).testTag(versionTag),
                        )
                        val nextEnabled = enabled && next != null
                        KiraPlainIconButton(
                            contentDescription = nextLabel,
                            onClick = { next?.let(selectVersion) },
                            enabled = nextEnabled,
                            modifier = Modifier.width(26.dp).height(26.dp).testTag(nextTag),
                        ) {
                            KiraVectorIcon(
                                kind = KiraIconKind.CHEVRON_RIGHT,
                                tint = if (nextEnabled) Kira.colors.onSurfaceVariant else Kira.colors.onSurfaceVariant.copy(alpha = 0.35f),
                                size = 12.dp,
                            )
                        }
                    }
                }
            }
        }
        if (copied) {
            Text(
                text = stringResource(Res.string.chat_message_copied),
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
                modifier = Modifier.testTag("chat.message.copied").semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionIcon(
    label: String,
    icon: KiraIconKind,
    tag: String,
    onClick: () -> Unit,
    active: Boolean = false,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        modifier = Modifier.testTag(tag),
    ) {
        KiraPlainIconButton(
            contentDescription = label,
            onClick = onClick,
            modifier = Modifier.width(34.dp).height(32.dp),
        ) {
            KiraVectorIcon(
                kind = icon,
                tint = if (active) Kira.colors.primary else Kira.colors.onSurfaceVariant.copy(alpha = 0.72f),
                size = 15.dp,
            )
        }
    }
}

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
                    icon = KiraIconKind.ARROW_UP,
                    enabled = draft.isNotBlank() && draft.trim() != message.text,
                    onClick = { onSubmit(draft.trim()); close() },
                    modifier = Modifier.testTag("chat.message.edit_send"),
                )
            }
        }
    }
}

@Composable
internal fun DeleteMessageSheet(
    message: ChatMessageUi,
    onDismiss: () -> Unit,
    onToggleExcludeFromContext: (excluded: Boolean, includePairedReply: Boolean) -> Unit,
    onDeleteFromChat: (includePairedReply: Boolean) -> Unit,
) {
    var includeReply by rememberSaveable(message.id) { mutableStateOf(message.hasPairedReply) }
    val title = stringResource(Res.string.chat_delete_sheet_title)
    val excludeTitle = stringResource(
        if (message.excludedFromContext) Res.string.chat_delete_reinclude_context else Res.string.chat_delete_exclude_context,
    )
    val excludeSubtitle = stringResource(
        if (message.excludedFromContext) Res.string.chat_delete_reinclude_context_subtitle else Res.string.chat_delete_exclude_context_subtitle,
    )
    KiraSheet(onDismiss = onDismiss, modifier = Modifier.testTag("chat.message.delete_sheet")) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = Kira.typography.title, color = Kira.colors.onSurface)
            if (message.isUser && message.hasPairedReply) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val includeLabel = stringResource(Res.string.chat_delete_include_reply)
                    KiraSwitch(
                        checked = includeReply,
                        onCheckedChange = { includeReply = it },
                        label = includeLabel,
                        modifier = Modifier.testTag("chat.message.delete.include_reply"),
                    )
                    Text(includeLabel, style = Kira.typography.body, color = Kira.colors.onSurface)
                }
            }
            KiraCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(excludeTitle, style = Kira.typography.label, color = Kira.colors.onSurface)
                    Text(excludeSubtitle, style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
                    KiraButton(
                        text = excludeTitle,
                        style = KiraButtonStyle.Secondary,
                        onClick = {
                            onToggleExcludeFromContext(!message.excludedFromContext, message.isUser && includeReply)
                            close()
                        },
                        modifier = Modifier.testTag("chat.message.delete.exclude_context"),
                    )
                }
            }
            KiraDivider()
            KiraCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(Res.string.chat_delete_permanently),
                        style = Kira.typography.label,
                        color = Kira.colors.danger,
                    )
                    Text(
                        stringResource(Res.string.chat_delete_permanently_subtitle),
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
                    KiraButton(
                        text = stringResource(Res.string.chat_delete_permanently),
                        icon = KiraIconKind.DELETE,
                        style = KiraButtonStyle.Destructive,
                        onClick = {
                            onDeleteFromChat(message.isUser && includeReply)
                            close()
                        },
                        modifier = Modifier.testTag("chat.message.delete.permanent"),
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                KiraButton(
                    text = LocalKiraStrings.current.cancel,
                    onClick = close,
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("chat.message.delete.cancel"),
                )
            }
        }
    }
}
