@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import dev.kira.ui.designsystem.components.KiraLayers
import dev.kira.ui.designsystem.components.LocalChatHeaderActions
import dev.kira.ui.designsystem.components.richChatPreview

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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import dev.kira.ui.designsystem.components.KiraActiveRoutinePill
import dev.kira.ui.designsystem.components.RoutineMessageGap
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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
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
import dev.kira.ui.kit.theme.KiraMotion
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private val RECEIPT_MARKUP_REGEX = Regex("""(\*\*|__|~~|[*`#>_]+|\[\[kira-[^\]]+]])""")
private val WHITESPACE_COLLAPSE_REGEX = Regex("""\s+""")

internal fun isStreamingMessageState(stateLabel: String?): Boolean =
    stateLabel == "streaming" || stateLabel?.startsWith("running_on_workspace") == true

@Immutable
data class LiveStreamingOverlay(
    val chatId: String? = null,
    val messageId: String? = null,
    val text: String? = null,
    val reasoningSummary: String? = null,
    val toolCalls: List<WorkLogToolItem>? = null,
    val active: Boolean = false,
)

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
    val hasDraft: Boolean = false,
    val draftPreview: String? = null,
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
    /** Optional specific pause reason hint shown beneath the Continue buttons (e.g. step limit vs repeat error). */
    val continueHint: String? = null,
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

@Immutable
internal data class PromptShortcut(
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
    liveOverlayFlow: StateFlow<LiveStreamingOverlay>? = null,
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
    val latestFlushDraft = rememberUpdatedState(onFlushDraft)
    DisposableEffect(state.activeChatId) {
        onDispose {
            latestFlushDraft.value()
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
    val latestKeyboardVisible = rememberUpdatedState(keyboardVisible)
    val latestDismissKeyboard = rememberUpdatedState(dismissKeyboard)
    val scrollDismissConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (latestKeyboardVisible.value && source == NestedScrollSource.UserInput && available.y > 12f) {
                    latestDismissKeyboard.value()
                }
                return Offset.Zero
            }
        }
    }

    val noModelConfigured = !state.modelConfigured

    val topControlsSlice = ChatTopControlsSlice(
        activeChatId = state.activeChatId,
        isHomeChat = state.isHomeChat,
        parentChatTitle = state.parentChatTitle,
        isIncognito = state.isIncognito,
        spaceNames = state.spaceNames,
        activeSpace = state.activeSpace,
        hasMessages = state.messages.isNotEmpty(),
        activeAutomations = state.activeAutomations,
        issue = state.issue,
        issueDetail = state.issueDetail,
    )
    val bottomOverlaysSlice = ChatBottomOverlaysSlice(
        hasOfflineQueued = state.hasOfflineQueued,
        isIncognito = state.isIncognito,
        hasMessages = state.messages.isNotEmpty(),
        pendingApprovals = state.pendingApprovals,
        pendingMemoryConfirmations = state.pendingMemoryConfirmations,
        queuedFollowUp = state.queuedFollowUp,
        pendingBrowserSecret = state.pendingBrowserSecret,
        liveBrowser = state.liveBrowser,
        skillSlashCommands = state.skillSlashCommands,
        pendingAttachments = state.pendingAttachments,
        attachmentBusy = state.attachmentBusy,
        activeRouteLabel = state.activeRouteLabel,
        assistantMentions = state.assistantMentions,
    )
    val composerSlice = ChatComposerSlice(
        voice = state.voice,
        streaming = state.streaming,
        hasPendingAttachments = state.pendingAttachments.isNotEmpty(),
        attachmentBusy = state.attachmentBusy,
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
        val controlsVisibilityState = animateFloatAsState(
            targetValue = if (collapseControls) 0f else 1f,
            animationSpec = tween(durationMillis = KiraMotion.LONG_MS, easing = KiraMotion.EasingEmphasized),
            label = "chat-controls-collapse",
        )
        Box(
            modifier = Modifier
                .widthIn(max = 780.dp)
                .fillMaxSize()
                .padding(horizontal = 12.dp),
        ) {
            var topControlsHeightPx by remember { mutableIntStateOf(0) }
            val topControlsHeight = with(density) { topControlsHeightPx.toDp() }
            var bottomDockHeightPx by remember { mutableIntStateOf(0) }
            val bottomDockHeight = with(density) { bottomDockHeightPx.toDp() }
            val controls: @Composable () -> Unit = {
                ChatTopControlsSection(
                    slice = topControlsSlice,
                    noModelConfigured = noModelConfigured,
                    organize = organize,
                    chatActions = chatActions,
                    modelPicker = modelPicker,
                    modelActions = modelActions,
                    spaceMenu = spaceMenu,
                    showSpaces = showSpaces,
                    onShowSpacesChange = { showSpaces = it },
                    keyboardVisible = keyboardVisible,
                    onDismissKeyboard = dismissKeyboard,
                    onOpenChatActions = { showChatActions = true },
                    onOpenNewSpace = { showNewSpace = true },
                    onSelectSpace = onSelectSpace,
                    onNewChat = onNewChat,
                    onOpenSettings = onOpenSettings,
                    onRetry = onRetry,
                    onBackToHome = onBackToHome,
                    onRecoverStore = onRecoverStore,
                    onOpenAppSettings = onOpenAppSettings,
                    onCreateSpace = onCreateSpace,
                    onOpenAutomations = onOpenAutomations,
                    onStopChatAutomation = onStopChatAutomation,
                )
            }
            val hasRoutine = state.activeAutomations.isNotEmpty()
            val effectiveTopClearance = when {
                scrollControls -> topInset + 8.dp
                hasRoutine -> maxOf(topControlsHeight, topInset) + RoutineMessageGap
                else -> maxOf(topControlsHeight, topInset) + 6.dp
            }
            if (state.messages.isEmpty()) {
                ChatEmptyWelcomeSection(
                    chats = state.chats,
                    isIncognito = state.isIncognito,
                    showRecentChats = showRecentChats,
                    viewportMaxWidth = viewportMaxWidth,
                    viewportMaxHeight = viewportMaxHeight,
                    effectiveTopClearance = effectiveTopClearance,
                    bottomDockHeight = bottomDockHeight,
                    scrollControls = scrollControls,
                    draftText = draft.text,
                    onSelectShortcut = { prompt ->
                        draft = TextFieldValue(prompt, TextRange(prompt.length))
                        composerFocus.requestFocus()
                        keyboard?.show()
                    },
                    onSelectChat = onSelectChat,
                    onOpenSearch = onOpenSearch,
                    onDismissKeyboard = { latestDismissKeyboard.value() },
                    controls = controls,
                )
            } else {
                val listState = rememberLazyListState()
                val messageCache = remember(state.activeChatId, state.isIncognito) { AssistantMessageCache() }
                val isScrollInProgressStable = remember(listState) { { listState.isScrollInProgress } }
                // Single derived pass over state.messages (avoids repeated list scans & allocations on every tick).
                val messageProjection = remember(state.messages) {
                    var promptId: String? = null
                    var replyId: String? = null
                    val msgs = state.messages
                    for (i in msgs.lastIndex downTo 0) {
                        val m = msgs[i]
                        if (m.isUser && promptId == null) promptId = m.id
                        if (!m.isUser && replyId == null) replyId = m.id
                        if (promptId != null && replyId != null) break
                    }
                    Triple(msgs.asReversed(), promptId, replyId)
                }
                val reversedMessages = messageProjection.first
                val latestPrompt = messageProjection.second
                val latestReply = messageProjection.third
                // A search hit opens its chat at the matching message once both its messages and the floating top/bottom
                // overlay heights have been measured (so contentPadding growth on reverseLayout doesn't push it offscreen).
                var focused by remember(focusMessageId) { mutableStateOf(false) }
                var prevMsgCount by remember(state.activeChatId) { mutableStateOf(state.messages.size) }
                val overlaysMeasured = (scrollControls || topControlsHeightPx > 0) && bottomDockHeightPx > 0
                val latestMessagesRef = rememberUpdatedState(state.messages)
                LaunchedEffect(state.activeChatId, state.messages.size, state.messages.lastOrNull()?.id, focusMessageId, overlaysMeasured) {
                    val msgs = latestMessagesRef.value
                    val curCount = msgs.size
                    val curLast = msgs.lastOrNull()
                    val addedCount = (curCount - prevMsgCount).coerceAtLeast(0)
                    val appendedUser = addedCount > 0 && (
                        curLast?.isUser == true ||
                            (addedCount > 1 && msgs.getOrNull(curCount - 2)?.isUser == true)
                        )
                    prevMsgCount = curCount
                    if (focusMessageId != null && !focused) {
                        val index = msgs.asReversed().indexOfFirst { it.id == focusMessageId }
                        if (index >= 0 && overlaysMeasured) {
                            listState.scrollToItem(index + if (scrollControls) 1 else 0)
                            focused = true
                        }
                    } else if (addedCount > 0 && followsNewest((listState.firstVisibleItemIndex - if (scrollControls) 1 else 0).coerceAtLeast(0), addedCount, appendedUser)) {
                        listState.scrollToItem(0)
                    }
                }
                var expandedActions by remember(state.activeChatId, latestPrompt, latestReply) { mutableStateOf<String?>(null) }
                val showJumpToBottom by remember(listState, scrollControls) {
                    derivedStateOf { listState.firstVisibleItemIndex > if (scrollControls) 2 else 1 }
                }
                val canDeleteMessages = onExcludeMessageFromContext != null || onDeleteMessageFromChat != null
                val onCitationClickStable = remember { { cite: String -> activeCitation = cite } }
                val onPreviewArtifactStable = remember { { lang: String, content: String -> activeArtifact = lang to content } }
                val onOpenCostBreakdownStable = remember { { msgId: String -> activeCostBreakdownMsgId = msgId } }
                val latestOnRegenerate = rememberUpdatedState(onRegenerate)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(scrollDismissConnection)
                        .pointerInput(Unit) {
                            detectTapGestures { latestDismissKeyboard.value() }
                        },
                ) {
                    // Content padding alone scrolls out of view. Keep the routine outside the message viewport.
                    val routineInset = if (hasRoutine && !scrollControls && !collapseControls) effectiveTopClearance else 0.dp
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = routineInset)
                            .testTag("chat.messages"),
                        reverseLayout = true,
                        contentPadding = PaddingValues(top = effectiveTopClearance - routineInset, bottom = bottomDockHeight + 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (scrollControls) item(key = "chat-context-controls", contentType = "chat-controls") {
                            Column(Modifier.padding(bottom = if (state.activeAutomations.isEmpty()) 0.dp else 8.dp)) { controls() }
                        }
                        itemsIndexed(
                            items = reversedMessages,
                            key = { _, m -> m.id },
                            contentType = { _, m -> if (m.isUser) "user-msg" else "assistant-msg" },
                        ) { revIdx, msg ->
                            // Keep the worklog visible after the lazy item is measured at its new height.
                            // Reverse layout measures from the bottom of the unobscured message area.
                            var anchorAfterResize by remember(msg.id) { mutableStateOf(false) }
                            val latestMsg = rememberUpdatedState(msg)
                            val isVeryFirstMessage = revIdx == reversedMessages.lastIndex
                            val isNewTurnStart = msg.isUser && !isVeryFirstMessage
                            val isPrimaryActions = if (expandedActions == null) {
                                msg.id == latestPrompt || msg.id == latestReply
                            } else {
                                expandedActions == msg.id
                            }
                            val itemMod = Modifier
                                .fillMaxWidth()
                                .let { base ->
                                    if (!anchorAfterResize) base else base.onSizeChanged { size ->
                                        if (anchorAfterResize) {
                                            anchorAfterResize = false
                                            val layout = listState.layoutInfo
                                            val available = layout.viewportEndOffset - layout.afterContentPadding
                                            val index = revIdx + if (scrollControls) 1 else 0
                                            listState.requestScrollToItem(index, size.height - available)
                                        }
                                    }
                                }
                                .padding(top = if (isNewTurnStart) 14.dp else 0.dp)
                            val onExpandedChangeStable = remember(msg.id) {
                                { open: Boolean -> expandedActions = if (open) msg.id else null }
                            }
                            val onActionStable = remember(state.activeChatId, msg.id, msg.isUser) {
                                {
                                    val cur = latestMsg.value
                                    if (cur.isUser) editing = cur else latestOnRegenerate.value(cur.id)
                                }
                            }
                            val onReadAloudStable = if (voiceActions === VoiceMessageActions.None) {
                                null
                            } else {
                                remember(msg.id, voiceActions) {
                                    { voiceActions.toggleReadAloud(msg.id, latestMsg.value.text) }
                                }
                            }
                            val onDeleteStable = if (canDeleteMessages) {
                                remember(msg.id) { { deleting = latestMsg.value } }
                            } else {
                                null
                            }
                            val onReasoningExpandStable = remember(msg.id) {
                                { anchorAfterResize = true }
                            }
                            val onReasoningCollapseStable = remember(msg.id, listState) {
                                {
                                    // In reverse layout offsets start at the bottom. A clipped top
                                    // extends beyond viewportEndOffset, including the sticky header.
                                    val layout = listState.layoutInfo
                                    val item = layout.visibleItemsInfo.firstOrNull { it.key == msg.id }
                                    if (item != null && item.offset + item.size > layout.viewportEndOffset - layout.afterContentPadding) {
                                        anchorAfterResize = true
                                        listState.requestScrollToItem(item.index)
                                    }
                                }
                            }
                            val attachmentsContentStable: (@Composable () -> Unit)? = remember(msg.id, msg.mediaAttachments, msg.isUser, loadAttachmentBytes) {
                                if (msg.mediaAttachments.isEmpty()) {
                                    null
                                } else {
                                    {
                                        MessageAttachmentsGallery(
                                            attachments = msg.mediaAttachments,
                                            isUser = msg.isUser,
                                            loadBytes = loadAttachmentBytes,
                                            onOpenImage = { att, bytes -> viewerImage = att to bytes },
                                        )
                                    }
                                }
                            }
                            val isMsgStreaming = isStreamingMessageState(msg.stateLabel)
                            val subscribeOverlay = !msg.isUser && liveOverlayFlow != null && (isMsgStreaming || msg.id == latestReply)
                            Box(modifier = itemMod) {
                                MessageActionHost(
                                    message = msg,
                                    showActions = !isMsgStreaming,
                                    expanded = expandedActions == msg.id,
                                    onExpandedChange = onExpandedChangeStable,
                                    enabled = !state.streaming,
                                    onAction = onActionStable,
                                    onSelectVersion = onSelectVersion,
                                    readingAloud = state.voice.readingMessageId == msg.id,
                                    onReadAloud = onReadAloudStable,
                                    onDelete = onDeleteStable,
                                    primaryActionTags = isPrimaryActions,
                                ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    if (subscribeOverlay) {
                                        StreamingOverlayBubbleHost(
                                            activeChatId = state.activeChatId,
                                            msg = msg,
                                            baseStreaming = isMsgStreaming,
                                            liveOverlayFlow = liveOverlayFlow,
                                            attachmentsContent = attachmentsContentStable,
                                            messageCache = messageCache,
                                            isScrollInProgress = isScrollInProgressStable,
                                            onReasoningExpand = onReasoningExpandStable,
                                            onReasoningCollapse = onReasoningCollapseStable,
                                            onCitationClick = onCitationClickStable,
                                            onPreviewArtifact = onPreviewArtifactStable,
                                            onRichUiAction = onRichUiAction,
                                            onExportBugReportSlice = onExportBugReportSlice,
                                            debugReportsEnabled = debugReportsEnabled,
                                            onOpenScheduleHistory = onOpenScheduleHistory,
                                        )
                                    } else {
                                        KiraMessageBubble(
                                            roleLabel = stringResource(if (msg.isUser) Res.string.chat_role_you else Res.string.chat_role_kira),
                                            text = msg.text,
                                            isUser = msg.isUser,
                                            stateLabel = msg.stateLabel?.let { stateText(it) },
                                            citations = msg.citations,
                                            attachments = msg.attachments,
                                            timestampLabel = msg.timestampLabel?.let { localizeTimestampLabel(it) },
                                            attachmentsContent = attachmentsContentStable,
                                            modifier = Modifier.testTag("chat.msg.${msg.id}"),
                                            streaming = isMsgStreaming,
                                            messageId = msg.id,
                                            messageCache = messageCache,
                                            reasoningSummary = msg.reasoningSummary,
                                            onReasoningExpand = onReasoningExpandStable,
                                            onReasoningCollapse = onReasoningCollapseStable,
                                            toolCalls = msg.toolCalls,
                                            onCitationClick = onCitationClickStable,
                                            onPreviewArtifact = onPreviewArtifactStable,
                                            onRichUiAction = onRichUiAction,
                                            onExportBugReportSlice = onExportBugReportSlice,
                                            debugReportsEnabled = debugReportsEnabled,
                                            onOpenScheduleHistory = onOpenScheduleHistory,
                                            isScrollInProgress = isScrollInProgressStable,
                                        )
                                    }
                                    ChatMessageExtrasSection(
                                        msg = msg,
                                        streaming = state.streaming,
                                        showMessageCost = state.showMessageCost,
                                        playingMessageId = state.voice.playingMessageId,
                                        voiceActions = voiceActions,
                                        onExcludeMessageFromContext = onExcludeMessageFromContext,
                                        onOpenThread = onOpenThread,
                                        onKeepThreadInMain = onKeepThreadInMain,
                                        onContinueMessage = onContinueMessage,
                                        onContinueUntilFinished = onContinueUntilFinished,
                                        onSaveMessageAsScript = onSaveMessageAsScript,
                                        onOpenCostBreakdown = onOpenCostBreakdownStable,
                                    )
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

            val canvasColor = KiraLayers.canvas
            val topScrimBrush = remember(canvasColor) {
                Brush.verticalGradient(
                    0.0f to canvasColor,
                    1.0f to Color.Transparent,
                )
            }
            val bottomDockBrush = remember(canvasColor) {
                Brush.verticalGradient(
                    0.0f to Color.Transparent,
                    0.14f to canvasColor.copy(alpha = 0.96f),
                    0.28f to canvasColor,
                    1.0f to canvasColor,
                )
            }
            if (!scrollControls) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .onSizeChanged { topControlsHeightPx = it.height }
                        .graphicsLayer {
                            val v = controlsVisibilityState.value
                            alpha = v
                            translationY = -(1f - v) * (size.height * 0.65f)
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(canvasColor)
                            .padding(top = topInset, bottom = 3.dp),
                    ) {
                        controls()
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(10.dp)
                            .background(topScrimBrush),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .onSizeChanged { bottomDockHeightPx = it.height }
                    .background(bottomDockBrush)
                    .padding(top = 10.dp, bottom = composerBottomPadding),
            ) {
                ChatBottomOverlaysSection(
                    slice = bottomOverlaysSlice,
                    viewportMaxHeight = viewportMaxHeight,
                    keyboardVisible = keyboardVisible,
                    popoverMaxHeight = popoverMaxHeight,
                    attachmentTrayLimit = attachmentTrayLimit,
                    draft = draft,
                    onUpdateDraft = { updated ->
                        draft = updated
                        onDraftChanged(updated.text)
                    },
                    onSend = onSend,
                    onRetry = onRetry,
                    onApproveEffect = onApproveEffect,
                    onApproveEffectAlways = onApproveEffectAlways,
                    onApproveEffectSession = onApproveEffectSession,
                    onEnableWorkspaceFullAutonomy = onEnableWorkspaceFullAutonomy,
                    onDenyEffect = onDenyEffect,
                    onConfirmMemory = onConfirmMemory,
                    onForgetMemory = onForgetMemory,
                    onCancelQueuedFollowUp = onCancelQueuedFollowUp,
                    onSubmitBrowserSecret = onSubmitBrowserSecret,
                    onDismissBrowserSecret = onDismissBrowserSecret,
                    onBrowserTakeControl = onBrowserTakeControl,
                    onBrowserReturnControl = onBrowserReturnControl,
                    onBrowserClose = onBrowserClose,
                    onBrowserSyncToWorkspace = onBrowserSyncToWorkspace,
                    onSlashNavigate = onSlashNavigate,
                    onRemoveAttachment = onRemoveAttachment,
                )
                ChatComposerSection(
                    slice = composerSlice,
                    draft = draft,
                    onDraftValueChange = { updated ->
                        draft = updated
                        onDraftChanged(updated.text)
                    },
                    composerModifier = Modifier.focusRequester(composerFocus),
                    voiceActions = voiceActions,
                    onOpenVoice = onOpenVoice,
                    onAttach = onAttach,
                    onAttachCamera = onAttachCamera,
                    onAttachPhotos = onAttachPhotos,
                    onSend = onSend,
                    onStop = onStop,
                )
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
            LaunchedEffect(targetMsgId, targetMsg == null) {
                if (targetMsg == null) activeCostBreakdownMsgId = null
            }
            if (targetMsg != null) {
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

/**
 * Isolated collector for [LiveStreamingOverlay] scoped exclusively to the active streaming
 * assistant bubble so high-frequency streaming deltas never recompose [ChatTopControlsSection],
 * [ChatBottomOverlaysSection], [ChatComposerSection], or sibling messages in `LazyColumn`.
 */
@Composable
private fun StreamingOverlayBubbleHost(
    activeChatId: String?,
    msg: ChatMessageUi,
    baseStreaming: Boolean,
    liveOverlayFlow: StateFlow<LiveStreamingOverlay>,
    attachmentsContent: (@Composable () -> Unit)?,
    messageCache: AssistantMessageCache,
    isScrollInProgress: () -> Boolean,
    onReasoningExpand: () -> Unit,
    onReasoningCollapse: () -> Unit,
    onCitationClick: (String) -> Unit,
    onPreviewArtifact: (String, String) -> Unit,
    onRichUiAction: ((String, String, String) -> Unit)?,
    onExportBugReportSlice: ((String) -> Unit)?,
    debugReportsEnabled: Boolean,
    onOpenScheduleHistory: ((daemonId: String, scheduleId: String, title: String, daemonLabel: String) -> Unit)?,
) {
    val overlay = liveOverlayFlow.collectAsState().value
    val applies = baseStreaming && overlay.active && overlay.chatId == activeChatId && overlay.messageId == msg.id
    val effectiveText = if (applies) overlay.text ?: msg.text else msg.text
    val effectiveReasoning = if (applies) overlay.reasoningSummary ?: msg.reasoningSummary else msg.reasoningSummary
    val effectiveTools = if (applies) overlay.toolCalls ?: msg.toolCalls else msg.toolCalls
    val effectiveStreaming = baseStreaming
    KiraMessageBubble(
        roleLabel = stringResource(Res.string.chat_role_kira),
        text = effectiveText,
        isUser = false,
        stateLabel = msg.stateLabel?.let { stateText(it) },
        citations = msg.citations,
        attachments = msg.attachments,
        timestampLabel = msg.timestampLabel?.let { localizeTimestampLabel(it) },
        attachmentsContent = attachmentsContent,
        modifier = Modifier.testTag("chat.msg.${msg.id}"),
        streaming = effectiveStreaming,
        messageId = msg.id,
        messageCache = messageCache,
        reasoningSummary = effectiveReasoning,
        onReasoningExpand = onReasoningExpand,
        onReasoningCollapse = onReasoningCollapse,
        toolCalls = effectiveTools,
        onCitationClick = onCitationClick,
        onPreviewArtifact = onPreviewArtifact,
        onRichUiAction = onRichUiAction,
        onExportBugReportSlice = onExportBugReportSlice,
        debugReportsEnabled = debugReportsEnabled,
        onOpenScheduleHistory = onOpenScheduleHistory,
        isScrollInProgress = isScrollInProgress,
    )
}

@Composable
internal fun SpawnedThreadCard(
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
                val cleanReceipt = remember(rawReceipt) {
                    rawReceipt
                        .replace(RECEIPT_MARKUP_REGEX, "")
                        .replace(WHITESPACE_COLLAPSE_REGEX, " ")
                        .trim()
                }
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
