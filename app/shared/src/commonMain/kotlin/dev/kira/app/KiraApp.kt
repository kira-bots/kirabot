package dev.kira.app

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.app.di.currentKiraKoinOrNull
import dev.kira.ui.chat.ChatScreen
import dev.kira.ui.designsystem.components.KiraBottomNavItem
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraLogoMark
import dev.kira.ui.designsystem.components.KiraNavItem
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.gallery.ComponentGallery
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.i18n.ProvideKiraLocale
import dev.kira.ui.designsystem.security.KiraLockScreen
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraTheme
import dev.kira.ui.inbox.InboxScreen
import dev.kira.ui.machines.MachinesScreen
import dev.kira.ui.mcp.McpServersScreen
import dev.kira.ui.memory.MemoryScreen
import dev.kira.ui.onboarding.OnboardingScreen
import dev.kira.ui.search.SearchScreen
import dev.kira.ui.settings.SettingsScreen
import dev.kira.ui.voice.VoiceScreen

/**
 * Root adaptive Kira R1 application shell backed by [KiraAppController] and the live encrypted
 * [KiraStore] (T-R1-UI-03..12).
 *
 * Redesigned Information Architecture:
 * - Mobile (< 720dp): 4 primary bottom-bar destinations (`Chats`, `Memory`, `Agents`, `Inbox`),
 *   zero overflow/clipping. Search and Settings live cleanly in the slim 48dp top bar; Voice opens
 *   directly from the chat composer as a focused full-screen experience; MCP tools live inside `Agents`
 *   (and Settings).
 * - Desktop (>= 720dp): True multi-pane workspace — left sidebar with New Chat, inline Search, live
 *   Recent Conversations list, Space switcher, and compact destination rail; spacious center canvas.
 */
@Composable
fun KiraApp(
    controller: KiraAppController? = remember { currentKiraKoinOrNull()?.let(::KiraAppController) },
    showGallery: Boolean = false,
    onDarkThemeChanged: ((Boolean) -> Unit)? = null,
) {
    val ui by (controller?.ui?.collectAsState() ?: remember { mutableStateOf(KiraUiSnapshot()) })
    var route by remember { mutableStateOf<KiraRoute>(KiraRoute.Chat()) }
    var agentsSubTab by remember { mutableStateOf(0) } // 0 = T3 Workspaces, 1 = Connected Tools (MCP)

    LaunchedEffect(controller) {
        controller?.start()
    }
    LaunchedEffect(ui.darkTheme) {
        onDarkThemeChanged?.invoke(ui.darkTheme)
    }

    KiraTheme(dark = ui.darkTheme) {
        ProvideKiraLocale(ui.language) {
            val strings = LocalKiraStrings.current
            val memoryNeedsAttention = ui.memory.pendingApprovals.isNotEmpty() || ui.memory.pendingConfirmations.isNotEmpty()

            when {
                ui.locked -> KiraLockScreen(onUnlock = { controller?.unlockApp() })
                showGallery && route is KiraRoute.Gallery -> ComponentGallery(onClose = { route = KiraRoute.Chat() })
                route is KiraRoute.Onboarding -> OnboardingScreen(
                    onSelectLanguage = { controller?.setLanguage(it) },
                    onComplete = { route = KiraRoute.Chat() },
                )
                else -> {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Kira.colors.surface)
                            .safeDrawingPadding()
                            .testTag("kira.root"),
                    ) {
                        val expanded = maxWidth >= 720.dp
                        val isSecondaryFullScreen = route is KiraRoute.Voice || route is KiraRoute.Search || route is KiraRoute.Settings

                        val bodyContent: @Composable (Modifier) -> Unit = { mod ->
                            Box(modifier = mod.background(Kira.colors.surface)) {
                                when (route) {
                                    is KiraRoute.Chat -> ChatScreen(
                                        state = ui.chat,
                                        onSelectSpace = { controller?.selectSpace(it) },
                                        onSelectChat = { controller?.selectChat(it) },
                                        onNewChat = { controller?.createNewChat() },
                                        onSend = { text -> controller?.sendMessageAsync(text) },
                                        onStop = { controller?.stopActiveTurn() },
                                        onRetry = { controller?.retryLastTurn() },
                                        onOpenVoice = { route = KiraRoute.Voice },
                                        onOpenSettings = { route = KiraRoute.Settings },
                                        onOpenSearch = { route = KiraRoute.Search() },
                                        showRecentChats = !expanded,
                                    )
                                    is KiraRoute.Search -> SearchScreen(
                                        state = ui.search,
                                        onQueryChange = { controller?.updateSearch(query = it) },
                                        onRoleFilterChange = { controller?.updateSearch(roleFilter = it) },
                                        onToggleAttachmentOnly = { controller?.updateSearch(toggleAttachment = true) },
                                        onOpenHit = { cid, _ ->
                                            controller?.selectChat(cid)
                                            route = KiraRoute.Chat(cid)
                                        },
                                    )
                                    KiraRoute.Memory -> MemoryScreen(
                                        state = ui.memory,
                                        onConfirmMemory = { controller?.confirmMemory(it) },
                                        onForgetMemory = { controller?.forgetMemory(it) },
                                        onApproveEffect = { controller?.approveEffect(it, createStandingRule = false) },
                                        onApproveEffectAlways = { controller?.approveEffect(it, createStandingRule = true) },
                                        onDenyEffect = { controller?.denyEffect(it) },
                                    )
                                    is KiraRoute.Machines, KiraRoute.Mcp -> {
                                        val selectedTab = if (route is KiraRoute.Mcp) 1 else agentsSubTab
                                        Column(modifier = Modifier.fillMaxSize()) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                KiraSegmentedControl(
                                                    options = listOf(strings.machinesTitle, strings.mcpTitle),
                                                    selectedIndex = selectedTab,
                                                    onSelect = { idx ->
                                                        agentsSubTab = idx
                                                        route = if (idx == 0) KiraRoute.Machines() else KiraRoute.Mcp
                                                    },
                                                    modifier = Modifier.fillMaxWidth(),
                                                    optionTagPrefix = "agents.tab",
                                                )
                                            }
                                            if (selectedTab == 0) {
                                                MachinesScreen(
                                                    state = ui.machines,
                                                    onAddMachine = { route = KiraRoute.Settings },
                                                    onRefreshMachine = { controller?.refreshMachine(it) },
                                                    onSummarizeThread = { mid, tid -> controller?.summarizeThread(mid, tid) },
                                                    onRemoveMachine = { controller?.removeMachine(it) },
                                                    modifier = Modifier.weight(1f),
                                                )
                                            } else {
                                                McpServersScreen(
                                                    state = ui.mcp,
                                                    onAddServer = { route = KiraRoute.Settings },
                                                    onSetPolicy = { sid, tool, pol -> controller?.setMcpToolPolicy(sid, tool, pol) },
                                                    onApproveDigest = { sid, tool -> controller?.approveMcpDigest(sid, tool) },
                                                    onRemoveServer = { controller?.removeMcpServer(it) },
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                        }
                                    }
                                    KiraRoute.Voice -> VoiceScreen(
                                        state = ui.voice,
                                        onStartSession = { controller?.startVoiceSession() },
                                        onEndSession = { controller?.endVoiceSession() },
                                        onBargeIn = { controller?.triggerVoiceBargeIn() },
                                        onClose = { route = KiraRoute.Chat() },
                                    )
                                    is KiraRoute.Inbox -> InboxScreen(
                                        state = ui.inbox,
                                        onNewReminder = { controller?.createQuickReminder() },
                                        onSnoozeReminder = { controller?.snoozeReminder(it) },
                                        onDoneReminder = { controller?.markReminderDone(it) },
                                        onDismissInbox = { controller?.dismissInboxItem(it) },
                                    )
                                    KiraRoute.Settings -> SettingsScreen(
                                        state = ui.settings,
                                        onSelectLanguage = { controller?.setLanguage(it) },
                                        onToggleDarkTheme = { controller?.setDarkTheme(it) },
                                        onToggleAppLock = { controller?.setAppLockEnabled(it) },
                                        onToggleQuietHours = { controller?.setQuietHoursEnabled(it) },
                                        onExportBackup = { controller?.exportBackupNotice() },
                                        onExportDiagnostics = { controller?.exportDiagnosticsSummary() },
                                        onOpenMcp = {
                                            agentsSubTab = 1
                                            route = KiraRoute.Mcp
                                        },
                                        onOpenGallery = { if (showGallery) route = KiraRoute.Gallery },
                                        showGallery = showGallery,
                                    )
                                    KiraRoute.Onboarding, KiraRoute.Gallery -> Unit
                                }
                            }
                        }

                        if (expanded) {
                            // Desktop Multi-Pane Workspace: Sidebar (Conversations + Navigation) | Active Content Pane
                            Row(modifier = Modifier.fillMaxSize()) {
                                Column(
                                    modifier = Modifier
                                        .width(256.dp)
                                        .fillMaxHeight()
                                        .background(Kira.colors.surfaceVariant)
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    // Brand + quick actions
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            KiraLogoMark(size = 24.dp)
                                            Text(
                                                text = strings.appName,
                                                style = Kira.typography.title,
                                                color = Kira.colors.onSurface,
                                                modifier = Modifier.testTag("kira.placeholder"),
                                            )
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                            KiraCircleIconButton(
                                                icon = KiraIconKind.PLUS,
                                                contentDescriptionText = strings.newChat,
                                                onClick = {
                                                    controller?.createNewChat()
                                                    route = KiraRoute.Chat()
                                                },
                                                sizeDp = 30,
                                                modifier = Modifier.testTag("sidebar.new-chat"),
                                            )
                                            KiraCircleIconButton(
                                                icon = if (ui.darkTheme) KiraIconKind.SUN else KiraIconKind.MOON,
                                                contentDescriptionText = if (ui.darkTheme) "Light mode" else "Dark mode",
                                                onClick = { controller?.setDarkTheme(!ui.darkTheme) },
                                                sizeDp = 30,
                                                modifier = Modifier.testTag("shell.theme"),
                                            )
                                        }
                                    }

                                    // Inline search bar in desktop sidebar
                                    KiraTextField(
                                        value = ui.search.query,
                                        onValueChange = { q ->
                                            controller?.updateSearch(query = q)
                                            if (q.isNotEmpty() && route !is KiraRoute.Search) {
                                                route = KiraRoute.Search(q)
                                            }
                                        },
                                        placeholder = strings.tabSearch,
                                        leadingIcon = KiraIconKind.SEARCH,
                                        singleLine = true,
                                        modifier = Modifier.testTag("nav.search"),
                                    )

                                    if (ui.chat.spaceNames.size > 1) {
                                        KiraSegmentedControl(
                                            options = ui.chat.spaceNames,
                                            selectedIndex = ui.chat.spaceNames.indexOf(ui.chat.activeSpace).coerceAtLeast(0),
                                            onSelect = { idx -> controller?.selectSpace(ui.chat.spaceNames[idx]) },
                                            modifier = Modifier.fillMaxWidth(),
                                            optionTagPrefix = "sidebar.space",
                                        )
                                    }

                                    // Live scrollable Recent Conversations in the sidebar
                                    Text(
                                        text = strings.tabChat,
                                        style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                        color = Kira.colors.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                    LazyColumn(
                                        modifier = Modifier.weight(1f).fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        if (ui.chat.chats.isEmpty()) {
                                            item {
                                                Text(
                                                    text = "No conversations yet",
                                                    style = Kira.typography.caption,
                                                    color = Kira.colors.onSurfaceVariant.copy(alpha = 0.7f),
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                                )
                                            }
                                        } else {
                                            items(ui.chat.chats, key = { it.id }) { chat ->
                                                val selected = route is KiraRoute.Chat && ui.chat.activeChatId == chat.id
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .background(if (selected) Kira.colors.surfaceElevated else Color.Transparent)
                                                        .clickable {
                                                            controller?.selectChat(chat.id)
                                                            route = KiraRoute.Chat(chat.id)
                                                        }
                                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        text = chat.title.ifBlank { "Untitled" },
                                                        style = Kira.typography.label.copy(
                                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                        ),
                                                        color = if (selected) Kira.colors.onSurface else Kira.colors.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    KiraDivider()

                                    // Compact secondary workspace destinations
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        KiraNavItem(
                                            label = strings.tabChat,
                                            icon = KiraIconKind.CHAT,
                                            selected = route is KiraRoute.Chat,
                                            onClick = { route = KiraRoute.Chat() },
                                            modifier = Modifier.testTag("nav.chat"),
                                        )
                                        KiraNavItem(
                                            label = strings.tabMemory,
                                            icon = KiraIconKind.MEMORY,
                                            selected = route is KiraRoute.Memory,
                                            onClick = { route = KiraRoute.Memory },
                                            badge = if (memoryNeedsAttention) "!" else null,
                                            modifier = Modifier.testTag("nav.memory"),
                                        )
                                        KiraNavItem(
                                            label = strings.tabMachines,
                                            icon = KiraIconKind.MACHINES,
                                            selected = route is KiraRoute.Machines || route is KiraRoute.Mcp,
                                            onClick = { route = KiraRoute.Machines() },
                                            modifier = Modifier.testTag("nav.machines"),
                                        )
                                        KiraNavItem(
                                            label = strings.tabInbox,
                                            icon = KiraIconKind.INBOX,
                                            selected = route is KiraRoute.Inbox,
                                            onClick = { route = KiraRoute.Inbox() },
                                            modifier = Modifier.testTag("nav.inbox"),
                                        )
                                        KiraNavItem(
                                            label = strings.tabVoice,
                                            icon = KiraIconKind.VOICE,
                                            selected = route is KiraRoute.Voice,
                                            onClick = { route = KiraRoute.Voice },
                                            modifier = Modifier.testTag("nav.voice"),
                                        )
                                        KiraNavItem(
                                            label = strings.tabSettings,
                                            icon = KiraIconKind.SETTINGS,
                                            selected = route is KiraRoute.Settings,
                                            onClick = { route = KiraRoute.Settings },
                                            modifier = Modifier.testTag("nav.settings"),
                                        )
                                        if (showGallery) {
                                            KiraNavItem(
                                                label = strings.galleryLabel,
                                                icon = KiraIconKind.LAYERS,
                                                selected = false,
                                                onClick = { route = KiraRoute.Gallery },
                                                modifier = Modifier.testTag("kira.open-gallery"),
                                            )
                                        }
                                    }
                                }
                                Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(Kira.colors.borderSubtle))
                                bodyContent(Modifier.weight(1f).fillMaxHeight())
                            }
                        } else {
                            // Mobile Shell: Slim 48dp Top Bar + Content + Compact 4-Destination Flush Bottom Bar
                            Column(modifier = Modifier.fillMaxSize()) {
                                if (route !is KiraRoute.Voice) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(48.dp)
                                            .padding(horizontal = 12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            if (isSecondaryFullScreen) {
                                                KiraCircleIconButton(
                                                    icon = KiraIconKind.BACK,
                                                    contentDescriptionText = "Back",
                                                    onClick = { route = KiraRoute.Chat() },
                                                    sizeDp = 32,
                                                    modifier = Modifier.testTag("shell.back"),
                                                )
                                                Text(
                                                    text = when (route) {
                                                        is KiraRoute.Search -> strings.tabSearch
                                                        is KiraRoute.Settings -> strings.settingsTitle
                                                        else -> strings.appName
                                                    },
                                                    style = Kira.typography.title,
                                                    color = Kira.colors.onSurface,
                                                )
                                            } else {
                                                KiraLogoMark(size = 24.dp)
                                                Text(
                                                    text = strings.appName,
                                                    style = Kira.typography.title,
                                                    color = Kira.colors.onSurface,
                                                    modifier = Modifier.testTag("kira.placeholder"),
                                                )
                                            }
                                        }

                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            if (route !is KiraRoute.Search) {
                                                KiraCircleIconButton(
                                                    icon = KiraIconKind.SEARCH,
                                                    contentDescriptionText = strings.tabSearch,
                                                    onClick = { route = KiraRoute.Search() },
                                                    sizeDp = 34,
                                                    modifier = Modifier.testTag("nav.search"),
                                                )
                                            }
                                            KiraCircleIconButton(
                                                icon = if (ui.darkTheme) KiraIconKind.SUN else KiraIconKind.MOON,
                                                contentDescriptionText = if (ui.darkTheme) "Light mode" else "Dark mode",
                                                onClick = { controller?.setDarkTheme(!ui.darkTheme) },
                                                sizeDp = 34,
                                                modifier = Modifier.testTag("shell.theme"),
                                            )
                                            if (route !is KiraRoute.Settings) {
                                                KiraCircleIconButton(
                                                    icon = KiraIconKind.SETTINGS,
                                                    contentDescriptionText = strings.settingsTitle,
                                                    onClick = { route = KiraRoute.Settings },
                                                    sizeDp = 34,
                                                    modifier = Modifier.testTag("nav.settings"),
                                                )
                                            }
                                            if (showGallery) {
                                                KiraCircleIconButton(
                                                    icon = KiraIconKind.LAYERS,
                                                    contentDescriptionText = strings.galleryLabel,
                                                    onClick = { route = KiraRoute.Gallery },
                                                    sizeDp = 34,
                                                    modifier = Modifier.testTag("kira.open-gallery"),
                                                )
                                            }
                                        }
                                    }
                                    KiraDivider()
                                }

                                bodyContent(Modifier.weight(1f).fillMaxWidth())

                                // Slim 4-destination bottom navigation (zero clipping, zero overflow, hidden in Voice)
                                if (!isSecondaryFullScreen) {
                                    KiraDivider()
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(Kira.colors.surface)
                                            .padding(horizontal = 8.dp, vertical = 2.dp),
                                        horizontalArrangement = Arrangement.SpaceEvenly,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        KiraBottomNavItem(
                                            label = strings.tabChat,
                                            icon = KiraIconKind.CHAT,
                                            selected = route is KiraRoute.Chat,
                                            onClick = { route = KiraRoute.Chat() },
                                            modifier = Modifier.weight(1f).testTag("nav.chat"),
                                        )
                                        KiraBottomNavItem(
                                            label = strings.tabMemory,
                                            icon = KiraIconKind.MEMORY,
                                            selected = route is KiraRoute.Memory,
                                            onClick = { route = KiraRoute.Memory },
                                            badgeDot = memoryNeedsAttention,
                                            modifier = Modifier.weight(1f).testTag("nav.memory"),
                                        )
                                        KiraBottomNavItem(
                                            label = strings.tabMachines,
                                            icon = KiraIconKind.MACHINES,
                                            selected = route is KiraRoute.Machines || route is KiraRoute.Mcp,
                                            onClick = { route = KiraRoute.Machines() },
                                            modifier = Modifier.weight(1f).testTag("nav.machines"),
                                        )
                                        KiraBottomNavItem(
                                            label = strings.tabInbox,
                                            icon = KiraIconKind.INBOX,
                                            selected = route is KiraRoute.Inbox,
                                            onClick = { route = KiraRoute.Inbox() },
                                            modifier = Modifier.weight(1f).testTag("nav.inbox"),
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
}
