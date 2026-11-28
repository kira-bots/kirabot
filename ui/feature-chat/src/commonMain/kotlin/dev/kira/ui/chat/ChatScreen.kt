package dev.kira.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraComposerBox
import dev.kira.ui.designsystem.components.KiraErrorBanner
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraLogoMark
import dev.kira.ui.designsystem.components.KiraMessageBubble
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraRadius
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
data class ChatStarterCardUi(
    val title: String,
    val subtitle: String,
    val prompt: String,
    val icon: KiraIconKind,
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

/**
 * Flagship production agentic Chat canvas (T-R1-UI-04, T-R1-UI-05):
 * - Slim model/route status bar (centered reading width <= 780dp on wide screens).
 * - Editorial hero welcome canvas with 2x2 agentic capability cards when empty.
 * - Clean editorial conversation thread with user pill bubbles + assistant logo/citations.
 * - Floating unified pill composer with Attach, Web search toggle, Voice trigger, and Send/Stop.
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
    onAttach: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    val lang = LocalKiraLanguage.current
    var draft by rememberSaveable { mutableStateOf("") }
    var webSearchEnabled by rememberSaveable { mutableStateOf(false) }

    val starterCards = if (lang == KiraLanguage.AR) {
        listOf(
            ChatStarterCardUi("تلخيص واستخلاص", "لخّص مستنداتك أو ملاحظاتك بدقة", "لخّص النقاط الرئيسية في: ", KiraIconKind.SPARKLES),
            ChatStarterCardUi("فحص أجهزة T3", "استعرض المهام الجارية وما تغيّر", "ما الذي تغيّر في خيوط T3 النشطة؟", KiraIconKind.TERMINAL),
            ChatStarterCardUi("ترجمة عربية / إنجليزية", "صياغة طبيعية ثنائية اللغة", "ترجم بصياغة احترافية: ", KiraIconKind.TRANSLATE),
            ChatStarterCardUi("تنظيم يومي", "التقويم والتذكيرات والالتزامات", "رتّب جدول اليوم والتذكيرات القادمة", KiraIconKind.CLOCK),
        )
    } else {
        listOf(
            ChatStarterCardUi("Summarize & distill", "Extract decisions from notes or PDFs", "Summarize the key points from: ", KiraIconKind.SPARKLES),
            ChatStarterCardUi("Check T3 machines", "Inspect running agent threads & deltas", "What changed across my active T3 threads?", KiraIconKind.TERMINAL),
            ChatStarterCardUi("Translate AR / EN", "Natural bilingual Arabic & English", "Translate naturally between English and Arabic: ", KiraIconKind.TRANSLATE),
            ChatStarterCardUi("Plan my day", "Review calendar, reminders & nudges", "What is on my schedule and reminders today?", KiraIconKind.CLOCK),
        )
    }

    Column(
        modifier = modifier.fillMaxSize().background(Kira.colors.surface).testTag("chat.root"),
    ) {
        // Slim editorial header strip: model route pill + space status + new chat
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = KiraSpacing.l, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KiraStatusPill(
                    text = state.activeRouteLabel,
                    tone = KiraPillTone.ACCENT,
                    showDot = true,
                    modifier = Modifier.testTag("chat.route"),
                )
                KiraStatusPill(
                    text = state.activeSpace,
                    tone = KiraPillTone.NEUTRAL,
                    modifier = Modifier.testTag("chat.space.${state.activeSpace}"),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(KiraRadius.xl))
                        .clickable(onClick = onNewChat)
                        .testTag("chat.new"),
                    shape = RoundedCornerShape(KiraRadius.xl),
                    color = Kira.colors.surfaceElevated,
                    border = BorderStroke(1.dp, Kira.colors.borderSubtle),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        KiraVectorIcon(kind = KiraIconKind.PLUS, tint = Kira.colors.onSurface, size = 14.dp)
                        Text(
                            text = strings.newChat,
                            style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = Kira.colors.onSurface,
                        )
                    }
                }
            }
        }

        // Subtle divider below header
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Kira.colors.borderSubtle))

        // Centered reading & composer column (max 780dp on wide desktop monitors)
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 780.dp)
                    .padding(horizontal = KiraSpacing.l, vertical = KiraSpacing.m),
                verticalArrangement = Arrangement.spacedBy(KiraSpacing.m),
            ) {
                state.errorBanner?.let { err ->
                    KiraErrorBanner(err, retryLabel = strings.retry, onRetry = onRetry, modifier = Modifier.testTag("chat.error"))
                }

                if (state.messages.isEmpty()) {
                    // Centered flagship agentic hero welcome canvas
                    BoxWithConstraints(
                        modifier = Modifier.weight(1f).fillMaxWidth().testTag("chat.empty"),
                        contentAlignment = Alignment.Center,
                    ) {
                        val compact = maxWidth < 500.dp
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(if (compact) 16.dp else 22.dp),
                        ) {
                            KiraLogoMark(size = if (compact) 46.dp else 54.dp)
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = if (lang == KiraLanguage.AR) "كيف يمكنني مساعدتك اليوم؟" else "How can I help you today?",
                                    style = Kira.typography.display,
                                    color = Kira.colors.onSurface,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = if (lang == KiraLanguage.AR) {
                                        "مساعدك الشخصي المشفّر محلياً · الذاكرة · أجهزة T3 · الصوت المباشر"
                                    } else {
                                        "Private local-first agent · Memory · T3 Machines · Live Voice"
                                    },
                                    style = Kira.typography.label,
                                    color = Kira.colors.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }

                            // 2x2 interactive agentic starter cards
                            Column(
                                modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                starterCards.chunked(2).forEach { pair ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        pair.forEach { card ->
                                            StarterActionCard(
                                                card = card,
                                                onClick = { draft = card.prompt },
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth().testTag("chat.messages"),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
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

                // Floating unified pill composer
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
                )

                // Subtle local-first encryption footer note (desktop & spacious mobile)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KiraVectorIcon(kind = KiraIconKind.SHIELD, tint = Kira.colors.onSurfaceVariant.copy(alpha = 0.7f), size = 12.dp)
                    Spacer(Modifier.size(6.dp))
                    Text(
                        text = if (lang == KiraLanguage.AR) "تخزين مشفّر محلياً · اتصال مباشر فقط بالوجهات المعتمدة" else "Encrypted local store · Egress restricted to approved destinations",
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant.copy(alpha = 0.75f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun StarterActionCard(
    card: ChatStarterCardUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(KiraRadius.l)
    Surface(
        modifier = modifier
            .clip(shape)
            .clickable(onClick = onClick)
            .semantics { role = Role.Button },
        shape = shape,
        color = Kira.colors.surfaceVariant,
        border = BorderStroke(1.dp, Kira.colors.borderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Kira.colors.primary.copy(alpha = if (Kira.colors.isDark) 0.16f else 0.10f))
                    .border(1.dp, Kira.colors.primary.copy(alpha = 0.25f), RoundedCornerShape(9.dp)),
                contentAlignment = Alignment.Center,
            ) {
                KiraVectorIcon(kind = card.icon, tint = Kira.colors.primary, size = 15.dp)
            }
            Text(
                text = card.title,
                style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                color = Kira.colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = card.subtitle,
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
