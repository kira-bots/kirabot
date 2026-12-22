@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.LocalKiraOverlayInsets
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.i18n.localizedChatTitle
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.chat_main_kira
import dev.kira.ui.designsystem.resources.chats_empty
import dev.kira.ui.designsystem.resources.chats_main_kira_subtitle
import dev.kira.ui.designsystem.resources.chats_new_chat
import dev.kira.ui.designsystem.resources.chats_search_placeholder
import dev.kira.ui.designsystem.resources.chats_subthreads_one
import dev.kira.ui.designsystem.resources.chats_subthreads_other
import dev.kira.ui.designsystem.resources.threads_filter_all
import dev.kira.ui.designsystem.resources.threads_filter_completed
import dev.kira.ui.designsystem.resources.threads_filter_running
import dev.kira.ui.designsystem.resources.threads_filter_waiting
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing
import org.jetbrains.compose.resources.stringResource

private data class ChatTreeNode(
    val chat: ChatListItemUi,
    val depth: Int,
    val directChildCount: Int,
    val totalDescendantCount: Int,
)

private val TREE_PREVIEW_STRIP_REGEX = Regex("""(\*\*|__|~~|[*`#>_]+|\[\[kira-[^\]]+]])""")

private fun cleanThreadSnippet(raw: String): String =
    raw.replace(TREE_PREVIEW_STRIP_REGEX, "").replace(Regex("""\s+"""), " ").trim()

/**
 * Dedicated full-screen native Chats & Hierarchical Threads directory for the `Chats` bottom tab:
 * - Single clean heading (uses native top bar — no duplicate "Chats" title).
 * - Hides empty 0-message "New chat" drafts unless pinned or currently active.
 * - Groups nested child/grandchild threads (`Chat 1 -> Chat 2 -> Chat 3`) under collapsible tree nodes.
 */
@Composable
fun ChatsDirectoryScreen(
    chats: List<ChatListItemUi>,
    activeChatId: String?,
    onSelectChat: (String) -> Unit,
    onNewChat: () -> Unit,
    onOpenHome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val overlay = LocalKiraOverlayInsets.current
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ThreadDirectoryFilter.ALL) }
    var collapsedIds by remember { mutableStateOf(emptySet<String>()) }

    val homeChat = remember(chats) { chats.firstOrNull { it.isHome } }
    val visibleNonHome = remember(chats, activeChatId, query, filter) {
        val needle = query.trim().lowercase()
        val nonHome = chats.filter { !it.isHome }
        val referencedParents = nonHome.mapNotNull { it.parentChatId }.toSet()
        nonHome
            // Hide empty untitled standalone "New chat" drafts unless active, pinned, titled, or parent of another thread.
            .filter { chat ->
                val isEmptyDraft = chat.title.isBlank() && !chat.hasMessages && !chat.pinned &&
                    chat.id != activeChatId && chat.parentChatId == null && chat.threadStatus == "idle" &&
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
            flat += ChatTreeNode(chat, depth = depth.coerceAtMost(3), directChildCount = kids.size, totalDescendantCount = totalDesc)
            if (kids.isNotEmpty() && (expandAll || chat.id !in collapsedIds)) {
                kids.forEach { child -> visit(child, depth + 1) }
            }
        }
        childrenByParent[null].orEmpty().forEach { root -> visit(root, 0) }
        // Safety pass in case of any cyclic parent pointer in legacy DB rows.
        visibleNonHome.forEach { chat -> if (chat.id !in visited) visit(chat, 0) }
        flat
    }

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
                bottom = overlay.calculateBottomPadding() + KiraSpacing.xl,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "search-and-action") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = KiraSpacing.l),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(Res.string.chats_main_kira_subtitle),
                            style = Kira.typography.caption,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                        )
                        KiraPrimaryPillButton(
                            text = stringResource(Res.string.chats_new_chat),
                            icon = KiraIconKind.PLUS,
                            onClick = onNewChat,
                            modifier = Modifier.testTag("chats.directory.new"),
                        )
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

            item(key = "filters") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = KiraSpacing.l),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val itemsList = listOf(
                        ThreadDirectoryFilter.ALL to Res.string.threads_filter_all,
                        ThreadDirectoryFilter.RUNNING to Res.string.threads_filter_running,
                        ThreadDirectoryFilter.WAITING_APPROVAL to Res.string.threads_filter_waiting,
                        ThreadDirectoryFilter.COMPLETED to Res.string.threads_filter_completed,
                    )
                    items(itemsList, key = { it.first.key }) { (f, labelRes) ->
                        KiraChip(
                            label = stringResource(labelRes),
                            selected = filter == f,
                            onClick = { filter = f },
                            modifier = Modifier.testTag("chats.filter.${f.key}"),
                        )
                    }
                }
            }

            if (homeChat != null && query.isBlank() && filter == ThreadDirectoryFilter.ALL) {
                item(key = "home-chat") {
                    val homeSelected = activeChatId == homeChat.id
                    Box(modifier = Modifier.padding(horizontal = KiraSpacing.l)) {
                        KiraCard(
                            containerColor = if (homeSelected) colors.navPill.copy(alpha = 0.14f) else colors.surfaceVariant,
                            borderColor = if (homeSelected) colors.primary.copy(alpha = 0.35f) else colors.borderSubtle,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .kiraClickable(
                                        shape = RoundedCornerShape(10.dp),
                                        role = Role.Button,
                                        contentDescriptionText = stringResource(Res.string.chat_main_kira),
                                        selectedState = homeSelected,
                                        onClick = onOpenHome,
                                    )
                                    .testTag("chats.directory.home"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(colors.primary.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    KiraVectorIcon(kind = KiraIconKind.SPARKLES, tint = colors.primary, size = 17.dp)
                                }
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = localizedChatTitle(homeChat.title, isHome = true),
                                            style = Kira.typography.label.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                textDirection = TextDirection.Content,
                                            ),
                                            color = colors.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        homeChat.updatedLabel?.takeIf { it.isNotBlank() }?.let { ts ->
                                            Text(
                                                text = ts,
                                                style = Kira.typography.caption.copy(fontSize = 11.sp),
                                                color = colors.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    val homeSnippet = cleanThreadSnippet(homeChat.preview).ifBlank {
                                        stringResource(Res.string.chats_main_kira_subtitle)
                                    }
                                    Text(
                                        text = homeSnippet,
                                        style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                                        color = colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (homeChat.streaming || homeChat.hasPendingApproval) {
                                    val status = effectiveThreadStatus(homeChat)
                                    KiraStatusPill(
                                        text = threadStatusLabel(status),
                                        tone = threadStatusTone(status),
                                        showDot = true,
                                    )
                                }
                                KiraVectorIcon(kind = KiraIconKind.CHEVRON_RIGHT, tint = colors.onSurfaceVariant, size = 16.dp)
                            }
                        }
                    }
                }
            }

            if (treeNodes.isEmpty()) {
                item(key = "empty") {
                    Box(modifier = Modifier.padding(horizontal = KiraSpacing.l)) {
                        KiraCard(containerColor = colors.surfaceVariant) {
                            Text(
                                text = stringResource(Res.string.chats_empty),
                                style = Kira.typography.body,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.testTag("chats.directory.empty"),
                            )
                        }
                    }
                }
            } else {
                items(treeNodes, key = { it.chat.id }) { node ->
                    val thread = node.chat
                    val selected = activeChatId == thread.id
                    val status = effectiveThreadStatus(thread)
                    val snippet = cleanThreadSnippet(
                        thread.summaryReceipt?.takeIf { it.isNotBlank() } ?: thread.preview,
                    )
                    val isCollapsed = thread.id in collapsedIds
                    val indentDp = (node.depth * 18).dp
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = KiraSpacing.l + indentDp, end = KiraSpacing.l),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (node.depth > 0) {
                            Box(
                                modifier = Modifier
                                    .width(2.dp)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(1.dp))
                                    .background(colors.primary.copy(alpha = 0.28f)),
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (selected) colors.navPill.copy(alpha = 0.14f) else colors.surfaceVariant)
                                .border(
                                    width = if (selected) 1.dp else 0.5.dp,
                                    color = if (selected) colors.primary.copy(alpha = 0.45f) else colors.borderSubtle.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(14.dp),
                                )
                                .kiraClickable(
                                    shape = RoundedCornerShape(14.dp),
                                    role = Role.Button,
                                    contentDescriptionText = localizedChatTitle(thread.title),
                                    selectedState = selected,
                                    onClick = { onSelectChat(thread.id) },
                                )
                                .padding(horizontal = 13.dp, vertical = 11.dp)
                                .testTag("chats.directory.item.${thread.id}"),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = localizedChatTitle(thread.title),
                                    style = Kira.typography.label.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        textDirection = TextDirection.Content,
                                    ),
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                thread.updatedLabel?.takeIf { it.isNotBlank() }?.let { ts ->
                                    Text(
                                        text = ts,
                                        style = Kira.typography.caption.copy(fontSize = 11.sp),
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                                if (status == "running" || status == "waiting_approval" || status == "failed") {
                                    KiraStatusPill(
                                        text = threadStatusLabel(status),
                                        tone = threadStatusTone(status),
                                        showDot = true,
                                    )
                                }
                                if (thread.isIncognito) {
                                    KiraStatusPill(text = "Private", tone = KiraPillTone.NEUTRAL)
                                }
                            }
                            if (snippet.isNotBlank()) {
                                Text(
                                    text = snippet,
                                    style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                                    color = colors.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            if (node.totalDescendantCount > 0 || !thread.modelLabel.isNullOrBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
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
                }
            }

            item(key = "bottom-spacer") { Spacer(Modifier.height(12.dp)) }
        }
    }
}
