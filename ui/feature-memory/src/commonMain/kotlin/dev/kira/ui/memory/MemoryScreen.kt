@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.memory

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraApprovalCard
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.kiraActionSemantics
import dev.kira.ui.designsystem.components.KiraDialog
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.LocalKiraOverlayInsets
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.memory_add_action
import dev.kira.ui.designsystem.resources.memory_add_placeholder
import dev.kira.ui.designsystem.resources.memory_add_title
import dev.kira.ui.designsystem.resources.memory_export_json
import dev.kira.ui.designsystem.resources.memory_exported_notice
import dev.kira.ui.designsystem.resources.memory_knowledge_chunks
import dev.kira.ui.designsystem.resources.memory_knowledge_subtitle
import dev.kira.ui.designsystem.resources.memory_knowledge_title
import dev.kira.ui.designsystem.resources.memory_learning_paused
import dev.kira.ui.designsystem.resources.memory_notes_add
import dev.kira.ui.designsystem.resources.memory_notes_body_placeholder
import dev.kira.ui.designsystem.resources.memory_notes_subtitle
import dev.kira.ui.designsystem.resources.memory_notes_title
import dev.kira.ui.designsystem.resources.memory_notes_title_placeholder
import dev.kira.ui.designsystem.resources.memory_pause_learning
import dev.kira.ui.designsystem.resources.memory_pin
import dev.kira.ui.designsystem.resources.memory_pinned
import dev.kira.ui.designsystem.resources.memory_search_placeholder
import dev.kira.ui.designsystem.resources.memory_type_preference
import dev.kira.ui.designsystem.resources.memory_type_fact
import dev.kira.ui.designsystem.resources.memory_type_person
import dev.kira.ui.designsystem.resources.memory_type_project
import dev.kira.ui.designsystem.resources.memory_type_decision
import dev.kira.ui.designsystem.resources.memory_type_commitment
import dev.kira.ui.designsystem.resources.memory_type_date
import dev.kira.ui.designsystem.resources.memory_type_instruction
import dev.kira.ui.designsystem.resources.memory_type_context
import dev.kira.ui.designsystem.resources.memory_type_other
import dev.kira.ui.designsystem.resources.memory_scope_space
import dev.kira.ui.designsystem.resources.memory_scope_personal
import dev.kira.ui.designsystem.resources.commitments
import dev.kira.ui.designsystem.resources.confirm_details_kira_noticed_before_saving
import dev.kira.ui.designsystem.resources.external_actions_waiting_for_your_explicit
import dev.kira.ui.designsystem.resources.facts
import dev.kira.ui.designsystem.resources.memory_confirm_named
import dev.kira.ui.designsystem.resources.memory_details_named
import dev.kira.ui.designsystem.resources.memory_review_named
import dev.kira.ui.designsystem.resources.memory_review_action
import dev.kira.ui.designsystem.resources.memory_details_action
import dev.kira.ui.designsystem.resources.memory_filter_all
import dev.kira.ui.designsystem.resources.memory_forget_named
import dev.kira.ui.designsystem.resources.no_matches_in_this_category
import dev.kira.ui.designsystem.resources.nothing_saved_yet
import dev.kira.ui.designsystem.resources.pending_approvals
import dev.kira.ui.designsystem.resources.preferences
import dev.kira.ui.designsystem.resources.preferences_facts_and_commitments_from_your
import dev.kira.ui.designsystem.resources.sensitive
import dev.kira.ui.designsystem.resources.switch_back_to_all_to_see
import dev.kira.ui.designsystem.resources.what_kira_remembers_for_you_stored
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing
import org.jetbrains.compose.resources.stringResource

@Immutable
data class MemoryItemUi(
    val id: String,
    val type: String,
    val scope: String,
    val displayText: String,
    val status: String,
    val sensitive: Boolean,
    val pinned: Boolean = false,
)

@Immutable
data class ChecklistItemUi(
    val id: String,
    val text: String,
    val done: Boolean,
)

@Immutable
data class NoteItemUi(
    val id: String,
    val title: String,
    val body: String,
    val checklist: List<ChecklistItemUi> = emptyList(),
)

@Immutable
data class KnowledgeDocUi(
    val docId: String,
    val title: String,
    val pageCount: Int,
    val chunkCount: Int,
)

@Immutable
data class PendingApprovalUi(
    val effectId: String,
    val kind: String,
    val target: String,
    val ceoJson: String,
    val tainted: Boolean,
    val expired: Boolean = false,
)

@Immutable
data class MemoryScreenState(
    val activeMemories: List<MemoryItemUi> = emptyList(),
    val pendingConfirmations: List<MemoryItemUi> = emptyList(),
    val pendingApprovals: List<PendingApprovalUi> = emptyList(),
    val learningPaused: Boolean = false,
    val exportedChars: Int? = null,
    val notes: List<NoteItemUi> = emptyList(),
    val knowledgeDocs: List<KnowledgeDocUi> = emptyList(),
) {
    fun containsMemory(id: String): Boolean =
        activeMemories.any { it.id == id } || pendingConfirmations.any { it.id == id }
}

private class MemoryInspection(val memoryId: String)

/** Clean personal Memory & Approvals hub with full English/Arabic localization (T-R1-UI-06). */
@Composable
fun MemoryScreen(
    state: MemoryScreenState,
    onConfirmMemory: (String) -> Unit,
    onForgetMemory: (String) -> Unit,
    onApproveEffect: (String) -> Unit,
    onApproveEffectAlways: (String) -> Unit,
    onDenyEffect: (String) -> Unit,
    readDetail: suspend (String) -> MemoryDetailUi?,
    onEditMemory: suspend (String, String) -> MemoryEditResult,
    onOpenSource: (memoryId: String, chatId: String, messageId: String?) -> Unit,
    modifier: Modifier = Modifier,
    onAddMemory: ((type: String, text: String) -> Unit)? = null,
    onTogglePinMemory: ((id: String, pinned: Boolean) -> Unit)? = null,
    onToggleLearningPaused: ((Boolean) -> Unit)? = null,
    onExportMemories: (() -> Unit)? = null,
    onCreateNote: ((title: String, body: String) -> Unit)? = null,
    onToggleChecklistItem: ((itemId: String, done: Boolean) -> Unit)? = null,
) {
    val strings = LocalKiraStrings.current
    var categoryFilter by rememberSaveable { mutableStateOf("all") }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var memoryToForget by remember { mutableStateOf<String?>(null) }
    var memoryToInspect by remember { mutableStateOf<MemoryInspection?>(null) }
    var showAddMemory by remember { mutableStateOf(false) }
    var showAddNote by remember { mutableStateOf(false) }

    val filteredMemories = state.activeMemories.filter { mem ->
        val matchesCategory = when (categoryFilter) {
            "preference" -> mem.type.contains("pref", ignoreCase = true)
            "fact" -> mem.type.contains("fact", ignoreCase = true) || mem.type.contains("profile", ignoreCase = true)
            "commitment" -> mem.type.contains("commit", ignoreCase = true) || mem.type.contains("task", ignoreCase = true)
            "person", "project", "decision", "date", "instruction" -> mem.type.equals(categoryFilter, ignoreCase = true)
            else -> true
        }
        val q = searchQuery.trim()
        matchesCategory && (q.isEmpty() || mem.displayText.contains(q, ignoreCase = true) || mem.type.contains(q, ignoreCase = true))
    }

    val overlay = LocalKiraOverlayInsets.current
    Box(
        modifier = modifier.fillMaxSize().testTag("memory.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxSize()
                .testTag("memory.list"),
            contentPadding = PaddingValues(
                start = KiraSpacing.l,
                end = KiraSpacing.l,
                top = overlay.calculateTopPadding() + KiraSpacing.m,
                bottom = overlay.calculateBottomPadding() + KiraSpacing.l,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    KiraSectionHeader(
                        title = strings.memoryTitle,
                        subtitle = stringResource(Res.string.what_kira_remembers_for_you_stored),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        KiraChip(
                            label = stringResource(Res.string.memory_filter_all, state.activeMemories.size),
                            selected = categoryFilter == "all",
                            onClick = { categoryFilter = "all" },
                        )
                        KiraChip(
                            label = stringResource(Res.string.preferences),
                            selected = categoryFilter == "preference",
                            onClick = { categoryFilter = "preference" },
                            modifier = Modifier.testTag("memory.filter.preferences"),
                        )
                        KiraChip(
                            label = stringResource(Res.string.facts),
                            selected = categoryFilter == "fact",
                            onClick = { categoryFilter = "fact" },
                            modifier = Modifier.testTag("memory.filter.facts"),
                        )
                        KiraChip(
                            label = stringResource(Res.string.commitments),
                            selected = categoryFilter == "commitment",
                            onClick = { categoryFilter = "commitment" },
                        )
                        listOf(
                            "person" to Res.string.memory_type_person,
                            "project" to Res.string.memory_type_project,
                            "decision" to Res.string.memory_type_decision,
                            "date" to Res.string.memory_type_date,
                            "instruction" to Res.string.memory_type_instruction,
                        ).forEach { (key, res) ->
                            if (state.activeMemories.any { it.type.equals(key, ignoreCase = true) } || categoryFilter == key) {
                                KiraChip(
                                    label = stringResource(res),
                                    selected = categoryFilter == key,
                                    onClick = { categoryFilter = key },
                                    modifier = Modifier.testTag("memory.filter.$key"),
                                )
                            }
                        }
                    }
                    if (state.activeMemories.isNotEmpty() || searchQuery.isNotEmpty()) {
                        KiraTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = stringResource(Res.string.memory_search_placeholder),
                            singleLine = true,
                            inputModifier = Modifier.testTag("memory.search"),
                        )
                    }
                }
            }

            if (state.pendingApprovals.isNotEmpty()) {
                item {
                    KiraSectionHeader(
                        title = stringResource(Res.string.pending_approvals),
                        subtitle = stringResource(Res.string.external_actions_waiting_for_your_explicit),
                    )
                }
                items(state.pendingApprovals, key = { "appr:${it.effectId}" }) { appr ->
                    KiraApprovalCard(
                        effectId = appr.effectId,
                        kind = appr.kind,
                        target = appr.target,
                        ceoJson = appr.ceoJson,
                        tainted = appr.tainted,
                        expired = appr.expired,
                        onApprove = { onApproveEffect(appr.effectId) },
                        onDeny = { onDenyEffect(appr.effectId) },
                        onApproveAlways = if (appr.tainted) null else ({ onApproveEffectAlways(appr.effectId) }),
                    )
                }
            }

            if (state.pendingConfirmations.isNotEmpty()) {
                item {
                    KiraSectionHeader(
                        title = strings.memoryPendingTitle,
                        subtitle = stringResource(Res.string.confirm_details_kira_noticed_before_saving),
                    )
                }
                items(state.pendingConfirmations, key = { "pend:${it.id}" }) { mem ->
                    KiraCard(
                        modifier = Modifier.testTag("memory.pending.${mem.id}"),
                        borderColor = Kira.colors.warning.copy(alpha = 0.35f),
                    ) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            KiraStatusPill(memoryTypeLabel(mem.type), tone = KiraPillTone.WARNING, showDot = true)
                            if (mem.sensitive) KiraStatusPill(stringResource(Res.string.sensitive), tone = KiraPillTone.DANGER)
                        }
                        Text(mem.displayText, style = Kira.typography.body.copy(textDirection = TextDirection.Content), color = Kira.colors.onSurface)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            // Each button names its memory, so a screen reader doesn't hear several identical buttons.
                            val confirmLabel = stringResource(Res.string.memory_confirm_named, mem.displayText)
                            val forgetLabel = stringResource(Res.string.memory_forget_named, mem.displayText)
                            KiraButton(
                                text = strings.confirm,
                                icon = KiraIconKind.CHECK,
                                onClick = { onConfirmMemory(mem.id) },
                                modifier = Modifier
                                    .testTag("memory.confirm.${mem.id}")
                                    .semantics { contentDescription = confirmLabel },
                            )
                            MemoryDetailsButton(mem) { memoryToInspect = MemoryInspection(mem.id) }
                            KiraCircleIconButton(
                                icon = KiraIconKind.DELETE,
                                contentDescriptionText = forgetLabel,
                                onClick = { memoryToForget = mem.id },
                                modifier = Modifier.testTag("memory.forget.pending.${mem.id}"),
                            )
                        }
                    }
                }
            }

            if (filteredMemories.isEmpty()) {
                item {
                    KiraEmptyState(
                        title = if (state.activeMemories.isEmpty()) {
                            stringResource(Res.string.nothing_saved_yet)
                        } else {
                            stringResource(Res.string.no_matches_in_this_category)
                        },
                        subtitle = if (state.activeMemories.isEmpty()) {
                            stringResource(Res.string.preferences_facts_and_commitments_from_your)
                        } else {
                            stringResource(Res.string.switch_back_to_all_to_see)
                        },
                        icon = KiraIconKind.MEMORY,
                    )
                }
            } else {
                itemsIndexed(filteredMemories, key = { _, mem -> mem.id }) { idx, mem ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("memory.item.${mem.id}")
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = mem.displayText,
                            style = Kira.typography.body.copy(textDirection = TextDirection.Content),
                            color = Kira.colors.onSurface,
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            KiraStatusPill(memoryTypeLabel(mem.type), tone = KiraPillTone.ACCENT)
                            KiraStatusPill(
                                stringResource(if (mem.scope == "space") Res.string.memory_scope_space else Res.string.memory_scope_personal),
                                tone = KiraPillTone.NEUTRAL,
                            )
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (onTogglePinMemory != null) {
                                KiraChip(
                                    label = stringResource(if (mem.pinned) Res.string.memory_pinned else Res.string.memory_pin),
                                    selected = mem.pinned,
                                    onClick = { onTogglePinMemory(mem.id, !mem.pinned) },
                                    modifier = Modifier.testTag("memory.pin.${mem.id}"),
                                )
                            }
                            MemoryDetailsButton(mem) { memoryToInspect = MemoryInspection(mem.id) }
                            val forgetLabel = stringResource(Res.string.memory_forget_named, mem.displayText)
                            KiraCircleIconButton(
                                icon = KiraIconKind.DELETE,
                                contentDescriptionText = forgetLabel,
                                onClick = { memoryToForget = mem.id },
                                modifier = Modifier.testTag("memory.forget.${mem.id}"),
                            )
                        }
                        if (idx < filteredMemories.lastIndex) {
                            Spacer(Modifier.height(4.dp))
                            KiraDivider()
                        }
                    }
                }
            }

            if (onAddMemory != null || onToggleLearningPaused != null || onExportMemories != null) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (onAddMemory != null) {
                                KiraButton(
                                    text = stringResource(Res.string.memory_add_action),
                                    icon = KiraIconKind.PLUS,
                                    onClick = { showAddMemory = true },
                                    style = KiraButtonStyle.Secondary,
                                    modifier = Modifier.testTag("memory.add"),
                                )
                            }
                            if (onToggleLearningPaused != null) {
                                KiraChip(
                                    label = stringResource(
                                        if (state.learningPaused) Res.string.memory_learning_paused else Res.string.memory_pause_learning,
                                    ),
                                    selected = state.learningPaused,
                                    onClick = { onToggleLearningPaused(!state.learningPaused) },
                                    modifier = Modifier.testTag("memory.pause-learning"),
                                )
                            }
                            if (onExportMemories != null && state.activeMemories.isNotEmpty()) {
                                KiraButton(
                                    text = stringResource(Res.string.memory_export_json),
                                    onClick = onExportMemories,
                                    style = KiraButtonStyle.Secondary,
                                    modifier = Modifier.testTag("memory.export"),
                                )
                            }
                        }
                        state.exportedChars?.let { chars ->
                            KiraStatusPill(
                                text = stringResource(Res.string.memory_exported_notice, chars),
                                tone = KiraPillTone.SUCCESS,
                                modifier = Modifier.testTag("memory.export.status"),
                            )
                        }
                    }
                }
            }

            if (state.notes.isNotEmpty() || onCreateNote != null) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().testTag("memory.notes.section"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        KiraSectionHeader(
                            title = stringResource(Res.string.memory_notes_title),
                            subtitle = stringResource(Res.string.memory_notes_subtitle),
                        )
                        if (onCreateNote != null) {
                            KiraButton(
                                text = stringResource(Res.string.memory_notes_add),
                                icon = KiraIconKind.PLUS,
                                onClick = { showAddNote = true },
                                style = KiraButtonStyle.Secondary,
                                modifier = Modifier.testTag("memory.notes.add"),
                            )
                        }
                        state.notes.forEach { note ->
                            KiraCard(
                                containerColor = Kira.colors.surfaceVariant,
                                modifier = Modifier.testTag("memory.note.${note.id}"),
                            ) {
                                Text(
                                    text = note.title,
                                    style = Kira.typography.label,
                                    color = Kira.colors.onSurface,
                                )
                                if (note.body.isNotBlank()) {
                                    Text(
                                        text = note.body,
                                        style = Kira.typography.body.copy(textDirection = TextDirection.Content),
                                        color = Kira.colors.onSurfaceVariant,
                                    )
                                }
                                note.checklist.forEach { item ->
                                    KiraChip(
                                        label = (if (item.done) "✓ " else "○ ") + item.text,
                                        selected = item.done,
                                        onClick = { onToggleChecklistItem?.invoke(item.id, !item.done) },
                                        modifier = Modifier.testTag("memory.checklist.${item.id}"),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (state.knowledgeDocs.isNotEmpty()) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().testTag("memory.knowledge.section"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        KiraSectionHeader(
                            title = stringResource(Res.string.memory_knowledge_title),
                            subtitle = stringResource(Res.string.memory_knowledge_subtitle),
                        )
                        state.knowledgeDocs.forEach { doc ->
                            KiraCard(containerColor = Kira.colors.surfaceVariant) {
                                Text(doc.title, style = Kira.typography.label, color = Kira.colors.onSurface)
                                Text(
                                    text = stringResource(Res.string.memory_knowledge_chunks, doc.pageCount, doc.chunkCount),
                                    style = Kira.typography.caption,
                                    color = Kira.colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
        }
    }
    if (showAddMemory && onAddMemory != null) {
        var newType by remember { mutableStateOf("fact") }
        var newText by remember { mutableStateOf("") }
        KiraSheet(onDismiss = { showAddMemory = false }) { close ->
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(Res.string.memory_add_title), style = Kira.typography.title, color = Kira.colors.onSurface)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("fact", "preference", "instruction", "commitment").forEach { kind ->
                        KiraChip(
                            label = memoryTypeLabel(kind),
                            selected = newType == kind,
                            onClick = { newType = kind },
                        )
                    }
                }
                KiraTextField(
                    value = newText,
                    onValueChange = { newText = it },
                    placeholder = stringResource(Res.string.memory_add_placeholder),
                    inputModifier = Modifier.testTag("memory.add.input"),
                )
                KiraButton(
                    text = strings.confirm,
                    enabled = newText.trim().isNotEmpty(),
                    onClick = {
                        onAddMemory(newType, newText.trim())
                        close()
                    },
                    modifier = Modifier.testTag("memory.add.save"),
                )
            }
        }
    }
    if (showAddNote && onCreateNote != null) {
        var noteTitle by remember { mutableStateOf("") }
        var noteBody by remember { mutableStateOf("") }
        KiraSheet(onDismiss = { showAddNote = false }) { close ->
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(Res.string.memory_notes_add), style = Kira.typography.title, color = Kira.colors.onSurface)
                KiraTextField(
                    value = noteTitle,
                    onValueChange = { noteTitle = it },
                    placeholder = stringResource(Res.string.memory_notes_title_placeholder),
                    singleLine = true,
                    inputModifier = Modifier.testTag("memory.notes.title.input"),
                )
                KiraTextField(
                    value = noteBody,
                    onValueChange = { noteBody = it },
                    placeholder = stringResource(Res.string.memory_notes_body_placeholder),
                    inputModifier = Modifier.testTag("memory.notes.body.input"),
                )
                KiraButton(
                    text = strings.confirm,
                    enabled = noteTitle.trim().isNotEmpty(),
                    onClick = {
                        onCreateNote(noteTitle.trim(), noteBody.trim())
                        close()
                    },
                    modifier = Modifier.testTag("memory.notes.save"),
                )
            }
        }
    }
    memoryToForget?.let { memoryId ->
        KiraDialog(
            title = strings.forgetMemoryTitle,
            modifier = Modifier.testTag("memory.forget.dialog"),
            text = strings.forgetMemoryMessage,
            confirmText = strings.forget,
            dismissText = strings.cancel,
            destructive = true,
            onDismiss = { memoryToForget = null },
            onConfirm = {
                memoryToForget = null
                onForgetMemory(memoryId)
            },
        )
    }
    memoryToInspect?.let { inspection ->
        val memoryId = inspection.memoryId
        val dismiss = { if (memoryToInspect === inspection) memoryToInspect = null }
        if (state.containsMemory(memoryId)) {
            key(inspection) {
                MemoryDetailSheet(
                    memoryId = memoryId,
                    readDetail = readDetail,
                    onEditMemory = onEditMemory,
                    onOpenSource = { chatId, messageId -> onOpenSource(memoryId, chatId, messageId) },
                    onDismiss = dismiss,
                )
            }
        } else {
            LaunchedEffect(inspection) { dismiss() }
        }
    }
}

@Composable
private fun MemoryDetailsButton(memory: MemoryItemUi, onClick: () -> Unit) {
    val pending = memory.status == "pending_confirmation"
    val label = stringResource(if (pending) Res.string.memory_review_named else Res.string.memory_details_named, memory.displayText)
    KiraButton(
        text = stringResource(if (pending) Res.string.memory_review_action else Res.string.memory_details_action),
        onClick = onClick,
        style = KiraButtonStyle.Secondary,
        modifier = Modifier.testTag("memory.details.${memory.id}").kiraActionSemantics(label, Role.Button, onClick = onClick),
    )
}

@Composable
internal fun memoryTypeLabel(type: String): String = stringResource(
    when (type) {
        "preference" -> Res.string.memory_type_preference
        "fact" -> Res.string.memory_type_fact
        "person" -> Res.string.memory_type_person
        "project" -> Res.string.memory_type_project
        "decision" -> Res.string.memory_type_decision
        "commitment" -> Res.string.memory_type_commitment
        "date" -> Res.string.memory_type_date
        "instruction" -> Res.string.memory_type_instruction
        "context" -> Res.string.memory_type_context
        else -> Res.string.memory_type_other
    },
)
