@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionActionHeader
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
import dev.kira.ui.designsystem.resources.chats_title
import dev.kira.ui.designsystem.resources.threads_filter_all
import dev.kira.ui.designsystem.resources.threads_filter_completed
import dev.kira.ui.designsystem.resources.threads_filter_running
import dev.kira.ui.designsystem.resources.threads_filter_waiting
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing
import org.jetbrains.compose.resources.stringResource

/**
 * Dedicated full-screen native Chats & Spawned Threads directory for the native `Chats` bottom tab.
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

    val homeChat = remember(chats) { chats.firstOrNull { it.isHome } }
    val otherChats = remember(chats, query, filter) {
        val needle = query.trim().lowercase()
        chats
            .filter { !it.isHome }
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
                start = KiraSpacing.l,
                end = KiraSpacing.l,
                top = overlay.calculateTopPadding() + KiraSpacing.m,
                bottom = overlay.calculateBottomPadding() + KiraSpacing.l,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "header") {
                KiraSectionActionHeader(
                    title = stringResource(Res.string.chats_title),
                    subtitle = stringResource(Res.string.chats_main_kira_subtitle),
                    action = {
                        KiraButton(
                            text = stringResource(Res.string.chats_new_chat),
                            icon = KiraIconKind.PLUS,
                            onClick = onNewChat,
                            modifier = Modifier.testTag("chats.directory.new"),
                        )
                    },
                )
            }

            item(key = "search") {
                KiraTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = stringResource(Res.string.chats_search_placeholder),
                    leadingIcon = KiraIconKind.SEARCH,
                    singleLine = true,
                    inputModifier = Modifier.testTag("chats.directory.search"),
                )
            }

            item(key = "filters") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(
                        ThreadDirectoryFilter.ALL to stringResource(Res.string.threads_filter_all),
                        ThreadDirectoryFilter.RUNNING to stringResource(Res.string.threads_filter_running),
                        ThreadDirectoryFilter.WAITING_APPROVAL to stringResource(Res.string.threads_filter_waiting),
                        ThreadDirectoryFilter.COMPLETED to stringResource(Res.string.threads_filter_completed),
                    ).forEach { (f, label) ->
                        KiraChip(
                            label = label,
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
                    KiraCard(containerColor = if (homeSelected) colors.navPill.copy(alpha = 0.14f) else colors.surfaceVariant) {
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
                            KiraVectorIcon(kind = KiraIconKind.SPARKLES, tint = colors.primary, size = 20.dp)
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = localizedChatTitle(homeChat.title, isHome = true),
                                    style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = homeChat.preview.ifBlank { stringResource(Res.string.chats_main_kira_subtitle) },
                                    style = Kira.typography.caption,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 2,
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

            if (otherChats.isEmpty()) {
                item(key = "empty") {
                    KiraCard(containerColor = colors.surfaceVariant) {
                        Text(
                            text = stringResource(Res.string.chats_empty),
                            style = Kira.typography.body,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.testTag("chats.directory.empty"),
                        )
                    }
                }
            } else {
                items(otherChats, key = { it.id }) { thread ->
                    val selected = activeChatId == thread.id
                    val status = effectiveThreadStatus(thread)
                    val snippet = thread.summaryReceipt?.takeIf { it.isNotBlank() } ?: thread.preview
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (selected) colors.navPill.copy(alpha = 0.14f) else colors.surfaceVariant)
                            .kiraClickable(
                                shape = RoundedCornerShape(14.dp),
                                role = Role.Button,
                                contentDescriptionText = localizedChatTitle(thread.title),
                                selectedState = selected,
                                onClick = { onSelectChat(thread.id) },
                            )
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                            .testTag("chats.directory.item.${thread.id}"),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = localizedChatTitle(thread.title),
                                style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (status != "idle") {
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
                                style = Kira.typography.caption,
                                color = colors.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            item(key = "bottom-spacer") { Spacer(Modifier.height(8.dp)) }
        }
    }
}
