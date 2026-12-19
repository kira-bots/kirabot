@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraMenu
import dev.kira.ui.designsystem.components.KiraMenuItem
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.i18n.localizedChatTitle
import dev.kira.ui.designsystem.i18n.localizedSpaceName
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.dismiss
import dev.kira.ui.designsystem.resources.chat_actions
import dev.kira.ui.designsystem.resources.chat_actions_archive
import dev.kira.ui.designsystem.resources.chat_actions_archived
import dev.kira.ui.designsystem.resources.chat_actions_copied_json
import dev.kira.ui.designsystem.resources.chat_actions_copied_md
import dev.kira.ui.designsystem.resources.chat_actions_delete
import dev.kira.ui.designsystem.resources.chat_actions_delete_confirm
import dev.kira.ui.designsystem.resources.chat_actions_delete_warning
import dev.kira.ui.designsystem.resources.chat_actions_export_json
import dev.kira.ui.designsystem.resources.chat_actions_export_md
import dev.kira.ui.designsystem.resources.chat_actions_failed
import dev.kira.ui.designsystem.resources.chat_actions_pin
import dev.kira.ui.designsystem.resources.chat_actions_rename
import dev.kira.ui.designsystem.resources.chat_actions_restore
import dev.kira.ui.designsystem.resources.chat_actions_title
import dev.kira.ui.designsystem.resources.chat_actions_trash
import dev.kira.ui.designsystem.resources.chat_actions_trash_hint
import dev.kira.ui.designsystem.resources.chat_actions_trash_title
import dev.kira.ui.designsystem.resources.chat_actions_unpin
import dev.kira.ui.designsystem.resources.chat_export_space_json
import dev.kira.ui.designsystem.resources.chat_export_space_markdown
import dev.kira.ui.designsystem.resources.chat_move_to_space
import dev.kira.ui.designsystem.resources.chat_actions_save_failed
import dev.kira.ui.designsystem.resources.chat_actions_save_json
import dev.kira.ui.designsystem.resources.chat_actions_save_md
import dev.kira.ui.designsystem.resources.chat_actions_saved
import dev.kira.ui.designsystem.files.FileSaveOutcome
import dev.kira.ui.designsystem.files.FileSaver
import dev.kira.ui.designsystem.files.safeFileStem
import dev.kira.ui.designsystem.theme.Kira
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.launch

/** A chat export ready for the clipboard, or for a file the user picks when [toFile] is set. */
@Immutable
data class ChatExportUi(val markdown: Boolean, val text: String, val toFile: Boolean = false)

@Immutable
data class ChatSpaceUi(val id: String, val name: String)

/** What the chat options sheet shows (C-04 organize, C-11 export). Titles are data; every label is a resource. */
@Immutable
data class ChatOrganizeUi(
    val title: String = "",
    val pinned: Boolean = false,
    /** True when the open chat is the permanent Main Kira home stream (archive/trash/move hidden). */
    val isHome: Boolean = false,
    val archived: List<ChatListItemUi> = emptyList(),
    val trashed: List<ChatListItemUi> = emptyList(),
    val export: ChatExportUi? = null,
    /** The last organize action failed; nothing was changed. */
    val failed: Boolean = false,
    val otherSpaces: List<ChatSpaceUi> = emptyList(),
)

/** Chat organize and export callbacks; the app controller implements them. */
interface ChatActions {
    fun rename(title: String)
    fun togglePin()
    fun archive()
    fun trash()
    fun restore(chatId: String)
    fun deleteForever(chatId: String)
    fun export(markdown: Boolean, space: Boolean = false, toFile: Boolean = false)
    fun consumeExport(export: ChatExportUi)
    fun move(spaceId: String)

    companion object {
        val None: ChatActions = object : ChatActions {
            override fun rename(title: String) = Unit
            override fun togglePin() = Unit
            override fun archive() = Unit
            override fun trash() = Unit
            override fun restore(chatId: String) = Unit
            override fun deleteForever(chatId: String) = Unit
            override fun export(markdown: Boolean, space: Boolean, toFile: Boolean) = Unit
            override fun consumeExport(export: ChatExportUi) = Unit
            override fun move(spaceId: String) = Unit
        }
    }
}

/**
 * Rename, pin, export, archive and trash the open chat; restore or permanently delete archived and trashed chats.
 * Rows are tagged by list position (most recent first) so UI workflows can address them.
 */
@Composable
fun ChatActionsSheet(
    organize: ChatOrganizeUi,
    actions: ChatActions,
    streaming: Boolean,
    onDismiss: () -> Unit,
    /** The host's save dialog; null hides the save-to-file buttons. */
    fileSaver: FileSaver? = null,
) {
    var title by remember(organize.title) { mutableStateOf(organize.title) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf<Pair<Boolean, Int>?>(null) }
    var saved by remember { mutableStateOf<FileSaveOutcome?>(null) }
    var showSpaces by remember { mutableStateOf(false) }
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    // The save outlives this effect: consuming the export clears organize.export, which restarts the effect
    // and would cancel a save that is still waiting on the system dialog.
    val saveScope = rememberCoroutineScope()
    LaunchedEffect(organize.export) {
        organize.export?.let {
            actions.consumeExport(it)
            if (it.toFile && fileSaver != null) {
                copied = null
                saved = null
                val stem = safeFileStem(organize.title, fallback = "kira-chat")
                saveScope.launch {
                    val outcome = fileSaver.save(
                        suggestedName = if (it.markdown) "$stem.md" else "$stem.json",
                        mimeType = if (it.markdown) "text/markdown" else "application/json",
                        bytes = it.text.encodeToByteArray(),
                    )
                    saved = outcome.takeUnless { o -> o == FileSaveOutcome.CANCELLED }
                }
            } else {
                saved = null
                clipboard.setText(AnnotatedString(it.text))
                copied = it.markdown to it.text.length
            }
        }
    }
    KiraSheet(onDismiss = onDismiss, modifier = Modifier.testTag("chat.actions.sheet"), preferHalfHeight = false) { close ->
        val scroll = rememberScrollState()
        val density = LocalDensity.current
        var viewport by remember { mutableStateOf(IntSize.Zero) }
        var minimumContentHeight by remember(viewport.width, density) { mutableStateOf(0.dp) }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .onSizeChanged { viewport = it }
                .verticalScroll(scroll)
                .heightIn(min = minimumContentHeight)
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(Res.string.chat_actions),
                    style = Kira.typography.title,
                    color = Kira.colors.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.dismiss),
                    onClick = close,
                    modifier = Modifier.testTag("chat.actions.close"),
                )
            }
            if (organize.failed) {
                Text(
                    text = stringResource(Res.string.chat_actions_failed),
                    style = Kira.typography.caption,
                    color = Kira.colors.danger,
                    modifier = Modifier.testTag("chat.actions.failed"),
                )
            }
            KiraTextField(
                value = title,
                onValueChange = { title = it },
                placeholder = stringResource(Res.string.chat_actions_title),
                singleLine = true,
                inputModifier = Modifier.testTag("chat.actions.title"),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                KiraButton(
                    text = stringResource(Res.string.chat_actions_rename),
                    icon = KiraIconKind.EDIT,
                    onClick = { actions.rename(title) },
                    enabled = title.isNotBlank() && title.trim() != organize.title,
                    modifier = Modifier.testTag("chat.actions.rename"),
                )
                KiraButton(
                    text = stringResource(if (organize.pinned) Res.string.chat_actions_unpin else Res.string.chat_actions_pin),
                    icon = if (organize.pinned) KiraIconKind.UNPIN else KiraIconKind.PIN,
                    onClick = actions::togglePin,
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("chat.actions.pin"),
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                KiraButton(
                    text = stringResource(Res.string.chat_actions_export_md),
                    icon = KiraIconKind.COPY,
                    onClick = { actions.export(markdown = true) },
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("chat.actions.export.md"),
                )
                KiraButton(
                    text = stringResource(Res.string.chat_actions_export_json),
                    icon = KiraIconKind.COPY,
                    onClick = { actions.export(markdown = false) },
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("chat.actions.export.json"),
                )
            }
            if (fileSaver != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    KiraButton(
                        text = stringResource(Res.string.chat_actions_save_md),
                        icon = KiraIconKind.DOWNLOAD,
                        onClick = { actions.export(markdown = true, toFile = true) },
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.testTag("chat.actions.save.md"),
                    )
                    KiraButton(
                        text = stringResource(Res.string.chat_actions_save_json),
                        icon = KiraIconKind.DOWNLOAD,
                        onClick = { actions.export(markdown = false, toFile = true) },
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.testTag("chat.actions.save.json"),
                    )
                }
            }
            saved?.let { outcome ->
                Text(
                    text = stringResource(
                        if (outcome == FileSaveOutcome.SAVED) Res.string.chat_actions_saved else Res.string.chat_actions_save_failed,
                    ),
                    style = Kira.typography.caption,
                    color = if (outcome == FileSaveOutcome.SAVED) Kira.colors.onSurfaceVariant else Kira.colors.danger,
                    modifier = Modifier.testTag("chat.actions.saved"),
                )
            }
            copied?.let { (markdown, length) ->
                Text(
                    text = stringResource(
                        if (markdown) Res.string.chat_actions_copied_md else Res.string.chat_actions_copied_json,
                        length,
                    ),
                    style = Kira.typography.caption,
                    color = Kira.colors.onSurfaceVariant,
                    modifier = Modifier.testTag("chat.actions.copied"),
                )
            }
            if (!organize.isHome) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    KiraButton(
                        text = stringResource(Res.string.chat_actions_archive),
                        icon = KiraIconKind.ARCHIVE,
                        onClick = { actions.archive(); close() },
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.testTag("chat.actions.archive"),
                    )
                    KiraButton(
                        text = stringResource(Res.string.chat_actions_trash),
                        icon = KiraIconKind.DELETE,
                        onClick = { actions.trash(); close() },
                        style = KiraButtonStyle.Destructive,
                        modifier = Modifier.testTag("chat.actions.trash"),
                    )
                }
            }
            if (organize.archived.isNotEmpty()) {
                SectionTitle(stringResource(Res.string.chat_actions_archived))
                organize.archived.forEachIndexed { index, chat ->
                    ChatLine(chat, index) {
                        KiraButton(
                            text = stringResource(Res.string.chat_actions_restore),
                            icon = KiraIconKind.RESTORE,
                            onClick = { actions.restore(chat.id) },
                            style = KiraButtonStyle.Secondary,
                            modifier = Modifier.testTag("chat.archived.$index.restore"),
                        )
                    }
                }
            }
            if (organize.trashed.isNotEmpty()) {
                SectionTitle(stringResource(Res.string.chat_actions_trash_title))
                Text(
                    text = stringResource(Res.string.chat_actions_trash_hint),
                    style = Kira.typography.caption,
                    color = Kira.colors.onSurfaceVariant,
                )
                organize.trashed.forEachIndexed { index, chat ->
                    ChatLine(chat, index) {
                        KiraButton(
                            text = stringResource(Res.string.chat_actions_restore),
                            icon = KiraIconKind.RESTORE,
                            onClick = { actions.restore(chat.id) },
                            style = KiraButtonStyle.Secondary,
                            modifier = Modifier.testTag("chat.trash.$index.restore"),
                        )
                        if (confirmDelete == chat.id) {
                            KiraButton(
                                text = stringResource(Res.string.chat_actions_delete_confirm),
                                icon = KiraIconKind.DELETE,
                                onClick = {
                                    // Keep the sheet anchor and current scroll offset when the trash row disappears.
                                    minimumContentHeight = with(density) { (viewport.height + scroll.value).toDp() }
                                    actions.deleteForever(chat.id)
                                    confirmDelete = null
                                },
                                style = KiraButtonStyle.Destructive,
                                modifier = Modifier.testTag("chat.trash.$index.confirm"),
                            )
                        } else {
                            KiraButton(
                                text = stringResource(Res.string.chat_actions_delete),
                                icon = KiraIconKind.DELETE,
                                onClick = { confirmDelete = chat.id },
                                style = KiraButtonStyle.Secondary,
                                modifier = Modifier.testTag("chat.trash.$index.delete"),
                            )
                        }
                    }
                    if (confirmDelete == chat.id) {
                        Text(
                            text = stringResource(Res.string.chat_actions_delete_warning),
                            style = Kira.typography.caption,
                            color = Kira.colors.danger,
                            modifier = Modifier.testTag("chat.trash.$index.warning"),
                        )
                    }
                }
            }
            if (!organize.isHome && organize.otherSpaces.isNotEmpty()) {
                Box {
                    KiraButton(
                        text = stringResource(Res.string.chat_move_to_space),
                        icon = KiraIconKind.LAYERS,
                        onClick = { showSpaces = true },
                        enabled = !streaming,
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.testTag("chat.actions.move"),
                    )
                    KiraMenu(
                        expanded = showSpaces,
                        onDismiss = { showSpaces = false },
                        items = organize.otherSpaces.map { space ->
                            KiraMenuItem(localizedSpaceName(space.name), onClick = { actions.move(space.id) })
                        },
                    )
                }
            }
            KiraButton(
                text = stringResource(Res.string.chat_export_space_markdown),
                icon = KiraIconKind.COPY,
                onClick = { actions.export(markdown = true, space = true) },
                style = KiraButtonStyle.Secondary,
                modifier = Modifier.testTag("chat.actions.export_space.md"),
            )
            KiraButton(
                text = stringResource(Res.string.chat_export_space_json),
                icon = KiraIconKind.COPY,
                onClick = { actions.export(markdown = false, space = true) },
                style = KiraButtonStyle.Secondary,
                modifier = Modifier.testTag("chat.actions.export_space.json"),
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = Kira.typography.label.copy(fontWeight = FontWeight.Bold),
        color = Kira.colors.onSurface,
        modifier = Modifier.padding(top = 8.dp).semantics { heading() },
    )
}

@Composable
private fun ChatLine(chat: ChatListItemUi, index: Int, buttons: @Composable () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().testTag("chat.line.$index")) {
        Text(text = localizedChatTitle(chat.title), style = Kira.typography.body, color = Kira.colors.onSurface)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { buttons() }
    }
}
