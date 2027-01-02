@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import dev.kira.ui.designsystem.components.richChatPreview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.i18n.localizedChatTitle
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.chat_main_kira
import dev.kira.ui.designsystem.resources.chat_thread_status_completed
import dev.kira.ui.designsystem.resources.chat_thread_status_failed
import dev.kira.ui.designsystem.resources.chat_thread_status_idle
import dev.kira.ui.designsystem.resources.chat_thread_status_running
import dev.kira.ui.designsystem.resources.chat_thread_status_waiting
import dev.kira.ui.designsystem.resources.dismiss
import dev.kira.ui.designsystem.resources.threads_empty
import dev.kira.ui.designsystem.resources.threads_filter_all
import dev.kira.ui.designsystem.resources.threads_filter_completed
import dev.kira.ui.designsystem.resources.threads_filter_running
import dev.kira.ui.designsystem.resources.threads_filter_waiting
import dev.kira.ui.designsystem.resources.threads_new
import dev.kira.ui.designsystem.resources.threads_search_placeholder
import dev.kira.ui.designsystem.resources.threads_title
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

enum class ThreadDirectoryFilter(val key: String) {
    ALL("all"),
    RUNNING("running"),
    WAITING_APPROVAL("waiting_approval"),
    COMPLETED("completed"),
}

@Composable
fun threadStatusLabel(status: String): String = when (status) {
    "running" -> stringResource(Res.string.chat_thread_status_running)
    "waiting_approval" -> stringResource(Res.string.chat_thread_status_waiting)
    "completed" -> stringResource(Res.string.chat_thread_status_completed)
    "failed" -> stringResource(Res.string.chat_thread_status_failed)
    else -> stringResource(Res.string.chat_thread_status_idle)
}

fun threadStatusTone(status: String): KiraPillTone = when (status) {
    "running" -> KiraPillTone.ACCENT
    "waiting_approval" -> KiraPillTone.WARNING
    "completed" -> KiraPillTone.SUCCESS
    "failed" -> KiraPillTone.DANGER
    else -> KiraPillTone.NEUTRAL
}

fun effectiveThreadStatus(chat: ChatListItemUi): String = when {
    chat.hasPendingApproval || chat.threadStatus == "waiting_approval" -> "waiting_approval"
    chat.streaming || chat.activeRunLabel != null -> "running"
    // Only trust persisted `threadStatus == "running"` when a newly spawned thread has not yet
    // produced messages; once messages exist and nothing is actively streaming or detached, never
    // let a stale DB marker surface a stuck "Running" badge.
    chat.threadStatus == "running" && !chat.hasMessages -> "running"
    chat.threadStatus == "failed" -> "failed"
    chat.threadStatus == "completed" -> "completed"
    else -> "idle"
}

/**
 * Instant 1-tap Thread Directory sheet: searchable, filterable list of all focused threads
 * (both auto-spawned from Main Kira and user-created), plus 1-tap jump to Main Kira or `+ New Thread`.
 */
@Composable
fun ThreadDirectorySheet(
    chats: List<ChatListItemUi>,
    activeChatId: String?,
    onSelectChat: (String) -> Unit,
    onNewThread: () -> Unit,
    onOpenHome: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = Kira.colors
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ThreadDirectoryFilter.ALL) }

    val homeChat = remember(chats) { chats.firstOrNull { it.isHome } }
    val focusedThreads = remember(chats, query, filter) {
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

    KiraSheet(onDismiss = onDismiss, modifier = Modifier.testTag("threads.directory.sheet")) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(Res.string.threads_title),
                    style = Kira.typography.title,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                KiraButton(
                    text = stringResource(Res.string.threads_new),
                    icon = KiraIconKind.PLUS,
                    onClick = {
                        onNewThread()
                        close()
                    },
                    modifier = Modifier.testTag("threads.directory.new"),
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.dismiss),
                    onClick = close,
                    sizeDp = 34,
                    modifier = Modifier.testTag("threads.directory.close"),
                )
            }

            KiraTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(Res.string.threads_search_placeholder),
                leadingIcon = KiraIconKind.SEARCH,
                singleLine = true,
                inputModifier = Modifier.testTag("threads.directory.search"),
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val filterChips = listOf(
                    ThreadDirectoryFilter.ALL to stringResource(Res.string.threads_filter_all),
                    ThreadDirectoryFilter.RUNNING to stringResource(Res.string.threads_filter_running),
                    ThreadDirectoryFilter.WAITING_APPROVAL to stringResource(Res.string.threads_filter_waiting),
                    ThreadDirectoryFilter.COMPLETED to stringResource(Res.string.threads_filter_completed),
                )
                filterChips.forEach { (f, label) ->
                    KiraChip(
                        label = label,
                        selected = filter == f,
                        onClick = { filter = f },
                        modifier = Modifier.testTag("threads.filter.${f.key}"),
                    )
                }
            }

            if (homeChat != null && query.isBlank() && filter == ThreadDirectoryFilter.ALL) {
                val homeSelected = activeChatId == homeChat.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (homeSelected) colors.navPill.copy(alpha = 0.14f) else colors.surfaceVariant)
                        .kiraClickable(
                            shape = RoundedCornerShape(12.dp),
                            role = Role.Button,
                            contentDescriptionText = stringResource(Res.string.chat_main_kira),
                            selectedState = homeSelected,
                            onClick = {
                                onOpenHome()
                                close()
                            },
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("threads.directory.home"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    KiraVectorIcon(kind = KiraIconKind.SPARKLES, tint = colors.primary, size = 18.dp)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = localizedChatTitle(homeChat.title, isHome = true),
                            style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                        )
                        if (homeChat.preview.isNotBlank()) {
                            Text(
                                text = homeChat.preview,
                                style = Kira.typography.caption,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    KiraVectorIcon(kind = KiraIconKind.CHEVRON_RIGHT, tint = colors.onSurfaceVariant, size = 16.dp)
                }
                KiraDivider()
            }

            if (focusedThreads.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(Res.string.threads_empty),
                        style = Kira.typography.caption,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.testTag("threads.directory.empty"),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("threads.directory.list"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(
                        items = focusedThreads,
                        key = { it.id },
                        contentType = { "thread-row" },
                    ) { thread ->
                        val selected = activeChatId == thread.id
                        val status = effectiveThreadStatus(thread)
                        val snippet = richChatPreview(thread.summaryReceipt?.takeIf { it.isNotBlank() } ?: thread.preview)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) colors.navPill.copy(alpha = 0.14f) else colors.surfaceVariant)
                                .kiraClickable(
                                    shape = RoundedCornerShape(12.dp),
                                    role = Role.Button,
                                    contentDescriptionText = localizedChatTitle(thread.title),
                                    selectedState = selected,
                                    onClick = {
                                        onSelectChat(thread.id)
                                        close()
                                    },
                                )
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .testTag("threads.directory.item.${thread.id}"),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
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
                                        showDot = status == "running" || status == "waiting_approval",
                                    )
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
            }
        }
    }
}
