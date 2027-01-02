@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.designsystem.components.KiraActionBanner
import dev.kira.ui.designsystem.components.KiraActiveRoutinePill
import dev.kira.ui.designsystem.components.KiraApprovalCard
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraComposerBox
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraErrorBanner
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraLayers
import dev.kira.ui.designsystem.components.KiraListRow
import dev.kira.ui.designsystem.components.KiraLogoMark
import dev.kira.ui.designsystem.components.KiraMenu
import dev.kira.ui.designsystem.components.KiraMenuItem
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.LocalChatHeaderActions
import dev.kira.ui.designsystem.components.kiraActionSemantics
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.components.richChatPreview
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.i18n.localizedChatTitle
import dev.kira.ui.designsystem.i18n.localizedSpaceName
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.ask_anything_summarize_notes_or_check
import dev.kira.ui.designsystem.resources.browser_secrets_inline_hint
import dev.kira.ui.designsystem.resources.browser_secrets_inline_title
import dev.kira.ui.designsystem.resources.browser_secrets_save_and_continue
import dev.kira.ui.designsystem.resources.browser_secrets_value_label
import dev.kira.ui.designsystem.resources.chat_actions
import dev.kira.ui.designsystem.resources.chat_answered_by
import dev.kira.ui.designsystem.resources.chat_answered_by_removed
import dev.kira.ui.designsystem.resources.chat_back_to_home
import dev.kira.ui.designsystem.resources.chat_cancel_queued
import dev.kira.ui.designsystem.resources.chat_choose_model
import dev.kira.ui.designsystem.resources.chat_connect_model
import dev.kira.ui.designsystem.resources.chat_continue_action
import dev.kira.ui.designsystem.resources.chat_continue_hint
import dev.kira.ui.designsystem.resources.chat_continue_until_finished
import dev.kira.ui.designsystem.resources.chat_cost_breakdown_action
import dev.kira.ui.designsystem.resources.chat_delete_reinclude_context
import dev.kira.ui.designsystem.resources.chat_inline_memory_prompt
import dev.kira.ui.designsystem.resources.chat_issue_run_on_phone
import dev.kira.ui.designsystem.resources.chat_message_excluded_badge
import dev.kira.ui.designsystem.resources.chat_offline_queued_banner
import dev.kira.ui.designsystem.resources.chat_open_settings
import dev.kira.ui.designsystem.resources.chat_parent_back_fmt
import dev.kira.ui.designsystem.resources.chat_private_banner
import dev.kira.ui.designsystem.resources.chat_queued_followup
import dev.kira.ui.designsystem.resources.chat_record_voice
import dev.kira.ui.designsystem.resources.chat_save_as_script
import dev.kira.ui.designsystem.resources.chat_set_up
import dev.kira.ui.designsystem.resources.confirm
import dev.kira.ui.designsystem.resources.forget
import dev.kira.ui.designsystem.resources.hide_keyboard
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
import dev.kira.ui.designsystem.resources.slash_assistants_desc
import dev.kira.ui.designsystem.resources.slash_browser_desc
import dev.kira.ui.designsystem.resources.slash_compact_desc
import dev.kira.ui.designsystem.resources.slash_mcp_desc
import dev.kira.ui.designsystem.resources.slash_memory_desc
import dev.kira.ui.designsystem.resources.slash_new_desc
import dev.kira.ui.designsystem.resources.slash_private_desc
import dev.kira.ui.designsystem.resources.slash_settings_desc
import dev.kira.ui.designsystem.resources.slash_t3_desc
import dev.kira.ui.designsystem.resources.slash_voice_desc
import dev.kira.ui.designsystem.resources.space_new
import dev.kira.ui.designsystem.resources.store_recovery_action
import dev.kira.ui.designsystem.resources.what_can_i_help_with
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

private val ChatTitleChipShape = RoundedCornerShape(8.dp)
private val ChatSpacePillShape = RoundedCornerShape(999.dp)
private val ChatPopoverShape = RoundedCornerShape(14.dp)
private val ChatPopoverRowShape = RoundedCornerShape(8.dp)
private val ChatRecentCardShape = RoundedCornerShape(20.dp)
private val ChatQueuedFollowUpShape = RoundedCornerShape(12.dp)
private val ChatActionPillShape = RoundedCornerShape(6.dp)
private val MENTION_TRIGGER_REGEX = Regex("""(?:^|\s)@([A-Za-z0-9_-]{0,24})$""")

/** Narrow `@Immutable` slice for [ChatTopControlsSection] so streaming message deltas never recompose top chrome. */
@Immutable
internal data class ChatTopControlsSlice(
    val activeChatId: String?,
    val isHomeChat: Boolean,
    val parentChatTitle: String?,
    val isIncognito: Boolean,
    val spaceNames: List<String>,
    val activeSpace: String,
    val hasMessages: Boolean,
    val activeAutomations: List<ActiveChatAutomationUi>,
    val issue: ChatIssue?,
    val issueDetail: String?,
)

/** Narrow `@Immutable` slice for [ChatBottomOverlaysSection] so streaming message deltas never recompose bottom overlays. */
@Immutable
internal data class ChatBottomOverlaysSlice(
    val hasOfflineQueued: Boolean,
    val isIncognito: Boolean,
    val hasMessages: Boolean,
    val pendingApprovals: List<ChatApprovalUi>,
    val pendingMemoryConfirmations: List<ChatMemoryConfirmUi>,
    val queuedFollowUp: String?,
    val pendingBrowserSecret: PendingBrowserSecretUi?,
    val liveBrowser: LiveBrowserBarUi?,
    val skillSlashCommands: List<Pair<String, String>>,
    val pendingAttachments: List<PendingAttachmentUi>,
    val attachmentBusy: Boolean,
    val activeRouteLabel: String,
    val assistantMentions: List<Pair<String, String>>,
)

/** Narrow `@Immutable` slice for [ChatComposerSection] so streaming message deltas never recompose the composer. */
@Immutable
internal data class ChatComposerSlice(
    val voice: VoiceComposerUi,
    val streaming: Boolean,
    val hasPendingAttachments: Boolean,
    val attachmentBusy: Boolean,
)

@Composable
internal fun ChatTopControlsSection(
    slice: ChatTopControlsSlice,
    noModelConfigured: Boolean,
    organize: ChatOrganizeUi,
    chatActions: ChatActions,
    modelPicker: ModelPickerUi,
    modelActions: ModelPickerActions,
    spaceMenu: Boolean,
    showSpaces: Boolean,
    onShowSpacesChange: (Boolean) -> Unit,
    keyboardVisible: Boolean,
    onDismissKeyboard: () -> Unit,
    onOpenChatActions: () -> Unit,
    onOpenNewSpace: () -> Unit,
    onSelectSpace: (String) -> Unit,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit,
    onRetry: () -> Unit,
    onBackToHome: (() -> Unit)?,
    onRecoverStore: (() -> Unit)?,
    onOpenAppSettings: (() -> Unit)?,
    onCreateSpace: ((name: String, isolated: Boolean) -> Unit)?,
    onOpenAutomations: (() -> Unit)?,
    onStopChatAutomation: ((daemonId: String, routineId: String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val strings = LocalKiraStrings.current
    Column(modifier = modifier.fillMaxWidth()) {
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
        if (slice.isIncognito) {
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
            if (!slice.isHomeChat && slice.activeChatId != null && onBackToHome != null) {
                val backDesc = slice.parentChatTitle?.takeIf { it.isNotBlank() }?.let {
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
                    if (!slice.isHomeChat && organize.title.isNotBlank() && slice.activeChatId != null && chatActions !== ChatActions.None) {
                        val titleDisplay = localizedChatTitle(organize.title, isHome = false)
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 34.dp)
                                .clip(ChatTitleChipShape)
                                .kiraClickable(
                                    shape = ChatTitleChipShape,
                                    role = Role.Button,
                                    contentDescriptionText = titleDisplay,
                                    onClick = onOpenChatActions,
                                )
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                                .testTag("chat.active-title"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            val titleStyle = Kira.typography.body.copy(
                                fontSize = 15.sp,
                                lineHeight = 21.sp,
                                fontWeight = FontWeight.SemiBold,
                                textDirection = TextDirection.Content,
                            )
                            if (shellActions != null) {
                                BoxWithConstraints(Modifier.weight(1f)) {
                                    val measurer = rememberTextMeasurer()
                                    val maxWidthPx = constraints.maxWidth
                                    val fitted = remember(titleDisplay, titleStyle, maxWidthPx, measurer) {
                                        (15 downTo 13).firstOrNull { size ->
                                            measurer.measure(
                                                titleDisplay,
                                                style = titleStyle.copy(fontSize = size.sp),
                                                softWrap = false,
                                            ).size.width <= maxWidthPx
                                        } ?: 13
                                    }
                                    Text(
                                        titleDisplay,
                                        style = titleStyle.copy(fontSize = fitted.sp),
                                        color = colors.onSurface,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth().testTag("kira.placeholder"),
                                    )
                                }
                            } else {
                                Text(
                                    titleDisplay,
                                    style = titleStyle,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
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
                            val spaceLabel = localizedSpaceName(slice.activeSpace)
                            val openSpaces = { onShowSpacesChange(true) }
                            val spaceAction = if (spaceMenu) {
                                Modifier.kiraActionSemantics(spaceLabel, Role.Button, onClick = openSpaces)
                                    .kiraClickable(shape = ChatSpacePillShape, role = Role.Button, onClick = openSpaces)
                            } else {
                                Modifier.clearAndSetSemantics { contentDescription = spaceLabel }
                            }
                            Box(
                                modifier = Modifier
                                    .testTag("chat.space")
                                    .clip(ChatSpacePillShape)
                                    .then(spaceAction)
                                    .heightIn(min = 26.dp)
                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    spaceLabel,
                                    modifier = Modifier.testTag("chat.space.label").clearAndSetSemantics {},
                                    style = Kira.typography.caption.copy(
                                        fontWeight = FontWeight.Medium,
                                        textDirection = TextDirection.Content,
                                    ),
                                    color = colors.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (spaceMenu && showSpaces) {
                                val newSpaceLabel = stringResource(Res.string.space_new)
                                KiraMenu(
                                    expanded = true,
                                    onDismiss = { onShowSpacesChange(false) },
                                    items = slice.spaceNames.map { space ->
                                        KiraMenuItem(localizedSpaceName(space), onClick = { onSelectSpace(space) })
                                    } + listOfNotNull(
                                        onCreateSpace?.let {
                                            KiraMenuItem(newSpaceLabel, icon = KiraIconKind.PLUS, onClick = onOpenNewSpace)
                                        },
                                    ),
                                )
                            }
                        }
                    }
                    if (keyboardVisible) {
                        KiraCircleIconButton(
                            icon = KiraIconKind.CHEVRON_DOWN,
                            contentDescriptionText = stringResource(Res.string.hide_keyboard),
                            onClick = onDismissKeyboard,
                            sizeDp = 30,
                            compact = true,
                            modifier = Modifier.testTag("chat.composer.dismiss-keyboard"),
                        )
                    }
                    if (slice.activeChatId != null && chatActions !== ChatActions.None) {
                        KiraCircleIconButton(
                            icon = KiraIconKind.DOCUMENT,
                            contentDescriptionText = stringResource(Res.string.chat_actions),
                            onClick = onOpenChatActions,
                            sizeDp = 30,
                            compact = true,
                            modifier = Modifier.testTag("chat.actions"),
                        )
                    }
                    if (slice.hasMessages) {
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

        if (slice.activeAutomations.isNotEmpty()) {
            val primaryAuto = slice.activeAutomations.first()
            val extraCount = (slice.activeAutomations.size - 1).coerceAtLeast(0)
            val autoTitle = if (extraCount > 0) "${primaryAuto.name} (+$extraCount)" else primaryAuto.name
            KiraActiveRoutinePill(
                autoTitle = autoTitle,
                intervalLabel = primaryAuto.intervalLabel,
                onOpenAutomations = onOpenAutomations,
                onStopChatAutomation = onStopChatAutomation?.let { stop ->
                    { stop(primaryAuto.daemonId, primaryAuto.routineId) }
                },
            )
        }

        slice.issue?.let { issue ->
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
                detail = slice.issueDetail,
                retryLabel = action?.first,
                onRetry = action?.second,
                modifier = Modifier.testTag("chat.error"),
                retryTestTag = "chat.error.retry",
            )
        }
    }
}

@Composable
internal fun ChatEmptyWelcomeSection(
    chats: List<ChatListItemUi>,
    isIncognito: Boolean,
    showRecentChats: Boolean,
    viewportMaxWidth: Dp,
    viewportMaxHeight: Dp,
    effectiveTopClearance: Dp,
    bottomDockHeight: Dp,
    scrollControls: Boolean,
    draftText: String,
    onSelectShortcut: (String) -> Unit,
    onSelectChat: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onDismissKeyboard: () -> Unit,
    controls: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val shortcuts = listOf(
        PromptShortcut(stringResource(Res.string.shortcut_summarize), stringResource(Res.string.shortcut_summarize_prompt), KiraIconKind.SPARKLES),
        PromptShortcut(stringResource(Res.string.shortcut_translate), stringResource(Res.string.shortcut_translate_prompt), KiraIconKind.TRANSLATE),
        PromptShortcut(stringResource(Res.string.shortcut_agents), stringResource(Res.string.shortcut_agents_prompt), KiraIconKind.TERMINAL),
        PromptShortcut(stringResource(Res.string.shortcut_today), stringResource(Res.string.shortcut_today_prompt), KiraIconKind.CLOCK),
    )
    val maxVisibleRecents = if (viewportMaxWidth < 600.dp || viewportMaxHeight < 760.dp) 3 else 5
    val visibleRecents = remember(chats, showRecentChats, isIncognito, maxVisibleRecents) {
        if (showRecentChats && !isIncognito) {
            chats.filter { it.hasMessages || it.pinned || effectiveThreadStatus(it) == "running" }.take(maxVisibleRecents)
        } else {
            emptyList()
        }
    }
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures { onDismissKeyboard() }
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
                            selected = draftText == item.prompt,
                            onClick = { onSelectShortcut(item.prompt) },
                            icon = item.icon,
                            modifier = Modifier.testTag("chat.shortcut.$idx"),
                        )
                    }
                }
            }

            if (visibleRecents.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .background(KiraLayers.card, ChatRecentCardShape)
                        .border(0.5.dp, KiraLayers.line, ChatRecentCardShape)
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
                                .kiraClickable(shape = ChatActionPillShape, onClick = onOpenSearch)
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
}

@Composable
internal fun ColumnScope.ChatMessageExtrasSection(
    msg: ChatMessageUi,
    streaming: Boolean,
    showMessageCost: Boolean,
    playingMessageId: String?,
    voiceActions: VoiceMessageActions,
    onExcludeMessageFromContext: ((messageId: String, excluded: Boolean, includePairedReply: Boolean) -> Unit)?,
    onOpenThread: (String) -> Unit,
    onKeepThreadInMain: (String) -> Unit,
    onContinueMessage: (String) -> Unit,
    onContinueUntilFinished: (String) -> Unit,
    onSaveMessageAsScript: ((ChatMessageUi) -> Unit)?,
    onOpenCostBreakdown: (String) -> Unit,
) {
    val colors = Kira.colors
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
            if (onExcludeMessageFromContext != null && !streaming) {
                Text(
                    text = stringResource(Res.string.chat_delete_reinclude_context),
                    style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                    color = colors.primary,
                    modifier = Modifier
                        .kiraClickable(shape = ChatActionPillShape) {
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
    if (msg.canContinue && !msg.isUser && !streaming) {
        var continueDispatched by remember(msg.id) { mutableStateOf(false) }
        if (!continueDispatched) {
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
                        onClick = {
                            if (!continueDispatched) {
                                continueDispatched = true
                                onContinueMessage(msg.id)
                            }
                        },
                        modifier = Modifier.testTag("chat.msg.${msg.id}.continue"),
                    )
                    KiraButton(
                        text = stringResource(Res.string.chat_continue_until_finished),
                        style = KiraButtonStyle.Secondary,
                        icon = KiraIconKind.SPARKLES,
                        onClick = {
                            if (!continueDispatched) {
                                continueDispatched = true
                                onContinueUntilFinished(msg.id)
                            }
                        },
                        modifier = Modifier.testTag("chat.msg.${msg.id}.continue-marathon"),
                    )
                }
                Text(
                    text = msg.continueHint ?: stringResource(Res.string.chat_continue_hint),
                    style = Kira.typography.caption,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
    msg.voiceDurationMillis?.let { duration ->
        VoiceMessageChip(
            messageId = msg.id,
            durationMillis = duration,
            playing = playingMessageId == msg.id,
            actions = voiceActions,
            modifier = Modifier.align(if (msg.isUser) Alignment.End else Alignment.Start).padding(top = 4.dp),
        )
    }
    val hasSaveableScript = remember(msg.id, msg.text.length, msg.stateLabel, msg.isUser) {
        !msg.isUser &&
            msg.stateLabel == null &&
            ("```python" in msg.text || "```bash" in msg.text || "```sh" in msg.text || "```js" in msg.text || "```node" in msg.text || msg.text.startsWith("[[kira-schedule|"))
    }
    val canSaveScript = hasSaveableScript && onSaveMessageAsScript != null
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
    val costMicros = msg.costMicros?.takeIf { showMessageCost && !msg.isUser && (it > 0L || msg.costBreakdown.isNotEmpty()) }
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
                Row(
                    modifier = Modifier
                        .clip(ChatTitleChipShape)
                        .kiraClickable(
                            shape = ChatTitleChipShape,
                            role = Role.Button,
                            onClick = { onOpenCostBreakdown(msg.id) },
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

@Composable
internal fun ChatBottomOverlaysSection(
    slice: ChatBottomOverlaysSlice,
    viewportMaxHeight: Dp,
    keyboardVisible: Boolean,
    popoverMaxHeight: Dp,
    attachmentTrayLimit: Dp,
    draft: TextFieldValue,
    onUpdateDraft: (TextFieldValue) -> Unit,
    onSend: (String) -> Unit,
    onRetry: () -> Unit,
    onApproveEffect: (String) -> Unit,
    onApproveEffectAlways: (String) -> Unit,
    onApproveEffectSession: (String) -> Unit,
    onEnableWorkspaceFullAutonomy: (String) -> Unit,
    onDenyEffect: (String) -> Unit,
    onConfirmMemory: (String) -> Unit,
    onForgetMemory: (String) -> Unit,
    onCancelQueuedFollowUp: () -> Unit,
    onSubmitBrowserSecret: (secretKey: String, value: String, domain: String, ref: String?, snapshotId: String?) -> Unit,
    onDismissBrowserSecret: () -> Unit,
    onBrowserTakeControl: () -> Unit,
    onBrowserReturnControl: () -> Unit,
    onBrowserClose: () -> Unit,
    onBrowserSyncToWorkspace: (() -> Unit)?,
    onSlashNavigate: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit,
) {
    val colors = Kira.colors
    val strings = LocalKiraStrings.current
    if (slice.hasOfflineQueued) {
        KiraActionBanner(
            text = stringResource(Res.string.chat_offline_queued_banner),
            actionLabel = strings.retry,
            tone = KiraPillTone.WARNING,
            onClick = onRetry,
            modifier = Modifier.padding(top = 4.dp).testTag("chat.offline.banner"),
        )
    }

    if (viewportMaxHeight >= 320.dp) {
        slice.pendingApprovals.takeUnless { slice.isIncognito && !slice.hasMessages }?.firstOrNull()?.let { pending ->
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
        } ?: slice.pendingMemoryConfirmations.takeUnless { slice.isIncognito || keyboardVisible }?.firstOrNull()?.let { mem ->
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

    slice.queuedFollowUp?.takeIf { it.isNotBlank() }?.let { queued ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .clip(ChatQueuedFollowUpShape)
                .background(colors.surfaceVariant)
                .border(1.dp, colors.borderSubtle, ChatQueuedFollowUpShape)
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

    slice.pendingBrowserSecret?.let { secReq ->
        ChatPendingBrowserSecretCard(
            secReq = secReq,
            popoverMaxHeight = popoverMaxHeight,
            onSubmit = onSubmitBrowserSecret,
            onDismiss = onDismissBrowserSecret,
        )
    }

    slice.liveBrowser?.let { liveSession ->
        KiraLiveBrowserBar(
            session = liveSession,
            onTakeControl = onBrowserTakeControl,
            onReturnControl = onBrowserReturnControl,
            onClose = onBrowserClose,
            onSyncToWorkspace = onBrowserSyncToWorkspace,
            modifier = Modifier.padding(bottom = 2.dp),
        )
    }

    val slashQuery = draft.text.takeIf { it.startsWith("/") && !it.contains("\n") && it.length <= 24 }
    if (slashQuery != null) {
        ChatSlashCommandPopover(
            slashQuery = slashQuery,
            skillSlashCommands = slice.skillSlashCommands,
            popoverMaxHeight = popoverMaxHeight,
            onInsertSkill = { cmd ->
                val inserted = "$cmd "
                onUpdateDraft(TextFieldValue(inserted, TextRange(inserted.length)))
            },
            onExecuteSlash = { action ->
                onUpdateDraft(TextFieldValue())
                when (action) {
                    "t3_status" -> onSend("/t3 status")
                    "compact" -> onSend("/compact")
                    else -> onSlashNavigate(action)
                }
            },
        )
    }

    PendingAttachmentsRow(
        attachments = slice.pendingAttachments,
        busy = slice.attachmentBusy,
        destination = slice.activeRouteLabel,
        onRemove = onRemoveAttachment,
        modifier = Modifier.heightIn(max = attachmentTrayLimit).verticalScroll(rememberScrollState()).padding(top = 4.dp),
    )

    val mentionMatch = MENTION_TRIGGER_REGEX.find(draft.text)
    if (slashQuery == null && mentionMatch != null && slice.assistantMentions.isNotEmpty()) {
        ChatMentionPopover(
            query = mentionMatch.groupValues[1],
            assistantMentions = slice.assistantMentions,
            draftText = draft.text,
            onApplyMention = { updated ->
                onUpdateDraft(TextFieldValue(updated, TextRange(updated.length)))
            },
        )
    }
}

@Composable
private fun ChatPendingBrowserSecretCard(
    secReq: PendingBrowserSecretUi,
    popoverMaxHeight: Dp,
    onSubmit: (secretKey: String, value: String, domain: String, ref: String?, snapshotId: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = Kira.colors
    val strings = LocalKiraStrings.current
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
                    onClick = onDismiss,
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
                    onSubmit(secReq.secretKey, submitted, secReq.domain, secReq.ref, secReq.snapshotId)
                },
                modifier = Modifier.fillMaxWidth().testTag("chat.inline.browser-secret.submit"),
            )
        }
    }
}

@Composable
private fun ChatSlashCommandPopover(
    slashQuery: String,
    skillSlashCommands: List<Pair<String, String>>,
    popoverMaxHeight: Dp,
    onInsertSkill: (String) -> Unit,
    onExecuteSlash: (String) -> Unit,
) {
    val colors = Kira.colors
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
    val commands = remember(slashQuery, builtInCommands, skillSlashCommands) {
        val skillCommands = skillSlashCommands.map { (slug, desc) ->
            Triple("/$slug", desc.ifBlank { "/$slug" }, "skill:$slug")
        }
        (builtInCommands + skillCommands)
            .filter { (cmd, _, _) -> cmd.startsWith(slashQuery, ignoreCase = true) }
    }
    if (commands.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 8.dp)
            .clip(ChatPopoverShape)
            .background(colors.surfaceElevated)
            .border(1.dp, colors.borderSubtle, ChatPopoverShape)
            .heightIn(max = popoverMaxHeight)
            .padding(top = 4.dp, bottom = 6.dp)
            .verticalScroll(rememberScrollState())
            .padding(top = 4.dp, bottom = 12.dp)
            .testTag("chat.slash.menu"),
    ) {
        commands.forEach { (cmd, desc, action) ->
            val invokeSlash: () -> Unit = {
                if (action.startsWith("skill:")) {
                    onInsertSkill(cmd)
                } else {
                    onExecuteSlash(action)
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("chat.slash.$action")
                    .kiraActionSemantics("$cmd — $desc", Role.Button, onClick = invokeSlash)
                    .kiraClickable(shape = ChatPopoverRowShape, role = Role.Button, onClick = invokeSlash)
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

@Composable
private fun ChatMentionPopover(
    query: String,
    assistantMentions: List<Pair<String, String>>,
    draftText: String,
    onApplyMention: (String) -> Unit,
) {
    val colors = Kira.colors
    val matches = remember(query, assistantMentions) {
        assistantMentions.filter { (handle, name) ->
            query.isEmpty() || handle.startsWith(query, ignoreCase = true) || name.contains(query, ignoreCase = true)
        }.take(5)
    }
    if (matches.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(ChatPopoverShape)
            .background(colors.surfaceElevated)
            .border(1.dp, colors.borderSubtle, ChatPopoverShape)
            .padding(vertical = 4.dp)
            .testTag("chat.mention.menu"),
    ) {
        matches.forEach { (handle, name) ->
            val applyMention = {
                val atIndex = draftText.lastIndexOf('@')
                val prefix = if (atIndex >= 0) draftText.substring(0, atIndex) else draftText
                onApplyMention("$prefix@$handle ")
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("chat.mention.$handle")
                    .kiraActionSemantics("@$handle — $name", Role.Button, onClick = applyMention)
                    .kiraClickable(shape = ChatPopoverRowShape, role = Role.Button, onClick = applyMention)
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

@Composable
internal fun ChatComposerSection(
    slice: ChatComposerSlice,
    draft: TextFieldValue,
    onDraftValueChange: (TextFieldValue) -> Unit,
    composerModifier: Modifier,
    voiceActions: VoiceMessageActions,
    onOpenVoice: () -> Unit,
    onAttach: (() -> Unit)?,
    onAttachCamera: (() -> Unit)?,
    onAttachPhotos: (() -> Unit)?,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
) {
    val strings = LocalKiraStrings.current
    if (slice.voice.recording || slice.voice.transcribing) {
        VoiceRecordingBar(slice.voice, voiceActions, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
    } else {
        val attachMenuItems = remember(
            strings.attachCamera,
            strings.attachPhotos,
            strings.attachFiles,
            onAttachCamera,
            onAttachPhotos,
            onAttach,
        ) {
            buildList {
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
        }
        KiraComposerBox(
            value = draft,
            onValueChange = onDraftValueChange,
            placeholder = strings.composerPlaceholder,
            sendLabel = strings.send,
            stopLabel = strings.stop,
            attachLabel = strings.attach,
            voiceLabel = strings.tabVoice,
            inputModifier = composerModifier,
            onOpenVoice = onOpenVoice,
            onAttach = onAttach,
            attachMenuItems = attachMenuItems,
            recordLabel = stringResource(Res.string.chat_record_voice),
            onRecord = voiceActions.takeIf { it !== VoiceMessageActions.None && !slice.hasPendingAttachments }
                ?.let { actions -> actions::startRecording },
            streaming = slice.streaming,
            canSend = slice.hasPendingAttachments && !slice.attachmentBusy,
            onSend = {
                val text = draft.text.trim()
                if (text.isNotEmpty() || (slice.hasPendingAttachments && !slice.attachmentBusy)) {
                    onDraftValueChange(TextFieldValue())
                    onSend(text)
                }
            },
            onStop = onStop,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}
