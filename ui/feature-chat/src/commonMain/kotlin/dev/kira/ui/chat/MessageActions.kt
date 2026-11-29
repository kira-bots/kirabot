package dev.kira.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.chat_edit_message
import dev.kira.ui.designsystem.resources.chat_edit_message_help
import dev.kira.ui.designsystem.resources.chat_next_version
import dev.kira.ui.designsystem.resources.chat_previous_version
import dev.kira.ui.designsystem.resources.chat_regenerate
import dev.kira.ui.designsystem.resources.chat_send_edited_message
import dev.kira.ui.designsystem.resources.chat_version_count
import dev.kira.ui.designsystem.theme.Kira
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun MessageActions(
    message: ChatMessageUi,
    enabled: Boolean,
    onAction: () -> Unit,
    onSelectVersion: (String) -> Unit,
) {
    if (!message.canModify && message.versions.isEmpty()) return
    val index = message.versions.indexOf(message.id)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp, if (message.isUser) Alignment.End else Alignment.Start),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (message.canModify) {
            KiraButton(
                text = stringResource(if (message.isUser) Res.string.chat_edit_message else Res.string.chat_regenerate),
                onClick = onAction,
                style = KiraButtonStyle.Secondary,
                enabled = enabled,
                modifier = Modifier.testTag(if (message.isUser) "chat.message.edit" else "chat.message.regenerate"),
            )
        }
        if (index >= 0) {
            val previous = message.versions.getOrNull(index - 1)
            val next = message.versions.getOrNull(index + 1)
            val kind = if (message.isUser) "prompt" else "reply"
            KiraCircleIconButton(
                icon = KiraIconKind.BACK,
                contentDescriptionText = stringResource(Res.string.chat_previous_version),
                onClick = { previous?.let(onSelectVersion) },
                enabled = enabled && previous != null,
                sizeDp = 44,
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
                contentDescriptionText = stringResource(Res.string.chat_next_version),
                onClick = { next?.let(onSelectVersion) },
                enabled = enabled && next != null,
                sizeDp = 44,
                modifier = Modifier.testTag("chat.message.$kind.next"),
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
            modifier = Modifier.fillMaxWidth().imePadding().padding(horizontal = 16.dp, vertical = 12.dp),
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KiraButton(
                    text = LocalKiraStrings.current.cancel,
                    onClick = close,
                    style = KiraButtonStyle.Secondary,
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
