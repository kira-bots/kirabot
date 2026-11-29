package dev.kira.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.designsystem.components.KiraAuraOrb
import dev.kira.ui.designsystem.components.KiraComposerBox
import dev.kira.ui.designsystem.components.KiraErrorBanner
import dev.kira.ui.designsystem.components.KiraExploreRow
import dev.kira.ui.designsystem.components.KiraGlassTile
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraMessageBubble
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraVectorIcon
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
data class ChatStarterCardUi(
    val title: String,
    val subtitle: String,
    val prompt: String,
    val icon: KiraIconKind,
    val opensVoice: Boolean = false,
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
 * Flagship atmospheric AI Chat canvas inspired by modern consumer AI assistants (T-R1-UI-04, T-R1-UI-05):
 * - Hero welcome screen with luminous 3D [KiraAuraOrb], two-tone editorial greeting, 2x2 glass capability
 *   tiles, and Recent Chats / Explore rows.
 * - Clean editorial thread view with user tinted pills, assistant mini-orb avatar, and syntax code blocks.
 * - Floating capsule composer with Attach, Web toggle, gradient Live Voice trigger, and circular Send/Stop.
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
    onOpenMemory: () -> Unit = {},
    onOpenMachines: () -> Unit = {},
    onAttach: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    val lang = LocalKiraLanguage.current
    val colors = Kira.colors
    var draft by rememberSaveable { mutableStateOf("") }
    var webSearchEnabled by rememberSaveable { mutableStateOf(false) }

    val starterCards = if (lang == KiraLanguage.AR) {
        listOf(
            ChatStarterCardUi("تلخيص وتحليل", "استخلص القرارات من الملاحظات والملفات", "لخّص النقاط الرئيسية في: ", KiraIconKind.SPARKLES),
            ChatStarterCardUi("المساعد الصوتي", "محادثة صوتية فورية بزمن استجابة منخفض", "", KiraIconKind.VOICE, opensVoice = true),
            ChatStarterCardUi("أجهزة T3", "راقب مهام الوكلاء وما تغيّر للتو", "ما الذي تغيّر في خيوط T3 النشطة؟", KiraIconKind.TERMINAL),
            ChatStarterCardUi("تنظيم اليوم", "جدولك والتذكيرات والالتزامات", "رتّب جدول اليوم والتذكيرات القادمة", KiraIconKind.CLOCK),
        )
    } else {
        listOf(
            ChatStarterCardUi("Analyze", "Notes, PDFs, images & research", "Summarize and extract key decisions from: ", KiraIconKind.SPARKLES),
            ChatStarterCardUi("Live Voice", "Real-time duplex voice session", "", KiraIconKind.VOICE, opensVoice = true),
            ChatStarterCardUi("T3 Agents", "Check running threads & deltas", "What changed across my active T3 threads?", KiraIconKind.TERMINAL),
            ChatStarterCardUi("Daily Plan", "Schedule, reminders & nudges", "What is on my schedule and reminders today?", KiraIconKind.CLOCK),
        )
    }

    val tileAccents = listOf(
        colors.primary,
        colors.glowTertiary,
        colors.accent,
        colors.warning,
    )

    Box(
        modifier = modifier.fillMaxSize().testTag("chat.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 780.dp)
                .padding(horizontal = KiraSpacing.l),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Compact floating context strip: active model route + new chat button
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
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
                    if (state.messages.isNotEmpty()) {
                        KiraStatusPill(
                            text = state.activeSpace,
                            tone = KiraPillTone.NEUTRAL,
                            modifier = Modifier.testTag("chat.space.${state.activeSpace}"),
                        )
                    }
                }
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onNewChat)
                        .testTag("chat.new"),
                    shape = RoundedCornerShape(999.dp),
                    color = if (colors.isDark) colors.surfaceElevated.copy(alpha = 0.85f) else colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        KiraVectorIcon(kind = KiraIconKind.PLUS, tint = colors.onSurface, size = 14.dp)
                        Text(
                            text = strings.newChat,
                            style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                        )
                    }
                }
            }

            state.errorBanner?.let { err ->
                KiraErrorBanner(err, retryLabel = strings.retry, onRetry = onRetry, modifier = Modifier.testTag("chat.error"))
            }

            if (state.messages.isEmpty()) {
                // Hero welcome dashboard (inspired by Images 1, 2, 3 & 4)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .testTag("chat.empty"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Spacer(Modifier.height(4.dp))

                    // Signature glowing 3D iridescent AI orb
                    KiraAuraOrb(size = 80.dp, active = false)

                    // Two-tone editorial greeting (Image 1 & 2 signature typography)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = if (lang == KiraLanguage.AR) "أهلاً بك!" else "Welcome!",
                            style = Kira.typography.display.copy(
                                fontSize = 30.sp,
                                lineHeight = 36.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = colors.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = if (lang == KiraLanguage.AR) "كيف يمكنني مساعدتك اليوم؟" else "How can I help you today?",
                            style = Kira.typography.display.copy(
                                fontSize = 24.sp,
                                lineHeight = 30.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            color = if (colors.isDark) colors.accent else colors.primary,
                            textAlign = TextAlign.Center,
                        )
                    }

                    // 2x2 Glassmorphic capability grid (Images 1 & 4)
                    Column(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        starterCards.chunked(2).forEachIndexed { rowIdx, pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                pair.forEachIndexed { colIdx, card ->
                                    val accent = tileAccents[(rowIdx * 2 + colIdx) % tileAccents.size]
                                    KiraGlassTile(
                                        title = card.title,
                                        subtitle = card.subtitle,
                                        icon = card.icon,
                                        accentColor = accent,
                                        onClick = {
                                            if (card.opensVoice) onOpenVoice() else draft = card.prompt
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }

                    // Recent chats or Explore rows (Images 1, 4 & 6)
                    Column(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (state.chats.isNotEmpty()) {
                                    if (lang == KiraLanguage.AR) "المحادثات الأخيرة" else "Recent Chats"
                                } else {
                                    if (lang == KiraLanguage.AR) "استكشف" else "Explore"
                                },
                                style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurface,
                            )
                            Text(
                                text = if (lang == KiraLanguage.AR) "مشفّر محلياً" else "Local · Private",
                                style = Kira.typography.caption,
                                color = colors.onSurfaceVariant,
                            )
                        }

                        if (state.chats.isNotEmpty()) {
                            state.chats.take(3).forEach { chat ->
                                KiraExploreRow(
                                    title = chat.title.ifBlank { "Untitled chat" },
                                    subtitle = chat.preview.ifBlank { chat.spaceName },
                                    icon = KiraIconKind.CHAT,
                                    accentColor = colors.primary,
                                    onClick = { onSelectChat(chat.id) },
                                )
                            }
                        } else {
                            KiraExploreRow(
                                title = if (lang == KiraLanguage.AR) "ذاكرتك الشخصية" else "Personal Memory Vault",
                                subtitle = if (lang == KiraLanguage.AR) "تفضيلات وحقائق موثّقة ومعزولة" else "Verified preferences & bilingual search",
                                icon = KiraIconKind.MEMORY,
                                accentColor = colors.primary,
                                onClick = onOpenMemory,
                            )
                            KiraExploreRow(
                                title = if (lang == KiraLanguage.AR) "أجهزة T3 البرمجية" else "T3 Remote Workspaces",
                                subtitle = if (lang == KiraLanguage.AR) "مراقبة خيوط الوكلاء والتعديلات" else "Monitor coding agents & review deltas",
                                icon = KiraIconKind.MACHINES,
                                accentColor = colors.accent,
                                onClick = onOpenMachines,
                            )
                        }
                    }

                    Spacer(Modifier.height(4.dp))
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag("chat.messages"),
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
                }
            }

            // Floating capsule composer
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
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
    }
}
