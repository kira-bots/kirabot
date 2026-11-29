package dev.kira.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.ui.unit.dp
import dev.kira.app.di.currentKiraKoinOrNull
import dev.kira.ui.chat.ChatScreen
import dev.kira.ui.designsystem.components.KiraAtmosphericCanvas
import dev.kira.ui.designsystem.components.KiraAuraOrb
import dev.kira.ui.designsystem.components.KiraBottomNavItem
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraHeroPillButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraNavItem
import dev.kira.ui.designsystem.components.KiraSegmentedControl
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
 * [KiraStore] (T-R1-UI-03..12, Issues #7 & #23).
 *
 * - Atmospheric obsidian-aurora (Dark) & porcelain-iridescent (Light) canvas.
 * - Floating glass pill header & floating translucent bottom dock on mobile; glass sidebar rail on desktop.
 * - Wraps content behind [KiraLockScreen] whenever App Lock is engaged.
 * - Hides the developer Component Gallery in release builds ([showGallery] = false).
 */
@Composable
fun KiraApp(
    controller: KiraAppController? = remember { currentKiraKoinOrNull()?.let(::KiraAppController) },
    showGallery: Boolean = false,
) {
    val ui by (controller?.ui?.collectAsState() ?: remember { mutableStateOf(KiraUiSnapshot()) })
    var route by remember { mutableStateOf<KiraRoute>(KiraRoute.Chat()) }

    LaunchedEffect(controller) {
        controller?.start()
    }

    KiraTheme(dark = ui.darkTheme) {
        ProvideKiraLocale(ui.language) {
            val strings = LocalKiraStrings.current
            when {
                ui.locked -> KiraLockScreen(onUnlock = { controller?.unlockApp() })
                showGallery && route is KiraRoute.Gallery -> ComponentGallery(onClose = { route = KiraRoute.Chat() })
                route is KiraRoute.Onboarding -> OnboardingScreen(
                    onSelectLanguage = { controller?.setLanguage(it) },
                    onComplete = { route = KiraRoute.Chat() },
                )
                else -> {
                    KiraAtmosphericCanvas(
                        centerGlow = route is KiraRoute.Voice,
                        modifier = Modifier.testTag("kira.root"),
                    ) {
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxSize()
                                .safeDrawingPadding(),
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
                                Box(modifier = mod) {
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
                                            onOpenMemory = { route = KiraRoute.Memory },
                                            onOpenMachines = { route = KiraRoute.Machines() },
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
                                        is KiraRoute.Machines -> MachinesScreen(
                                            state = ui.machines,
                                            onAddMachine = { route = KiraRoute.Settings },
                                            onRefreshMachine = { controller?.refreshMachine(it) },
                                            onSummarizeThread = { mid, tid -> controller?.summarizeThread(mid, tid) },
                                            onRemoveMachine = { controller?.removeMachine(it) },
                                        )
                                        KiraRoute.Voice -> VoiceScreen(
                                            state = ui.voice,
                                            onStartSession = { controller?.startVoiceSession() },
                                            onEndSession = { controller?.endVoiceSession() },
                                            onBargeIn = { controller?.triggerVoiceBargeIn() },
                                        )
                                        KiraRoute.Mcp -> McpServersScreen(
                                            state = ui.mcp,
                                            onAddServer = { route = KiraRoute.Settings },
                                            onSetPolicy = { sid, tool, pol -> controller?.setMcpToolPolicy(sid, tool, pol) },
                                            onApproveDigest = { sid, tool -> controller?.approveMcpDigest(sid, tool) },
                                            onRemoveServer = { controller?.removeMcpServer(it) },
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
                                            onOpenMcp = { route = KiraRoute.Mcp },
                                            onOpenGallery = { if (showGallery) route = KiraRoute.Gallery },
                                        )
                                        KiraRoute.Onboarding, KiraRoute.Gallery -> Unit
                                    }
                                }
                            }

                            if (expanded) {
                                Row(modifier = Modifier.fillMaxSize()) {
                                    // Glassmorphic desktop sidebar rail
                                    Column(
                                        modifier = Modifier
                                            .width(268.dp)
                                            .fillMaxHeight()
                                            .background(
                                                if (Kira.colors.isDark) {
                                                    Kira.colors.surfaceVariant.copy(alpha = 0.78f)
                                                } else {
                                                    Kira.colors.surfaceElevated.copy(alpha = 0.85f)
                                                },
                                            )
                                            .padding(horizontal = 16.dp, vertical = 16.dp),
                                        verticalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            ) {
                                                KiraAuraOrb(size = 28.dp)
                                                Text(
                                                    text = strings.appName,
                                                    style = Kira.typography.title.copy(fontWeight = FontWeight.Bold),
                                                    color = Kira.colors.onSurface,
                                                    modifier = Modifier.testTag("kira.placeholder"),
                                                )
                                            }
                                            KiraCircleIconButton(
                                                icon = if (ui.darkTheme) KiraIconKind.SUN else KiraIconKind.MOON,
                                                contentDescriptionText = if (ui.darkTheme) "Light mode" else "Dark mode",
                                                onClick = { controller?.setDarkTheme(!ui.darkTheme) },
                                                sizeDp = 34,
                                                modifier = Modifier.testTag("shell.theme"),
                                            )
                                        }

                                        KiraHeroPillButton(
                                            text = strings.newChat,
                                            icon = KiraIconKind.PLUS,
                                            onClick = {
                                                controller?.createNewChat()
                                                route = KiraRoute.Chat()
                                            },
                                            modifier = Modifier.fillMaxWidth().testTag("sidebar.new-chat"),
                                        )

                                        val spaceOptions = ui.chat.spaceNames.ifEmpty { listOf("Personal") }
                                        KiraSegmentedControl(
                                            options = spaceOptions,
                                            selectedIndex = spaceOptions.indexOf(ui.chat.activeSpace).coerceAtLeast(0),
                                            onSelect = { idx -> controller?.selectSpace(spaceOptions[idx]) },
                                            modifier = Modifier.fillMaxWidth(),
                                            optionTagPrefix = "sidebar.space",
                                        )

                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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

                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Kira.colors.borderSubtle))
                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(Kira.colors.success))
                                                Text(
                                                    text = if (ui.ready) "Encrypted · Local-first" else "Opening vault…",
                                                    style = Kira.typography.caption,
                                                    color = Kira.colors.onSurfaceVariant,
                                                )
                                            }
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
                                Column(modifier = Modifier.fillMaxSize()) {
                                    // Minimal atmospheric mobile top bar (Images 1, 2, 4, 5)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        // Floating brand + model pill (inspired by Image 2's top pill)
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = if (Kira.colors.isDark) {
                                                Kira.colors.surfaceElevated.copy(alpha = 0.80f)
                                            } else {
                                                Kira.colors.surfaceElevated.copy(alpha = 0.92f)
                                            },
                                            border = BorderStroke(1.dp, Kira.colors.borderSubtle),
                                            modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable {
                                                route = KiraRoute.Chat()
                                            },
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(start = 6.dp, end = 14.dp, top = 5.dp, bottom = 5.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                KiraAuraOrb(size = 22.dp)
                                                Text(
                                                    text = strings.appName,
                                                    style = Kira.typography.label.copy(fontWeight = FontWeight.Bold),
                                                    color = Kira.colors.onSurface,
                                                    modifier = Modifier.testTag("kira.placeholder"),
                                                )
                                                Box(
                                                    modifier = Modifier
                                                        .size(4.dp)
                                                        .clip(CircleShape)
                                                        .background(Kira.colors.accent),
                                                )
                                                Text(
                                                    text = ui.chat.activeSpace,
                                                    style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                                    color = Kira.colors.onSurfaceVariant,
                                                )
                                            }
                                        }

                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            KiraCircleIconButton(
                                                icon = if (ui.darkTheme) KiraIconKind.SUN else KiraIconKind.MOON,
                                                contentDescriptionText = if (ui.darkTheme) "Light mode" else "Dark mode",
                                                onClick = { controller?.setDarkTheme(!ui.darkTheme) },
                                                sizeDp = 38,
                                                modifier = Modifier.testTag("shell.theme"),
                                            )
                                            if (showGallery) {
                                                KiraCircleIconButton(
                                                    icon = KiraIconKind.LAYERS,
                                                    contentDescriptionText = strings.galleryLabel,
                                                    onClick = { route = KiraRoute.Gallery },
                                                    sizeDp = 38,
                                                    modifier = Modifier.testTag("kira.open-gallery"),
                                                )
                                            }
                                        }
                                    }

                                    bodyContent(Modifier.weight(1f).fillMaxWidth())

                                    // Floating translucent glass bottom dock (Images 4 & 5)
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        shape = RoundedCornerShape(24.dp),
                                        color = if (Kira.colors.isDark) {
                                            Kira.colors.surfaceVariant.copy(alpha = 0.92f)
                                        } else {
                                            Kira.colors.surfaceElevated.copy(alpha = 0.96f)
                                        },
                                        border = BorderStroke(1.dp, Kira.colors.borderSubtle),
                                    ) {
                                        LazyRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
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
        }
    }
}
