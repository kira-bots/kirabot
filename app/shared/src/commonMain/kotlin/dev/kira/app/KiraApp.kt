package dev.kira.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.chat.ChatListItemUi
import dev.kira.ui.chat.ChatMessageUi
import dev.kira.ui.chat.ChatScreen
import dev.kira.ui.chat.ChatScreenState
import dev.kira.ui.designsystem.components.KiraBottomNavItem
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraLogoMark
import dev.kira.ui.designsystem.components.KiraNavItem
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.gallery.ComponentGallery
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.i18n.ProvideKiraLocale
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraRadius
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
 * Root adaptive Kira R1 flagship shell (T-R1-UI-03..12):
 * - Defaults to obsidian Dark mode with instant Light/Dark toggle & EN/AR (RTL) support.
 * - Expanded (>= 720dp): sleek 256dp sidebar with brand mark, "+ New chat" CTA, segmented workspace switcher,
 *   icon-led navigation, and encrypted-store status footer.
 * - Compact (< 720dp): clean top app bar with brand mark + space toggle + theme switch, full-bleed workspace,
 *   and icon-above-label bottom navigation bar.
 * - Preserves `kira.root`, `kira.placeholder`, `kira.open-gallery`, and `nav.*` tags for CI qualification.
 */
@Composable
fun KiraApp() {
    var dark by rememberSaveable { mutableStateOf(true) }
    var language by rememberSaveable { mutableStateOf(KiraLanguage.EN) }
    var route by remember { mutableStateOf<KiraRoute>(KiraRoute.Chat()) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var activeSpace by rememberSaveable { mutableStateOf("Personal") }
    var appLockEnabled by rememberSaveable { mutableStateOf(false) }
    var quietHoursEnabled by rememberSaveable { mutableStateOf(false) }
    var voiceActive by rememberSaveable { mutableStateOf(false) }
    val messages = remember { mutableStateListOf<ChatMessageUi>() }
    val spaces = remember { listOf("Personal", "Work") }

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
                    val tabMeta: (KiraTopTab) -> Pair<String, KiraIconKind> = { tab ->
                        when (tab) {
                            KiraTopTab.CHAT -> strings.tabChat to KiraIconKind.CHAT
                            KiraTopTab.SEARCH -> strings.tabSearch to KiraIconKind.SEARCH
                            KiraTopTab.MEMORY -> strings.tabMemory to KiraIconKind.MEMORY
                            KiraTopTab.MACHINES -> strings.tabMachines to KiraIconKind.MACHINES
                            KiraTopTab.VOICE -> strings.tabVoice to KiraIconKind.VOICE
                            KiraTopTab.INBOX -> strings.tabInbox to KiraIconKind.INBOX
                            KiraTopTab.SETTINGS -> strings.tabSettings to KiraIconKind.SETTINGS
                        }
                    }

                    val bodyContent: @Composable (Modifier) -> Unit = { mod ->
                        Box(modifier = mod.background(Kira.colors.surface)) {
                            when (route) {
                                is KiraRoute.Chat -> ChatScreen(
                                    state = ChatScreenState(
                                        spaceNames = spaces,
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
                                    onOpenVoice = { route = KiraRoute.Voice },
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
                            // Sleek 256dp Desktop Navigation Sidebar
                            Column(
                                modifier = Modifier
                                    .width(256.dp)
                                    .fillMaxHeight()
                                    .background(Kira.colors.surfaceVariant)
                                    .padding(horizontal = 14.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                // Brand header + theme toggle
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        KiraLogoMark(size = 28.dp)
                                        Text(
                                            text = strings.appName,
                                            style = Kira.typography.title.copy(fontWeight = FontWeight.Bold),
                                            color = Kira.colors.onSurface,
                                            modifier = Modifier.testTag("kira.placeholder"),
                                        )
                                    }
                                    KiraCircleIconButton(
                                        icon = if (dark) KiraIconKind.SUN else KiraIconKind.MOON,
                                        contentDescriptionText = if (dark) "Light mode" else "Dark mode",
                                        onClick = { dark = !dark },
                                        sizeDp = 32,
                                        modifier = Modifier.testTag("shell.theme"),
                                    )
                                }

                                // Primary "+ New chat" sidebar CTA
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(KiraRadius.m))
                                        .clickable {
                                            messages.clear()
                                            route = KiraRoute.Chat()
                                        }
                                        .testTag("sidebar.new-chat"),
                                    shape = RoundedCornerShape(KiraRadius.m),
                                    color = Kira.colors.surfaceElevated,
                                    border = BorderStroke(1.dp, Kira.colors.borderSubtle),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            KiraVectorIcon(kind = KiraIconKind.PLUS, tint = Kira.colors.primary, size = 16.dp)
                                            Text(
                                                text = strings.newChat,
                                                style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                                color = Kira.colors.onSurface,
                                            )
                                        }
                                        Text(
                                            text = "⌘N",
                                            style = Kira.typography.caption,
                                            color = Kira.colors.onSurfaceVariant,
                                        )
                                    }
                                }

                                // Segmented workspace switcher
                                KiraSegmentedControl(
                                    options = spaces,
                                    selectedIndex = spaces.indexOf(activeSpace).coerceAtLeast(0),
                                    onSelect = { idx -> activeSpace = spaces[idx] },
                                    modifier = Modifier.fillMaxWidth(),
                                    optionTagPrefix = "sidebar.space",
                                )

                                // Navigation destinations
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    KiraTopTab.entries.forEach { tab ->
                                        val (label, icon) = tabMeta(tab)
                                        KiraNavItem(
                                            label = label,
                                            icon = icon,
                                            selected = route::class == tab.route::class,
                                            onClick = { route = tab.route },
                                            modifier = Modifier.testTag(tab.tag),
                                        )
                                    }
                                }

                                Spacer(Modifier.weight(1f))

                                // Footer: encrypted vault indicator + subtle Component gallery link
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Kira.colors.borderSubtle))
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(Kira.colors.success))
                                        Text(
                                            text = "Encrypted · Local-first",
                                            style = Kira.typography.caption,
                                            color = Kira.colors.onSurfaceVariant,
                                        )
                                    }
                                    KiraNavItem(
                                        label = strings.galleryLabel,
                                        icon = KiraIconKind.LAYERS,
                                        selected = false,
                                        onClick = { route = KiraRoute.Gallery },
                                        modifier = Modifier.testTag("kira.open-gallery"),
                                    )
                                }
                            }
                            // Hairline vertical rail divider
                            Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(Kira.colors.borderSubtle))
                            bodyContent(Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        // Compact Mobile Shell (Android / iOS)
                        Column(modifier = Modifier.fillMaxSize()) {
                            // Clean 54dp mobile top app bar
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Kira.colors.surface)
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    KiraLogoMark(size = 28.dp)
                                    Text(
                                        text = strings.appName,
                                        style = Kira.typography.title.copy(fontWeight = FontWeight.Bold),
                                        color = Kira.colors.onSurface,
                                        modifier = Modifier.testTag("kira.placeholder"),
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    KiraCircleIconButton(
                                        icon = if (dark) KiraIconKind.SUN else KiraIconKind.MOON,
                                        contentDescriptionText = if (dark) "Light mode" else "Dark mode",
                                        onClick = { dark = !dark },
                                        sizeDp = 34,
                                        modifier = Modifier.testTag("shell.theme"),
                                    )
                                    KiraCircleIconButton(
                                        icon = KiraIconKind.LAYERS,
                                        contentDescriptionText = strings.galleryLabel,
                                        onClick = { route = KiraRoute.Gallery },
                                        sizeDp = 34,
                                        modifier = Modifier.testTag("kira.open-gallery"),
                                    )
                                }
                            }
                            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Kira.colors.borderSubtle))

                            bodyContent(Modifier.weight(1f).fillMaxWidth())

                            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Kira.colors.borderSubtle))
                            // Sleek icon-above-label bottom navigation bar
                            LazyRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Kira.colors.surfaceVariant)
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                items(KiraTopTab.entries, key = { it.name }) { tab ->
                                    val (label, icon) = tabMeta(tab)
                                    KiraBottomNavItem(
                                        label = label,
                                        icon = icon,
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
