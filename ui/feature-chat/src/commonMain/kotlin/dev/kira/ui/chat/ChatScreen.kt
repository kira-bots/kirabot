@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import dev.kira.ui.designsystem.components.KiraLayers
import dev.kira.ui.designsystem.components.LocalChatHeaderActions
import dev.kira.ui.designsystem.components.richChatPreview

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import dev.kira.ui.kit.files.FileSaver
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.designsystem.components.KiraActionBanner
import dev.kira.ui.designsystem.components.AssistantMessageCache
import dev.kira.ui.designsystem.components.KiraApprovalCard
import dev.kira.ui.designsystem.components.KiraArtifactSheet
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraComposerBox
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraErrorBanner
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraListRow
import dev.kira.ui.designsystem.components.KiraLogoMark
import dev.kira.ui.designsystem.components.KiraMenu
import dev.kira.ui.designsystem.components.KiraMenuItem
import dev.kira.ui.designsystem.components.KiraMessageBubble
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.LocalKiraChromeHidden
import dev.kira.ui.designsystem.components.LocalKiraOverlayInsets
import dev.kira.ui.designsystem.components.WorkLogToolItem
import dev.kira.ui.designsystem.components.kiraActionSemantics
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.i18n.localizedChatTitle
import dev.kira.ui.designsystem.i18n.localizedSpaceName
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.chat_cancel_queued
import dev.kira.ui.designsystem.resources.chat_citation_title
import dev.kira.ui.designsystem.resources.close
import dev.kira.ui.designsystem.resources.chat_cost_breakdown_action
import dev.kira.ui.designsystem.resources.chat_cost_breakdown_cached
import dev.kira.ui.designsystem.resources.chat_cost_breakdown_empty
import dev.kira.ui.designsystem.resources.chat_cost_breakdown_estimated_note
import dev.kira.ui.designsystem.resources.chat_cost_breakdown_reasoning
import dev.kira.ui.designsystem.resources.chat_cost_breakdown_role_decision
import dev.kira.ui.designsystem.resources.chat_cost_breakdown_role_embeddings
import dev.kira.ui.designsystem.resources.chat_cost_breakdown_role_fast
import dev.kira.ui.designsystem.resources.chat_cost_breakdown_role_main
import dev.kira.ui.designsystem.resources.chat_cost_breakdown_role_web
import dev.kira.ui.designsystem.resources.chat_cost_breakdown_title
import dev.kira.ui.designsystem.resources.chat_cost_breakdown_tokens
import dev.kira.ui.designsystem.resources.chat_cost_breakdown_total
import dev.kira.ui.designsystem.resources.hide_keyboard
import dev.kira.ui.designsystem.resources.chat_inline_memory_prompt
import dev.kira.ui.designsystem.resources.chat_jump_to_latest
import dev.kira.ui.designsystem.resources.chat_offline_queued_banner
import dev.kira.ui.designsystem.resources.chat_private_banner
import dev.kira.ui.designsystem.resources.chat_queued_followup
import dev.kira.ui.designsystem.resources.confirm
import dev.kira.ui.designsystem.resources.dismiss
import dev.kira.ui.designsystem.resources.forget
import dev.kira.ui.designsystem.resources.slash_assistants_desc
import dev.kira.ui.designsystem.resources.chat_delete_reinclude_context
import dev.kira.ui.designsystem.resources.chat_message_excluded_badge
import dev.kira.ui.designsystem.resources.slash_browser_desc
import dev.kira.ui.designsystem.resources.slash_compact_desc
import dev.kira.ui.designsystem.resources.slash_mcp_desc
import dev.kira.ui.designsystem.resources.slash_memory_desc
import dev.kira.ui.designsystem.resources.slash_new_desc
import dev.kira.ui.designsystem.resources.slash_private_desc
import dev.kira.ui.designsystem.resources.slash_settings_desc
import dev.kira.ui.designsystem.resources.slash_t3_desc
import dev.kira.ui.designsystem.resources.slash_voice_desc
import dev.kira.ui.designsystem.resources.store_recovery_action
import kotlinx.coroutines.launch
import dev.kira.ui.designsystem.resources.chat_automation_active_pill_fmt
import dev.kira.ui.designsystem.resources.chat_automation_stop_short
import dev.kira.ui.designsystem.resources.chat_save_as_script
import dev.kira.ui.designsystem.resources.chat_state_queued
import dev.kira.ui.designsystem.resources.chat_state_running_on_workspace
import dev.kira.ui.designsystem.resources.chat_state_running_on_workspace_fmt
import dev.kira.ui.designsystem.resources.chat_state_sending
import dev.kira.ui.designsystem.resources.chat_state_streaming
import dev.kira.ui.designsystem.resources.chat_state_stopped
import dev.kira.ui.designsystem.resources.chat_state_interrupted
import dev.kira.ui.designsystem.resources.chat_state_failed
import dev.kira.ui.designsystem.resources.chat_actions
import dev.kira.ui.designsystem.resources.ask_anything_summarize_notes_or_check
import dev.kira.ui.designsystem.resources.chat_answered_by
import dev.kira.ui.designsystem.resources.chat_answered_by_removed
import dev.kira.ui.designsystem.resources.chat_back_to_home
import dev.kira.ui.designsystem.resources.chat_back_to_home_cd
import dev.kira.ui.designsystem.resources.chat_parent_back_fmt
import dev.kira.ui.designsystem.resources.chat_choose_model
import dev.kira.ui.designsystem.resources.chat_issue_attachment_model
import dev.kira.ui.designsystem.resources.chat_issue_attachment_too_large
import dev.kira.ui.designsystem.resources.chat_issue_attachment_type
import dev.kira.ui.designsystem.resources.chat_issue_attachment_unreadable
import dev.kira.ui.designsystem.resources.chat_issue_camera_permission
import dev.kira.ui.designsystem.resources.chat_issue_camera_unavailable
import dev.kira.ui.designsystem.resources.chat_issue_daemon_offline_wait
import dev.kira.ui.designsystem.resources.chat_issue_microphone
import dev.kira.ui.designsystem.resources.chat_issue_run_on_phone
import dev.kira.ui.designsystem.resources.chat_issue_microphone_failed
import dev.kira.ui.designsystem.resources.chat_connect_model
import dev.kira.ui.designsystem.resources.chat_issue_model_unavailable
import dev.kira.ui.designsystem.resources.chat_issue_network
import dev.kira.ui.designsystem.resources.chat_issue_provider_settings
import dev.kira.ui.designsystem.resources.chat_issue_provider_unavailable
import dev.kira.ui.designsystem.resources.chat_issue_rate_limit
import dev.kira.ui.designsystem.resources.chat_issue_send_failed
import dev.kira.ui.designsystem.resources.browser_secrets_inline_hint
import dev.kira.ui.designsystem.resources.browser_secrets_inline_title
import dev.kira.ui.designsystem.resources.browser_secrets_save_and_continue
import dev.kira.ui.designsystem.resources.browser_secrets_value_label
import dev.kira.ui.designsystem.resources.chat_continue_action
import dev.kira.ui.designsystem.resources.chat_continue_until_finished
import dev.kira.ui.designsystem.resources.chat_continue_hint
import dev.kira.ui.designsystem.resources.chat_issue_store_failed
import dev.kira.ui.designsystem.resources.chat_issue_store_key_missing
import dev.kira.ui.designsystem.resources.chat_issue_store_key_unreadable
import dev.kira.ui.designsystem.resources.chat_issue_store_migration_failed
import dev.kira.ui.designsystem.resources.chat_issue_store_unavailable
import dev.kira.ui.designsystem.resources.chat_issue_store_update_required
import dev.kira.ui.designsystem.resources.chat_issue_voice_unavailable
import dev.kira.ui.designsystem.resources.chat_open_settings
import dev.kira.ui.designsystem.resources.chat_record_voice
import dev.kira.ui.designsystem.resources.chat_role_kira
import dev.kira.ui.designsystem.resources.chat_role_you
import dev.kira.ui.designsystem.resources.chat_set_up
import dev.kira.ui.designsystem.resources.chat_thread_keep_in_main
import dev.kira.ui.designsystem.resources.recent
import dev.kira.ui.designsystem.resources.search_all
import dev.kira.ui.designsystem.resources.shortcut_agents
import dev.kira.ui.designsystem.resources.shortcut_agents_prompt
import dev.kira.ui.designsystem.resources.shortcut_summarize
import dev.kira.ui.designsystem.resources.shortcut_summarize_prompt
import dev.kira.ui.designsystem.resources.shortcut_today
import dev.kira.ui.designsystem.resources.shortcut_today_prompt
import dev.kira.ui.designsystem.resources.shortcut_translate
import dev.kira.ui.designsystem.resources.shortcut_translate_prompt
import dev.kira.ui.designsystem.resources.space_create_failed
import dev.kira.ui.designsystem.resources.space_new
import dev.kira.ui.designsystem.resources.space_personal
import dev.kira.ui.designsystem.resources.time_am
import dev.kira.ui.designsystem.resources.time_day_short_fmt
import dev.kira.ui.designsystem.resources.time_hour_short_fmt
import dev.kira.ui.designsystem.resources.time_min_short_fmt
import dev.kira.ui.designsystem.resources.time_now
import dev.kira.ui.designsystem.resources.time_pm
import dev.kira.ui.designsystem.resources.untitled_conversation
import dev.kira.ui.designsystem.resources.what_can_i_help_with
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Immutable
data class ChatListItemUi(
    val id: String,
    val title: String,
    val spaceName: String,
    val pinned: Boolean = false,
    val preview: String = "",
    val hasMessages: Boolean = preview.isNotBlank(),
    val streaming: Boolean = false,
    val hasPendingApproval: Boolean = false,
    val isHome: Boolean = false,
    val parentChatId: String? = null,
    val threadStatus: String = "idle",
    val summaryReceipt: String? = null,
    val isIncognito: Boolean = false,
    val updatedAt: Long = 0L,
    val updatedLabel: String? = null,
    val modelLabel: String? = null,
    val activeRunLabel: String? = null,
)

@Immutable
data class SpawnedThreadCardUi(
    val threadId: String,
    val title: String,
    val status: String,
    val summaryReceipt: String? = null,
)

@Immutable
data class PendingBrowserSecretUi(
    val secretKey: String,
    val domain: String,
    val reason: String,
    val ref: String? = null,
    val snapshotId: String? = null,
)

@Immutable
data class ChatApprovalUi(
    val effectId: String,
    val kind: String,
    val target: String,
    val ceoJson: String,
    val tainted: Boolean,
    val expired: Boolean,
    val isSubmitting: Boolean = false,
    val submittingLabel: String? = null,
    val errorMessage: String? = null,
    val workspaceLabel: String? = null,
    val supportsSessionAllow: Boolean = false,
    val supportsWorkspaceFullAutonomy: Boolean = false,
)

@Immutable
data class ChatMemoryConfirmUi(
    val id: String,
    val displayText: String,
    val type: String,
)

@Immutable
data class TurnCostItemUi(
    val modelId: String,
    val modelLabel: String,
    /** `"main"`, `"decision"`, `"fast"`, `"web_search"`, or `"embeddings"`. */
    val roleKey: String,
    val callCount: Int = 1,
    val tokensIn: Long = 0L,
    val tokensCached: Long = 0L,
    val tokensReasoning: Long = 0L,
    val tokensOut: Long = 0L,
    val latencyMs: Long = 0L,
    val costMicros: Long = 0L,
    val estimated: Boolean = false,
)

@Immutable
data class ChatMessageUi(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val stateLabel: String? = null,
    val citations: List<String> = emptyList(),
    val attachments: List<String> = emptyList(),
    /** Rich typed attachments (visual image thumbnails vs. document chips) for both user uploads & generated images. */
    val mediaAttachments: List<MessageAttachmentUi> = emptyList(),
    /** Formatted message timestamp (e.g. "3:39 PM"). */
    val timestampLabel: String? = null,
    /** The model display name that answered this message ("Gemini 4 Helium"), shown under assistant replies. */
    val routeLabel: String? = null,
    /** True when the route that answered has since been removed. */
    val routeRemoved: Boolean = false,
    val versions: List<String> = emptyList(),
    val canModify: Boolean = false,
    /** Length of the recording when this is a voice message (AT-VMSG-01). */
    val voiceDurationMillis: Long? = null,
    /** Persisted reasoning summary for collapsible work log display. */
    val reasoningSummary: String? = null,
    /** Persisted tool calls executed during this reply's run. */
    val toolCalls: List<WorkLogToolItem> = emptyList(),
    /** Total estimated API cost in USD micros (1_000_000 = $1.00) across ALL model calls for this user turn. */
    val costMicros: Long? = null,
    /** Per-model/role cost & token breakdown for this turn (Main, Decision, Fast/Extraction, Web, Embeddings). */
    val costBreakdown: List<TurnCostItemUi> = emptyList(),
    /** Non-null when this user message in Main Kira auto-spawned a focused child thread. */
    val spawnedThread: SpawnedThreadCardUi? = null,
    /** True when this message is excluded from AI context while remaining visible in chat history. */
    val excludedFromContext: Boolean = false,
    /** True when this user message has a paired assistant reply that can be deleted/excluded together. */
    val hasPairedReply: Boolean = false,
    /** True when this assistant reply paused gracefully at the step budget and can resume with 1-tap Continue. */
    val canContinue: Boolean = false,
)

@Immutable
data class ActiveChatAutomationUi(
    val daemonId: String,
    val daemonLabel: String,
    val routineId: String,
    val name: String,
    val intervalLabel: String,
    val noopCount: Long = 0L,
    val actionCount: Long = 0L,
)

@Immutable
data class ChatScreenState(
    val spaceNames: List<String> = listOf("Personal"),
    val activeSpace: String = "Personal",
    val chats: List<ChatListItemUi> = emptyList(),
    val activeChatId: String? = null,
    /** True when [activeChatId] is the permanent Main Kira home conversation of this Space. */
    val isHomeChat: Boolean = false,
    /** Parent chat id when viewing a branched child/grandchild thread (enables Chat 3 -> Chat 2 -> Chat 1 back navigation). */
    val parentChatId: String? = null,
    /** Localized or titled parent thread label shown as a subtle breadcrumb when nested. */
    val parentChatTitle: String? = null,
    val activeRouteLabel: String = "Auto · Main",
    /** False when no configured route can answer, so the chat asks the user to set up a provider. */
    val modelConfigured: Boolean = true,
    val messages: List<ChatMessageUi> = emptyList(),
    val streaming: Boolean = false,
    val issue: ChatIssue? = null,
    /** Optional short redacted provider error detail shown under [issue] to aid diagnosis. */
    val issueDetail: String? = null,
    /** Files picked for the next message, already stored encrypted in the active space. */
    val pendingAttachments: List<PendingAttachmentUi> = emptyList(),
    /** True while a picked file is being read and stored. */
    val attachmentBusy: Boolean = false,
    val voice: VoiceComposerUi = VoiceComposerUi(),
    /** Text another app shared into Kira, for the composer to take once so the user can review and send it (#93). */
    val sharedText: String? = null,
    /** Pending EffectBroker approvals in this space surfaced inline above the composer. */
    val pendingApprovals: List<ChatApprovalUi> = emptyList(),
    /** Pending memory confirmations in this space surfaced inline above the composer. */
    val pendingMemoryConfirmations: List<ChatMemoryConfirmUi> = emptyList(),
    /** Optional follow-up message queued while Kira is currently streaming. */
    val queuedFollowUp: String? = null,
    /** True when at least one message in this chat is queued waiting for connectivity. */
    val hasOfflineQueued: Boolean = false,
    /** Draft text persisted for [activeChatId] across chat switches. */
    val savedDraft: String = "",
    /** True when the active chat is ephemeral/incognito (no memory loaded, saved, or backed up). */
    val isIncognito: Boolean = false,
    /** Available custom assistants (`handle` to `displayName`) for `@` mention quick-insertion. */
    val assistantMentions: List<Pair<String, String>> = emptyList(),
    /** When true, show the minimal estimated API cost beneath each assistant reply. */
    val showMessageCost: Boolean = false,
    /** Active on-device or daemon live browser session docked cleanly above the composer. */
    val liveBrowser: LiveBrowserBarUi? = null,
    /** Pending encrypted browser secret requested by Kira (rendered as a masked inline vault card above composer). */
    val pendingBrowserSecret: PendingBrowserSecretUi? = null,
    /** Space-scoped skills (`slug` to `description`) surfaced in the `/` quick-trigger popover. */
    val skillSlashCommands: List<Pair<String, String>> = emptyList(),
    /** Chat IDs currently undergoing AI Smart Rename (shows live indicator on rows). */
    val aiRenamingChatIds: Set<String> = emptySet(),
    /** Active recurring daemon automations/monitors attached to this chat (surfaced as a compact header pill). */
    val activeAutomations: List<ActiveChatAutomationUi> = emptyList(),
)

enum class ChatIssue(val message: StringResource) {
    STORE_UNAVAILABLE(Res.string.chat_issue_store_unavailable),
    STORE_KEY_MISSING(Res.string.chat_issue_store_key_missing),
    STORE_UPDATE_REQUIRED(Res.string.chat_issue_store_update_required),
    STORE_MIGRATION_FAILED(Res.string.chat_issue_store_migration_failed),
    STORE_KEY_UNREADABLE(Res.string.chat_issue_store_key_unreadable),
    STORE_FAILED(Res.string.chat_issue_store_failed),
    PROVIDER_SETTINGS(Res.string.chat_issue_provider_settings),

    /** The provider failed on its side (HTTP 5xx, overloaded); nothing in the user's settings needs changing. */
    PROVIDER_UNAVAILABLE(Res.string.chat_issue_provider_unavailable),
    NETWORK(Res.string.chat_issue_network),
    RATE_LIMIT(Res.string.chat_issue_rate_limit),
    SEND_FAILED(Res.string.chat_issue_send_failed),

    /** Microphone access was refused, so nothing could be recorded. */
    MICROPHONE(Res.string.chat_issue_microphone),
    MICROPHONE_FAILED(Res.string.chat_issue_microphone_failed),
    VOICE_UNAVAILABLE(Res.string.chat_issue_voice_unavailable),

    /** The chat's manual model can't answer; Kira never switches it silently (architecture §7.4). */
    MODEL_UNAVAILABLE(Res.string.chat_issue_model_unavailable),

    /** The chat's model can't read an attached file type, so the user picks one that can. */
    ATTACHMENT_MODEL(Res.string.chat_issue_attachment_model),
    ATTACHMENT_TOO_LARGE(Res.string.chat_issue_attachment_too_large),
    ATTACHMENT_TYPE(Res.string.chat_issue_attachment_type),
    ATTACHMENT_UNREADABLE(Res.string.chat_issue_attachment_unreadable),
    CAMERA_PERMISSION_DENIED(Res.string.chat_issue_camera_permission),
    CAMERA_UNAVAILABLE(Res.string.chat_issue_camera_unavailable),
    SPACE_CREATE_FAILED(Res.string.space_create_failed),
    DAEMON_OFFLINE_WAIT(Res.string.chat_issue_daemon_offline_wait),
}

private data class PromptShortcut(
    val label: String,
    val prompt: String,
    val icon: KiraIconKind,
)

/**
 * Balanced, conversation-first Chat experience (T-R1-UI-04, T-R1-UI-05):
 * - Vertically balanced empty state that adapts cleanly to first launch vs. populated history.
 * - Full Markdown, code blocks, citations, attachments, and streaming support in active threads.
 * - Sleek single-row pill composer anchored cleanly above the floating navigation bar.
 */
/**
 * Whether the chat list jumps to the newest message after [addedCount] messages arrived. The list is laid out in
 * reverse and keeps its position by key, so each message added below the bottom item raises the visible index by
 * one: a list that was at the bottom now shows index [addedCount]. Live Android run 46910700613: the user's message
 * and the reply's placeholder arrived together, the index became 2, and a rule of "index 1 or less" left the whole
 * new turn below the screen. A turn the user just sent is always brought into view.
 */
internal fun followsNewest(firstVisibleIndex: Int, addedCount: Int, addedFromUser: Boolean): Boolean =
    addedFromUser || firstVisibleIndex <= maxOf(addedCount, 1)

@Composable
fun ChatScreen(
    state: ChatScreenState,
    onSelectSpace: (String) -> Unit,
    onSelectChat: (String) -> Unit,
    onNewChat: () -> Unit,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onOpenVoice: () -> Unit = {},
    /** Opens the restore sheet when the store's key is lost (#128); null hides the action. */
    onRecoverStore: (() -> Unit)? = null,
    onOpenSettings: () -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onAttach: (() -> Unit)? = null,
    onAttachCamera: (() -> Unit)? = null,
    onAttachPhotos: (() -> Unit)? = null,
    onOpenAppSettings: (() -> Unit)? = null,
    onRemoveAttachment: (String) -> Unit = {},
    onOpenThread: (String) -> Unit = {},
    onKeepThreadInMain: (String) -> Unit = {},
    onBackToHome: (() -> Unit)? = null,
    /** Creates a space from its name and whether it is kept separate; null hides space creation. */
    onCreateSpace: ((name: String, isolated: Boolean) -> Unit)? = null,
    voiceActions: VoiceMessageActions = VoiceMessageActions.None,
    showRecentChats: Boolean = true,
    modelPicker: ModelPickerUi = ModelPickerUi(),
    modelActions: ModelPickerActions = ModelPickerActions.None,
    organize: ChatOrganizeUi = ChatOrganizeUi(),
    chatActions: ChatActions = ChatActions.None,
    /** The host's save dialog for chat exports; null keeps export to the clipboard only. */
    fileSaver: FileSaver? = null,
    focusMessageId: String? = null,
    onEditMessage: (String, String) -> Unit = { _, _ -> },
    onRegenerate: (String) -> Unit = {},
    onSelectVersion: (String) -> Unit = {},
    onExcludeMessageFromContext: ((messageId: String, excluded: Boolean, includePairedReply: Boolean) -> Unit)? = null,
    onDeleteMessageFromChat: ((messageId: String, includePairedReply: Boolean) -> Unit)? = null,
    /** Called once the composer has taken [ChatScreenState.sharedText]. */
    onSharedTextUsed: () -> Unit = {},
    onDraftChanged: (String) -> Unit = {},
    onFlushDraft: () -> Unit = {},
    onCancelQueuedFollowUp: () -> Unit = {},
    onApproveEffect: (String) -> Unit = {},
    onApproveEffectAlways: (String) -> Unit = {},
    onDenyEffect: (String) -> Unit = {},
    onConfirmMemory: (String) -> Unit = {},
    onForgetMemory: (String) -> Unit = {},
    onSlashNavigate: (String) -> Unit = {},
    resolveCitation: ((String) -> String?)? = null,
    onBrowserTakeControl: () -> Unit = {},
    onBrowserReturnControl: () -> Unit = {},
    onBrowserClose: () -> Unit = {},
    onBrowserSyncToWorkspace: (() -> Unit)? = null,
    onSubmitBrowserSecret: (secretKey: String, value: String, domain: String, ref: String?, snapshotId: String?) -> Unit = { _, _, _, _, _ -> },
    onDismissBrowserSecret: () -> Unit = {},
    onContinueMessage: (String) -> Unit = {},
    onContinueUntilFinished: (String) -> Unit = {},
    onOpenAutomations: (() -> Unit)? = null,
    onStopChatAutomation: ((daemonId: String, routineId: String) -> Unit)? = null,
    onSaveMessageAsScript: ((ChatMessageUi) -> Unit)? = null,
    onRichUiAction: ((actionType: String, payload: String, label: String) -> Unit)? = null,
    onExportBugReportSlice: ((String) -> Unit)? = null,
    debugReportsEnabled: Boolean = false,
    onOpenScheduleHistory: ((daemonId: String, scheduleId: String, title: String, daemonLabel: String) -> Unit)? = null,
    /** Loads encrypted attachment bytes on demand for visual image thumbnails and fullscreen preview. */
    loadAttachmentBytes: (suspend (sha256: String) -> ByteArray?)? = null,
    modifier: Modifier = Modifier,
    onApproveEffectSession: (String) -> Unit = {},
    onEnableWorkspaceFullAutonomy: (String) -> Unit = {},
) {
    var showChatActions by remember { mutableStateOf(false) }
    var showSpaces by remember { mutableStateOf(false) }
    var showNewSpace by remember { mutableStateOf(false) }
    var viewerImage by remember { mutableStateOf<Pair<MessageAttachmentUi, ByteArray>?>(null) }
    var activeArtifact by remember { mutableStateOf<Pair<String, String>?>(null) }
    var activeCitation by remember { mutableStateOf<String?>(null) }
    var activeCostBreakdownMsgId by remember { mutableStateOf<String?>(null) }
    val spaceMenu = state.spaceNames.size > 1 || onCreateSpace != null
    var editing by remember(state.activeChatId) { mutableStateOf<ChatMessageUi?>(null) }
    var deleting by remember(state.activeChatId) { mutableStateOf<ChatMessageUi?>(null) }
    val strings = LocalKiraStrings.current
    val colors = Kira.colors
    val coroutineScope = rememberCoroutineScope()
    var draft by rememberSaveable(state.activeChatId, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(state.savedDraft, TextRange(state.savedDraft.length)))
    }
    var draftHydrated by remember(state.activeChatId) { mutableStateOf(state.savedDraft.isNotEmpty()) }
    LaunchedEffect(state.activeChatId, state.savedDraft) {
        if (!draftHydrated && draft.text.isEmpty() && state.savedDraft.isNotEmpty()) {
            draft = TextFieldValue(state.savedDraft, TextRange(state.savedDraft.length))
            draftHydrated = true
        } else if (draft.text.isNotEmpty()) {
            draftHydrated = true
        }
    }
    DisposableEffect(state.activeChatId) {
        onDispose {
            onFlushDraft()
        }
    }
    // Shared text goes into the composer after anything already typed; nothing is sent until the user sends it.
    LaunchedEffect(state.sharedText) {
        val shared = state.sharedText ?: return@LaunchedEffect
        val text = if (draft.text.isBlank()) shared else draft.text.trimEnd() + "\n" + shared
        draft = TextFieldValue(text, TextRange(text.length))
        onDraftChanged(text)
        onSharedTextUsed()
    }
    val composerFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val keyboardVisible by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    val dismissKeyboard: () -> Unit = {
        focusManager.clearFocus()
        keyboard?.hide()
    }
    val scrollDismissConnection = remember(keyboardVisible) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (keyboardVisible && source == NestedScrollSource.UserInput && available.y > 12f) {
                    dismissKeyboard()
                }
                return Offset.Zero
            }
        }
    }

    val noModelConfigured = !state.modelConfigured

    val shortcuts = listOf(
        PromptShortcut(stringResource(Res.string.shortcut_summarize), stringResource(Res.string.shortcut_summarize_prompt), KiraIconKind.SPARKLES),
        PromptShortcut(stringResource(Res.string.shortcut_translate), stringResource(Res.string.shortcut_translate_prompt), KiraIconKind.TRANSLATE),
        PromptShortcut(stringResource(Res.string.shortcut_agents), stringResource(Res.string.shortcut_agents_prompt), KiraIconKind.TERMINAL),
        PromptShortcut(stringResource(Res.string.shortcut_today), stringResource(Res.string.shortcut_today_prompt), KiraIconKind.CLOCK),
    )

    BoxWithConstraints(
        modifier = modifier.fillMaxSize().testTag("chat.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        // With the keyboard or large text, let setup and error notices scroll
        // with the conversation. They must never consume the composer's last available row.
        val viewportMaxWidth = maxWidth
        val viewportMaxHeight = maxHeight
        val scrollControls = viewportMaxHeight < 320.dp || LocalDensity.current.fontScale >= 1.45f
        val attachmentTrayLimit = viewportMaxHeight * 0.30f
        val popoverMaxHeight = (viewportMaxHeight * 0.45f).coerceIn(140.dp, 312.dp)
        val overlayInsets = LocalKiraOverlayInsets.current
        val chromeHidden = LocalKiraChromeHidden.current
        val statusBarTop = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
        val topInset = maxOf(overlayInsets.calculateTopPadding(), statusBarTop)
        val imeBottom = with(density) { WindowInsets.ime.getBottom(density).toDp() }
        val navBottom = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
        val composerBottomPadding = if (imeBottom > 0.dp) {
            imeBottom + 4.dp
        } else {
            val tabBottom = overlayInsets.calculateBottomPadding()
            if (tabBottom > navBottom) tabBottom + 6.dp else (navBottom - 12.dp).coerceAtLeast(8.dp)
        }
        val keepControlsVisible = LocalChatHeaderActions.current != null || noModelConfigured || state.issue != null || state.isIncognito || state.messages.isEmpty()
        val collapseControls = chromeHidden && !keepControlsVisible && !scrollControls
        val controlsVisibility by animateFloatAsState(
            targetValue = if (collapseControls) 0f else 1f,
            animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
            label = "chat-controls-collapse",
        )
        Box(
            modifier = Modifier
                .widthIn(max = 780.dp)
                .fillMaxSize()
                .padding(horizontal = 12.dp),
        ) {
            var topControlsHeightPx by remember { mutableStateOf(0) }
            val topControlsHeight = with(density) { topControlsHeightPx.toDp() }
            var bottomDockHeightPx by remember { mutableStateOf(0) }
            val bottomDockHeight = with(density) { bottomDockHeightPx.toDp() }
            val controls: @Composable () -> Unit = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Honest warning banner when no model is configured (never a green pill)
                    if (noModelConfigured) {
                        Spacer(Modifier.height(8.dp))
                        KiraActionBanner(
                            text = stringResource(Res.string.chat_connect_model),
                            actionLabel = stringResource(Res.string.chat_set_up),
                            tone = KiraPillTone.WARNING,
                            onClick = onOpenSettings,
                            modifier = Modifier.testTag("chat.setup"),
                        )
                    }
                    if (state.isIncognito) {
                        Spacer(Modifier.height(4.dp))
                        KiraStatusPill(
                            text = stringResource(Res.string.chat_private_banner),
                            tone = KiraPillTone.WARNING,
                            showDot = true,
                            modifier = Modifier.testTag("chat.incognito.badge"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!state.isHomeChat && state.activeChatId != null && onBackToHome != null) {
                            val backDesc = state.parentChatTitle?.takeIf { it.isNotBlank() }?.let {
                                stringResource(Res.string.chat_parent_back_fmt, it)
                            } ?: stringResource(Res.string.chat_back_to_home)
                            KiraCircleIconButton(
                                icon = KiraIconKind.BACK,
                                contentDescriptionText = backDesc,
                                onClick = onBackToHome,
                                sizeDp = 30,
                                compact = true,
                                modifier = Modifier.testTag("chat.back-to-home"),
                            )
                        }
                        val shellActions = LocalChatHeaderActions.current
                        Column(Modifier.weight(1f)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                if (!state.isHomeChat && organize.title.isNotBlank() && state.activeChatId != null && chatActions !== ChatActions.None) {
                                    val titleDisplay = localizedChatTitle(organize.title, isHome = false)
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 34.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .kiraClickable(
                                                shape = RoundedCornerShape(8.dp),
                                                role = Role.Button,
                                                contentDescriptionText = titleDisplay,
                                                onClick = { showChatActions = true },
                                            )
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                            .testTag("chat.active-title"),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        val titleStyle = Kira.typography.body.copy(
                                            fontSize = 15.sp, lineHeight = 21.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            textDirection = TextDirection.Content,
                                        )
                                        if (shellActions != null) {
                                            // Measure with the actual face and space remaining after the actions.
                                            // Give the title the pencil's space before reducing its size.
                                            BoxWithConstraints(Modifier.weight(1f)) {
                                                val measurer = rememberTextMeasurer()
                                                val fitted = (15 downTo 13).firstOrNull { size ->
                                                    measurer.measure(
                                                        titleDisplay, style = titleStyle.copy(fontSize = size.sp), softWrap = false,
                                                    ).size.width <= constraints.maxWidth
                                                } ?: 13
                                                Text(
                                                    titleDisplay, style = titleStyle.copy(fontSize = fitted.sp),
                                                    color = colors.onSurface,
                                                    maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.fillMaxWidth().testTag("kira.placeholder"),
                                                )
                                            }
                                        } else {
                                            Text(
                                                titleDisplay, style = titleStyle, color = colors.onSurface,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false).clearAndSetSemantics {},
                                            )
                                            KiraVectorIcon(
                                                kind = KiraIconKind.EDIT,
                                                tint = colors.onSurfaceVariant.copy(alpha = 0.65f),
                                                size = 11.dp,
                                            )
                                        }
                                    }
                                }
                                shellActions?.invoke()
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                FlowRow(
                                    modifier = Modifier.weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalArrangement = Arrangement.spacedBy(0.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ModelChip(picker = modelPicker, onClick = modelActions::open)
                                    Box {
                                        val spaceLabel = localizedSpaceName(state.activeSpace)
                                        val openSpaces = { showSpaces = true }
                                        val spacePillShape = RoundedCornerShape(999.dp)
                                        val spaceAction = if (spaceMenu) {
                                            Modifier.kiraActionSemantics(spaceLabel, Role.Button, onClick = openSpaces)
                                                .kiraClickable(shape = spacePillShape, role = Role.Button, onClick = openSpaces)
                                        } else {
                                            Modifier.clearAndSetSemantics { contentDescription = spaceLabel }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .testTag("chat.space")
                                                .clip(spacePillShape)
                                                .then(spaceAction)
                                                .heightIn(min = 26.dp)
                                                .padding(horizontal = 5.dp, vertical = 2.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                spaceLabel,
                                                modifier = Modifier.testTag("chat.space.label").clearAndSetSemantics {},
                                                style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium, textDirection = TextDirection.Content),
                                                color = colors.onSurfaceVariant,
                                                maxLines = 3,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (spaceMenu) {
                                            val newSpaceLabel = stringResource(Res.string.space_new)
                                            KiraMenu(
                                                expanded = showSpaces,
                                                onDismiss = { showSpaces = false },
                                                items = state.spaceNames.map { space ->
                                                    KiraMenuItem(localizedSpaceName(space), onClick = { onSelectSpace(space) })
                                                } + listOfNotNull(
                                                    onCreateSpace?.let { KiraMenuItem(newSpaceLabel, icon = KiraIconKind.PLUS, onClick = { showNewSpace = true }) },
                                                ),
                                            )
                                        }
                                    }
                                }
                                if (keyboardVisible) {
                                    KiraCircleIconButton(
                                        icon = KiraIconKind.CHEVRON_DOWN,
                                        contentDescriptionText = stringResource(Res.string.hide_keyboard),
                                        onClick = dismissKeyboard,
                                        sizeDp = 30,
                                        compact = true,
                                        modifier = Modifier.testTag("chat.composer.dismiss-keyboard"),
                                    )
                                }
                                if (state.activeChatId != null && chatActions !== ChatActions.None) {
                                    KiraCircleIconButton(
                                        icon = KiraIconKind.DOCUMENT,
                                        contentDescriptionText = stringResource(Res.string.chat_actions),
                                        onClick = { showChatActions = true },
                                        sizeDp = 30,
                                        compact = true,
                                        modifier = Modifier.testTag("chat.actions"),
                                    )
                                }
                                if (state.messages.isNotEmpty()) {
                                    KiraCircleIconButton(
                                        icon = KiraIconKind.PLUS,
                                        contentDescriptionText = strings.newChat,
                                        onClick = onNewChat,
                                        sizeDp = 30,
                                        compact = true,
                                        modifier = Modifier.testTag("chat.new"),
                                    )
                                }
                            }
                        }
                    }

                    if (state.activeAutomations.isNotEmpty()) {
                        val primaryAuto = state.activeAutomations.first()
                        val extraCount = (state.activeAutomations.size - 1).coerceAtLeast(0)
                        val autoTitle = if (extraCount > 0) "${primaryAuto.name} (+$extraCount)" else primaryAuto.name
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
                                        primaryAuto.intervalLabel,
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
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(colors.danger.copy(alpha = 0.075f))
                                        .kiraClickable(
                                            shape = RoundedCornerShape(999.dp),
                                            role = Role.Button,
                                            onClick = { onStopChatAutomation(primaryAuto.daemonId, primaryAuto.routineId) },
                                        )
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                        .testTag("chat.active-automation-pill.stop"),
                                )
                            }
                        }
                    }

                    state.issue?.let { issue ->
                        Spacer(Modifier.height(4.dp))
                        val action = when (issue) {
                            ChatIssue.STORE_UPDATE_REQUIRED -> null
                            ChatIssue.STORE_KEY_MISSING -> onRecoverStore?.let { stringResource(Res.string.store_recovery_action) to it } ?: (strings.retry to onRetry)
                            ChatIssue.PROVIDER_SETTINGS -> strings.settingsTitle to onOpenSettings
                            ChatIssue.MODEL_UNAVAILABLE, ChatIssue.ATTACHMENT_MODEL ->
                                stringResource(Res.string.chat_choose_model) to modelActions::open
                            ChatIssue.CAMERA_PERMISSION_DENIED ->
                                onOpenAppSettings?.let { stringResource(Res.string.chat_open_settings) to it }
                            ChatIssue.DAEMON_OFFLINE_WAIT ->
                                stringResource(Res.string.chat_issue_run_on_phone) to onRetry
                            ChatIssue.ATTACHMENT_TOO_LARGE, ChatIssue.ATTACHMENT_TYPE, ChatIssue.ATTACHMENT_UNREADABLE,
                            ChatIssue.CAMERA_UNAVAILABLE,
                            ChatIssue.SPACE_CREATE_FAILED, ChatIssue.MICROPHONE, ChatIssue.MICROPHONE_FAILED, ChatIssue.VOICE_UNAVAILABLE -> null
                            else -> strings.retry to onRetry
                        }
                        KiraErrorBanner(
                            message = stringResource(issue.message),
                            detail = state.issueDetail,
                            retryLabel = action?.first,
                            onRetry = action?.second,
                            modifier = Modifier.testTag("chat.error"),
                            retryTestTag = "chat.error.retry",
                        )
                    }
                }
            }
            val effectiveTopClearance = if (scrollControls) topInset + 8.dp else maxOf(topControlsHeight, topInset) +
                if (state.activeAutomations.isEmpty()) 6.dp else 16.dp
            if (state.messages.isEmpty()) {
                val maxVisibleRecents = if (viewportMaxWidth < 600.dp || viewportMaxHeight < 760.dp) 3 else 5
                val visibleRecents = if (showRecentChats && !state.isIncognito) {
                    state.chats.filter { it.hasMessages || it.pinned || effectiveThreadStatus(it) == "running" }.take(maxVisibleRecents)
                } else {
                    emptyList()
                }
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures { dismissKeyboard() }
                        }
                        .testTag("chat.empty"),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    val viewportHeight = (maxHeight - bottomDockHeight).coerceAtLeast(160.dp)
                    Column(
                        modifier = Modifier
                            .widthIn(max = 520.dp)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .heightIn(min = viewportHeight)
                            .padding(top = effectiveTopClearance + 8.dp, bottom = bottomDockHeight + 56.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
                    ) {
                        if (scrollControls) controls()
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            KiraLogoMark(
                                size = (viewportHeight * .13f).coerceIn(44.dp, 76.dp),
                                modifier = Modifier.testTag("chat.welcome.logo"),
                            )
                            Text(
                                text = stringResource(Res.string.what_can_i_help_with),
                                style = Kira.typography.display.copy(fontSize = 28.sp, lineHeight = 35.sp, fontWeight = FontWeight.SemiBold),
                                color = colors.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = stringResource(Res.string.ask_anything_summarize_notes_or_check),
                                style = Kira.typography.caption,
                                color = colors.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.widthIn(max = 320.dp),
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp).padding(top = 6.dp),
                            ) {
                                shortcuts.forEachIndexed { idx, item ->
                                    KiraChip(
                                        label = item.label,
                                        selected = draft.text == item.prompt,
                                        onClick = {
                                            draft = TextFieldValue(item.prompt, TextRange(item.prompt.length))
                                            composerFocus.requestFocus()
                                            keyboard?.show()
                                        },
                                        icon = item.icon,
                                        modifier = Modifier.testTag("chat.shortcut.$idx"),
                                    )
                                }
                            }
                        }

                        if (visibleRecents.isNotEmpty()) {
                            Column(
                                modifier = Modifier.fillMaxWidth()
                                    .background(KiraLayers.card, RoundedCornerShape(20.dp))
                                    .border(0.5.dp, KiraLayers.line, RoundedCornerShape(20.dp))
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = stringResource(Res.string.recent),
                                        style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.onSurfaceVariant,
                                    )
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .kiraClickable(shape = RoundedCornerShape(6.dp), onClick = onOpenSearch)
                                            .padding(horizontal = 6.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = stringResource(Res.string.search_all),
                                            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                            color = colors.primary,
                                        )
                                    }
                                }
                                KiraDivider()
                                visibleRecents.forEachIndexed { idx, chat ->
                                    val displayTitle = localizedChatTitle(chat.title, isHome = chat.isHome)
                                    val displaySub = chat.summaryReceipt?.takeIf { it.isNotBlank() }
                                        ?: chat.preview.ifBlank { localizedSpaceName(chat.spaceName) }
                                    KiraListRow(
                                        title = displayTitle,
                                        subtitle = richChatPreview(displaySub).ifBlank { localizedSpaceName(chat.spaceName) },
                                        runningContext = if (effectiveThreadStatus(chat) == "running") chat.activeRunLabel.orEmpty() else null,
                                        leadingIcon = KiraIconKind.CHAT,
                                        showChevron = true,
                                        onClick = { onSelectChat(chat.id) },
                                        modifier = Modifier.testTag("chat.recent.${chat.id}"),
                                        titleMaxLines = 1,
                                        subtitleMaxLines = 1,
                                    )
                                    if (idx < visibleRecents.lastIndex) {
                                        KiraDivider()
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                val listState = rememberLazyListState()
                val messageCache = remember(state.activeChatId, state.isIncognito) { AssistantMessageCache() }
                // A search hit opens its chat at the matching message once both its messages and the floating top/bottom
                // overlay heights have been measured (so contentPadding growth on reverseLayout doesn't push it offscreen).
                var focused by remember(focusMessageId) { mutableStateOf(false) }
                var seenIds by remember(state.activeChatId) { mutableStateOf(emptySet<String>()) }
                val overlaysMeasured = (scrollControls || topControlsHeightPx > 0) && bottomDockHeightPx > 0
                LaunchedEffect(state.activeChatId, state.messages.size, state.messages.lastOrNull()?.id, focusMessageId, overlaysMeasured) {
                    val added = state.messages.filter { it.id !in seenIds }
                    seenIds = state.messages.mapTo(HashSet()) { it.id }
                    if (focusMessageId != null && !focused) {
                        val index = state.messages.asReversed().indexOfFirst { it.id == focusMessageId }
                        if (index >= 0 && overlaysMeasured) {
                            listState.scrollToItem(index + if (scrollControls) 1 else 0)
                            focused = true
                        }
                    } else if (followsNewest((listState.firstVisibleItemIndex - if (scrollControls) 1 else 0).coerceAtLeast(0), added.size, added.any { it.isUser })) {
                        listState.scrollToItem(0)
                    }
                }
                val latestPrompt = state.messages.lastOrNull { it.isUser }?.id
                val latestReply = state.messages.lastOrNull { !it.isUser }?.id
                var expandedActions by remember(state.activeChatId, latestPrompt, latestReply) { mutableStateOf<String?>(null) }
                val showJumpToBottom by remember(listState, scrollControls) {
                    derivedStateOf { listState.firstVisibleItemIndex > if (scrollControls) 2 else 1 }
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(scrollDismissConnection)
                        .pointerInput(Unit) {
                            detectTapGestures { dismissKeyboard() }
                        },
                ) {
                    val reversedMessages = remember(state.messages) { state.messages.asReversed() }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("chat.messages"),
                        reverseLayout = true,
                        contentPadding = PaddingValues(top = effectiveTopClearance, bottom = bottomDockHeight + 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (scrollControls) item(key = "chat-context-controls") {
                            Column(Modifier.padding(bottom = if (state.activeAutomations.isEmpty()) 0.dp else 8.dp)) { controls() }
                        }
                        itemsIndexed(reversedMessages, key = { _, m -> m.id }) { revIdx, msg ->
                            // Keep the worklog visible after the lazy item is measured at its new height.
                            // Reverse layout measures from the bottom of the unobscured message area.
                            var anchorAfterResize by remember(msg.id) { mutableStateOf(false) }
                            val isVeryFirstMessage = revIdx == reversedMessages.lastIndex
                            val isNewTurnStart = msg.isUser && !isVeryFirstMessage
                            val isPrimaryActions = if (expandedActions == null) {
                                msg.id == latestPrompt || msg.id == latestReply
                            } else {
                                expandedActions == msg.id
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onSizeChanged { size ->
                                        if (anchorAfterResize) {
                                            anchorAfterResize = false
                                            val layout = listState.layoutInfo
                                            val available = layout.viewportEndOffset - layout.afterContentPadding
                                            val index = revIdx + if (scrollControls) 1 else 0
                                            listState.requestScrollToItem(index, size.height - available)
                                        }
                                    }
                                    .padding(top = if (isNewTurnStart) 14.dp else 0.dp),
                            ) {
                                MessageActionHost(
                                    message = msg,
                                    showActions = msg.stateLabel != "streaming",
                                    expanded = expandedActions == msg.id,
                                    onExpandedChange = { open -> expandedActions = if (open) msg.id else null },
                                    enabled = !state.streaming,
                                    onAction = remember(msg, onRegenerate) {
                                        { if (msg.isUser) editing = msg else onRegenerate(msg.id) }
                                    },
                                    onSelectVersion = onSelectVersion,
                                    readingAloud = state.voice.readingMessageId == msg.id,
                                    onReadAloud = if (voiceActions === VoiceMessageActions.None) {
                                        null
                                    } else {
                                        remember(msg.id, msg.text, voiceActions) { { voiceActions.toggleReadAloud(msg.id, msg.text) } }
                                    },
                                    onDelete = if (onExcludeMessageFromContext != null || onDeleteMessageFromChat != null) {
                                        { deleting = msg }
                                    } else {
                                        null
                                    },
                                    primaryActionTags = isPrimaryActions,
                                ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    KiraMessageBubble(
                                        roleLabel = stringResource(if (msg.isUser) Res.string.chat_role_you else Res.string.chat_role_kira),
                                        text = msg.text,
                                        isUser = msg.isUser,
                                        stateLabel = msg.stateLabel?.let { stateText(it) },
                                        citations = msg.citations,
                                        attachments = msg.attachments,
                                        timestampLabel = msg.timestampLabel?.let { localizeTimestampLabel(it) },
                                        attachmentsContent = if (msg.mediaAttachments.isNotEmpty()) {
                                            {
                                                MessageAttachmentsGallery(
                                                    attachments = msg.mediaAttachments,
                                                    isUser = msg.isUser,
                                                    loadBytes = loadAttachmentBytes,
                                                    onOpenImage = { att, bytes -> viewerImage = att to bytes },
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                        modifier = Modifier.testTag("chat.msg.${msg.id}"),
                                        streaming = msg.stateLabel == "streaming" || msg.stateLabel?.startsWith("running_on_workspace") == true,
                                        messageId = msg.id,
                                        messageCache = messageCache,
                                        reasoningSummary = msg.reasoningSummary,
                                        onReasoningExpand = { anchorAfterResize = true },
                                        onReasoningCollapse = {
                                            // In reverse layout offsets start at the bottom. A clipped top
                                            // extends beyond viewportEndOffset, including the sticky header.
                                            val layout = listState.layoutInfo
                                            val item = layout.visibleItemsInfo.firstOrNull { it.key == msg.id }
                                            if (item != null && item.offset + item.size > layout.viewportEndOffset - layout.afterContentPadding) {
                                                anchorAfterResize = true
                                                listState.requestScrollToItem(item.index)
                                            }
                                        },
                                        toolCalls = msg.toolCalls,
                                        onCitationClick = { activeCitation = it },
                                        onPreviewArtifact = { lang, content -> activeArtifact = lang to content },
                                        onRichUiAction = onRichUiAction,
                                        onExportBugReportSlice = onExportBugReportSlice,
                                        debugReportsEnabled = debugReportsEnabled,
                                        onOpenScheduleHistory = onOpenScheduleHistory,
                                    )
                                    if (msg.excludedFromContext) {
                                        Row(
                                            modifier = Modifier
                                                .align(if (msg.isUser) Alignment.End else Alignment.Start)
                                                .padding(top = 4.dp)
                                                .testTag("chat.msg.${msg.id}.excluded"),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            KiraStatusPill(
                                                text = stringResource(Res.string.chat_message_excluded_badge),
                                                tone = KiraPillTone.NEUTRAL,
                                            )
                                            if (onExcludeMessageFromContext != null && !state.streaming) {
                                                Text(
                                                    text = stringResource(Res.string.chat_delete_reinclude_context),
                                                    style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                                    color = colors.primary,
                                                    modifier = Modifier
                                                        .kiraClickable(shape = RoundedCornerShape(6.dp)) {
                                                            onExcludeMessageFromContext(msg.id, false, msg.hasPairedReply)
                                                        }
                                                        .padding(horizontal = 4.dp, vertical = 2.dp)
                                                        .testTag("chat.msg.${msg.id}.reinclude"),
                                                )
                                            }
                                        }
                                    }
                                    msg.spawnedThread?.let { card ->
                                        SpawnedThreadCard(
                                            card = card,
                                            onOpen = { onOpenThread(card.threadId) },
                                            onKeepInMain = { onKeepThreadInMain(card.threadId) },
                                            modifier = Modifier.padding(top = 6.dp),
                                        )
                                    }
                                    if (msg.canContinue && !msg.isUser && !state.streaming) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = 8.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            FlowRow(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                                itemVerticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                KiraButton(
                                                    text = stringResource(Res.string.chat_continue_action),
                                                    icon = KiraIconKind.PLAY,
                                                    onClick = { onContinueMessage(msg.id) },
                                                    modifier = Modifier.testTag("chat.msg.${msg.id}.continue"),
                                                )
                                                KiraButton(
                                                    text = stringResource(Res.string.chat_continue_until_finished),
                                                    style = KiraButtonStyle.Secondary,
                                                    icon = KiraIconKind.SPARKLES,
                                                    onClick = { onContinueUntilFinished(msg.id) },
                                                    modifier = Modifier.testTag("chat.msg.${msg.id}.continue-marathon"),
                                                )
                                            }
                                            Text(
                                                text = stringResource(Res.string.chat_continue_hint),
                                                style = Kira.typography.caption,
                                                color = colors.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    msg.voiceDurationMillis?.let { duration ->
                                        VoiceMessageChip(
                                            messageId = msg.id,
                                            durationMillis = duration,
                                            playing = state.voice.playingMessageId == msg.id,
                                            actions = voiceActions,
                                            modifier = Modifier.align(if (msg.isUser) Alignment.End else Alignment.Start).padding(top = 4.dp),
                                        )
                                    }
                                    val canSaveScript = !msg.isUser &&
                                        msg.stateLabel == null &&
                                        onSaveMessageAsScript != null &&
                                        ("```python" in msg.text || "```bash" in msg.text || "```sh" in msg.text || "```js" in msg.text || "```node" in msg.text || msg.text.startsWith("[[kira-schedule|"))
                                    if (canSaveScript) {
                                        Row(
                                            modifier = Modifier.padding(top = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            KiraChip(
                                                label = stringResource(Res.string.chat_save_as_script),
                                                selected = false,
                                                onClick = { onSaveMessageAsScript(msg) },
                                                modifier = Modifier.testTag("chat.msg.${msg.id}.save-script"),
                                            )
                                        }
                                    }
                                    val hasRouteMeta = !msg.isUser && (msg.routeLabel != null || msg.routeRemoved)
                                    val costMicros = msg.costMicros?.takeIf { state.showMessageCost && !msg.isUser && (it > 0L || msg.costBreakdown.isNotEmpty()) }
                                    if (hasRouteMeta || costMicros != null) {
                                        FlowRow(
                                            modifier = Modifier.padding(top = 4.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            if (hasRouteMeta) {
                                                val displayRoute = msg.routeLabel?.takeIf { it.isNotBlank() }
                                                    ?: stringResource(Res.string.chat_answered_by_removed)
                                                val a11yRoute = msg.routeLabel?.let { stringResource(Res.string.chat_answered_by, it) }
                                                    ?: stringResource(Res.string.chat_answered_by_removed)
                                                Text(
                                                    text = displayRoute,
                                                    style = Kira.typography.caption.copy(fontSize = 11.5.sp),
                                                    color = colors.onSurfaceVariant.copy(alpha = 0.74f),
                                                    modifier = Modifier
                                                        .testTag("chat.reply.route")
                                                        .semantics { contentDescription = a11yRoute },
                                                )
                                            }
                                            if (costMicros != null) {
                                                val prefix = if (hasRouteMeta) "· " else ""
                                                val breakdownLabel = stringResource(Res.string.chat_cost_breakdown_action)
                                                val pillShape = RoundedCornerShape(8.dp)
                                                Row(
                                                    modifier = Modifier
                                                        .clip(pillShape)
                                                        .kiraClickable(
                                                            shape = pillShape,
                                                            role = Role.Button,
                                                            onClick = { activeCostBreakdownMsgId = msg.id },
                                                        )
                                                        .padding(horizontal = 4.dp, vertical = 1.dp)
                                                        .testTag("chat.msg.${msg.id}.cost"),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                ) {
                                                    Text(
                                                        text = prefix + formatMessageCost(costMicros),
                                                        style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                                        color = colors.onSurfaceVariant.copy(alpha = 0.9f),
                                                    )
                                                    Text(
                                                        text = "ⓘ",
                                                        style = Kira.typography.caption,
                                                        color = colors.accent.copy(alpha = 0.85f),
                                                        modifier = Modifier
                                                            .testTag("chat.msg.${msg.id}.cost.info")
                                                            .clearAndSetSemantics { contentDescription = breakdownLabel },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            }
                        }
                    }
                    if (showJumpToBottom) {
                        KiraCircleIconButton(
                            icon = KiraIconKind.ARROW_DOWN,
                            contentDescriptionText = stringResource(Res.string.chat_jump_to_latest),
                            onClick = { coroutineScope.launch { listState.animateScrollToItem(0) } },
                            filledPrimary = true,
                            sizeDp = 36,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 4.dp, bottom = bottomDockHeight + 12.dp)
                                .testTag("chat.jump-bottom"),
                        )
                    }
                }
            }

            if (!scrollControls) {
                val topHeaderBackdrop = KiraLayers.canvas
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .onSizeChanged { topControlsHeightPx = it.height }
                        .graphicsLayer {
                            alpha = controlsVisibility
                            translationY = -(1f - controlsVisibility) * (size.height * 0.65f)
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(topHeaderBackdrop)
                            .padding(top = topInset, bottom = 3.dp),
                    ) {
                        controls()
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(10.dp)
                            .background(
                                Brush.verticalGradient(
                                    0.0f to topHeaderBackdrop,
                                    1.0f to Color.Transparent,
                                ),
                            ),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .onSizeChanged { bottomDockHeightPx = it.height }
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.14f to KiraLayers.canvas.copy(alpha = 0.96f),
                            0.28f to KiraLayers.canvas,
                            1.0f to KiraLayers.canvas,
                        ),
                    )
                    .padding(top = 10.dp, bottom = composerBottomPadding),
            ) {
            if (state.hasOfflineQueued) {
                KiraActionBanner(
                    text = stringResource(Res.string.chat_offline_queued_banner),
                    actionLabel = strings.retry,
                    tone = KiraPillTone.WARNING,
                    onClick = onRetry,
                    modifier = Modifier.padding(top = 4.dp).testTag("chat.offline.banner"),
                )
            }

            // Inline Human-in-the-Loop approval card directly above the composer (t3code pattern).
            if (viewportMaxHeight >= 320.dp) {
                state.pendingApprovals.takeUnless { state.isIncognito && state.messages.isEmpty() }?.firstOrNull()?.let { pending ->
                    Box(modifier = Modifier.heightIn(max = viewportMaxHeight * 0.34f).verticalScroll(rememberScrollState())) {
                        KiraApprovalCard(
                            effectId = pending.effectId,
                            kind = pending.kind,
                            target = pending.target,
                            ceoJson = pending.ceoJson,
                            tainted = pending.tainted,
                            expired = pending.expired,
                            onApprove = { onApproveEffect(pending.effectId) },
                            onDeny = { onDenyEffect(pending.effectId) },
                            isSubmitting = pending.isSubmitting,
                            submittingLabel = pending.submittingLabel,
                            errorMessage = pending.errorMessage,
                            workspaceLabel = pending.workspaceLabel,
                            onApproveSession = if (pending.supportsSessionAllow) ({ onApproveEffectSession(pending.effectId) }) else null,
                            onEnableFullAutonomy = if (pending.supportsWorkspaceFullAutonomy) ({ onEnableWorkspaceFullAutonomy(pending.effectId) }) else null,
                            onApproveAlways = if (pending.tainted) null else ({ onApproveEffectAlways(pending.effectId) }),
                            modifier = Modifier.padding(top = 6.dp).testTag("chat.inline.approval"),
                        )
                    }
                } ?: state.pendingMemoryConfirmations.takeUnless { state.isIncognito || keyboardVisible }?.firstOrNull()?.let { mem ->
                    KiraCard(
                        modifier = Modifier.padding(top = 6.dp).testTag("chat.inline.memory"),
                        containerColor = colors.surfaceElevated,
                        borderColor = colors.primary.copy(alpha = 0.25f),
                    ) {
                        Text(
                            text = stringResource(Res.string.chat_inline_memory_prompt),
                            style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.primary,
                        )
                        Text(
                            text = mem.displayText,
                            style = Kira.typography.body,
                            color = colors.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            KiraButton(
                                text = stringResource(Res.string.confirm),
                                icon = KiraIconKind.CHECK,
                                onClick = { onConfirmMemory(mem.id) },
                                modifier = Modifier.testTag("chat.inline.memory.confirm"),
                            )
                            KiraButton(
                                text = stringResource(Res.string.forget),
                                onClick = { onForgetMemory(mem.id) },
                                style = KiraButtonStyle.Secondary,
                                modifier = Modifier.testTag("chat.inline.memory.forget"),
                            )
                        }
                    }
                }
            }

            state.queuedFollowUp?.takeIf { it.isNotBlank() }?.let { queued ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceVariant)
                        .border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .testTag("chat.queued.followup"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.chat_queued_followup, queued),
                        style = Kira.typography.caption,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    KiraCircleIconButton(
                        icon = KiraIconKind.CLOSE,
                        contentDescriptionText = stringResource(Res.string.chat_cancel_queued),
                        onClick = onCancelQueuedFollowUp,
                        sizeDp = 28,
                        modifier = Modifier.testTag("chat.queued.cancel"),
                    )
                }
            }

            state.pendingBrowserSecret?.let { secReq ->
                var secretDraft by remember(secReq.secretKey, secReq.domain) { mutableStateOf("") }
                KiraCard(
                    modifier = Modifier.padding(top = 6.dp).testTag("chat.inline.browser-secret"),
                    containerColor = colors.surfaceElevated,
                    borderColor = colors.primary.copy(alpha = 0.35f),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = popoverMaxHeight)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                KiraVectorIcon(kind = KiraIconKind.LOCK, tint = colors.primary, size = 15.dp)
                                Text(
                                    text = stringResource(Res.string.browser_secrets_inline_title),
                                    style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            KiraCircleIconButton(
                                icon = KiraIconKind.CLOSE,
                                contentDescriptionText = strings.cancel,
                                onClick = onDismissBrowserSecret,
                                sizeDp = 26,
                                modifier = Modifier.testTag("chat.inline.browser-secret.dismiss"),
                            )
                        }
                        Text(
                            text = buildString {
                                append(secReq.reason)
                                if (secReq.domain.isNotBlank()) append(" (${secReq.domain})")
                            },
                            style = Kira.typography.body.copy(textDirection = TextDirection.Content),
                            color = colors.onSurface,
                        )
                        Text(
                            text = stringResource(Res.string.browser_secrets_inline_hint),
                            style = Kira.typography.caption,
                            color = colors.onSurfaceVariant,
                        )
                        KiraTextField(
                            value = secretDraft,
                            onValueChange = { secretDraft = it },
                            placeholder = stringResource(Res.string.browser_secrets_value_label),
                            singleLine = true,
                            password = true,
                            modifier = Modifier.fillMaxWidth(),
                            inputModifier = Modifier.testTag("chat.inline.browser-secret.input"),
                        )
                        KiraButton(
                            text = stringResource(Res.string.browser_secrets_save_and_continue),
                            icon = KiraIconKind.LOCK,
                            enabled = secretDraft.isNotEmpty(),
                            onClick = {
                                val submitted = secretDraft
                                secretDraft = ""
                                onSubmitBrowserSecret(secReq.secretKey, submitted, secReq.domain, secReq.ref, secReq.snapshotId)
                            },
                            modifier = Modifier.fillMaxWidth().testTag("chat.inline.browser-secret.submit"),
                        )
                    }
                }
            }

            state.liveBrowser?.let { liveSession ->
                KiraLiveBrowserBar(
                    session = liveSession,
                    onTakeControl = onBrowserTakeControl,
                    onReturnControl = onBrowserReturnControl,
                    onClose = onBrowserClose,
                    onSyncToWorkspace = onBrowserSyncToWorkspace,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
            }

            // Slash command quick-trigger popover above the composer when typing `/...`.
            val slashQuery = draft.text.takeIf { it.startsWith("/") && !it.contains("\n") && it.length <= 24 }
            if (slashQuery != null) {
                val builtInCommands = listOf(
                    Triple("/new", stringResource(Res.string.slash_new_desc), "new"),
                    Triple("/private", stringResource(Res.string.slash_private_desc), "private"),
                    Triple("/compact", stringResource(Res.string.slash_compact_desc), "compact"),
                    Triple("/browser", stringResource(Res.string.slash_browser_desc), "browser"),
                    Triple("/assistants", stringResource(Res.string.slash_assistants_desc), "assistants"),
                    Triple("/memory", stringResource(Res.string.slash_memory_desc), "memory"),
                    Triple("/t3 status", stringResource(Res.string.slash_t3_desc), "t3_status"),
                    Triple("/mcp", stringResource(Res.string.slash_mcp_desc), "mcp"),
                    Triple("/voice", stringResource(Res.string.slash_voice_desc), "voice"),
                    Triple("/settings", stringResource(Res.string.slash_settings_desc), "settings"),
                )
                val skillCommands = state.skillSlashCommands.map { (slug, desc) ->
                    Triple("/$slug", desc.ifBlank { "/$slug" }, "skill:$slug")
                }
                val commands = (builtInCommands + skillCommands)
                    .filter { (cmd, _, _) -> cmd.startsWith(slashQuery, ignoreCase = true) }
                if (commands.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, bottom = 8.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.surfaceElevated)
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(14.dp))
                            .heightIn(max = popoverMaxHeight)
                            .padding(top = 4.dp, bottom = 6.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(top = 4.dp, bottom = 12.dp)
                            .testTag("chat.slash.menu"),
                    ) {
                        commands.forEach { (cmd, desc, action) ->
                            val invokeSlash: () -> Unit = {
                                if (action.startsWith("skill:")) {
                                    val inserted = "$cmd "
                                    draft = TextFieldValue(inserted, TextRange(inserted.length))
                                    onDraftChanged(inserted)
                                } else {
                                    draft = TextFieldValue()
                                    onDraftChanged("")
                                    when (action) {
                                        "t3_status" -> onSend("/t3 status")
                                        "compact" -> onSend("/compact")
                                        else -> onSlashNavigate(action)
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("chat.slash.$action")
                                    .kiraActionSemantics("$cmd — $desc", Role.Button, onClick = invokeSlash)
                                    .kiraClickable(shape = RoundedCornerShape(8.dp), role = Role.Button, onClick = invokeSlash)
                                    .heightIn(min = 44.dp)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = cmd,
                                    style = Kira.typography.label.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = colors.primary,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                                Text(
                                    text = desc,
                                    style = Kira.typography.caption,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).clearAndSetSemantics {},
                                )
                            }
                        }
                    }
                }
            }

            PendingAttachmentsRow(
                attachments = state.pendingAttachments,
                busy = state.attachmentBusy,
                destination = state.activeRouteLabel,
                onRemove = onRemoveAttachment,
                modifier = Modifier.heightIn(max = attachmentTrayLimit).verticalScroll(rememberScrollState()).padding(top = 4.dp),
            )
            // Sleek single-row pill composer; while a voice message is recorded or transcribed, its bar takes the place.
            // @assistant mention quick-trigger popover above the composer when typing `@...`.
            val mentionMatch = Regex("(?:^|\\s)@([A-Za-z0-9_-]{0,24})$").find(draft.text)
            if (slashQuery == null && mentionMatch != null && state.assistantMentions.isNotEmpty()) {
                val query = mentionMatch.groupValues[1]
                val matches = state.assistantMentions.filter { (handle, name) ->
                    query.isEmpty() || handle.startsWith(query, ignoreCase = true) || name.contains(query, ignoreCase = true)
                }.take(5)
                if (matches.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.surfaceElevated)
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(14.dp))
                            .padding(vertical = 4.dp)
                            .testTag("chat.mention.menu"),
                    ) {
                        matches.forEach { (handle, name) ->
                            val applyMention = {
                                val atIndex = draft.text.lastIndexOf('@')
                                val prefix = if (atIndex >= 0) draft.text.substring(0, atIndex) else draft.text
                                val updated = "$prefix@$handle "
                                draft = TextFieldValue(updated, TextRange(updated.length))
                                onDraftChanged(updated)
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("chat.mention.$handle")
                                    .kiraActionSemantics("@$handle — $name", Role.Button, onClick = applyMention)
                                    .kiraClickable(shape = RoundedCornerShape(8.dp), role = Role.Button, onClick = applyMention)
                                    .heightIn(min = 44.dp)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "\u2066@$handle\u2069",
                                    style = Kira.typography.label.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        textDirection = TextDirection.Ltr,
                                    ),
                                    color = colors.primary,
                                )
                                Text(
                                    text = name,
                                    style = Kira.typography.caption,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }

            if (state.voice.recording || state.voice.transcribing) {
                VoiceRecordingBar(state.voice, voiceActions, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
            } else {
                val attachMenuItems = buildList {
                    onAttachCamera?.let {
                        add(
                            KiraMenuItem(
                                title = strings.attachCamera,
                                icon = KiraIconKind.CAMERA,
                                testTag = "chat.attach.camera",
                                onClick = it,
                            ),
                        )
                    }
                    onAttachPhotos?.let {
                        add(
                            KiraMenuItem(
                                title = strings.attachPhotos,
                                icon = KiraIconKind.PHOTO,
                                testTag = "chat.attach.photos",
                                onClick = it,
                            ),
                        )
                    }
                    onAttach?.let {
                        add(
                            KiraMenuItem(
                                title = strings.attachFiles,
                                icon = KiraIconKind.DOCUMENT,
                                testTag = "chat.attach.files",
                                onClick = it,
                            ),
                        )
                    }
                }
                KiraComposerBox(
                    value = draft,
                    onValueChange = {
                        draft = it
                        onDraftChanged(it.text)
                    },
                    placeholder = strings.composerPlaceholder,
                    sendLabel = strings.send,
                    stopLabel = strings.stop,
                    attachLabel = strings.attach,
                    voiceLabel = strings.tabVoice,
                    inputModifier = Modifier.focusRequester(composerFocus),
                    onOpenVoice = onOpenVoice,
                    onAttach = onAttach,
                    attachMenuItems = attachMenuItems,
                    recordLabel = stringResource(Res.string.chat_record_voice),
                    onRecord = voiceActions.takeIf { it !== VoiceMessageActions.None && state.pendingAttachments.isEmpty() }
                        ?.let { actions -> actions::startRecording },
                    streaming = state.streaming,
                    canSend = state.pendingAttachments.isNotEmpty() && !state.attachmentBusy,
                    onSend = {
                        val text = draft.text.trim()
                        if (text.isNotEmpty() || (state.pendingAttachments.isNotEmpty() && !state.attachmentBusy)) {
                            draft = TextFieldValue()
                            onDraftChanged("")
                            onSend(text)
                        }
                    },
                    onStop = onStop,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            }
        }
        ChatModelPickerHost(modelPicker, modelActions)
        activeArtifact?.let { (lang, content) ->
            KiraArtifactSheet(
                language = lang,
                content = content,
                onDismiss = { activeArtifact = null },
            )
        }
        activeCitation?.let { cite ->
            val resolved = remember(cite) { resolveCitation?.invoke(cite) }
            KiraSheet(onDismiss = { activeCitation = null }, modifier = Modifier.testTag("chat.citation.sheet")) { close ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(Res.string.chat_citation_title),
                            style = Kira.typography.title,
                            color = colors.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        KiraCircleIconButton(
                            icon = KiraIconKind.CLOSE,
                            contentDescriptionText = stringResource(Res.string.dismiss),
                            onClick = close,
                            modifier = Modifier.testTag("chat.citation.close"),
                        )
                    }
                    Text(
                        text = cite,
                        style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                        color = colors.primary,
                    )
                    if (!resolved.isNullOrBlank()) {
                        Text(
                            text = resolved,
                            style = Kira.typography.body,
                            color = colors.onSurface,
                        )
                    }
                }
            }
        }
        if (showChatActions) {
            ChatActionsSheet(
                organize = organize,
                actions = chatActions,
                streaming = state.streaming,
                onDismiss = { showChatActions = false },
                fileSaver = fileSaver,
            )
        }
        if (showNewSpace && onCreateSpace != null) {
            NewSpaceSheet(
                existingNames = state.spaceNames,
                onCreate = onCreateSpace,
                onDismiss = { showNewSpace = false },
            )
        }
        state.voice.draft?.let { draft -> VoiceDraftSheet(draft, voiceActions, directSend = state.voice.directSend) }
        editing?.let { message ->
            EditMessageSheet(
                message = message,
                onDismiss = { editing = null },
                onSubmit = { text -> onEditMessage(message.id, text) },
            )
        }
        deleting?.let { target ->
            DeleteMessageSheet(
                message = target,
                onDismiss = { deleting = null },
                onToggleExcludeFromContext = { excluded, includeReply ->
                    deleting = null
                    onExcludeMessageFromContext?.invoke(target.id, excluded, includeReply)
                },
                onDeleteFromChat = { includeReply ->
                    deleting = null
                    onDeleteMessageFromChat?.invoke(target.id, includeReply)
                },
            )
        }
        activeCostBreakdownMsgId?.let { targetMsgId ->
            val targetMsg = state.messages.firstOrNull { it.id == targetMsgId }
            if (targetMsg == null) {
                activeCostBreakdownMsgId = null
            } else {
                TurnCostBreakdownSheet(
                    totalMicros = targetMsg.costMicros ?: 0L,
                    entries = targetMsg.costBreakdown,
                    onDismiss = { activeCostBreakdownMsgId = null },
                )
            }
        }
        viewerImage?.let { (att, bytes) ->
            FullscreenImageViewerSheet(
                attachment = att,
                bytes = bytes,
                fileSaver = fileSaver,
                onDismiss = { viewerImage = null },
            )
        }
    }
}

@Composable
private fun SpawnedThreadCard(
    card: SpawnedThreadCardUi,
    onOpen: () -> Unit,
    onKeepInMain: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .height(IntrinsicSize.Min)
            .testTag("chat.thread-card.${card.threadId}")
            .clip(shape)
            .background(colors.surfaceElevated)
            .border(0.5.dp, colors.borderSubtle, shape)
            .kiraClickable(
                shape = shape,
                role = Role.Button,
                contentDescriptionText = localizedChatTitle(card.title),
                onClick = onOpen,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(colors.primary.copy(alpha = 0.72f)),
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            KiraVectorIcon(
                kind = KiraIconKind.THREADS,
                tint = colors.primary,
                size = 16.dp,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = localizedChatTitle(card.title),
                    style = Kira.typography.label.copy(
                        fontWeight = FontWeight.SemiBold,
                        textDirection = TextDirection.Content,
                    ),
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                KiraStatusPill(
                    text = threadStatusLabel(card.status),
                    tone = threadStatusTone(card.status),
                    showDot = card.status == "running" || card.status == "waiting_approval",
                    modifier = Modifier.testTag("chat.thread-card.${card.threadId}.status"),
                )
            }
            card.summaryReceipt?.takeIf { it.isNotBlank() }?.let { rawReceipt ->
                val cleanReceipt = rawReceipt
                    .replace(Regex("""(\*\*|__|~~|[*`#>_]+|\[\[kira-[^\]]+]])"""), "")
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                if (cleanReceipt.isNotEmpty()) {
                    Text(
                        text = cleanReceipt,
                        style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("chat.thread-card.${card.threadId}.receipt"),
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .size(28.dp)
                .semantics(mergeDescendants = true) {}
                .testTag("chat.thread-card.${card.threadId}.open"),
            contentAlignment = Alignment.Center,
        ) {
            KiraVectorIcon(
                kind = KiraIconKind.CHEVRON_RIGHT,
                tint = colors.onSurfaceVariant,
                size = 16.dp,
            )
        }
        }
    }
}

@Composable
private fun TurnCostBreakdownSheet(
    totalMicros: Long,
    entries: List<TurnCostItemUi>,
    onDismiss: () -> Unit,
) {
    val colors = Kira.colors
    KiraSheet(onDismiss = onDismiss, modifier = Modifier.testTag("chat.cost-breakdown.sheet")) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(Res.string.chat_cost_breakdown_title),
                        style = Kira.typography.title,
                        color = colors.onSurface,
                    )
                    Text(
                        text = "${stringResource(Res.string.chat_cost_breakdown_total)}: ${formatMessageCost(totalMicros)}",
                        style = Kira.typography.body.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
                        color = colors.accent,
                        modifier = Modifier.testTag("chat.cost-breakdown.total"),
                    )
                }
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = close,
                    sizeDp = 32,
                    modifier = Modifier.testTag("chat.cost-breakdown.close"),
                )
            }
            if (entries.isEmpty()) {
                Text(
                    text = stringResource(Res.string.chat_cost_breakdown_empty),
                    style = Kira.typography.caption,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    entries.forEach { entry ->
                        val roleLabel = when (entry.roleKey) {
                            "main" -> stringResource(Res.string.chat_cost_breakdown_role_main)
                            "decision" -> stringResource(Res.string.chat_cost_breakdown_role_decision)
                            "fast" -> stringResource(Res.string.chat_cost_breakdown_role_fast)
                            "web_search" -> stringResource(Res.string.chat_cost_breakdown_role_web)
                            "embeddings" -> stringResource(Res.string.chat_cost_breakdown_role_embeddings)
                            else -> entry.roleKey
                        }
                        val roleTone = when (entry.roleKey) {
                            "main" -> KiraPillTone.ACCENT
                            "decision" -> KiraPillTone.SUCCESS
                            else -> KiraPillTone.NEUTRAL
                        }
                        KiraCard(
                            modifier = Modifier.fillMaxWidth().testTag("chat.cost-breakdown.row.${entry.roleKey}.${entry.modelId}"),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                FlowRow(
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    KiraStatusPill(text = roleLabel, tone = roleTone)
                                    val countSuffix = if (entry.callCount > 1) " ×${entry.callCount}" else ""
                                    Text(
                                        text = entry.modelLabel + countSuffix,
                                        style = Kira.typography.body.copy(
                                            fontWeight = FontWeight.Medium,
                                            textDirection = TextDirection.Content,
                                        ),
                                        color = colors.onSurface,
                                    )
                                }
                                Text(
                                    text = formatMessageCost(entry.costMicros),
                                    style = Kira.typography.body.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurface,
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        Res.string.chat_cost_breakdown_tokens,
                                        formatCompactTokens(entry.tokensIn),
                                        formatCompactTokens(entry.tokensOut),
                                    ),
                                    style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                    color = colors.onSurfaceVariant,
                                )
                                if (entry.tokensCached > 0L) {
                                    Text(
                                        text = "· " + stringResource(
                                            Res.string.chat_cost_breakdown_cached,
                                            formatCompactTokens(entry.tokensCached),
                                        ),
                                        style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                                if (entry.tokensReasoning > 0L) {
                                    Text(
                                        text = "· " + stringResource(
                                            Res.string.chat_cost_breakdown_reasoning,
                                            formatCompactTokens(entry.tokensReasoning),
                                        ),
                                        style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                                if (entry.latencyMs > 0L) {
                                    Text(
                                        text = "· " + formatLatencyMs(entry.latencyMs),
                                        style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    if (entries.any { it.estimated }) {
                        Text(
                            text = stringResource(Res.string.chat_cost_breakdown_estimated_note),
                            style = Kira.typography.caption,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private fun formatCompactTokens(tokens: Long): String = when {
    tokens >= 1_000_000L -> "${(tokens / 100_000L) / 10.0}M"
    tokens >= 10_000L -> "${(tokens / 100L) / 10.0}k"
    else -> tokens.toString()
}

private fun formatLatencyMs(ms: Long): String = when {
    ms < 1_000L -> "${ms}ms"
    else -> "${((ms + 50L) / 100L) / 10.0}s"
}

@Composable
private fun ChatModelPickerHost(picker: ModelPickerUi, actions: ModelPickerActions) {
    if (picker.open) ModelPickerSheet(picker = picker, actions = actions)
}

/** The localized label for a message state's wire value (`message.state`); unknown values show as they are. */
@Composable
private fun stateText(wire: String): String = when {
    wire == "queued" -> stringResource(Res.string.chat_state_queued)
    wire == "sending" -> stringResource(Res.string.chat_state_sending)
    wire == "streaming" -> stringResource(Res.string.chat_state_streaming)
    wire == "running_on_workspace" -> stringResource(Res.string.chat_state_running_on_workspace)
    wire.startsWith("running_on_workspace:") -> {
        val label = wire.removePrefix("running_on_workspace:").trim()
        if (label.isEmpty()) {
            stringResource(Res.string.chat_state_running_on_workspace)
        } else {
            stringResource(Res.string.chat_state_running_on_workspace_fmt, label)
        }
    }
    wire == "stopped" -> stringResource(Res.string.chat_state_stopped)
    wire == "interrupted" -> stringResource(Res.string.chat_state_interrupted)
    wire == "failed" -> stringResource(Res.string.chat_state_failed)
    else -> wire
}

/** Localizes message clock AM/PM and relative directory timestamps (`now`, `5m`, `2h`, `3d`). */
private val REL_MIN_REGEX = Regex("""^(\d+)\s*m$""", RegexOption.IGNORE_CASE)
private val REL_HOUR_REGEX = Regex("""^(\d+)\s*h$""", RegexOption.IGNORE_CASE)
private val REL_DAY_REGEX = Regex("""^(\d+)\s*d$""", RegexOption.IGNORE_CASE)
private val CLOCK_AM_PM_REGEX = Regex("""^(\d{1,2}:\d{2})\s*(AM|PM)$""", RegexOption.IGNORE_CASE)

@Composable
internal fun localizeTimestampLabel(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return trimmed
    if (trimmed.equals("now", ignoreCase = true)) {
        return stringResource(Res.string.time_now)
    }
    REL_MIN_REGEX.matchEntire(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { mins ->
        return stringResource(Res.string.time_min_short_fmt, mins)
    }
    REL_HOUR_REGEX.matchEntire(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { hours ->
        return stringResource(Res.string.time_hour_short_fmt, hours)
    }
    REL_DAY_REGEX.matchEntire(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { days ->
        return stringResource(Res.string.time_day_short_fmt, days)
    }
    CLOCK_AM_PM_REGEX.matchEntire(trimmed)?.let { match ->
        val clock = match.groupValues[1]
        val period = if (match.groupValues[2].equals("AM", ignoreCase = true)) {
            stringResource(Res.string.time_am)
        } else {
            stringResource(Res.string.time_pm)
        }
        return "\u2066$clock\u2069 $period"
    }
    return "\u2066$trimmed\u2069"
}

/** Formats USD micros (`1_000_000 == $1.00`) into a minimal, readable cost caption. */
fun formatMessageCost(micros: Long): String {
    if (micros <= 0L) return "$0.00"
    if (micros < 100L) return "<$0.0001"
    return when {
        micros < 10_000L -> {
            val tenThousandths = (micros + 50L) / 100L
            val whole = tenThousandths / 10_000L
            val frac = (tenThousandths % 10_000L).toString().padStart(4, '0')
            "$$whole.$frac"
        }
        micros < 1_000_000L -> {
            val thousandths = (micros + 500L) / 1_000L
            val whole = thousandths / 1_000L
            val frac = (thousandths % 1_000L).toString().padStart(3, '0')
            "$$whole.$frac"
        }
        else -> {
            val cents = (micros + 5_000L) / 10_000L
            val whole = cents / 100L
            val frac = (cents % 100L).toString().padStart(2, '0')
            "$$whole.$frac"
        }
    }
}
