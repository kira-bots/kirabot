@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraActionBanner
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraComposerBox
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraErrorBanner
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraListRow
import dev.kira.ui.designsystem.components.KiraLogoMark
import dev.kira.ui.designsystem.components.KiraMessageBubble
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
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
    val activeRouteLabel: String = "Auto · Main",
    val messages: List<ChatMessageUi> = emptyList(),
    val streaming: Boolean = false,
    val errorBanner: String? = null,
    val quickTemplates: List<String> = listOf("Summarize", "Translate AR/EN", "Draft reply"),
)

private data class PromptShortcut(
    val label: String,
    val prompt: String,
    val icon: KiraIconKind,
)

/**
 * Clean, conversation-first Chat experience (T-R1-UI-04, T-R1-UI-05):
 * - Honest warning strip when no model route is configured (guides directly to Settings).
 * - Calm, restrained empty state with small brand mark, proportional greeting, compact inline
 *   prompt chips, and directly accessible borderless Recent Conversations list.
 * - Clean editorial thread view with minimal header and lightweight single-row composer.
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
    onOpenVoice: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onAttach: () -> Unit = {},
    showRecentChats: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    val lang = LocalKiraLanguage.current
    val colors = Kira.colors
    var draft by rememberSaveable { mutableStateOf("") }
    var webSearchEnabled by rememberSaveable { mutableStateOf(false) }

    val noModelConfigured = state.activeRouteLabel.contains("no model", ignoreCase = true) ||
        state.activeRouteLabel.contains("not configured", ignoreCase = true)

    val shortcuts = if (lang == KiraLanguage.AR) {
        listOf(
            PromptShortcut("تلخيص", "لخّص النقاط الأساسية في: ", KiraIconKind.SPARKLES),
            PromptShortcut("ترجمة عربي/إنجليزي", "ترجم بصياغة طبيعية: ", KiraIconKind.TRANSLATE),
            PromptShortcut("حالة الوكلاء", "ما الذي تغيّر في مهامي النشطة؟", KiraIconKind.TERMINAL),
            PromptShortcut("جدول اليوم", "ما مواعيدي وتذكيراتي اليوم؟", KiraIconKind.CLOCK),
        )
    } else {
        listOf(
            PromptShortcut("Summarize", "Summarize the key points from: ", KiraIconKind.SPARKLES),
            PromptShortcut("Translate AR/EN", "Translate naturally between English and Arabic: ", KiraIconKind.TRANSLATE),
            PromptShortcut("Agent updates", "What changed across my active agent threads?", KiraIconKind.TERMINAL),
            PromptShortcut("Plan today", "What is on my schedule and reminders today?", KiraIconKind.CLOCK),
        )
    }

    Box(
        modifier = modifier.fillMaxSize().testTag("chat.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .padding(horizontal = KiraSpacing.l),
        ) {
            // Subtle context bar: active model (or warning banner if unconfigured) + new chat when in thread
            if (noModelConfigured) {
                Spacer(Modifier.height(8.dp))
                KiraActionBanner(
                    text = if (lang == KiraLanguage.AR) "لم يتم إعداد نموذج محادثة بعد" else "Connect a model provider to start chatting",
                    actionLabel = if (lang == KiraLanguage.AR) "إعداد" else "Set up",
                    tone = KiraPillTone.WARNING,
                    onClick = onOpenSettings,
                    modifier = Modifier.testTag("chat.route"),
                )
            } else if (state.messages.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${state.activeRouteLabel} · ${state.activeSpace}",
                        style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("chat.route"),
                    )
                    KiraCircleIconButton(
                        icon = KiraIconKind.PLUS,
                        contentDescriptionText = strings.newChat,
                        onClick = onNewChat,
                        sizeDp = 30,
                        modifier = Modifier.testTag("chat.new"),
                    )
                }
            }

            state.errorBanner?.let { err ->
                Spacer(Modifier.height(8.dp))
                KiraErrorBanner(err, retryLabel = strings.retry, onRetry = onRetry, modifier = Modifier.testTag("chat.error"))
            }

            if (state.messages.isEmpty()) {
                // Clean, calm conversation-first home view
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .testTag("chat.empty"),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    // Centered minimal prompt area
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 36.dp, bottom = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        KiraLogoMark(size = 32.dp)
                        Text(
                            text = if (lang == KiraLanguage.AR) "كيف يمكنني مساعدتك؟" else "What can I help with?",
                            style = Kira.typography.display,
                            color = colors.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp).padding(top = 4.dp),
                        ) {
                            shortcuts.forEachIndexed { idx, item ->
                                KiraChip(
                                    label = item.label,
                                    selected = false,
                                    onClick = { draft = item.prompt },
                                    icon = item.icon,
                                    modifier = Modifier.testTag("chat.shortcut.$idx"),
                                )
                            }
                        }
                    }

                    // Directly accessible borderless Recent Conversations list on mobile
                    if (showRecentChats && state.chats.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (lang == KiraLanguage.AR) "المحادثات الأخيرة" else "Recent",
                                    style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurfaceVariant,
                                )
                                Text(
                                    text = if (lang == KiraLanguage.AR) "بحث" else "Search all",
                                    style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                    color = colors.primary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable(onClick = onOpenSearch)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            KiraDivider()
                            state.chats.take(5).forEachIndexed { idx, chat ->
                                KiraListRow(
                                    title = chat.title.ifBlank { "Untitled conversation" },
                                    subtitle = chat.preview.ifBlank { chat.spaceName },
                                    leadingIcon = KiraIconKind.CHAT,
                                    showChevron = true,
                                    onClick = { onSelectChat(chat.id) },
                                )
                                if (idx < state.chats.take(5).lastIndex) {
                                    KiraDivider()
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .testTag("chat.messages"),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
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
                    item { Spacer(Modifier.height(8.dp)) }
                }
            }

            // Sleek, lightweight single-row composer (no oversized rectangular box)
            KiraComposerBox(
                value = draft,
                onValueChange = { draft = it },
                placeholder = strings.composerPlaceholder,
                sendLabel = strings.send,
                stopLabel = strings.stop,
                attachLabel = strings.attach,
                webSearchEnabled = webSearchEnabled,
                onToggleWebSearch = { webSearchEnabled = !webSearchEnabled },
                onOpenVoice = onOpenVoice,
                onAttach = onAttach,
                streaming = state.streaming,
                onSend = {
                    val text = draft.trim()
                    if (text.isNotEmpty()) {
                        draft = ""
                        onSend(text)
                    }
                },
                onStop = onStop,
                modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
            )
        }
    }
}
