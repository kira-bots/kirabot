@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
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
    val hasMessages: Boolean = preview.isNotBlank(),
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
    val issue: ChatIssue? = null,
    val quickTemplates: List<String> = listOf("Summarize", "Translate AR/EN", "Draft reply"),
)

enum class ChatIssue(val english: String, val arabic: String) {
    STORE_UNAVAILABLE(
        "Kira couldn't open your encrypted vault. Unlock your device or system keychain, then retry.",
        "تعذّر فتح خزنتك المشفّرة. افتح قفل الجهاز أو مخزن المفاتيح ثم أعد المحاولة.",
    ),
    STORE_KEY_MISSING(
        "Your vault's encryption key is missing. If the key becomes available again, retry to reopen the vault.",
        "مفتاح تشفير الخزنة غير متاح. إذا استعدت المفتاح، أعد المحاولة لفتح الخزنة.",
    ),
    STORE_UPDATE_REQUIRED(
        "This vault was opened by a newer version of Kira. Update Kira to continue.",
        "فُتحت هذه الخزنة بإصدار أحدث من كيرا. حدّث التطبيق للمتابعة.",
    ),
    STORE_MIGRATION_FAILED(
        "Kira couldn't update the vault. Restart the app or retry to open it again.",
        "تعذّر تحديث الخزنة. أعد تشغيل التطبيق أو حاول فتحها مجدداً.",
    ),
    STORE_KEY_UNREADABLE(
        "The key for your encrypted vault couldn't be read. Retry; Kira hasn't changed or deleted your data.",
        "تعذّرت قراءة مفتاح خزنتك المشفّرة. أعد المحاولة؛ لم يغيّر كيرا بياناتك ولم يحذفها.",
    ),
    STORE_FAILED(
        "Kira couldn't open your encrypted vault. Retry; your data hasn't been changed.",
        "تعذّر على كيرا فتح خزنتك المشفّرة. أعد المحاولة؛ لم تتغيّر بياناتك.",
    ),
    PROVIDER_SETTINGS(
        "Check your model provider and account in Settings before trying again.",
        "تحقّق من مزوّد النموذج وحسابك في الإعدادات قبل إعادة المحاولة.",
    ),
    NETWORK("Couldn't connect. Check your connection and retry.", "تعذّر الاتصال. تحقّق من اتصالك ثم أعد المحاولة."),
    RATE_LIMIT("The provider is busy. Wait a moment, then retry.", "المزوّد مشغول. انتظر قليلاً ثم أعد المحاولة."),
    SEND_FAILED("Kira couldn't complete the response. Try again.", "تعذّر إكمال الرد. أعد المحاولة."),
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
    onAttach: (() -> Unit)? = null,
    showRecentChats: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    val lang = LocalKiraLanguage.current
    val isAr = lang == KiraLanguage.AR
    val colors = Kira.colors
    var draft by rememberSaveable(state.activeChatId, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val composerFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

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

            state.issue?.let { issue ->
                Spacer(Modifier.height(8.dp))
                val action = when (issue) {
                    ChatIssue.STORE_UPDATE_REQUIRED -> null
                    ChatIssue.PROVIDER_SETTINGS -> strings.settingsTitle to onOpenSettings
                    else -> strings.retry to onRetry
                }
                KiraErrorBanner(
                    message = if (isAr) issue.arabic else issue.english,
                    retryLabel = action?.first,
                    onRetry = action?.second,
                    modifier = Modifier.testTag("chat.error"),
                )
            }

            if (state.messages.isEmpty()) {
                val visibleRecents = if (showRecentChats) {
                    state.chats.filter { it.hasMessages || it.pinned }.take(5)
                } else {
                    emptyList()
                }
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("chat.empty"),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    val viewportHeight = maxHeight
                    Column(
                        modifier = Modifier
                            .widthIn(max = 520.dp)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .heightIn(min = viewportHeight)
                            .padding(vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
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
                                        chat.title.isBlank() || (isAr && chat.title.equals("New chat", ignoreCase = true)) ->
                                            if (isAr) "محادثة جديدة" else "Untitled conversation"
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
                }
            } else {
                val listState = rememberLazyListState()
                LaunchedEffect(state.activeChatId, state.messages.size) {
                    if (listState.firstVisibleItemIndex <= 1) listState.scrollToItem(0)
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("chat.messages"),
                    reverseLayout = true,
                    contentPadding = PaddingValues(top = 8.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(state.messages.asReversed(), key = { it.id }) { msg ->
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
                voiceLabel = strings.tabVoice,
                inputModifier = Modifier.focusRequester(composerFocus),
                onOpenVoice = onOpenVoice,
                onAttach = onAttach,
                streaming = state.streaming,
                onSend = {
                    val text = draft.text.trim()
                    if (text.isNotEmpty()) {
                        draft = TextFieldValue()
                        onSend(text)
                    }
                },
                onStop = onStop,
                modifier = Modifier.padding(top = 6.dp, bottom = 6.dp),
            )
        }
    }
}
