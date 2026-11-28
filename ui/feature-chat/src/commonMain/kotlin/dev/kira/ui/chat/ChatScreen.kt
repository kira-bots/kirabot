package dev.kira.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraErrorBanner
import dev.kira.ui.designsystem.components.KiraMessageBubble
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing

@Immutable
data class ChatListItemUi(
    val id: String,
    val title: String,
    val spaceName: String,
    val pinned: Boolean = false,
    val preview: String = "",
)

@Immutable
data class ChatMessageUi(
    val id: String,
    val roleLabel: String,
    val isUser: Boolean,
    val text: String,
    val stateLabel: String? = null,
    val citations: List<String> = emptyList(),
)

@Immutable
data class ChatScreenState(
    val spaceNames: List<String> = listOf("Personal"),
    val activeSpace: String = "Personal",
    val chats: List<ChatListItemUi> = emptyList(),
    val activeChatId: String? = null,
    val activeRouteLabel: String = "Auto (Main)",
    val messages: List<ChatMessageUi> = emptyList(),
    val streaming: Boolean = false,
    val errorBanner: String? = null,
    val quickTemplates: List<String> = listOf("Summarize", "Translate AR/EN", "Draft reply"),
)

/**
 * Chat list + conversation screen with space switcher, quick-action templates, streaming status,
 * stop/retry, and composer (T-R1-UI-04, T-R1-UI-05).
 */
@Composable
fun ChatScreen(
    state: ChatScreenState,
    onSelectSpace: (String) -> Unit,
    onSelectChat: (String) -> Unit,
    onNewChat: () -> Unit,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    var draft by rememberSaveable { mutableStateOf("") }

    Column(
        modifier = modifier.fillMaxSize().padding(KiraSpacing.l).testTag("chat.root"),
        verticalArrangement = Arrangement.spacedBy(KiraSpacing.m),
    ) {
        // Space switcher + new chat
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s),
            ) {
                items(state.spaceNames, key = { it }) { space ->
                    KiraChip(
                        label = space,
                        selected = space == state.activeSpace,
                        onClick = { onSelectSpace(space) },
                        modifier = Modifier.testTag("chat.space.$space"),
                    )
                }
            }
            KiraButton(strings.newChat, onClick = onNewChat, style = KiraButtonStyle.Secondary, modifier = Modifier.testTag("chat.new"))
        }

        // Route pill + chat selector strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KiraStatusPill(state.activeRouteLabel, modifier = Modifier.testTag("chat.route"))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                items(state.chats, key = { it.id }) { chat ->
                    KiraChip(
                        label = chat.title,
                        selected = chat.id == state.activeChatId,
                        onClick = { onSelectChat(chat.id) },
                        modifier = Modifier.testTag("chat.item.${chat.id}"),
                    )
                }
            }
        }

        state.errorBanner?.let { err ->
            KiraErrorBanner(err, retryLabel = strings.retry, onRetry = onRetry, modifier = Modifier.testTag("chat.error"))
        }

        // Message list
        if (state.messages.isEmpty()) {
            KiraEmptyState(
                title = strings.appName,
                subtitle = strings.composerPlaceholder,
                modifier = Modifier.weight(1f).testTag("chat.empty"),
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().testTag("chat.messages"),
                verticalArrangement = Arrangement.spacedBy(KiraSpacing.s),
            ) {
                items(state.messages, key = { it.id }) { msg ->
                    KiraMessageBubble(
                        roleLabel = msg.roleLabel,
                        text = msg.text,
                        isUser = msg.isUser,
                        stateLabel = msg.stateLabel,
                        citations = msg.citations,
                        modifier = Modifier.testTag("chat.msg.${msg.id}"),
                    )
                }
            }
        }

        // Quick-action templates
        if (state.quickTemplates.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                items(state.quickTemplates, key = { it }) { tpl ->
                    KiraChip(label = tpl, selected = false, onClick = { draft = "$tpl: $draft" })
                }
            }
        }

        // Composer
        KiraCard {
            KiraTextField(
                value = draft,
                onValueChange = { draft = it },
                placeholder = strings.composerPlaceholder,
                modifier = Modifier.testTag("chat.composer.input"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.streaming) {
                    KiraButton(strings.stop, onClick = onStop, style = KiraButtonStyle.Destructive, modifier = Modifier.testTag("chat.composer.stop"))
                } else {
                    KiraButton(
                        text = strings.send,
                        onClick = {
                            val text = draft.trim()
                            if (text.isNotEmpty()) {
                                draft = ""
                                onSend(text)
                            }
                        },
                        enabled = draft.isNotBlank(),
                        modifier = Modifier.testTag("chat.composer.send"),
                    )
                }
            }
        }
    }
}
