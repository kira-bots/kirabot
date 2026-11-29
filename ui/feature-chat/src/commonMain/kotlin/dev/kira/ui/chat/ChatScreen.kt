@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.chat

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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import dev.kira.ui.designsystem.components.kiraClickable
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
    val attachments: List<String> = emptyList(),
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
 * Balanced, conversation-first Chat experience (T-R1-UI-04, T-R1-UI-05):
 * - Vertically balanced empty state that adapts cleanly to first launch vs. populated history.
 * - Full Markdown, code blocks, citations, attachments, and streaming support in active threads.
 * - Sleek single-row pill composer anchored cleanly above the floating navigation bar.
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
    val isAr = lang == KiraLanguage.AR
    val colors = Kira.colors
    var draft by rememberSaveable { mutableStateOf("") }
    var webSearchEnabled by rememberSaveable { mutableStateOf(false) }

    val noModelConfigured = state.activeRouteLabel.contains("no model", ignoreCase = true) ||
        state.activeRouteLabel.contains("not configured", ignoreCase = true)

    val shortcuts = if (isAr) {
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

    val listState = rememberLazyListState()
    LaunchedEffect(state.activeChatId) {
        draft = ""
    }
    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    Box(
        modifier = modifier.fillMaxSize().testTag("chat.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 780.dp)
                .padding(horizontal = KiraSpacing.l),
        ) {
            // Honest warning banner when no model is configured (never a green pill)
            if (noModelConfigured) {
                Spacer(Modifier.height(8.dp))
                KiraActionBanner(
                    text = if (isAr) "اربط مزوّد نموذج لبدء المحادثة" else "Connect a model provider to start chatting",
                    actionLabel = if (isAr) "إعداد" else "Set up",
                    tone = KiraPillTone.WARNING,
                    onClick = onOpenSettings,
                    modifier = Modifier.testTag("chat.route"),
                )
            } else if (state.messages.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${state.activeRouteLabel} · ${if (isAr && state.activeSpace.equals("Personal", true)) "شخصي" else state.activeSpace}",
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
                val visibleRecents = if (showRecentChats) state.chats.take(5) else emptyList()
                // Balanced vertical composition: centered prompt stage + grounded Recent list above composer
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .testTag("chat.empty"),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = if (visibleRecents.isEmpty()) 96.dp else 44.dp, bottom = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        KiraLogoMark(size = 36.dp)
                        Text(
                            text = if (isAr) "كيف يمكنني مساعدتك اليوم؟" else "What can I help with?",
                            style = Kira.typography.display,
                            color = colors.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = if (isAr) {
                                "اسأل أي شيء، لخّص ملفاتك، أو تابع مهام وكلائك."
                            } else {
                                "Ask anything, summarize notes, or check on your coding agents."
                            },
                            style = Kira.typography.caption,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.widthIn(max = 320.dp),
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp).padding(top = 6.dp),
                        ) {
                            shortcuts.forEachIndexed { idx, item ->
                                KiraChip(
                                    label = item.label,
                                    selected = draft == item.prompt,
                                    onClick = { draft = item.prompt },
                                    icon = item.icon,
                                    modifier = Modifier.testTag("chat.shortcut.$idx"),
                                )
                            }
                        }
                    }

                    if (visibleRecents.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (isAr) "المحادثات الأخيرة" else "Recent",
                                    style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurfaceVariant,
                                )
                                Text(
                                    text = if (isAr) "عرض الكل" else "Search all",
                                    style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                    color = colors.primary,
                                    modifier = Modifier
                                        .kiraClickable(shape = RoundedCornerShape(6.dp), onClick = onOpenSearch)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            KiraDivider()
                            visibleRecents.forEachIndexed { idx, chat ->
                                val displayTitle = when {
                                    isAr && chat.title.equals("General", ignoreCase = true) -> "عام"
                                    chat.title.isBlank() -> if (isAr) "محادثة جديدة" else "Untitled conversation"
                                    else -> chat.title
                                }
                                val displaySub = chat.preview.ifBlank {
                                    if (isAr && chat.spaceName.equals("Personal", ignoreCase = true)) "شخصي" else chat.spaceName
                                }
                                KiraListRow(
                                    title = displayTitle,
                                    subtitle = displaySub,
                                    leadingIcon = KiraIconKind.CHAT,
                                    showChevron = true,
                                    onClick = { onSelectChat(chat.id) },
                                    modifier = Modifier.testTag("chat.recent.${chat.id}"),
                                )
                                if (idx < visibleRecents.lastIndex) {
                                    KiraDivider()
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .testTag("chat.messages"),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(state.messages, key = { it.id }) { msg ->
                        KiraMessageBubble(
                            roleLabel = if (isAr && msg.roleLabel.equals("Kira", ignoreCase = true)) "كيرا" else msg.roleLabel,
                            text = msg.text,
                            isUser = msg.isUser,
                            stateLabel = msg.stateLabel,
                            citations = msg.citations,
                            attachments = msg.attachments,
                            modifier = Modifier.testTag("chat.msg.${msg.id}"),
                        )
                    }
                    item { Spacer(Modifier.height(10.dp)) }
                }
            }

            // Sleek single-row pill composer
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
                modifier = Modifier.padding(top = 6.dp, bottom = 6.dp),
            )
        }
    }
}
