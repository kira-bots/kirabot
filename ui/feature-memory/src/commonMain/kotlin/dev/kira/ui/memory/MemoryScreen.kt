@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.memory

import dev.kira.ui.designsystem.components.KiraLayers
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.designsystem.components.KiraApprovalCard
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDialog
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraMenu
import dev.kira.ui.designsystem.components.KiraMenuItem
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPlainIconButton
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.LocalKiraOverlayInsets
import dev.kira.ui.designsystem.components.formatReminderDueLabel
import dev.kira.ui.designsystem.components.kiraActionSemantics
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.components.normalizeReminderDueString
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.memory_confidence_fmt
import dev.kira.ui.designsystem.resources.memory_needs_review
import kotlin.math.roundToInt
import dev.kira.ui.designsystem.resources.commitments
import dev.kira.ui.designsystem.resources.confirm_details_kira_noticed_before_saving
import dev.kira.ui.designsystem.resources.dismiss
import dev.kira.ui.designsystem.resources.external_actions_waiting_for_your_explicit
import dev.kira.ui.designsystem.resources.facts
import dev.kira.ui.designsystem.resources.life_hub_archetype_action
import dev.kira.ui.designsystem.resources.life_hub_archetype_all
import dev.kira.ui.designsystem.resources.life_hub_archetype_exchange
import dev.kira.ui.designsystem.resources.life_hub_archetype_record
import dev.kira.ui.designsystem.resources.life_hub_delete
import dev.kira.ui.designsystem.resources.life_hub_empty_subtitle
import dev.kira.ui.designsystem.resources.life_hub_empty_title
import dev.kira.ui.designsystem.resources.life_hub_mark_done
import dev.kira.ui.designsystem.resources.life_hub_mark_settled
import dev.kira.ui.designsystem.resources.life_hub_stale_badge
import dev.kira.ui.designsystem.resources.life_hub_status_done
import dev.kira.ui.designsystem.resources.life_hub_status_open
import dev.kira.ui.designsystem.resources.life_hub_status_pinned
import dev.kira.ui.designsystem.resources.life_hub_status_returned
import dev.kira.ui.designsystem.resources.life_hub_status_settled
import dev.kira.ui.designsystem.resources.life_hub_subtitle
import dev.kira.ui.designsystem.resources.memory_add_action
import dev.kira.ui.designsystem.resources.memory_add_placeholder
import dev.kira.ui.designsystem.resources.memory_add_title
import dev.kira.ui.designsystem.resources.memory_confirm_named
import dev.kira.ui.designsystem.resources.memory_details_action
import dev.kira.ui.designsystem.resources.memory_details_named
import dev.kira.ui.designsystem.resources.memory_docs_empty_subtitle
import dev.kira.ui.designsystem.resources.memory_docs_empty_title
import dev.kira.ui.designsystem.resources.memory_export_json
import dev.kira.ui.designsystem.resources.memory_exported_notice
import dev.kira.ui.designsystem.resources.memory_filter_all
import dev.kira.ui.designsystem.resources.memory_forget_named
import dev.kira.ui.designsystem.resources.memory_knowledge_chunks
import dev.kira.ui.designsystem.resources.memory_knowledge_delete
import dev.kira.ui.designsystem.resources.memory_knowledge_delete_message
import dev.kira.ui.designsystem.resources.memory_knowledge_delete_title
import dev.kira.ui.designsystem.resources.memory_learning_paused
import dev.kira.ui.designsystem.resources.memory_more_actions
import dev.kira.ui.designsystem.resources.memory_note_delete
import dev.kira.ui.designsystem.resources.memory_notes_add
import dev.kira.ui.designsystem.resources.memory_notes_body_placeholder
import dev.kira.ui.designsystem.resources.memory_notes_empty_subtitle
import dev.kira.ui.designsystem.resources.memory_notes_empty_title
import dev.kira.ui.designsystem.resources.memory_notes_title_placeholder
import dev.kira.ui.designsystem.resources.memory_pause_learning
import dev.kira.ui.designsystem.resources.memory_pin
import dev.kira.ui.designsystem.resources.memory_pinned
import dev.kira.ui.designsystem.resources.memory_reminders_empty_subtitle
import dev.kira.ui.designsystem.resources.memory_reminders_empty_title
import dev.kira.ui.designsystem.resources.reminder_date_label
import dev.kira.ui.designsystem.resources.reminder_months
import dev.kira.ui.designsystem.resources.reminder_snooze_15m
import dev.kira.ui.designsystem.resources.reminder_snooze_1h
import dev.kira.ui.designsystem.resources.reminder_state_cancelled
import dev.kira.ui.designsystem.resources.reminder_state_delivered
import dev.kira.ui.designsystem.resources.reminder_state_done
import dev.kira.ui.designsystem.resources.reminder_state_missed
import dev.kira.ui.designsystem.resources.reminder_state_scheduled
import dev.kira.ui.designsystem.resources.reminder_state_snoozed
import dev.kira.ui.designsystem.resources.memory_review_action
import dev.kira.ui.designsystem.resources.memory_review_named
import dev.kira.ui.designsystem.resources.memory_scope_personal
import dev.kira.ui.designsystem.resources.memory_scope_space
import dev.kira.ui.designsystem.resources.memory_search_placeholder
import dev.kira.ui.designsystem.resources.memory_tab_docs
import dev.kira.ui.designsystem.resources.memory_tab_life_hub
import dev.kira.ui.designsystem.resources.memory_tab_memories
import dev.kira.ui.designsystem.resources.memory_tab_notes
import dev.kira.ui.designsystem.resources.memory_tab_reminders
import dev.kira.ui.designsystem.resources.memory_tab_skills
import dev.kira.ui.designsystem.resources.skills_title
import dev.kira.ui.designsystem.resources.memory_tab_trash
import dev.kira.ui.designsystem.resources.memory_trash_days_left
import dev.kira.ui.designsystem.resources.memory_trash_delete_forever
import dev.kira.ui.designsystem.resources.memory_trash_empty_all
import dev.kira.ui.designsystem.resources.memory_trash_empty_confirm_body
import dev.kira.ui.designsystem.resources.memory_trash_empty_confirm_title
import dev.kira.ui.designsystem.resources.memory_trash_empty_subtitle
import dev.kira.ui.designsystem.resources.memory_trash_empty_title
import dev.kira.ui.designsystem.resources.memory_trash_kind_life_item
import dev.kira.ui.designsystem.resources.memory_trash_kind_memory
import dev.kira.ui.designsystem.resources.memory_trash_kind_note
import dev.kira.ui.designsystem.resources.memory_trash_kind_reminder
import dev.kira.ui.designsystem.resources.memory_trash_less_than_day
import dev.kira.ui.designsystem.resources.memory_trash_restore
import dev.kira.ui.designsystem.resources.memory_trash_subtitle
import dev.kira.ui.designsystem.resources.memory_trash_title
import dev.kira.ui.designsystem.resources.memory_type_commitment
import dev.kira.ui.designsystem.resources.memory_type_context
import dev.kira.ui.designsystem.resources.memory_type_date
import dev.kira.ui.designsystem.resources.memory_type_decision
import dev.kira.ui.designsystem.resources.memory_type_fact
import dev.kira.ui.designsystem.resources.memory_type_instruction
import dev.kira.ui.designsystem.resources.memory_type_other
import dev.kira.ui.designsystem.resources.memory_type_person
import dev.kira.ui.designsystem.resources.memory_type_preference
import dev.kira.ui.designsystem.resources.memory_type_project
import dev.kira.ui.designsystem.resources.no_matches_in_this_category
import dev.kira.ui.designsystem.resources.nothing_saved_yet
import dev.kira.ui.designsystem.resources.pending_approvals
import dev.kira.ui.designsystem.resources.preferences
import dev.kira.ui.designsystem.resources.preferences_facts_and_commitments_from_your
import dev.kira.ui.designsystem.resources.sensitive
import dev.kira.ui.designsystem.resources.switch_back_to_all_to_see
import dev.kira.ui.designsystem.resources.what_kira_remembers_for_you_stored
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraSpacing
import kotlinx.datetime.LocalDateTime
import org.jetbrains.compose.resources.stringArrayResource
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
    val confidence: Double? = null,
    val updatedLabel: String? = null,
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
data class LifeItemUi(
    val id: String,
    val archetype: String,
    val status: String,
    val title: String,
    val category: String = "",
    val entityName: String? = null,
    val contextTag: String = "",
    val attributesPreview: String = "",
    val staleDays: Int? = null,
)

@Immutable
data class MemoryReminderUi(
    val id: String,
    val title: String,
    val localIso: String,
    val state: String,
)

@Immutable
data class PendingApprovalUi(
    val effectId: String,
    val kind: String,
    val target: String,
    val ceoJson: String,
    val tainted: Boolean,
    val expired: Boolean = false,
    val isSubmitting: Boolean = false,
    val submittingLabel: String? = null,
    val errorMessage: String? = null,
    val workspaceLabel: String? = null,
    val supportsSessionAllow: Boolean = false,
    val supportsWorkspaceFullAutonomy: Boolean = false,
)

@Immutable
data class TrashedItemUi(
    val id: String,
    /** `"memory"`, `"note"`, `"reminder"`, or `"life_item"`. */
    val kind: String,
    val title: String,
    val subtitle: String = "",
    /** Remaining whole days until automatic 7-day permanent purge (0 means `<1d left`). */
    val daysRemaining: Int = 7,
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
    val lifeItems: List<LifeItemUi> = emptyList(),
    val reminders: List<MemoryReminderUi> = emptyList(),
    val skills: List<SkillItemUi> = emptyList(),
    val skillError: String? = null,
    val trashedItems: List<TrashedItemUi> = emptyList(),
) {
    fun containsMemory(id: String): Boolean =
        activeMemories.any { it.id == id } || pendingConfirmations.any { it.id == id }
}

private enum class MemoryHubTab(val key: String) {
    MEMORIES("memories"),
    LIFE_HUB("life_hub"),
    NOTES("notes"),
    REMINDERS("reminders"),
    DOCS("docs"),
    SKILLS("skills"),
    TRASH("trash"),
}

/**
 * Pure-Compose quiet borderless icon button for `LazyColumn` cards inside [MemoryScreen].
 * Never mounts a native iOS `UIKitView` inside scrolling lists (eliminating Metal/Skia canvas
 * tearing and blanking frames on open/scroll) while preserving accessible touch targets.
 */
@Composable
private fun MemoryPlainActionIcon(
    icon: KiraIconKind,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Kira.colors.onSurfaceVariant,
) {
    KiraPlainIconButton(
        contentDescription = contentDescription,
        onClick = onClick,
        modifier = modifier.sizeIn(minWidth = 34.dp, minHeight = 34.dp),
    ) {
        KiraVectorIcon(kind = icon, tint = tint, size = 15.dp)
    }
}

private val BIDI_INLINE_TOKEN_REGEX = Regex(
    """(?:https?://[^\s\u2066\u2069.,;:!?()\[\]]+|@[A-Za-z0-9_](?:[A-Za-z0-9_.-]*[A-Za-z0-9_])?|[A-Za-z][A-Za-z0-9_./:-]*[A-Za-z0-9_])""",
)
private val ARABIC_CHAR_REGEX = Regex("""[\u0600-\u06FF\u0750-\u077F\u08A0-\u08FF]""")
private val HANDLE_TRAILING_PUNCT_REGEX = Regex("""(\u2066@[^\u2069]+\u2069\u200F)([.،؛!؟:])""")

/**
 * Wraps inline LTR tokens (`@handles`, URLs, Latin identifiers/code) inside Arabic/RTL sentences
 * with Unicode Left-to-Right Isolate (`\u2066` ... `\u2069`) while keeping sentence punctuation
 * strictly outside the isolate and anchored cleanly in RTL flow (`\u200F`), so `@l1911l1.` and
 * `t3code.` render naturally without flipping `@` or gluing `.@` together at line wraps.
 */
internal fun isolateBidiInlineTokens(text: String): String {
    if (!ARABIC_CHAR_REGEX.containsMatchIn(text)) return text
    val isolated = BIDI_INLINE_TOKEN_REGEX.replace(text) { m -> "\u2066${m.value}\u2069\u200F" }
    return HANDLE_TRAILING_PUNCT_REGEX.replace(isolated) { m -> "${m.groupValues[1]}\u2009${m.groupValues[2]}" }
}

private fun memoryCategoryIcon(type: String): KiraIconKind = when (type.lowercase()) {
    "instruction" -> KiraIconKind.SPARKLES
    "preference" -> KiraIconKind.SETTINGS
    "person" -> KiraIconKind.CHAT
    "commitment" -> KiraIconKind.CHECK
    "project" -> KiraIconKind.LAYERS
    "date" -> KiraIconKind.CLOCK
    "decision" -> KiraIconKind.SHIELD
    "fact" -> KiraIconKind.DOCUMENT
    else -> KiraIconKind.MEMORY
}

@Composable
private fun memoryCategoryAccent(type: String): Color {
    val c = Kira.colors
    return when (type.lowercase()) {
        "instruction", "preference" -> c.primary
        "person" -> if (c.isDark) Color(0xFF818CF8) else Color(0xFF4F46E5)
        "commitment", "project" -> c.success
        "date", "decision" -> c.warning
        "fact" -> if (c.isDark) Color(0xFF38BDF8) else Color(0xFF0284C7)
        else -> c.primary
    }
}

private class MemoryInspection(val memoryId: String)

/**
 * Clean, scannable personal Knowledge & Life Hub (T-R1-UI-06):
 * - Pending approvals & memory confirmations surface immediately at the top.
 * - Tabbed navigation cleanly separates Memories, Life Hub, Notes, Reminders, and Space Docs
 *   without cluttering a single endless column.
 */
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
    onDeleteNote: ((noteId: String) -> Unit)? = null,
    onDeleteKnowledgeDoc: ((docId: String) -> Unit)? = null,
    onUpdateLifeItemStatus: ((id: String, status: String) -> Unit)? = null,
    onDeleteLifeItem: ((id: String) -> Unit)? = null,
    onMarkReminderDone: ((id: String) -> Unit)? = null,
    onSnoozeReminder: ((id: String, minutes: Int) -> Unit)? = null,
    onDeleteReminder: ((id: String) -> Unit)? = null,
    onRestoreTrashedItem: ((kind: String, id: String) -> Unit)? = null,
    onDeleteTrashedPermanently: ((kind: String, id: String) -> Unit)? = null,
    onEmptyTrash: (() -> Unit)? = null,
    onSaveSkill: ((SkillDraftInput) -> Unit)? = null,
    onImportSkill: ((rawMarkdown: String) -> Unit)? = null,
    onToggleSkillActivation: ((id: String, always: Boolean) -> Unit)? = null,
    onPromoteSkill: ((id: String) -> Unit)? = null,
    onDemoteSkill: ((id: String) -> Unit)? = null,
    onDeleteSkill: ((id: String) -> Unit)? = null,
    onApproveEffectSession: (String) -> Unit = {},
    onEnableWorkspaceFullAutonomy: (String) -> Unit = {},
) {
    val strings = LocalKiraStrings.current
    var activeTabKey by rememberSaveable { mutableStateOf(MemoryHubTab.MEMORIES.key) }
    val activeTab = MemoryHubTab.entries.firstOrNull { it.key == activeTabKey } ?: MemoryHubTab.MEMORIES
    val tabListState = rememberLazyListState()
    val activeTabIndex = MemoryHubTab.entries.indexOf(activeTab).coerceAtLeast(0)
    LaunchedEffect(activeTabIndex) {
        tabListState.animateScrollToItem(activeTabIndex)
    }

    var categoryFilter by rememberSaveable { mutableStateOf("all") }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var lifeArchetypeFilter by rememberSaveable { mutableStateOf("all") }

    var memoryToForget by remember { mutableStateOf<String?>(null) }
    var docToDelete by remember { mutableStateOf<KnowledgeDocUi?>(null) }
    var confirmEmptyTrash by remember { mutableStateOf(false) }
    var memoryToInspect by remember { mutableStateOf<MemoryInspection?>(null) }
    var showAddMemory by remember { mutableStateOf(false) }
    var showAddNote by remember { mutableStateOf(false) }
    var showSkillEditor by remember { mutableStateOf(false) }
    var editingSkill by remember { mutableStateOf<SkillItemUi?>(null) }
    var showSkillImport by remember { mutableStateOf(false) }
    var reviewingSkill by remember { mutableStateOf<SkillItemUi?>(null) }
    var skillToDelete by remember { mutableStateOf<SkillItemUi?>(null) }

    val filteredMemories = remember(state.activeMemories, categoryFilter, searchQuery) {
        val q = searchQuery.trim()
        state.activeMemories.filter { mem ->
            val matchesCategory = when (categoryFilter) {
                "preference" -> mem.type.contains("pref", ignoreCase = true)
                "fact" -> mem.type.contains("fact", ignoreCase = true) || mem.type.contains("profile", ignoreCase = true)
                "commitment" -> mem.type.contains("commit", ignoreCase = true) || mem.type.contains("task", ignoreCase = true)
                "person", "project", "decision", "date", "instruction" -> mem.type.equals(categoryFilter, ignoreCase = true)
                else -> true
            }
            matchesCategory && (q.isEmpty() || mem.displayText.contains(q, ignoreCase = true) || mem.type.contains(q, ignoreCase = true))
        }
    }

    val filteredLifeItems = remember(state.lifeItems, lifeArchetypeFilter) {
        state.lifeItems.filter { item ->
            lifeArchetypeFilter == "all" || item.archetype.equals(lifeArchetypeFilter, ignoreCase = true)
        }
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
                top = overlay.calculateTopPadding() + KiraSpacing.s,
                bottom = overlay.calculateBottomPadding() + KiraSpacing.xl,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Single clean header (native top bar owns the "Memory" title) + full-bleed scrollable sub-tabs
            item(key = "hub.header", contentType = "hub-header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(Res.string.what_kira_remembers_for_you_stored),
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = KiraSpacing.l),
                    )
                    LazyRow(
                        state = tabListState,
                        contentPadding = PaddingValues(horizontal = KiraSpacing.l),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth().testTag("memory.tabs"),
                    ) {
                        val tabs = listOf(
                            Triple(MemoryHubTab.MEMORIES, Res.string.memory_tab_memories, state.activeMemories.size),
                            Triple(MemoryHubTab.LIFE_HUB, Res.string.memory_tab_life_hub, state.lifeItems.size),
                            Triple(MemoryHubTab.NOTES, Res.string.memory_tab_notes, state.notes.size),
                            Triple(MemoryHubTab.REMINDERS, Res.string.memory_tab_reminders, state.reminders.size),
                            Triple(MemoryHubTab.DOCS, Res.string.memory_tab_docs, state.knowledgeDocs.size),
                            Triple(MemoryHubTab.SKILLS, Res.string.memory_tab_skills, state.skills.size),
                            Triple(MemoryHubTab.TRASH, Res.string.memory_tab_trash, state.trashedItems.size),
                        )
                        items(tabs, key = { it.first.key }, contentType = { "hub-tab" }) { (tab, labelRes, count) ->
                            val title = stringResource(labelRes)
                            KiraChip(
                                label = if (count > 0) "$title ($count)" else title,
                                selected = activeTab == tab,
                                onClick = { activeTabKey = tab.key },
                                modifier = Modifier.testTag("memory.tab.${tab.key}"),
                            )
                        }
                    }
                }
            }

            // Always surface pending approvals & confirmations at the top so nothing requires tab-hunting.
            if (state.pendingApprovals.isNotEmpty()) {
                item(key = "hub.approvals.header", contentType = "section-header") {
                    KiraSectionHeader(
                        title = stringResource(Res.string.pending_approvals),
                        subtitle = stringResource(Res.string.external_actions_waiting_for_your_explicit),
                        modifier = Modifier.padding(horizontal = KiraSpacing.l),
                    )
                }
                items(state.pendingApprovals, key = { "appr:${it.effectId}" }, contentType = { "approval-card" }) { appr ->
                    KiraApprovalCard(
                        effectId = appr.effectId,
                        kind = appr.kind,
                        target = appr.target,
                        ceoJson = appr.ceoJson,
                        tainted = appr.tainted,
                        expired = appr.expired,
                        onApprove = { onApproveEffect(appr.effectId) },
                        onDeny = { onDenyEffect(appr.effectId) },
                        isSubmitting = appr.isSubmitting,
                        submittingLabel = appr.submittingLabel,
                        errorMessage = appr.errorMessage,
                        workspaceLabel = appr.workspaceLabel,
                        onApproveSession = if (appr.supportsSessionAllow) ({ onApproveEffectSession(appr.effectId) }) else null,
                        onEnableFullAutonomy = if (appr.supportsWorkspaceFullAutonomy) ({ onEnableWorkspaceFullAutonomy(appr.effectId) }) else null,
                        onApproveAlways = if (appr.tainted) null else ({ onApproveEffectAlways(appr.effectId) }),
                        modifier = Modifier.padding(horizontal = KiraSpacing.l),
                    )
                }
            }

            if (state.pendingConfirmations.isNotEmpty()) {
                item(key = "hub.pending.header", contentType = "section-header") {
                    KiraSectionHeader(
                        title = strings.memoryPendingTitle,
                        subtitle = stringResource(Res.string.confirm_details_kira_noticed_before_saving),
                        modifier = Modifier.padding(horizontal = KiraSpacing.l),
                    )
                }
                items(state.pendingConfirmations, key = { "pend:${it.id}" }, contentType = { "pending-memory" }) { mem ->
                    KiraCard(
                        modifier = Modifier.padding(horizontal = KiraSpacing.l).testTag("memory.pending.${mem.id}"),
                        borderColor = Kira.colors.warning.copy(alpha = 0.28f),
                    ) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            KiraStatusPill(memoryTypeLabel(mem.type), tone = KiraPillTone.WARNING, showDot = true)
                            if (mem.sensitive) KiraStatusPill(stringResource(Res.string.sensitive), tone = KiraPillTone.DANGER)
                        }
                        Text(
                            text = isolateBidiInlineTokens(mem.displayText),
                            style = Kira.typography.body.copy(textDirection = TextDirection.Content),
                            color = Kira.colors.onSurface,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                            MemoryPlainActionIcon(
                                icon = KiraIconKind.DELETE,
                                contentDescription = forgetLabel,
                                onClick = { memoryToForget = mem.id },
                                tint = Kira.colors.danger.copy(alpha = 0.85f),
                                modifier = Modifier.testTag("memory.forget.pending.${mem.id}"),
                            )
                        }
                    }
                }
            }

            when (activeTab) {
                MemoryHubTab.MEMORIES -> {
                    item(key = "memories.controls", contentType = "memories-controls") {
                        var moreMenuOpen by remember { mutableStateOf(false) }
                        val hasOverflowActions = onToggleLearningPaused != null || (onExportMemories != null && state.activeMemories.isNotEmpty())
                        val showSearch = state.activeMemories.isNotEmpty() || searchQuery.isNotEmpty()
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (showSearch || onAddMemory != null || hasOverflowActions) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = KiraSpacing.l),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (showSearch) {
                                        KiraTextField(
                                            value = searchQuery,
                                            onValueChange = { searchQuery = it },
                                            placeholder = stringResource(Res.string.memory_search_placeholder),
                                            leadingIcon = KiraIconKind.SEARCH,
                                            singleLine = true,
                                            modifier = Modifier.weight(1f),
                                            inputModifier = Modifier.testTag("memory.search"),
                                        )
                                    } else {
                                        Spacer(Modifier.weight(1f))
                                    }
                                    if (onAddMemory != null) {
                                        if (showSearch) {
                                            MemoryPlainActionIcon(
                                                icon = KiraIconKind.PLUS,
                                                contentDescription = stringResource(Res.string.memory_add_action),
                                                onClick = { showAddMemory = true },
                                                tint = Kira.colors.onCtaSurface,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(Kira.colors.ctaSurface)
                                                    .testTag("memory.add"),
                                            )
                                        } else {
                                            KiraPrimaryPillButton(
                                                text = stringResource(Res.string.memory_add_action),
                                                icon = KiraIconKind.PLUS,
                                                onClick = { showAddMemory = true },
                                                modifier = Modifier.testTag("memory.add"),
                                            )
                                        }
                                    }
                                    if (hasOverflowActions) {
                                        Box {
                                            val moreShape = RoundedCornerShape(10.dp)
                                            MemoryPlainActionIcon(
                                                icon = KiraIconKind.MORE,
                                                contentDescription = stringResource(Res.string.memory_more_actions),
                                                onClick = { moreMenuOpen = true },
                                                modifier = Modifier
                                                    .clip(moreShape)
                                                    .background(Kira.colors.surfaceElevated)
                                                    .border(
                                                        1.dp,
                                                        Kira.colors.outline.copy(alpha = if (Kira.colors.isDark) 0.22f else 0.25f),
                                                        moreShape,
                                                    )
                                                    .testTag("memory.more"),
                                            )
                                            val pauseLabel = stringResource(
                                                if (state.learningPaused) Res.string.memory_learning_paused else Res.string.memory_pause_learning,
                                            )
                                            val exportLabel = stringResource(Res.string.memory_export_json)
                                            KiraMenu(
                                                expanded = moreMenuOpen,
                                                onDismiss = { moreMenuOpen = false },
                                                items = buildList {
                                                    if (onToggleLearningPaused != null) {
                                                        add(
                                                            KiraMenuItem(
                                                                title = pauseLabel,
                                                                icon = if (state.learningPaused) KiraIconKind.PLAY else KiraIconKind.LOCK,
                                                                testTag = "memory.pause-learning",
                                                                onClick = { onToggleLearningPaused(!state.learningPaused) },
                                                            ),
                                                        )
                                                    }
                                                    if (onExportMemories != null && state.activeMemories.isNotEmpty()) {
                                                        add(
                                                            KiraMenuItem(
                                                                title = exportLabel,
                                                                icon = KiraIconKind.DOWNLOAD,
                                                                testTag = "memory.export",
                                                                onClick = onExportMemories,
                                                            ),
                                                        )
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                            if (state.learningPaused) {
                                Box(Modifier.padding(horizontal = KiraSpacing.l)) {
                                    KiraStatusPill(
                                        text = stringResource(Res.string.memory_learning_paused),
                                        tone = KiraPillTone.WARNING,
                                        showDot = true,
                                    )
                                }
                            }
                            state.exportedChars?.let { chars ->
                                Box(Modifier.padding(horizontal = KiraSpacing.l)) {
                                    KiraStatusPill(
                                        text = stringResource(Res.string.memory_exported_notice, chars),
                                        tone = KiraPillTone.SUCCESS,
                                        modifier = Modifier.testTag("memory.export.status"),
                                    )
                                }
                            }
                            val presentTypes = remember(state.activeMemories) {
                                state.activeMemories.mapTo(hashSetOf()) { it.type.lowercase() }
                            }
                            val filterItems = buildList {
                                add(Triple("all", stringResource(Res.string.memory_filter_all, state.activeMemories.size), null as String?))
                                add(Triple("preference", stringResource(Res.string.preferences), "memory.filter.preferences"))
                                add(Triple("fact", stringResource(Res.string.facts), "memory.filter.facts"))
                                add(Triple("commitment", stringResource(Res.string.commitments), null))
                                listOf(
                                    "person" to Res.string.memory_type_person,
                                    "project" to Res.string.memory_type_project,
                                    "decision" to Res.string.memory_type_decision,
                                    "date" to Res.string.memory_type_date,
                                    "instruction" to Res.string.memory_type_instruction,
                                ).forEach { (key, res) ->
                                    if (key in presentTypes || categoryFilter == key) {
                                        add(Triple(key, stringResource(res), "memory.filter.$key"))
                                    }
                                }
                            }
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = KiraSpacing.l),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                items(filterItems, key = { it.first }, contentType = { "filter-chip" }) { (key, label, tag) ->
                                    KiraChip(
                                        label = label,
                                        selected = categoryFilter == key,
                                        onClick = { categoryFilter = key },
                                        modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
                                    )
                                }
                            }
                        }
                    }

                    if (filteredMemories.isEmpty()) {
                        item(key = "memories.empty", contentType = "empty-state") {
                            KiraEmptyState(
                                actionLabel = if (state.activeMemories.isEmpty()) null else stringResource(Res.string.memory_filter_all, state.activeMemories.size),
                                onAction = { categoryFilter = "all"; searchQuery = "" },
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
                                modifier = Modifier.padding(horizontal = KiraSpacing.l),
                            )
                        }
                    } else {
                        items(filteredMemories, key = { mem -> "mem:${mem.id}" }, contentType = { "memory-card" }) { mem ->
                            val scopeLabel = stringResource(
                                if (mem.scope == "space") Res.string.memory_scope_space else Res.string.memory_scope_personal,
                            )
                            val detailsDesc = stringResource(Res.string.memory_details_named, mem.displayText)
                            val openDetails = { memoryToInspect = MemoryInspection(mem.id) }
                            val forgetLabel = stringResource(Res.string.memory_forget_named, mem.displayText)
                            val displayText = remember(mem.displayText) { isolateBidiInlineTokens(mem.displayText) }
                            val isLowConfidence = mem.confidence != null && mem.confidence in 0.0..<0.70
                            val accent = memoryCategoryAccent(mem.type)
                            val shape = RoundedCornerShape(16.dp)
                            val headerMeta = buildString {
                                append(scopeLabel)
                                mem.updatedLabel?.takeIf { it.isNotBlank() }?.let {
                                    append(" · ")
                                    append(it)
                                }
                            }
                            val stripeColor = accent.copy(alpha = if (mem.pinned) 0.92f else 0.62f)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = KiraSpacing.l)
                                    .clip(shape)
                                    .background(KiraLayers.card)
                                    .drawBehind {
                                        val barPx = 3.dp.toPx()
                                        val x = if (layoutDirection == LayoutDirection.Rtl) size.width - barPx else 0f
                                        drawRect(stripeColor, Offset(x, 0f), Size(barPx, size.height))
                                    }
                                    .border(
                                        width = if (mem.pinned) 1.dp else 0.5.dp,
                                        color = if (mem.pinned) accent.copy(alpha = 0.45f) else KiraLayers.line,
                                        shape = shape,
                                    )
                                    .testTag("memory.item.${mem.id}"),
                            ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 15.dp, end = 6.dp, top = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(24.dp)
                                                .clip(RoundedCornerShape(7.dp))
                                                .background(accent.copy(alpha = if (Kira.colors.isDark) 0.16f else 0.11f)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            KiraVectorIcon(
                                                kind = memoryCategoryIcon(mem.type),
                                                tint = accent,
                                                size = 13.dp,
                                            )
                                        }
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = memoryTypeLabel(mem.type),
                                                style = Kira.typography.caption.copy(
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontSize = 12.sp,
                                                ),
                                                color = accent,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "· $headerMeta",
                                                style = Kira.typography.caption.copy(fontSize = 11.sp),
                                                color = Kira.colors.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            if (isLowConfidence) {
                                                KiraStatusPill(
                                                    text = stringResource(Res.string.memory_needs_review),
                                                    tone = KiraPillTone.WARNING,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(0.dp),
                                        ) {
                                            if (onTogglePinMemory != null) {
                                                MemoryPlainActionIcon(
                                                    icon = if (mem.pinned) KiraIconKind.UNPIN else KiraIconKind.PIN,
                                                    contentDescription = stringResource(if (mem.pinned) Res.string.memory_pinned else Res.string.memory_pin),
                                                    onClick = { onTogglePinMemory(mem.id, !mem.pinned) },
                                                    tint = if (mem.pinned) accent else Kira.colors.onSurfaceVariant.copy(alpha = 0.52f),
                                                    modifier = Modifier.testTag("memory.pin.${mem.id}"),
                                                )
                                            }
                                            MemoryPlainActionIcon(
                                                icon = KiraIconKind.DELETE,
                                                contentDescription = forgetLabel,
                                                onClick = { memoryToForget = mem.id },
                                                tint = Kira.colors.onSurfaceVariant.copy(alpha = 0.52f),
                                                modifier = Modifier.testTag("memory.forget.${mem.id}"),
                                            )
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("memory.details.${mem.id}")
                                            .kiraClickable(
                                                shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp),
                                                contentDescriptionText = detailsDesc,
                                                onClick = openDetails,
                                            )
                                            .kiraActionSemantics(detailsDesc, Role.Button, onClick = openDetails)
                                            .padding(start = 15.dp, end = 14.dp, top = 6.dp, bottom = 14.dp),
                                        contentAlignment = Alignment.CenterStart,
                                    ) {
                                        Text(
                                            text = displayText,
                                            style = Kira.typography.body.copy(
                                                fontSize = 15.sp,
                                                lineHeight = 23.sp,
                                                textDirection = TextDirection.Content,
                                            ),
                                            color = Kira.colors.onSurface,
                                        )
                                    }
                            }
                        }
                    }
                }

                MemoryHubTab.LIFE_HUB -> {
                    item(key = "lifehub.controls", contentType = "lifehub-controls") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = KiraSpacing.l).testTag("life_hub.section"),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(Res.string.life_hub_subtitle),
                                style = Kira.typography.caption,
                                color = Kira.colors.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                listOf(
                                    "all" to Res.string.life_hub_archetype_all,
                                    "action" to Res.string.life_hub_archetype_action,
                                    "exchange" to Res.string.life_hub_archetype_exchange,
                                    "record" to Res.string.life_hub_archetype_record,
                                ).forEach { (key, res) ->
                                    KiraChip(
                                        label = stringResource(res),
                                        selected = lifeArchetypeFilter == key,
                                        onClick = { lifeArchetypeFilter = key },
                                        modifier = Modifier.testTag("life_hub.filter.$key"),
                                    )
                                }
                            }
                        }
                    }

                    if (filteredLifeItems.isEmpty()) {
                        item(key = "lifehub.empty", contentType = "empty-state") {
                            KiraEmptyState(
                                title = stringResource(Res.string.life_hub_empty_title),
                                subtitle = stringResource(Res.string.life_hub_empty_subtitle),
                                icon = KiraIconKind.LAYERS,
                                modifier = Modifier.padding(horizontal = KiraSpacing.l),
                            )
                        }
                    } else {
                        items(filteredLifeItems, key = { "life:${it.id}" }, contentType = { "life-item" }) { entry ->
                            val statusTone = when (entry.status) {
                                "done", "settled", "returned" -> KiraPillTone.SUCCESS
                                "pinned" -> KiraPillTone.NEUTRAL
                                else -> if (entry.staleDays != null) KiraPillTone.WARNING else KiraPillTone.ACCENT
                            }
                            KiraCard(
                                borderColor = if (entry.staleDays != null) Kira.colors.warning.copy(alpha = 0.3f) else Color.Transparent,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = KiraSpacing.l).testTag("life_hub.item.${entry.id}"),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    FlowRow(
                                        modifier = Modifier.weight(1f),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        KiraStatusPill(
                                            text = "${lifeArchetypeLabel(entry.archetype)} · ${lifeStatusLabel(entry.status)}",
                                            tone = statusTone,
                                            showDot = entry.status == "open",
                                        )
                                        if (entry.category.isNotBlank()) {
                                            KiraStatusPill(entry.category, tone = KiraPillTone.NEUTRAL)
                                        }
                                        if (entry.contextTag.isNotBlank()) {
                                            KiraStatusPill("#${entry.contextTag}", tone = KiraPillTone.NEUTRAL)
                                        }
                                        entry.staleDays?.let { days ->
                                            KiraStatusPill(
                                                text = stringResource(Res.string.life_hub_stale_badge, days),
                                                tone = KiraPillTone.WARNING,
                                            )
                                        }
                                    }
                                    if (onDeleteLifeItem != null) {
                                        MemoryPlainActionIcon(
                                            icon = KiraIconKind.DELETE,
                                            contentDescription = stringResource(Res.string.life_hub_delete),
                                            onClick = { onDeleteLifeItem(entry.id) },
                                            modifier = Modifier.testTag("life_hub.delete.${entry.id}"),
                                        )
                                    }
                                }
                                Text(
                                    text = entry.title,
                                    style = Kira.typography.body.copy(
                                        fontWeight = FontWeight.Medium,
                                        textDirection = TextDirection.Content,
                                    ),
                                    color = Kira.colors.onSurface,
                                )
                                entry.entityName?.takeIf { it.isNotBlank() }?.let { entity ->
                                    Text(
                                        text = entity,
                                        style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                                        color = Kira.colors.onSurfaceVariant,
                                    )
                                }
                                if (entry.attributesPreview.isNotBlank()) {
                                    Text(
                                        text = entry.attributesPreview,
                                        style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                                        color = Kira.colors.onSurfaceVariant,
                                    )
                                }
                                if (onUpdateLifeItemStatus != null && entry.status == "open") {
                                    val nextStatus = if (entry.archetype == "exchange") "settled" else "done"
                                    val actionLabel = stringResource(
                                        if (entry.archetype == "exchange") Res.string.life_hub_mark_settled else Res.string.life_hub_mark_done,
                                    )
                                    KiraButton(
                                        text = actionLabel,
                                        icon = KiraIconKind.CHECK,
                                        onClick = { onUpdateLifeItemStatus(entry.id, nextStatus) },
                                        style = KiraButtonStyle.Secondary,
                                        modifier = Modifier.testTag("life_hub.action.${entry.id}"),
                                    )
                                }
                            }
                        }
                    }
                }

                MemoryHubTab.NOTES -> {
                    if (onCreateNote != null) {
                        item(key = "notes.add", contentType = "notes-add") {
                            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = KiraSpacing.l).testTag("memory.notes.section")) {
                                KiraButton(
                                    text = stringResource(Res.string.memory_notes_add),
                                    icon = KiraIconKind.PLUS,
                                    onClick = { showAddNote = true },
                                    style = KiraButtonStyle.Secondary,
                                    modifier = Modifier.testTag("memory.notes.add"),
                                )
                            }
                        }
                    }
                    if (state.notes.isEmpty()) {
                        item(key = "notes.empty", contentType = "empty-state") {
                            KiraEmptyState(
                                title = stringResource(Res.string.memory_notes_empty_title),
                                subtitle = stringResource(Res.string.memory_notes_empty_subtitle),
                                icon = KiraIconKind.EDIT,
                                modifier = Modifier.padding(horizontal = KiraSpacing.l),
                            )
                        }
                    } else {
                        items(state.notes, key = { "note:${it.id}" }, contentType = { "note-card" }) { note ->
                            KiraCard(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = KiraSpacing.l).testTag("memory.note.${note.id}"),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = note.title,
                                        style = Kira.typography.label.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            textDirection = TextDirection.Content,
                                        ),
                                        color = Kira.colors.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (onDeleteNote != null) {
                                        MemoryPlainActionIcon(
                                            icon = KiraIconKind.DELETE,
                                            contentDescription = stringResource(Res.string.memory_note_delete, note.title),
                                            onClick = { onDeleteNote(note.id) },
                                            modifier = Modifier.testTag("memory.note.delete.${note.id}"),
                                        )
                                    }
                                }
                                if (note.body.isNotBlank()) {
                                    Text(
                                        text = note.body,
                                        style = Kira.typography.body.copy(textDirection = TextDirection.Content),
                                        color = Kira.colors.onSurfaceVariant,
                                    )
                                }
                                if (note.checklist.isNotEmpty()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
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
                }

                MemoryHubTab.REMINDERS -> {
                    if (state.reminders.isEmpty()) {
                        item(key = "reminders.empty", contentType = "empty-state") {
                            KiraEmptyState(
                                title = stringResource(Res.string.memory_reminders_empty_title),
                                subtitle = stringResource(Res.string.memory_reminders_empty_subtitle),
                                icon = KiraIconKind.CLOCK,
                                modifier = Modifier.padding(horizontal = KiraSpacing.l),
                            )
                        }
                    } else {
                        items(state.reminders, key = { "rem:${it.id}" }, contentType = { "reminder-card" }) { rem ->
                            val isDone = rem.state == "done"
                            KiraCard(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = KiraSpacing.l).testTag("memory.reminder.${rem.id}"),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = rem.title,
                                            style = Kira.typography.body.copy(
                                                fontWeight = FontWeight.Medium,
                                                textDirection = TextDirection.Content,
                                            ),
                                            color = Kira.colors.onSurface,
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                            itemVerticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            KiraStatusPill(
                                                text = memoryReminderStateLabel(rem.state),
                                                tone = when {
                                                    rem.state == "missed" -> KiraPillTone.DANGER
                                                    isDone -> KiraPillTone.SUCCESS
                                                    else -> KiraPillTone.ACCENT
                                                },
                                            )
                                            Text(
                                                text = memoryReminderDueLabel(rem.localIso),
                                                style = Kira.typography.caption,
                                                color = Kira.colors.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    if (onDeleteReminder != null) {
                                        MemoryPlainActionIcon(
                                            icon = KiraIconKind.DELETE,
                                            contentDescription = stringResource(Res.string.life_hub_delete),
                                            onClick = { onDeleteReminder(rem.id) },
                                            modifier = Modifier.testTag("memory.reminder.delete.${rem.id}"),
                                        )
                                    }
                                }
                                if (!isDone && (onMarkReminderDone != null || onSnoozeReminder != null)) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (onMarkReminderDone != null) {
                                            KiraButton(
                                                text = stringResource(Res.string.life_hub_mark_done),
                                                icon = KiraIconKind.CHECK,
                                                onClick = { onMarkReminderDone(rem.id) },
                                                style = KiraButtonStyle.Secondary,
                                                modifier = Modifier.testTag("memory.reminder.done.${rem.id}"),
                                            )
                                        }
                                        if (onSnoozeReminder != null) {
                                            KiraButton(
                                                text = stringResource(Res.string.reminder_snooze_15m),
                                                icon = KiraIconKind.CLOCK,
                                                onClick = { onSnoozeReminder(rem.id, 15) },
                                                style = KiraButtonStyle.Secondary,
                                                modifier = Modifier.testTag("memory.reminder.snooze15.${rem.id}"),
                                            )
                                            KiraButton(
                                                text = stringResource(Res.string.reminder_snooze_1h),
                                                icon = KiraIconKind.CLOCK,
                                                onClick = { onSnoozeReminder(rem.id, 60) },
                                                style = KiraButtonStyle.Secondary,
                                                modifier = Modifier.testTag("memory.reminder.snooze60.${rem.id}"),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                MemoryHubTab.DOCS -> {
                    if (state.knowledgeDocs.isEmpty()) {
                        item(key = "docs.empty", contentType = "empty-state") {
                            KiraEmptyState(
                                title = stringResource(Res.string.memory_docs_empty_title),
                                subtitle = stringResource(Res.string.memory_docs_empty_subtitle),
                                icon = KiraIconKind.LAYERS,
                                modifier = Modifier.padding(horizontal = KiraSpacing.l).testTag("memory.knowledge.section"),
                            )
                        }
                    } else {
                        items(state.knowledgeDocs, key = { "doc:${it.docId}" }, contentType = { "doc-card" }) { doc ->
                            KiraCard(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = KiraSpacing.l).testTag("memory.doc.${doc.docId}"),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = doc.title,
                                            style = Kira.typography.label.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                textDirection = TextDirection.Content,
                                            ),
                                            color = Kira.colors.onSurface,
                                        )
                                        Text(
                                            text = stringResource(Res.string.memory_knowledge_chunks, doc.pageCount, doc.chunkCount),
                                            style = Kira.typography.caption,
                                            color = Kira.colors.onSurfaceVariant,
                                        )
                                    }
                                    if (onDeleteKnowledgeDoc != null) {
                                        MemoryPlainActionIcon(
                                            icon = KiraIconKind.DELETE,
                                            contentDescription = stringResource(Res.string.memory_knowledge_delete, doc.title),
                                            onClick = { docToDelete = doc },
                                            modifier = Modifier.testTag("memory.doc.delete.${doc.docId}"),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                MemoryHubTab.SKILLS -> {
                    skillsTabItems(
                        skills = state.skills,
                        skillError = state.skillError,
                        onNewSkill = {
                            editingSkill = null
                            showSkillEditor = true
                        },
                        onImportSkill = { showSkillImport = true },
                        onEditSkill = { skill ->
                            editingSkill = skill
                            showSkillEditor = true
                        },
                        onToggleActivation = { skill ->
                            onToggleSkillActivation?.invoke(skill.id, !skill.isAlways)
                        },
                        onReviewSkill = { skill -> reviewingSkill = skill },
                        onDemoteSkill = { skill -> onDemoteSkill?.invoke(skill.id) },
                        onRequestDelete = { skill -> skillToDelete = skill },
                    )
                }
                MemoryHubTab.TRASH -> {
                    item(key = "trash.header", contentType = "trash-header") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = KiraSpacing.l),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(Res.string.memory_trash_title),
                                    style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                    color = Kira.colors.onSurface,
                                )
                                Text(
                                    text = stringResource(Res.string.memory_trash_subtitle),
                                    style = Kira.typography.caption,
                                    color = Kira.colors.onSurfaceVariant,
                                )
                            }
                            if (state.trashedItems.isNotEmpty() && onEmptyTrash != null) {
                                KiraButton(
                                    text = stringResource(Res.string.memory_trash_empty_all),
                                    icon = KiraIconKind.DELETE,
                                    style = KiraButtonStyle.Secondary,
                                    onClick = { confirmEmptyTrash = true },
                                    modifier = Modifier.testTag("memory.trash.empty"),
                                )
                            }
                        }
                    }
                    if (state.trashedItems.isEmpty()) {
                        item(key = "trash.empty", contentType = "empty-state") {
                            KiraEmptyState(
                                title = stringResource(Res.string.memory_trash_empty_title),
                                subtitle = stringResource(Res.string.memory_trash_empty_subtitle),
                                icon = KiraIconKind.DELETE,
                                modifier = Modifier.padding(horizontal = KiraSpacing.l).testTag("memory.trash.empty-state"),
                            )
                        }
                    } else {
                        items(state.trashedItems, key = { "trash:${it.kind}:${it.id}" }, contentType = { "trash-card" }) { item ->
                            val kindLabel = when (item.kind.lowercase()) {
                                "memory" -> stringResource(Res.string.memory_trash_kind_memory)
                                "note" -> stringResource(Res.string.memory_trash_kind_note)
                                "reminder" -> stringResource(Res.string.memory_trash_kind_reminder)
                                "life_item" -> stringResource(Res.string.memory_trash_kind_life_item)
                                "skill" -> stringResource(Res.string.skills_title)
                                "preference", "fact", "person", "project", "decision",
                                "commitment", "date", "instruction", "context", "other" ->
                                    memoryTypeLabel(item.kind.lowercase())
                                else -> item.kind.replaceFirstChar { it.uppercase() }
                            }
                            val displaySubtitle = when {
                                item.subtitle.isBlank() -> ""
                                item.kind.equals("memory", ignoreCase = true) -> memoryTypeLabelOrRaw(item.subtitle)
                                else -> item.subtitle
                            }
                            val remainingLabel = if (item.daysRemaining <= 0) {
                                stringResource(Res.string.memory_trash_less_than_day)
                            } else {
                                stringResource(Res.string.memory_trash_days_left, item.daysRemaining)
                            }
                            KiraCard(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = KiraSpacing.l).testTag("memory.trash.${item.kind}.${item.id}"),
                            ) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    KiraStatusPill(kindLabel, tone = KiraPillTone.NEUTRAL)
                                    KiraStatusPill(
                                        remainingLabel,
                                        tone = if (item.daysRemaining <= 1) KiraPillTone.WARNING else KiraPillTone.ACCENT,
                                    )
                                }
                                Text(
                                    text = item.title,
                                    style = Kira.typography.body.copy(
                                        fontWeight = FontWeight.Medium,
                                        textDirection = TextDirection.Content,
                                    ),
                                    color = Kira.colors.onSurface,
                                )
                                if (displaySubtitle.isNotBlank()) {
                                    Text(
                                        text = displaySubtitle,
                                        style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                                        color = Kira.colors.onSurfaceVariant,
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    if (onRestoreTrashedItem != null) {
                                        KiraButton(
                                            text = stringResource(Res.string.memory_trash_restore),
                                            icon = KiraIconKind.RESTORE,
                                            style = KiraButtonStyle.Secondary,
                                            onClick = { onRestoreTrashedItem(item.kind, item.id) },
                                            modifier = Modifier.testTag("memory.trash.restore.${item.kind}.${item.id}"),
                                        )
                                    }
                                    if (onDeleteTrashedPermanently != null) {
                                        KiraButton(
                                            text = stringResource(Res.string.memory_trash_delete_forever),
                                            icon = KiraIconKind.DELETE,
                                            style = KiraButtonStyle.Destructive,
                                            onClick = { onDeleteTrashedPermanently(item.kind, item.id) },
                                            modifier = Modifier.testTag("memory.trash.delete.${item.kind}.${item.id}"),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "hub.bottom.spacer", contentType = "spacer") { Spacer(Modifier.height(8.dp)) }
        }
    }

    if (confirmEmptyTrash && onEmptyTrash != null) {
        KiraDialog(
            title = stringResource(Res.string.memory_trash_empty_confirm_title),
            text = stringResource(Res.string.memory_trash_empty_confirm_body, state.trashedItems.size),
            confirmText = stringResource(Res.string.memory_trash_empty_all),
            dismissText = strings.cancel,
            destructive = true,
            onConfirm = {
                onEmptyTrash()
                confirmEmptyTrash = false
            },
            onDismiss = { confirmEmptyTrash = false },
            modifier = Modifier.testTag("memory.trash.empty.dialog"),
        )
    }

    if (showAddMemory && onAddMemory != null) {
        var newType by remember { mutableStateOf("fact") }
        var newText by remember { mutableStateOf("") }
        KiraSheet(
            onDismiss = { showAddMemory = false },
            modifier = Modifier.testTag("memory.add.sheet"),
        ) { close ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(Res.string.memory_add_title),
                        style = Kira.typography.title,
                        color = Kira.colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    KiraCircleIconButton(
                        icon = KiraIconKind.CLOSE,
                        contentDescriptionText = stringResource(Res.string.dismiss),
                        onClick = close,
                        sizeDp = 32,
                    )
                }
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
                    minLines = 3,
                    inputModifier = Modifier.testTag("memory.add.input"),
                )
                KiraButton(
                    text = strings.confirm,
                    enabled = newText.trim().isNotEmpty(),
                    onClick = {
                        onAddMemory(newType, newText.trim())
                        close()
                    },
                    modifier = Modifier.fillMaxWidth().testTag("memory.add.save"),
                )
            }
        }
    }
    if (showAddNote && onCreateNote != null) {
        var noteTitle by remember { mutableStateOf("") }
        var noteBody by remember { mutableStateOf("") }
        KiraSheet(
            onDismiss = { showAddNote = false },
            modifier = Modifier.testTag("memory.notes.add.sheet"),
        ) { close ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(Res.string.memory_notes_add),
                        style = Kira.typography.title,
                        color = Kira.colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    KiraCircleIconButton(
                        icon = KiraIconKind.CLOSE,
                        contentDescriptionText = stringResource(Res.string.dismiss),
                        onClick = close,
                        sizeDp = 32,
                    )
                }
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
                    minLines = 4,
                    inputModifier = Modifier.testTag("memory.notes.body.input"),
                )
                KiraButton(
                    text = strings.confirm,
                    enabled = noteTitle.trim().isNotEmpty(),
                    onClick = {
                        onCreateNote(noteTitle.trim(), noteBody.trim())
                        close()
                    },
                    modifier = Modifier.fillMaxWidth().testTag("memory.notes.save"),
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
    docToDelete?.let { doc ->
        KiraDialog(
            title = stringResource(Res.string.memory_knowledge_delete_title),
            modifier = Modifier.testTag("memory.doc.delete.dialog"),
            text = stringResource(Res.string.memory_knowledge_delete_message, doc.title),
            confirmText = stringResource(Res.string.life_hub_delete),
            dismissText = strings.cancel,
            destructive = true,
            onDismiss = { docToDelete = null },
            onConfirm = {
                docToDelete = null
                onDeleteKnowledgeDoc?.invoke(doc.docId)
            },
        )
    }
    if (showSkillEditor && onSaveSkill != null) {
        SkillEditorSheet(
            editing = editingSkill,
            onSave = onSaveSkill,
            onDismiss = {
                showSkillEditor = false
                editingSkill = null
            },
        )
    }
    if (showSkillImport && onImportSkill != null) {
        SkillImportSheet(
            onImport = onImportSkill,
            onDismiss = { showSkillImport = false },
        )
    }
    reviewingSkill?.let { skill ->
        if (onPromoteSkill != null) {
            SkillReviewSheet(
                skill = skill,
                onPromote = onPromoteSkill,
                onDismiss = { reviewingSkill = null },
            )
        }
    }
    skillToDelete?.let { skill ->
        SkillDeleteConfirmDialog(
            skill = skill,
            onConfirm = {
                skillToDelete = null
                onDeleteSkill?.invoke(skill.id)
            },
            onDismiss = { skillToDelete = null },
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
private fun lifeArchetypeLabel(archetype: String): String = stringResource(
    when (archetype) {
        "action" -> Res.string.life_hub_archetype_action
        "exchange" -> Res.string.life_hub_archetype_exchange
        "record" -> Res.string.life_hub_archetype_record
        else -> Res.string.life_hub_archetype_all
    },
)

@Composable
private fun lifeStatusLabel(status: String): String = stringResource(
    when (status) {
        "done" -> Res.string.life_hub_status_done
        "settled" -> Res.string.life_hub_status_settled
        "returned" -> Res.string.life_hub_status_returned
        "pinned" -> Res.string.life_hub_status_pinned
        else -> Res.string.life_hub_status_open
    },
)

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

@Composable
private fun memoryTypeLabelOrRaw(raw: String): String = when (val key = raw.trim().lowercase()) {
    "preference", "fact", "person", "project", "decision",
    "commitment", "date", "instruction", "context", "other" -> memoryTypeLabel(key)
    else -> raw
}

@Composable
private fun memoryReminderStateLabel(state: String): String = when (state) {
    "scheduled" -> stringResource(Res.string.reminder_state_scheduled)
    "snoozed" -> stringResource(Res.string.reminder_state_snoozed)
    "delivered" -> stringResource(Res.string.reminder_state_delivered)
    "done" -> stringResource(Res.string.reminder_state_done)
    "missed" -> stringResource(Res.string.reminder_state_missed)
    "cancelled" -> stringResource(Res.string.reminder_state_cancelled)
    else -> state
}

@Composable
private fun memoryReminderDueLabel(localIso: String): String {
    val parsed = remember(localIso) { runCatching { LocalDateTime.parse(localIso) }.getOrNull() }
    val language = LocalKiraLanguage.current
    if (parsed == null) {
        return normalizeReminderDueString(localIso)
    }
    val months = stringArrayResource(Res.array.reminder_months)
    val date = parsed.date
    val time = parsed.time
    val dateLabel = stringResource(
        Res.string.reminder_date_label,
        months[date.month.ordinal],
        date.day.toString().localizedDigits(language),
        date.year.toString().localizedDigits(language),
    )
    val hh = time.hour.toString().padStart(2, '0')
    val mm = time.minute.toString().padStart(2, '0')
    val timeLabel = "$hh:$mm".localizedDigits(language)
    return formatReminderDueLabel(dateLabel, timeLabel)
}

private fun String.localizedDigits(language: KiraLanguage): String {
    if (language != KiraLanguage.AR) return this
    return map { if (it in '0'..'9') '٠' + (it - '0') else it }.joinToString("")
}
