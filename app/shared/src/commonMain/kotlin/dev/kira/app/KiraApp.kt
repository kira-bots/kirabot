package dev.kira.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.kira.ui.chat.ChatListItemUi
import dev.kira.ui.chat.ChatMessageUi
import dev.kira.ui.chat.ChatScreen
import dev.kira.ui.chat.ChatScreenState
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.gallery.ComponentGallery
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.i18n.ProvideKiraLocale
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing
import dev.kira.ui.designsystem.theme.KiraTheme
import dev.kira.ui.inbox.InboxScreen
import dev.kira.ui.inbox.InboxScreenState
import dev.kira.ui.machines.MachinesScreen
import dev.kira.ui.machines.MachinesScreenState
import dev.kira.ui.mcp.McpScreenState
import dev.kira.ui.mcp.McpServersScreen
import dev.kira.ui.memory.MemoryScreen
import dev.kira.ui.memory.MemoryScreenState
import dev.kira.ui.onboarding.OnboardingScreen
import dev.kira.ui.search.SearchScreen
import dev.kira.ui.search.SearchScreenState
import dev.kira.ui.settings.SettingsScreen
import dev.kira.ui.settings.SettingsScreenState
import dev.kira.ui.voice.VoiceScreen
import dev.kira.ui.voice.VoiceScreenState

/**
 * Root adaptive Kira R1 app shell (T-R1-UI-03..12):
 * - Compact (< 720dp): top header + content + bottom scrollable navigation strip.
 * - Expanded (>= 720dp): persistent left navigation rail + detail pane.
 * - Preserves `kira.root`, `kira.placeholder`, and `kira.open-gallery` tags for CI smoke & gallery qualification.
 */
@Composable
fun KiraApp() {
    var dark by rememberSaveable { mutableStateOf(false) }
    var language by rememberSaveable { mutableStateOf(KiraLanguage.EN) }
    var route by remember { mutableStateOf<KiraRoute>(KiraRoute.Chat()) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var activeSpace by rememberSaveable { mutableStateOf("Personal") }
    var appLockEnabled by rememberSaveable { mutableStateOf(false) }
    var quietHoursEnabled by rememberSaveable { mutableStateOf(false) }
    var voiceActive by rememberSaveable { mutableStateOf(false) }
    val messages = remember { mutableStateListOf<ChatMessageUi>() }

    KiraTheme(dark = dark) {
        ProvideKiraLocale(language) {
            val strings = LocalKiraStrings.current
            if (route is KiraRoute.Gallery) {
                ComponentGallery(onClose = { route = KiraRoute.Chat() })
            } else if (route is KiraRoute.Onboarding) {
                OnboardingScreen(
                    onSelectLanguage = { language = it },
                    onComplete = { route = KiraRoute.Chat() },
                )
            } else {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Kira.colors.surface)
                        .safeDrawingPadding()
                        .testTag("kira.root"),
                ) {
                    val expanded = maxWidth >= 720.dp
                    val tabLabel: (KiraTopTab) -> String = { tab ->
                        when (tab) {
                            KiraTopTab.CHAT -> strings.tabChat
                            KiraTopTab.SEARCH -> strings.tabSearch
                            KiraTopTab.MEMORY -> strings.tabMemory
                            KiraTopTab.MACHINES -> strings.tabMachines
                            KiraTopTab.VOICE -> strings.tabVoice
                            KiraTopTab.INBOX -> strings.tabInbox
                            KiraTopTab.SETTINGS -> strings.tabSettings
                        }
                    }

                    val bodyContent: @Composable (Modifier) -> Unit = { mod ->
                        Box(modifier = mod) {
                            when (route) {
                                is KiraRoute.Chat -> ChatScreen(
                                    state = ChatScreenState(
                                        spaceNames = listOf("Personal", "Work"),
                                        activeSpace = activeSpace,
                                        chats = listOf(ChatListItemUi("default", "General", activeSpace)),
                                        activeChatId = "default",
                                        messages = messages.toList(),
                                    ),
                                    onSelectSpace = { activeSpace = it },
                                    onSelectChat = {},
                                    onNewChat = { messages.clear() },
                                    onSend = { text ->
                                        messages += ChatMessageUi(
                                            id = "u-${messages.size + 1}",
                                            roleLabel = "You",
                                            isUser = true,
                                            text = text,
                                            stateLabel = "queued",
                                        )
                                    },
                                    onStop = {},
                                    onRetry = {},
                                )
                                is KiraRoute.Search -> SearchScreen(
                                    state = SearchScreenState(query = searchQuery),
                                    onQueryChange = { searchQuery = it },
                                    onRoleFilterChange = {},
                                    onToggleAttachmentOnly = {},
                                    onOpenHit = { cid, _ -> route = KiraRoute.Chat(cid) },
                                )
                                KiraRoute.Memory -> MemoryScreen(
                                    state = MemoryScreenState(),
                                    onConfirmMemory = {},
                                    onForgetMemory = {},
                                    onApproveEffect = {},
                                    onApproveEffectAlways = {},
                                    onDenyEffect = {},
                                )
                                is KiraRoute.Machines -> MachinesScreen(
                                    state = MachinesScreenState(),
                                    onAddMachine = {},
                                    onRefreshMachine = {},
                                    onSummarizeThread = { _, _ -> },
                                    onRemoveMachine = {},
                                )
                                KiraRoute.Voice -> VoiceScreen(
                                    state = VoiceScreenState(
                                        sessionState = if (voiceActive) "Listening" else "Idle",
                                        active = voiceActive,
                                        micActive = voiceActive,
                                    ),
                                    onStartSession = { voiceActive = true },
                                    onEndSession = { voiceActive = false },
                                    onBargeIn = {},
                                )
                                KiraRoute.Mcp -> McpServersScreen(
                                    state = McpScreenState(),
                                    onAddServer = {},
                                    onSetPolicy = { _, _, _ -> },
                                    onApproveDigest = { _, _ -> },
                                    onRemoveServer = {},
                                )
                                is KiraRoute.Inbox -> InboxScreen(
                                    state = InboxScreenState(),
                                    onNewReminder = {},
                                    onSnoozeReminder = {},
                                    onDoneReminder = {},
                                    onDismissInbox = {},
                                )
                                KiraRoute.Settings -> SettingsScreen(
                                    state = SettingsScreenState(
                                        darkTheme = dark,
                                        appLockEnabled = appLockEnabled,
                                        quietHoursEnabled = quietHoursEnabled,
                                    ),
                                    onSelectLanguage = { language = it },
                                    onToggleDarkTheme = { dark = it },
                                    onToggleAppLock = { appLockEnabled = it },
                                    onToggleQuietHours = { quietHoursEnabled = it },
                                    onExportBackup = {},
                                    onExportDiagnostics = {},
                                    onOpenMcp = { route = KiraRoute.Mcp },
                                    onOpenGallery = { route = KiraRoute.Gallery },
                                )
                                KiraRoute.Onboarding, KiraRoute.Gallery -> Unit
                            }
                        }
                    }

                    if (expanded) {
                        Row(modifier = Modifier.fillMaxSize()) {
                            Column(
                                modifier = Modifier
                                    .width(200.dp)
                                    .fillMaxHeight()
                                    .background(Kira.colors.surfaceVariant)
                                    .padding(KiraSpacing.m),
                                verticalArrangement = Arrangement.spacedBy(KiraSpacing.s),
                            ) {
                                BasicText(
                                    text = strings.appName,
                                    style = Kira.typography.display.copy(color = Kira.colors.onSurface),
                                    modifier = Modifier.testTag("kira.placeholder"),
                                )
                                KiraTopTab.entries.forEach { tab ->
                                    KiraChip(
                                        label = tabLabel(tab),
                                        selected = route::class == tab.route::class,
                                        onClick = { route = tab.route },
                                        modifier = Modifier.fillMaxWidth().testTag(tab.tag),
                                    )
                                }
                                KiraButton(
                                    strings.galleryLabel,
                                    onClick = { route = KiraRoute.Gallery },
                                    style = KiraButtonStyle.Secondary,
                                    modifier = Modifier.fillMaxWidth().testTag("kira.open-gallery"),
                                )
                            }
                            bodyContent(Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Kira.colors.surfaceVariant)
                                    .padding(horizontal = KiraSpacing.l, vertical = KiraSpacing.s),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BasicText(
                                    text = strings.appName,
                                    style = Kira.typography.title.copy(color = Kira.colors.onSurface),
                                    modifier = Modifier.testTag("kira.placeholder"),
                                )
                                KiraButton(
                                    strings.galleryLabel,
                                    onClick = { route = KiraRoute.Gallery },
                                    style = KiraButtonStyle.Secondary,
                                    modifier = Modifier.testTag("kira.open-gallery"),
                                )
                            }
                            bodyContent(Modifier.weight(1f).fillMaxWidth())
                            LazyRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Kira.colors.surfaceVariant)
                                    .padding(KiraSpacing.s),
                                horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s),
                            ) {
                                items(KiraTopTab.entries, key = { it.name }) { tab ->
                                    KiraChip(
                                        label = tabLabel(tab),
                                        selected = route::class == tab.route::class,
                                        onClick = { route = tab.route },
                                        modifier = Modifier.testTag(tab.tag),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
