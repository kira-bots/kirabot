package dev.kira.ui.chat

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.foundation.background
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.chat_attach_destination
import dev.kira.ui.designsystem.resources.chat_attachment_adding
import dev.kira.ui.designsystem.resources.chat_attachment_remove
import dev.kira.ui.designsystem.resources.space_create
import dev.kira.ui.designsystem.resources.space_isolated
import dev.kira.ui.designsystem.resources.space_isolated_hint
import dev.kira.ui.designsystem.resources.space_name
import dev.kira.ui.designsystem.resources.space_name_taken
import dev.kira.ui.designsystem.resources.space_new
import dev.kira.ui.designsystem.resources.space_new_body
import dev.kira.ui.designsystem.theme.Kira
import org.jetbrains.compose.resources.stringResource

/** A file the user picked for the next message. It is already encrypted in the space's attachment store. */
@Immutable
data class PendingAttachmentUi(val id: String, val name: String, val mimeType: String)

/**
 * The files waiting to be sent, each removable, and where they will go (AT-CHAT-02: the user sees the recipient
 * before anything leaves the device).
 */
@Composable
internal fun PendingAttachmentsRow(
    attachments: List<PendingAttachmentUi>,
    busy: Boolean,
    destination: String,
    onRemove: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (attachments.isEmpty() && !busy) return
    val colors = Kira.colors
    Column(modifier = modifier.fillMaxWidth().testTag("chat.attachments"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            attachments.forEachIndexed { index, file ->
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceVariant)
                        .padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp)
                        .testTag("chat.attachment.$index"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    KiraVectorIcon(
                        kind = KiraIconKind.ATTACH,
                        tint = colors.onSurfaceVariant,
                        size = 14.dp,
                    )
                    Text(
                        text = file.name,
                        style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurface,
                        // The tray scrolls horizontally, so even a long filename can be read in full.
                    )
                    KiraCircleIconButton(
                        icon = KiraIconKind.CLOSE,
                        contentDescriptionText = stringResource(Res.string.chat_attachment_remove, file.name),
                        onClick = { onRemove(file.id) },
                        sizeDp = 26,
                        modifier = Modifier.testTag("chat.attachment.$index.remove"),
                    )
                }
            }
            if (busy) {
                Text(
                    text = stringResource(Res.string.chat_attachment_adding),
                    style = Kira.typography.caption,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.testTag("chat.attachment.adding").semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        if (attachments.isNotEmpty()) {
            Text(
                text = stringResource(Res.string.chat_attach_destination, destination),
                style = Kira.typography.caption,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp).testTag("chat.attachment.destination"),
            )
        }
    }
}

/**
 * Creates a space (C-05). A separate (isolated) space neither reads the shared memories nor adds to them (#35).
 * Names are compared without case, so two spaces never look the same in the switcher.
 */
@Composable
internal fun NewSpaceSheet(
    existingNames: List<String>,
    onCreate: (name: String, isolated: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var isolated by remember { mutableStateOf(false) }
    val trimmed = name.trim()
    val taken = existingNames.any { it.equals(trimmed, ignoreCase = true) }
    KiraSheet(onDismiss = onDismiss, modifier = Modifier.testTag("space.new.sheet")) { close ->
        Column(
            modifier = Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(Res.string.space_new),
                style = Kira.typography.title,
                color = Kira.colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(Res.string.space_new_body),
                style = Kira.typography.body,
                color = Kira.colors.onSurfaceVariant,
            )
            KiraTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = stringResource(Res.string.space_name),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                inputModifier = Modifier.testTag("space.new.name"),
            )
            if (taken) {
                Text(
                    text = stringResource(Res.string.space_name_taken),
                    style = Kira.typography.caption,
                    color = Kira.colors.danger,
                    modifier = Modifier.testTag("space.new.taken").semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(Res.string.space_isolated),
                        style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                        color = Kira.colors.onSurface,
                    )
                    Text(
                        text = stringResource(Res.string.space_isolated_hint),
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
                }
                KiraSwitch(
                    checked = isolated,
                    onCheckedChange = { isolated = it },
                    modifier = Modifier.testTag("space.new.isolated"),
                    label = stringResource(Res.string.space_isolated),
                )
            }
            KiraButton(
                text = stringResource(Res.string.space_create),
                icon = KiraIconKind.PLUS,
                onClick = {
                    onCreate(trimmed, isolated)
                    close()
                },
                enabled = trimmed.isNotEmpty() && !taken,
                modifier = Modifier.testTag("space.new.create"),
            )
            KiraButton(
                text = LocalKiraStrings.current.cancel,
                onClick = close,
                style = KiraButtonStyle.Secondary,
                modifier = Modifier.testTag("space.new.cancel"),
            )
        }
    }
}
