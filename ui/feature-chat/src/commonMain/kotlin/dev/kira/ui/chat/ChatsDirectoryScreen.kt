@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package dev.kira.ui.chat

import dev.kira.ui.designsystem.components.KiraLayers
import dev.kira.ui.designsystem.components.richChatPreview

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraMenu
import dev.kira.ui.designsystem.components.KiraMenuItem
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPlainIconButton
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraProgress
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraRunningPill
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.LocalKiraOverlayInsets
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.i18n.localizedChatTitle
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.chat_actions_archive
import dev.kira.ui.designsystem.resources.chat_actions_pin
import dev.kira.ui.designsystem.resources.chat_actions_trash
import dev.kira.ui.designsystem.resources.chat_actions_unpin
import dev.kira.ui.designsystem.resources.chat_draft_badge
import dev.kira.ui.designsystem.resources.chat_main_badge
import dev.kira.ui.designsystem.resources.chat_main_kira
import dev.kira.ui.designsystem.resources.chat_private_badge
import dev.kira.ui.designsystem.resources.chat_actions_rename
import dev.kira.ui.designsystem.resources.chat_actions_title
import dev.kira.ui.designsystem.resources.chats_rename_save
import dev.kira.ui.designsystem.resources.chats_rename_title
import dev.kira.ui.designsystem.resources.chats_ai_rename
import dev.kira.ui.designsystem.resources.chats_ai_renaming
import dev.kira.ui.designsystem.resources.chats_bulk_delete_fmt
import dev.kira.ui.designsystem.resources.chats_delete_only_keep_subchats_fmt
import dev.kira.ui.designsystem.resources.chats_delete_subchats_body_fmt
import dev.kira.ui.designsystem.resources.chats_delete_subchats_title
import dev.kira.ui.designsystem.resources.chats_delete_with_subchats_fmt
import dev.kira.ui.designsystem.resources.chats_depth_badge_fmt
import dev.kira.ui.designsystem.resources.chats_deselect_all
import dev.kira.ui.designsystem.resources.chats_empty
import dev.kira.ui.designsystem.resources.chats_empty_start_hint
import dev.kira.ui.designsystem.resources.chats_main_kira_subtitle
import dev.kira.ui.designsystem.resources.chats_new_chat
import dev.kira.ui.designsystem.resources.chats_search_placeholder
import dev.kira.ui.designsystem.resources.chats_select_all
import dev.kira.ui.designsystem.resources.chats_select_done
import dev.kira.ui.designsystem.resources.chats_select_mode
import dev.kira.ui.designsystem.resources.chats_selected_count_fmt
import dev.kira.ui.designsystem.resources.chats_subthreads_one
import dev.kira.ui.designsystem.resources.chats_subthreads_other
import dev.kira.ui.designsystem.resources.dismiss
import dev.kira.ui.designsystem.resources.threads_filter_all
import dev.kira.ui.designsystem.resources.threads_filter_completed
import dev.kira.ui.designsystem.resources.threads_filter_running
import dev.kira.ui.designsystem.resources.threads_filter_waiting
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraMotion
import dev.kira.ui.kit.theme.KiraSpacing
import org.jetbrains.compose.resources.stringResource

private val ChatRowShape = RoundedCornerShape(18.dp)

@Immutable
private data class ChatTreeNode(
    val chat: ChatListItemUi,
    val visualDepth: Int,
    val rawDepth: Int,
    val directChildCount: Int,
    val totalDescendantCount: Int,
)

private val TREE_PREVIEW_STRIP_REGEX = Regex("""(\*\*|__|~~|[*`#>_]+|\[\[kira-[^\]]+]]|\[(?:m|mem|doc):[^\]]+])""")
private val TREE_WHITESPACE_REGEX = Regex("""\s+""")
private val DIRECTORY_FILTER_OPTIONS = listOf(
    ThreadDirectoryFilter.ALL to Res.string.threads_filter_all,
    ThreadDirectoryFilter.RUNNING to Res.string.threads_filter_running,
    ThreadDirectoryFilter.WAITING_APPROVAL to Res.string.threads_filter_waiting,
    ThreadDirectoryFilter.COMPLETED to Res.string.threads_filter_completed,
)

@Composable
private fun ChatDraftPreviewRow(
    draftPreview: String?,
    layoutStartAlign: TextAlign,
    chatId: String,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("chats.draft.$chatId"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(Res.string.chat_draft_badge),
            style = Kira.typography.caption.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = colors.warning,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(colors.warning.copy(alpha = if (colors.isDark) 0.16f else 0.12f))
                .padding(horizontal = 6.dp, vertical = 1.dp)
                .testTag("chats.draft.badge.$chatId"),
        )
        if (!draftPreview.isNullOrBlank()) {
            Text(
                text = draftPreview,
                style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                color = colors.onSurfaceVariant,
                textAlign = layoutStartAlign,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private fun cleanThreadSnippet(raw: String): String =
    richChatPreview(raw).replace(TREE_PREVIEW_STRIP_REGEX, "").replace(TREE_WHITESPACE_REGEX, " ").trim()

/**
 * Dedicated full-screen native Chats & Hierarchical Threads directory for the `Chats` bottom tab:
 * - Single clean heading (uses native top bar — no duplicate "Chats" title).
 * - Hides empty 0-message "New chat" drafts unless pinned or currently active.
 * - Groups nested child/grandchild threads (`Chat 1 -> Chat 2 -> Chat 3`) with visual indent capped at 3
 *   plus a compact depth badge (`↳ L4`) beyond level 3.
 * - Effortless chat management: RTL-aware swipe actions (Pin / AI Rename / Archive / Delete),
 *   long-press context menu, and Multi-Select mode with floating bulk action bar.
 * - Safe parent deletion: when deleting chats that have nested sub-chats, asks whether to keep/promote
 *   children or delete them all together.
 */
@Composable
fun ChatsDirectoryScreen(
    chats: List<ChatListItemUi>,
    activeChatId: String?,
    onSelectChat: (String) -> Unit,
    onNewChat: () -> Unit,
    onOpenHome: () -> Unit,
    modifier: Modifier = Modifier,
    onTogglePinChats: (List<String>) -> Unit = {},
    onRenameChat: (chatId: String, title: String) -> Unit = { _, _ -> },
    onAiRenameChats: (List<String>) -> Unit = {},
    onArchiveChats: (List<String>, Boolean) -> Unit = { _, _ -> },
    onDeleteChats: (List<String>, Boolean) -> Unit = { _, _ -> },
    aiRenamingChatIds: Set<String> = emptySet(),
) {
    val colors = Kira.colors
    val overlay = LocalKiraOverlayInsets.current
    val layoutDirection = LocalLayoutDirection.current
    val isRtl = layoutDirection == LayoutDirection.Rtl
    val density = LocalDensity.current

    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ThreadDirectoryFilter.ALL) }
    var collapsedIds by remember { mutableStateOf(emptySet<String>()) }
    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    var swipedChatId by remember { mutableStateOf<String?>(null) }
    var menuChatId by remember { mutableStateOf<String?>(null) }
    var renamingChat by remember { mutableStateOf<ChatListItemUi?>(null) }
    var pendingDeleteRequest by remember { mutableStateOf<Pair<List<String>, Int>?>(null) }

    val homeChat = remember(chats) { chats.firstOrNull { it.isHome } }
    val allNonHome = remember(chats) { chats.filter { !it.isHome } }
    val allChildrenByParent = remember(allNonHome) {
        val byId = allNonHome.associateBy { it.id }
        allNonHome.groupBy { chat ->
            val pid = chat.parentChatId
            if (pid != null && pid in byId && pid != chat.id) pid else null
        }
    }

    fun externalDescendantCount(targetIds: List<String>): Int {
        val targetSet = targetIds.toSet()
        val found = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        targetIds.forEach { queue.addLast(it) }
        val visited = targetSet.toMutableSet()
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            for (child in allChildrenByParent[current].orEmpty()) {
                if (visited.add(child.id)) {
                    if (child.id !in targetSet) found += child.id
                    queue.addLast(child.id)
                }
            }
        }
        return found.size
    }

    fun requestDelete(targetIds: List<String>) {
        if (targetIds.isEmpty()) return
        swipedChatId = null
        val subCount = externalDescendantCount(targetIds)
        if (subCount > 0) {
            pendingDeleteRequest = targetIds to subCount
        } else {
            onDeleteChats(targetIds, false)
            if (multiSelectMode) {
                selectedIds = selectedIds - targetIds.toSet()
                if (selectedIds.isEmpty()) multiSelectMode = false
            }
        }
    }

    val visibleNonHome = remember(chats, activeChatId, query, filter) {
        val needle = query.trim().lowercase()
        val nonHome = chats.filter { !it.isHome }
        val referencedParents = nonHome.mapNotNull { it.parentChatId }.toSet()
        nonHome
            .filter { chat ->
                val isEmptyDraft = chat.title.isBlank() && !chat.hasMessages && !chat.pinned && !chat.hasDraft &&
                    chat.id != activeChatId && chat.parentChatId == null && effectiveThreadStatus(chat) == "idle" &&
                    chat.id !in referencedParents
                !isEmptyDraft
            }
            .filter { chat ->
                val status = effectiveThreadStatus(chat)
                when (filter) {
                    ThreadDirectoryFilter.ALL -> true
                    ThreadDirectoryFilter.RUNNING -> status == "running"
                    ThreadDirectoryFilter.WAITING_APPROVAL -> status == "waiting_approval"
                    ThreadDirectoryFilter.COMPLETED -> status == "completed"
                }
            }
            .filter { chat ->
                if (needle.isEmpty()) true
                else chat.title.lowercase().contains(needle) ||
                    chat.preview.lowercase().contains(needle) ||
                    chat.draftPreview.orEmpty().lowercase().contains(needle) ||
                    chat.summaryReceipt.orEmpty().lowercase().contains(needle)
            }
    }

    val treeNodes = remember(visibleNonHome, collapsedIds, query, filter) {
        val byId = visibleNonHome.associateBy { it.id }
        val childrenByParent = visibleNonHome.groupBy { chat ->
            val pid = chat.parentChatId
            if (pid != null && pid in byId && pid != chat.id) pid else null
        }
        fun descendantCount(id: String, visited: MutableSet<String>): Int {
            if (!visited.add(id)) return 0
            val kids = childrenByParent[id].orEmpty()
            return kids.size + kids.sumOf { descendantCount(it.id, visited) }
        }
        val flat = mutableListOf<ChatTreeNode>()
        val visited = mutableSetOf<String>()
        val expandAll = query.isNotBlank() || filter != ThreadDirectoryFilter.ALL
        fun visit(chat: ChatListItemUi, depth: Int) {
            if (!visited.add(chat.id)) return
            val kids = childrenByParent[chat.id].orEmpty()
            val totalDesc = descendantCount(chat.id, mutableSetOf())
            flat += ChatTreeNode(
                chat = chat,
                visualDepth = depth.coerceAtMost(3),
                rawDepth = depth,
                directChildCount = kids.size,
                totalDescendantCount = totalDesc,
            )
            if (kids.isNotEmpty() && (expandAll || chat.id !in collapsedIds)) {
                kids.forEach { child -> visit(child, depth + 1) }
            }
        }
        childrenByParent[null].orEmpty().forEach { root -> visit(root, 0) }
        visibleNonHome.forEach { chat -> if (chat.id !in visited) visit(chat, 0) }
        flat
    }

    val visibleIds = remember(treeNodes) { treeNodes.map { it.chat.id }.toSet() }
    val activeSelectedIds = remember(selectedIds, visibleIds) { selectedIds.intersect(visibleIds) }
    val showBulkBar = multiSelectMode && activeSelectedIds.isNotEmpty()
    val bulkBarReserve = if (showBulkBar) 74.dp else 0.dp

    Box(
        modifier = modifier.fillMaxSize().testTag("chats.directory.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxSize()
                .testTag("chats.directory.list"),
            contentPadding = PaddingValues(
                top = overlay.calculateTopPadding() + KiraSpacing.s,
                bottom = overlay.calculateBottomPadding() + KiraSpacing.xl + bulkBarReserve,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "search-and-action", contentType = "search-header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = KiraSpacing.l),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (multiSelectMode) {
                        val allSelected = visibleIds.isNotEmpty() && activeSelectedIds.size == visibleIds.size
                        Row(
                            modifier = Modifier.fillMaxWidth().testTag("chats.multiselect.header"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                KiraButton(
                                    text = stringResource(if (allSelected) Res.string.chats_deselect_all else Res.string.chats_select_all),
                                    style = KiraButtonStyle.Secondary,
                                    onClick = {
                                        selectedIds = if (allSelected) emptySet() else visibleIds
                                    },
                                    modifier = Modifier.testTag("chats.multiselect.select_all"),
                                )
                                Text(
                                    text = stringResource(Res.string.chats_selected_count_fmt, activeSelectedIds.size),
                                    style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            KiraButton(
                                text = stringResource(Res.string.chats_select_done),
                                style = KiraButtonStyle.Secondary,
                                onClick = {
                                    multiSelectMode = false
                                    selectedIds = emptySet()
                                },
                                modifier = Modifier.testTag("chats.multiselect.done"),
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (visibleNonHome.isNotEmpty()) {
                                    KiraButton(
                                        text = stringResource(Res.string.chats_select_mode),
                                        style = KiraButtonStyle.Secondary,
                                        onClick = {
                                            swipedChatId = null
                                            multiSelectMode = true
                                            selectedIds = emptySet()
                                        },
                                        modifier = Modifier.testTag("chats.directory.select"),
                                    )
                                }
                                KiraPrimaryPillButton(
                                    text = stringResource(Res.string.chats_new_chat),
                                    icon = KiraIconKind.PLUS,
                                    onClick = onNewChat,
                                    modifier = Modifier.testTag("chats.directory.new"),
                                )
                            }
                        }
                    }
                    KiraTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = stringResource(Res.string.chats_search_placeholder),
                        leadingIcon = KiraIconKind.SEARCH,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        inputModifier = Modifier.testTag("chats.directory.search"),
                    )
                }
            }

            item(key = "filters", contentType = "filters") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = KiraSpacing.l),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(
                        items = DIRECTORY_FILTER_OPTIONS,
                        key = { it.first.key },
                        contentType = { "filter-chip" },
                    ) { (f, labelRes) ->
                        KiraChip(
                            label = stringResource(labelRes),
                            selected = filter == f,
                            onClick = { filter = f },
                            modifier = Modifier.testTag("chats.filter.${f.key}"),
                        )
                    }
                }
            }

            if (homeChat != null && query.isBlank() && filter == ThreadDirectoryFilter.ALL && !multiSelectMode) {
                item(key = "home-chat", contentType = "home-chat") {
                    val homeSelected = activeChatId == homeChat.id
                    val heroGradient = remember(colors.isDark, colors.primary, colors.surfaceElevated, homeSelected) {
                        Brush.horizontalGradient(
                            colors = if (colors.isDark) {
                                listOf(
                                    colors.primary.copy(alpha = if (homeSelected) 0.24f else 0.16f),
                                    colors.surfaceElevated,
                                )
                            } else {
                                listOf(
                                    colors.primary.copy(alpha = if (homeSelected) 0.14f else 0.08f),
                                    Color.White,
                                )
                            },
                        )
                    }
                    val heroBorder = colors.primary.copy(
                        alpha = when {
                            homeSelected -> 0.72f
                            colors.isDark -> 0.42f
                            else -> 0.34f
                        },
                    )
                    Box(modifier = Modifier.padding(horizontal = KiraSpacing.l)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ChatRowShape)
                                .background(heroGradient)
                                .border(1.dp, heroBorder, ChatRowShape)
                                .kiraClickable(
                                    shape = ChatRowShape,
                                    role = Role.Button,
                                    contentDescriptionText = stringResource(Res.string.chat_main_kira),
                                    selectedState = homeSelected,
                                    onClick = onOpenHome,
                                )
                                .testTag("chats.directory.home")
                                .padding(horizontal = 14.dp, vertical = 13.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(colors.primary.copy(alpha = if (colors.isDark) 0.24f else 0.16f))
                                        .border(1.dp, colors.primary.copy(alpha = 0.55f), CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    KiraVectorIcon(kind = KiraIconKind.SPARKLES, tint = colors.primary, size = 19.dp)
                                }
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    val layoutStartAlign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        KiraStatusPill(
                                            text = stringResource(Res.string.chat_main_badge),
                                            tone = KiraPillTone.ACCENT,
                                            showDot = true,
                                            maxLines = 1,
                                        )
                                        Text(
                                            text = stringResource(Res.string.chats_main_kira_subtitle),
                                            style = Kira.typography.caption.copy(
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium,
                                            ),
                                            color = colors.primary.copy(alpha = if (colors.isDark) 0.90f else 0.85f),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        homeChat.updatedLabel?.takeIf { it.isNotBlank() }?.let { ts ->
                                            Text(
                                                text = localizeTimestampLabel(ts),
                                                style = Kira.typography.caption.copy(fontSize = 11.sp),
                                                color = colors.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    Text(
                                        text = localizedChatTitle(homeChat.title, isHome = true),
                                        style = Kira.typography.label.copy(
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            textDirection = TextDirection.Content,
                                        ),
                                        color = colors.onSurface,
                                        textAlign = layoutStartAlign,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    if (homeChat.hasDraft) {
                                        ChatDraftPreviewRow(
                                            draftPreview = if (homeChat.isIncognito) null else homeChat.draftPreview,
                                            layoutStartAlign = layoutStartAlign,
                                            chatId = homeChat.id,
                                        )
                                    } else {
                                        val cleanedHomePreview = remember(homeChat.preview) {
                                            cleanThreadSnippet(homeChat.preview)
                                        }
                                        val homeSnippet = cleanedHomePreview.ifBlank {
                                            stringResource(Res.string.chats_main_kira_subtitle)
                                        }
                                        Text(
                                            text = homeSnippet,
                                            style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                                            color = colors.onSurfaceVariant,
                                            textAlign = layoutStartAlign,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                                if (effectiveThreadStatus(homeChat) == "running") {
                                    Box(Modifier.widthIn(max = 140.dp)) { KiraRunningPill(homeChat.activeRunLabel) }
                                } else if (homeChat.hasPendingApproval) {
                                    val status = effectiveThreadStatus(homeChat)
                                    KiraStatusPill(
                                        text = threadStatusLabel(status),
                                        tone = threadStatusTone(status),
                                        showDot = true,
                                    )
                                }
                                KiraVectorIcon(
                                    kind = KiraIconKind.CHEVRON_RIGHT,
                                    tint = colors.primary.copy(alpha = 0.78f),
                                    size = 16.dp,
                                )
                            }
                        }
                    }
                }
            }

            if (treeNodes.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    val emptyCopy = if (homeChat != null && query.isBlank() && filter == ThreadDirectoryFilter.ALL) {
                        stringResource(Res.string.chats_empty_start_hint)
                    } else {
                        stringResource(Res.string.chats_empty)
                    }
                    Box(modifier = Modifier.padding(horizontal = KiraSpacing.l)) {
                        KiraCard {
                            Text(
                                text = emptyCopy,
                                style = Kira.typography.body,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.testTag("chats.directory.empty"),
                            )
                        }
                    }
                }
            } else {
                items(
                    items = treeNodes,
                    key = { it.chat.id },
                    contentType = { "chat-row" },
                ) { node ->
                    val thread = node.chat
                    val selected = activeChatId == thread.id
                    val isChecked = thread.id in activeSelectedIds
                    val isRenaming = thread.id in aiRenamingChatIds
                    val status = effectiveThreadStatus(thread)
                    val snippet = remember(thread.summaryReceipt, thread.preview) {
                        cleanThreadSnippet(
                            thread.summaryReceipt?.takeIf { it.isNotBlank() } ?: thread.preview,
                        )
                    }
                    val isCollapsed = thread.id in collapsedIds
                    val indentDp = (node.visualDepth * 16).dp
                    val revealPx = with(density) { 124.dp.toPx() }
                    var dragOffsetPx by remember(thread.id) { mutableFloatStateOf(0f) }
                    LaunchedEffect(swipedChatId, thread.id) {
                        if (swipedChatId != thread.id && dragOffsetPx != 0f) {
                            dragOffsetPx = 0f
                        }
                    }
                    val animatedOffsetState = animateFloatAsState(
                        targetValue = if (multiSelectMode) 0f else dragOffsetPx,
                        animationSpec = tween(durationMillis = KiraMotion.SHORT_MS, easing = KiraMotion.EasingStandard),
                        label = "chatSwipe",
                    )
                    val showSwipeTray by remember(multiSelectMode) {
                        derivedStateOf {
                            !multiSelectMode && (animatedOffsetState.value > 2f || animatedOffsetState.value < -2f)
                        }
                    }
                    val showingLeading by remember(isRtl) {
                        derivedStateOf {
                            if (isRtl) animatedOffsetState.value < 0f else animatedOffsetState.value > 0f
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = KiraSpacing.l + indentDp, end = KiraSpacing.l),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (node.visualDepth > 0) {
                            Box(
                                modifier = Modifier
                                    .width(2.dp)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(1.dp))
                                    .background(colors.primary.copy(alpha = 0.28f)),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(IntrinsicSize.Min)
                                .clip(ChatRowShape),
                        ) {
                            // Revealed Swipe Action Tray (only mounted when row is actively dragged/swiped open)
                            if (showSwipeTray) {
                                Row(
                                    modifier = Modifier
                                        .matchParentSize()
                                        .background(colors.surfaceVariant.copy(alpha = 0.6f))
                                        .padding(horizontal = 4.dp),
                                    horizontalArrangement = if (showingLeading) Arrangement.Start else Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (showingLeading) {
                                        SwipeActionPill(
                                            icon = if (thread.pinned) KiraIconKind.UNPIN else KiraIconKind.PIN,
                                            label = stringResource(if (thread.pinned) Res.string.chat_actions_unpin else Res.string.chat_actions_pin),
                                            containerColor = colors.primary.copy(alpha = 0.16f),
                                            contentColor = colors.primary,
                                            onClick = {
                                                swipedChatId = null
                                                dragOffsetPx = 0f
                                                onTogglePinChats(listOf(thread.id))
                                            },
                                            modifier = Modifier.testTag("chats.swipe.pin.${thread.id}"),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        SwipeActionPill(
                                            icon = KiraIconKind.SPARKLES,
                                            label = stringResource(Res.string.chats_ai_rename),
                                            containerColor = colors.accent.copy(alpha = 0.16f),
                                            contentColor = colors.accent,
                                            onClick = {
                                                swipedChatId = null
                                                dragOffsetPx = 0f
                                                onAiRenameChats(listOf(thread.id))
                                            },
                                            modifier = Modifier.testTag("chats.swipe.ai_rename.${thread.id}"),
                                        )
                                    } else {
                                        SwipeActionPill(
                                            icon = KiraIconKind.ARCHIVE,
                                            label = stringResource(Res.string.chat_actions_archive),
                                            containerColor = colors.onSurfaceVariant.copy(alpha = 0.16f),
                                            contentColor = colors.onSurface,
                                            onClick = {
                                                swipedChatId = null
                                                dragOffsetPx = 0f
                                                onArchiveChats(listOf(thread.id), false)
                                            },
                                            modifier = Modifier.testTag("chats.swipe.archive.${thread.id}"),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        SwipeActionPill(
                                            icon = KiraIconKind.DELETE,
                                            label = stringResource(Res.string.chat_actions_trash),
                                            containerColor = colors.danger.copy(alpha = 0.18f),
                                            contentColor = colors.danger,
                                            onClick = {
                                                dragOffsetPx = 0f
                                                requestDelete(listOf(thread.id))
                                            },
                                            modifier = Modifier.testTag("chats.swipe.delete.${thread.id}"),
                                        )
                                    }
                                }
                            }

                            // Foreground Chat Card — clean layered dark surface, zero bright wireframe outline
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer { translationX = animatedOffsetState.value }
                                    .clip(ChatRowShape)
                                    .background(
                                        when {
                                            isChecked -> colors.primary.copy(alpha = 0.14f)
                                            selected -> colors.navPill.copy(alpha = 0.14f)
                                            else -> KiraLayers.card
                                        },
                                    )
                                    .then(
                                        if (isChecked || selected) {
                                            Modifier.border(
                                                width = 1.dp,
                                                color = if (isChecked) colors.primary.copy(alpha = 0.45f) else colors.primary.copy(alpha = 0.30f),
                                                shape = ChatRowShape,
                                            )
                                        } else {
                                            Modifier.border(0.5.dp, KiraLayers.line, ChatRowShape)
                                        },
                                    )
                                    .then(
                                        if (!multiSelectMode) {
                                            Modifier.pointerInput(thread.id, isRtl) {
                                                detectHorizontalDragGestures(
                                                    onHorizontalDrag = { _, dragAmount ->
                                                        swipedChatId = thread.id
                                                        dragOffsetPx = (dragOffsetPx + dragAmount).coerceIn(-revealPx, revealPx)
                                                    },
                                                    onDragEnd = {
                                                        val threshold = revealPx * 0.42f
                                                        dragOffsetPx = when {
                                                            dragOffsetPx > threshold -> revealPx
                                                            dragOffsetPx < -threshold -> -revealPx
                                                            else -> {
                                                                if (swipedChatId == thread.id) swipedChatId = null
                                                                0f
                                                            }
                                                        }
                                                    },
                                                    onDragCancel = {
                                                        dragOffsetPx = 0f
                                                        if (swipedChatId == thread.id) swipedChatId = null
                                                    },
                                                )
                                            }
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .combinedClickable(
                                        role = Role.Button,
                                        onClick = {
                                            when {
                                                multiSelectMode -> {
                                                    selectedIds = if (isChecked) selectedIds - thread.id else selectedIds + thread.id
                                                }
                                                swipedChatId == thread.id && animatedOffsetState.value != 0f -> {
                                                    swipedChatId = null
                                                    dragOffsetPx = 0f
                                                }
                                                else -> {
                                                    swipedChatId = null
                                                    onSelectChat(thread.id)
                                                }
                                            }
                                        },
                                        onLongClick = {
                                            swipedChatId = null
                                            dragOffsetPx = 0f
                                            if (multiSelectMode) {
                                                selectedIds = if (isChecked) selectedIds - thread.id else selectedIds + thread.id
                                            } else {
                                                menuChatId = thread.id
                                            }
                                        },
                                    )
                                    .padding(horizontal = 13.dp, vertical = 11.dp)
                                    .testTag("chats.directory.item.${thread.id}"),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    if (multiSelectMode) {
                                        Box(
                                            modifier = Modifier
                                                .size(22.dp)
                                                .clip(CircleShape)
                                                .background(if (isChecked) colors.primary else Color.Transparent)
                                                .border(
                                                    width = 1.5.dp,
                                                    color = if (isChecked) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.55f),
                                                    shape = CircleShape,
                                                )
                                                .testTag("chats.select.check.${thread.id}"),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (isChecked) {
                                                KiraVectorIcon(kind = KiraIconKind.CHECK, tint = colors.onNavPill, size = 13.dp)
                                            }
                                        }
                                    }
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        val layoutStartAlign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            if (thread.pinned) {
                                                KiraVectorIcon(
                                                    kind = KiraIconKind.PIN,
                                                    tint = colors.primary,
                                                    size = 15.dp,
                                                )
                                            }
                                            Text(
                                                text = localizedChatTitle(thread.title),
                                                style = Kira.typography.body.copy(
                                                    fontSize = 16.sp, lineHeight = 22.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    textDirection = TextDirection.Content,
                                                ),
                                                color = colors.onSurface,
                                                textAlign = layoutStartAlign,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (isRenaming) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                ) {
                                                    KiraProgress(modifier = Modifier.size(11.dp))
                                                    Text(
                                                        text = stringResource(Res.string.chats_ai_renaming),
                                                        style = Kira.typography.caption.copy(fontSize = 10.sp),
                                                        color = colors.primary,
                                                    )
                                                }
                                            } else {
                                                thread.updatedLabel?.takeIf { it.isNotBlank() }?.let { ts ->
                                                    Text(
                                                        text = localizeTimestampLabel(ts),
                                                        style = Kira.typography.caption.copy(fontSize = 11.sp),
                                                        color = colors.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                            if (status == "waiting_approval" || status == "failed") {
                                                KiraStatusPill(
                                                    text = threadStatusLabel(status),
                                                    tone = threadStatusTone(status),
                                                    showDot = true,
                                                )
                                            }
                                            if (thread.isIncognito) {
                                                KiraStatusPill(
                                                    text = stringResource(Res.string.chat_private_badge),
                                                    tone = KiraPillTone.NEUTRAL,
                                                )
                                            }
                                        }
                                        if (status == "running") KiraRunningPill(thread.activeRunLabel)
                                        if (thread.hasDraft) {
                                            ChatDraftPreviewRow(
                                                draftPreview = if (thread.isIncognito) null else thread.draftPreview,
                                                layoutStartAlign = layoutStartAlign,
                                                chatId = thread.id,
                                            )
                                        } else if (snippet.isNotBlank()) {
                                            Text(
                                                text = snippet,
                                                style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                                                color = colors.onSurfaceVariant,
                                                textAlign = layoutStartAlign,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }
                                        if (node.totalDescendantCount > 0 || node.rawDepth > 3 || !thread.modelLabel.isNullOrBlank()) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                if (node.rawDepth > 3) {
                                                    Text(
                                                        text = stringResource(Res.string.chats_depth_badge_fmt, node.rawDepth + 1),
                                                        style = Kira.typography.caption.copy(
                                                            fontSize = 10.sp,
                                                            fontWeight = FontWeight.Medium,
                                                        ),
                                                        color = colors.primary,
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(6.dp))
                                                            .background(colors.primary.copy(alpha = 0.12f))
                                                            .padding(horizontal = 5.dp, vertical = 2.dp),
                                                    )
                                                }
                                                if (!thread.modelLabel.isNullOrBlank()) {
                                                    Text(
                                                        text = thread.modelLabel,
                                                        style = Kira.typography.caption.copy(fontSize = 11.sp),
                                                        color = colors.onSurfaceVariant.copy(alpha = 0.85f),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f, fill = false),
                                                    )
                                                }
                                                if (node.totalDescendantCount > 0) {
                                                    val subLabel = if (node.totalDescendantCount == 1) {
                                                        stringResource(Res.string.chats_subthreads_one)
                                                    } else {
                                                        stringResource(Res.string.chats_subthreads_other, node.totalDescendantCount)
                                                    }
                                                    Row(
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(8.dp))
                                                            .background(colors.primary.copy(alpha = 0.12f))
                                                            .kiraClickable(shape = RoundedCornerShape(8.dp), role = Role.Button) {
                                                                collapsedIds = if (isCollapsed) collapsedIds - thread.id else collapsedIds + thread.id
                                                            }
                                                            .padding(horizontal = 7.dp, vertical = 3.dp)
                                                            .testTag("chats.tree.toggle.${thread.id}"),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                    ) {
                                                        KiraVectorIcon(
                                                            kind = if (isCollapsed) KiraIconKind.CHEVRON_RIGHT else KiraIconKind.CHEVRON_DOWN,
                                                            tint = colors.primary,
                                                            size = 12.dp,
                                                        )
                                                        Text(
                                                            text = subLabel,
                                                            style = Kira.typography.caption.copy(
                                                                fontSize = 11.sp,
                                                                fontWeight = FontWeight.Medium,
                                                            ),
                                                            color = colors.primary,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                // Long-press Context Menu anchored to this row (mounted only when open)
                                if (menuChatId == thread.id) {
                                    KiraMenu(
                                        expanded = true,
                                        onDismiss = { menuChatId = null },
                                        items = listOf(
                                            KiraMenuItem(
                                                title = stringResource(Res.string.chat_actions_rename),
                                                icon = KiraIconKind.EDIT,
                                                testTag = "chats.menu.rename.${thread.id}",
                                                onClick = { renamingChat = thread },
                                            ),
                                            KiraMenuItem(
                                                title = stringResource(Res.string.chats_ai_rename),
                                                icon = KiraIconKind.SPARKLES,
                                                testTag = "chats.menu.ai_rename.${thread.id}",
                                                onClick = { onAiRenameChats(listOf(thread.id)) },
                                            ),
                                            KiraMenuItem(
                                                title = stringResource(if (thread.pinned) Res.string.chat_actions_unpin else Res.string.chat_actions_pin),
                                                icon = if (thread.pinned) KiraIconKind.UNPIN else KiraIconKind.PIN,
                                                onClick = { onTogglePinChats(listOf(thread.id)) },
                                            ),
                                            KiraMenuItem(
                                                title = stringResource(Res.string.chat_actions_archive),
                                                icon = KiraIconKind.ARCHIVE,
                                                onClick = { onArchiveChats(listOf(thread.id), false) },
                                            ),
                                            KiraMenuItem(
                                                title = stringResource(Res.string.chats_select_mode),
                                                icon = KiraIconKind.CHECK,
                                                onClick = {
                                                    multiSelectMode = true
                                                    selectedIds = setOf(thread.id)
                                                },
                                            ),
                                            KiraMenuItem(
                                                title = stringResource(Res.string.chat_actions_trash),
                                                icon = KiraIconKind.DELETE,
                                                destructive = true,
                                                onClick = { requestDelete(listOf(thread.id)) },
                                            ),
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "bottom-spacer", contentType = "spacer") { Spacer(Modifier.height(12.dp)) }
        }

        // Floating Multi-Select Bulk Action Bar
        if (showBulkBar) {
            val selectedList = activeSelectedIds.toList()
            val nonHomeById = remember(allNonHome) { allNonHome.associateBy { it.id } }
            val allPinned = selectedList.all { id -> nonHomeById[id]?.pinned == true }
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .padding(
                        start = KiraSpacing.l,
                        end = KiraSpacing.l,
                        bottom = overlay.calculateBottomPadding() + 10.dp,
                    )
                    .clip(RoundedCornerShape(18.dp))
                    .background(colors.surfaceElevated)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .testTag("chats.multiselect.bar"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                BulkActionChip(
                    icon = if (allPinned) KiraIconKind.UNPIN else KiraIconKind.PIN,
                    label = stringResource(if (allPinned) Res.string.chat_actions_unpin else Res.string.chat_actions_pin),
                    tint = colors.onSurface,
                    onClick = {
                        onTogglePinChats(selectedList)
                        multiSelectMode = false
                        selectedIds = emptySet()
                    },
                    modifier = Modifier.testTag("chats.bulk.pin"),
                )
                BulkActionChip(
                    icon = KiraIconKind.SPARKLES,
                    label = stringResource(Res.string.chats_ai_rename),
                    tint = colors.primary,
                    onClick = {
                        onAiRenameChats(selectedList)
                        multiSelectMode = false
                        selectedIds = emptySet()
                    },
                    modifier = Modifier.testTag("chats.bulk.ai_rename"),
                )
                BulkActionChip(
                    icon = KiraIconKind.ARCHIVE,
                    label = stringResource(Res.string.chat_actions_archive),
                    tint = colors.onSurface,
                    onClick = {
                        onArchiveChats(selectedList, false)
                        multiSelectMode = false
                        selectedIds = emptySet()
                    },
                    modifier = Modifier.testTag("chats.bulk.archive"),
                )
                BulkActionChip(
                    icon = KiraIconKind.DELETE,
                    label = stringResource(Res.string.chats_bulk_delete_fmt, selectedList.size),
                    tint = colors.danger,
                    onClick = { requestDelete(selectedList) },
                    modifier = Modifier.testTag("chats.bulk.delete"),
                )
            }
        }
    }

    // Manual Rename sheet triggered from Chats directory long-press menu
    renamingChat?.let { target ->
        var draftTitle by remember(target.id) { mutableStateOf(target.title) }
        val dirty = draftTitle.trim().isNotEmpty() && draftTitle.trim() != target.title.trim()
        KiraSheet(
            onDismiss = { renamingChat = null },
            modifier = Modifier.testTag("chats.rename.sheet"),
        ) { close ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(Res.string.chats_rename_title),
                        style = Kira.typography.title,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    KiraPlainIconButton(
                        contentDescription = stringResource(Res.string.dismiss),
                        onClick = close,
                        modifier = Modifier.size(32.dp),
                    ) {
                        KiraVectorIcon(kind = KiraIconKind.CLOSE, tint = colors.onSurfaceVariant, size = 18.dp)
                    }
                }
                KiraTextField(
                    value = draftTitle,
                    onValueChange = { draftTitle = it },
                    placeholder = stringResource(Res.string.chat_actions_title),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    inputModifier = Modifier.testTag("chats.rename.input"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KiraButton(
                        text = stringResource(Res.string.dismiss),
                        style = KiraButtonStyle.Secondary,
                        onClick = close,
                        modifier = Modifier.testTag("chats.rename.cancel"),
                    )
                    KiraButton(
                        text = stringResource(Res.string.chats_rename_save),
                        icon = KiraIconKind.CHECK,
                        enabled = dirty,
                        onClick = {
                            val trimmed = draftTitle.trim()
                            if (trimmed.isNotEmpty()) {
                                onRenameChat(target.id, trimmed)
                                renamingChat = null
                                close()
                            }
                        },
                        modifier = Modifier.testTag("chats.rename.save"),
                    )
                }
            }
        }
    }

    // Sub-chat deletion choice sheet (keep & promote sub-chats vs cascade delete all)
    pendingDeleteRequest?.let { (targetIds, subCount) ->
        KiraSheet(
            onDismiss = { pendingDeleteRequest = null },
            modifier = Modifier.testTag("chats.delete.subchats.sheet"),
        ) { close ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(Res.string.chats_delete_subchats_title),
                        style = Kira.typography.title,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    KiraPlainIconButton(
                        contentDescription = stringResource(Res.string.dismiss),
                        onClick = close,
                        modifier = Modifier.size(32.dp),
                    ) {
                        KiraVectorIcon(kind = KiraIconKind.CLOSE, tint = colors.onSurfaceVariant, size = 18.dp)
                    }
                }
                Text(
                    text = stringResource(Res.string.chats_delete_subchats_body_fmt, subCount),
                    style = Kira.typography.body,
                    color = colors.onSurfaceVariant,
                )
                KiraButton(
                    text = stringResource(Res.string.chats_delete_only_keep_subchats_fmt, subCount),
                    icon = KiraIconKind.DELETE,
                    style = KiraButtonStyle.Secondary,
                    onClick = {
                        pendingDeleteRequest = null
                        onDeleteChats(targetIds, false)
                        if (multiSelectMode) {
                            selectedIds = selectedIds - targetIds.toSet()
                            if (selectedIds.isEmpty()) multiSelectMode = false
                        }
                        close()
                    },
                    modifier = Modifier.fillMaxWidth().testTag("chats.delete.keep_subchats"),
                )
                KiraButton(
                    text = stringResource(Res.string.chats_delete_with_subchats_fmt, subCount),
                    icon = KiraIconKind.DELETE,
                    style = KiraButtonStyle.Destructive,
                    onClick = {
                        pendingDeleteRequest = null
                        onDeleteChats(targetIds, true)
                        if (multiSelectMode) {
                            selectedIds = selectedIds - targetIds.toSet()
                            if (selectedIds.isEmpty()) multiSelectMode = false
                        }
                        close()
                    },
                    modifier = Modifier.fillMaxWidth().testTag("chats.delete.cascade_subchats"),
                )
                KiraButton(
                    text = stringResource(Res.string.dismiss),
                    style = KiraButtonStyle.Secondary,
                    onClick = close,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun SwipeActionPill(
    icon: KiraIconKind,
    label: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .width(56.dp)
            .fillMaxHeight()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(containerColor)
            .kiraClickable(
                shape = RoundedCornerShape(10.dp),
                role = Role.Button,
                contentDescriptionText = label,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        KiraVectorIcon(kind = icon, tint = contentColor, size = 16.dp)
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = Kira.typography.caption.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Medium),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BulkActionChip(
    icon: KiraIconKind,
    label: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .kiraClickable(
                shape = RoundedCornerShape(10.dp),
                role = Role.Button,
                contentDescriptionText = label,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        KiraVectorIcon(kind = icon, tint = tint, size = 17.dp)
        Text(
            text = label,
            style = Kira.typography.caption.copy(fontSize = 10.5.sp, fontWeight = FontWeight.Medium),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
