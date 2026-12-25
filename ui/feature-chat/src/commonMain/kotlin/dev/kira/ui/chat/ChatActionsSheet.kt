@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraMenu
import dev.kira.ui.designsystem.components.KiraMenuItem
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.files.FileSaveOutcome
import dev.kira.ui.designsystem.files.FileSaver
import dev.kira.ui.designsystem.files.safeFileStem
import dev.kira.ui.designsystem.i18n.localizedChatTitle
import dev.kira.ui.designsystem.i18n.localizedSpaceName
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.chat_actions
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import dev.kira.ui.designsystem.components.KiraProgress
import dev.kira.ui.designsystem.resources.chat_actions_renamed
import dev.kira.ui.designsystem.resources.chats_ai_renaming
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
import dev.kira.ui.designsystem.resources.chat_actions_save_failed
import dev.kira.ui.designsystem.resources.chat_actions_save_json
import dev.kira.ui.designsystem.resources.chat_actions_save_md
import dev.kira.ui.designsystem.resources.chat_actions_save_title
import dev.kira.ui.designsystem.resources.chat_actions_saved
import dev.kira.ui.designsystem.resources.chat_actions_section_actions
import dev.kira.ui.designsystem.resources.chat_actions_section_execution
import dev.kira.ui.designsystem.resources.chat_actions_section_export
import dev.kira.ui.designsystem.resources.chat_actions_section_space
import dev.kira.ui.designsystem.resources.chat_execution_inherit
import dev.kira.ui.designsystem.resources.chat_execution_on_device
import dev.kira.ui.designsystem.resources.chat_actions_title
import dev.kira.ui.designsystem.resources.chat_actions_trash
import dev.kira.ui.designsystem.resources.chat_actions_trash_hint
import dev.kira.ui.designsystem.resources.chat_actions_trash_title
import dev.kira.ui.designsystem.resources.chat_actions_unpin
import dev.kira.ui.designsystem.resources.chat_export_space_json
import dev.kira.ui.designsystem.resources.chat_export_space_markdown
import dev.kira.ui.designsystem.resources.chat_move_to_space
import dev.kira.ui.designsystem.resources.chats_ai_rename
import dev.kira.ui.designsystem.resources.chats_delete_only_keep_subchats_fmt
import dev.kira.ui.designsystem.resources.chats_delete_subchats_body_fmt
import dev.kira.ui.designsystem.resources.chats_delete_subchats_title
import dev.kira.ui.designsystem.resources.chats_delete_with_subchats_fmt
import dev.kira.ui.designsystem.resources.close
import dev.kira.ui.designsystem.theme.Kira
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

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
    /** True while AI Smart Rename is running for the active chat. */
    val aiRenaming: Boolean = false,
    /** Count of non-trashed nested sub-chats under the active chat (for parent-delete choice confirmation). */
    val activeSubChatCount: Int = 0,
    val archived: List<ChatListItemUi> = emptyList(),
    val trashed: List<ChatListItemUi> = emptyList(),
    val export: ChatExportUi? = null,
    /** The last organize action failed; nothing was changed. */
    val failed: Boolean = false,
    val otherSpaces: List<ChatSpaceUi> = emptyList(),
    /** Per-chat execution override (`""` inherit, `"on_device"`, or `"daemon:<id>"`). */
    val executionOverride: String = "",
    /** Paired enabled daemons (`id` to `label`) available for per-chat execution override. */
    val executionDaemons: List<Pair<String, String>> = emptyList(),
)

/** Chat organize and export callbacks; the app controller implements them. */
interface ChatActions {
    fun rename(title: String)
    fun aiRename() = Unit
    fun togglePin()
    fun archive()
    fun archive(cascadeChildren: Boolean) = archive()
    fun trash()
    fun trash(cascadeChildren: Boolean) = trash()
    fun restore(chatId: String)
    fun deleteForever(chatId: String)
    fun export(markdown: Boolean, space: Boolean = false, toFile: Boolean = false)
    fun consumeExport(export: ChatExportUi)
    fun move(spaceId: String)
    fun setExecutionOverride(override: String) = Unit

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
 * Grouped iOS-grade Chat Options sheet: inline rename save, grouped surface rows for chat actions,
 * export, space actions, and clean card-wrapped archived/trashed chats with RTL-safe truncation.
 */
@Composable
fun ChatActionsSheet(
    organize: ChatOrganizeUi,
    actions: ChatActions,
    streaming: Boolean,
    onDismiss: () -> Unit,
    fileSaver: FileSaver? = null,
) {
    var title by remember(organize.title) { mutableStateOf(organize.title) }
    var justRenamed by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    var confirmSubChatTrash by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf<Pair<Boolean, Int>?>(null) }
    var saved by remember { mutableStateOf<FileSaveOutcome?>(null) }
    var showSpaces by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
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
        val renameDirty = title.isNotBlank() && title.trim() != organize.title
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .onSizeChanged { viewport = it }
                .verticalScroll(scroll)
                .heightIn(min = minimumContentHeight)
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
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
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = close,
                    sizeDp = 32,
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
            // Inline rename field with compact save button right alongside the input.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KiraTextField(
                    value = title,
                    onValueChange = {
                        title = it
                        justRenamed = false
                    },
                    placeholder = stringResource(Res.string.chat_actions_title),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    inputModifier = Modifier.testTag("chat.actions.title"),
                )
                KiraButton(
                    text = stringResource(Res.string.chat_actions_rename),
                    icon = KiraIconKind.CHECK,
                    onClick = {
                        val trimmed = title.trim()
                        if (trimmed.isNotEmpty()) {
                            focusManager.clearFocus()
                            keyboard?.hide()
                            justRenamed = true
                            actions.rename(trimmed)
                        }
                    },
                    enabled = renameDirty,
                    modifier = Modifier.testTag("chat.actions.rename"),
                )
            }
            if (justRenamed && !renameDirty && !organize.failed) {
                Text(
                    text = stringResource(Res.string.chat_actions_renamed),
                    style = Kira.typography.caption,
                    color = Kira.colors.success,
                    modifier = Modifier.testTag("chat.actions.renamed"),
                )
            }

            // Per-chat execution override when at least one workspace daemon is paired.
            if (organize.executionDaemons.isNotEmpty()) {
                SectionTitle(stringResource(Res.string.chat_actions_section_execution))
                KiraCard(containerColor = Kira.colors.surfaceVariant) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().testTag("chat.actions.execution"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        KiraChip(
                            label = stringResource(Res.string.chat_execution_inherit),
                            selected = organize.executionOverride.isBlank(),
                            onClick = { actions.setExecutionOverride("") },
                            modifier = Modifier.testTag("chat.actions.execution.inherit"),
                        )
                        KiraChip(
                            label = stringResource(Res.string.chat_execution_on_device),
                            selected = organize.executionOverride.equals("on_device", ignoreCase = true),
                            onClick = { actions.setExecutionOverride("on_device") },
                            modifier = Modifier.testTag("chat.actions.execution.on_device"),
                        )
                        organize.executionDaemons.forEach { (daemonId, daemonLabel) ->
                            val wire = "daemon:$daemonId"
                            KiraChip(
                                label = daemonLabel,
                                selected = organize.executionOverride == wire,
                                onClick = { actions.setExecutionOverride(wire) },
                                modifier = Modifier.testTag("chat.actions.execution.daemon.$daemonId"),
                            )
                        }
                    }
                }
            }

            // Grouped Chat Actions
            SectionTitle(stringResource(Res.string.chat_actions_section_actions))
            KiraCard(containerColor = Kira.colors.surfaceVariant) {
                SheetActionRow(
                    label = stringResource(if (organize.pinned) Res.string.chat_actions_unpin else Res.string.chat_actions_pin),
                    icon = if (organize.pinned) KiraIconKind.UNPIN else KiraIconKind.PIN,
                    onClick = actions::togglePin,
                    modifier = Modifier.testTag("chat.actions.pin"),
                )
                KiraDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        SheetActionRow(
                            label = stringResource(if (organize.aiRenaming) Res.string.chats_ai_renaming else Res.string.chats_ai_rename),
                            icon = KiraIconKind.SPARKLES,
                            enabled = !streaming && !organize.aiRenaming,
                            onClick = {
                                justRenamed = false
                                actions.aiRename()
                            },
                            modifier = Modifier.testTag("chat.actions.ai_rename"),
                        )
                    }
                    if (organize.aiRenaming) {
                        KiraProgress(modifier = Modifier.size(16.dp).padding(end = 6.dp))
                    }
                }
                if (!organize.isHome && organize.otherSpaces.isNotEmpty()) {
                    KiraDivider()
                    Box {
                        SheetActionRow(
                            label = stringResource(Res.string.chat_move_to_space),
                            icon = KiraIconKind.LAYERS,
                            enabled = !streaming,
                            onClick = { showSpaces = true },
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
                if (!organize.isHome) {
                    KiraDivider()
                    SheetActionRow(
                        label = stringResource(Res.string.chat_actions_archive),
                        icon = KiraIconKind.ARCHIVE,
                        onClick = { actions.archive(); close() },
                        modifier = Modifier.testTag("chat.actions.archive"),
                    )
                    KiraDivider()
                    SheetActionRow(
                        label = stringResource(Res.string.chat_actions_trash),
                        icon = KiraIconKind.DELETE,
                        destructive = true,
                        onClick = {
                            if (organize.activeSubChatCount > 0) {
                                confirmSubChatTrash = true
                            } else {
                                actions.trash(cascadeChildren = false)
                                close()
                            }
                        },
                        modifier = Modifier.testTag("chat.actions.trash"),
                    )
                    if (confirmSubChatTrash && organize.activeSubChatCount > 0) {
                        val n = organize.activeSubChatCount
                        KiraDivider()
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("chat.actions.trash.subchats"),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(Res.string.chats_delete_subchats_title),
                                style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                color = Kira.colors.onSurface,
                            )
                            Text(
                                text = stringResource(Res.string.chats_delete_subchats_body_fmt, n),
                                style = Kira.typography.caption,
                                color = Kira.colors.onSurfaceVariant,
                            )
                            KiraButton(
                                text = stringResource(Res.string.chats_delete_only_keep_subchats_fmt, n),
                                icon = KiraIconKind.DELETE,
                                style = KiraButtonStyle.Secondary,
                                onClick = {
                                    confirmSubChatTrash = false
                                    actions.trash(cascadeChildren = false)
                                    close()
                                },
                                modifier = Modifier.fillMaxWidth().testTag("chat.actions.trash.keep_children"),
                            )
                            KiraButton(
                                text = stringResource(Res.string.chats_delete_with_subchats_fmt, n),
                                icon = KiraIconKind.DELETE,
                                style = KiraButtonStyle.Destructive,
                                onClick = {
                                    confirmSubChatTrash = false
                                    actions.trash(cascadeChildren = true)
                                    close()
                                },
                                modifier = Modifier.fillMaxWidth().testTag("chat.actions.trash.cascade"),
                            )
                        }
                    }
                }
            }

            if (organize.archived.isNotEmpty()) {
                SectionTitle(stringResource(Res.string.chat_actions_archived))
                KiraCard(containerColor = Kira.colors.surfaceVariant) {
                    organize.archived.forEachIndexed { index, chat ->
                        if (index > 0) KiraDivider()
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
            }

            if (organize.trashed.isNotEmpty()) {
                SectionTitle(stringResource(Res.string.chat_actions_trash_title))
                Text(
                    text = stringResource(Res.string.chat_actions_trash_hint),
                    style = Kira.typography.caption,
                    color = Kira.colors.onSurfaceVariant,
                )
                KiraCard(containerColor = Kira.colors.surfaceVariant) {
                    organize.trashed.forEachIndexed { index, chat ->
                        if (index > 0) KiraDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                }
            }

            // Compact Export Actions
            SectionTitle(stringResource(Res.string.chat_actions_section_export))
            saved?.let { outcome ->
                Text(
                    text = stringResource(
                        if (outcome == FileSaveOutcome.SAVED) Res.string.chat_actions_saved else Res.string.chat_actions_save_failed,
                    ),
                    style = Kira.typography.caption,
                    color = if (outcome == FileSaveOutcome.SAVED) Kira.colors.success else Kira.colors.danger,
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
                    color = Kira.colors.success,
                    modifier = Modifier.testTag("chat.actions.copied"),
                )
            }
            KiraCard(containerColor = Kira.colors.surfaceVariant) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KiraButton(
                        text = stringResource(Res.string.chat_actions_export_md),
                        icon = KiraIconKind.COPY,
                        style = KiraButtonStyle.Secondary,
                        onClick = { actions.export(markdown = true) },
                        modifier = Modifier.weight(1f).fillMaxHeight().testTag("chat.actions.export.md"),
                    )
                    KiraButton(
                        text = stringResource(Res.string.chat_actions_export_json),
                        icon = KiraIconKind.COPY,
                        style = KiraButtonStyle.Secondary,
                        onClick = { actions.export(markdown = false) },
                        modifier = Modifier.weight(1f).fillMaxHeight().testTag("chat.actions.export.json"),
                    )
                }
                if (fileSaver != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KiraButton(
                            text = stringResource(Res.string.chat_actions_save_md),
                            icon = KiraIconKind.DOWNLOAD,
                            style = KiraButtonStyle.Secondary,
                            onClick = { actions.export(markdown = true, toFile = true) },
                            modifier = Modifier.weight(1f).fillMaxHeight().testTag("chat.actions.save.md"),
                        )
                        KiraButton(
                            text = stringResource(Res.string.chat_actions_save_json),
                            icon = KiraIconKind.DOWNLOAD,
                            style = KiraButtonStyle.Secondary,
                            onClick = { actions.export(markdown = false, toFile = true) },
                            modifier = Modifier.weight(1f).fillMaxHeight().testTag("chat.actions.save.json"),
                        )
                    }
                }
            }

            SectionTitle(stringResource(Res.string.chat_actions_section_space))
            KiraCard(containerColor = Kira.colors.surfaceVariant) {
                SheetActionRow(
                    label = stringResource(Res.string.chat_export_space_markdown),
                    icon = KiraIconKind.COPY,
                    onClick = { actions.export(markdown = true, space = true) },
                    modifier = Modifier.testTag("chat.actions.export_space.md"),
                )
                KiraDivider()
                SheetActionRow(
                    label = stringResource(Res.string.chat_export_space_json),
                    icon = KiraIconKind.COPY,
                    onClick = { actions.export(markdown = false, space = true) },
                    modifier = Modifier.testTag("chat.actions.export_space.json"),
                )
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    label: String,
    icon: KiraIconKind,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = Kira.colors
    val fg = when {
        !enabled -> colors.onSurfaceVariant.copy(alpha = 0.5f)
        destructive -> colors.danger
        else -> colors.onSurface
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .kiraClickable(shape = RoundedCornerShape(10.dp), role = Role.Button, enabled = enabled, onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        KiraVectorIcon(kind = icon, tint = if (destructive) colors.danger else colors.onSurfaceVariant, size = 17.dp)
        Text(
            text = label,
            style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
            color = fg,
            modifier = Modifier.weight(1f),
        )
        KiraVectorIcon(kind = KiraIconKind.CHEVRON_RIGHT, tint = colors.onSurfaceVariant.copy(alpha = 0.5f), size = 15.dp)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
        color = Kira.colors.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp, start = 4.dp).semantics { heading() },
    )
}

@Composable
private fun ChatLine(chat: ChatListItemUi, index: Int, buttons: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).testTag("chat.line.$index"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = localizedChatTitle(chat.title),
            style = Kira.typography.body.copy(
                fontWeight = FontWeight.Medium,
                textDirection = TextDirection.Content,
            ),
            color = Kira.colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            buttons()
        }
    }
}
