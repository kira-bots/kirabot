package dev.kira.app

import dev.kira.ui.designsystem.files.FileSaveOutcome
import dev.kira.ui.designsystem.files.FileSaver
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.app.di.processKiraControllerOrNull
import dev.kira.ui.chat.ChatActions
import dev.kira.ui.chat.ChatScreen
import dev.kira.ui.chat.ModelPickerActions
import dev.kira.ui.chat.VoiceMessageActions
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraFloatingNavBar
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraListRow
import dev.kira.ui.designsystem.components.KiraLogoMark
import dev.kira.ui.designsystem.components.KiraMenu
import dev.kira.ui.designsystem.components.KiraMenuItem
import dev.kira.ui.designsystem.components.KiraNavDestination
import dev.kira.ui.designsystem.components.KiraNavItem
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.gallery.ComponentGallery
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.i18n.ProvideKiraLocale
import dev.kira.ui.designsystem.i18n.localizedChatTitle
import dev.kira.ui.designsystem.i18n.localizedSpaceName
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.active_model
import dev.kira.ui.designsystem.resources.agents_tools
import dev.kira.ui.designsystem.resources.app_lock_off_reason
import dev.kira.ui.designsystem.resources.app_lock_on_reason
import dev.kira.ui.designsystem.resources.back
import dev.kira.ui.designsystem.resources.dark_mode
import dev.kira.ui.designsystem.resources.encrypted_local_first_vault
import dev.kira.ui.designsystem.resources.inspector_agents_count
import dev.kira.ui.designsystem.resources.inspector_memory_count
import dev.kira.ui.designsystem.resources.inspector_today_count
import dev.kira.ui.designsystem.resources.light_mode
import dev.kira.ui.designsystem.resources.load_sample_workspace
import dev.kira.ui.designsystem.resources.lock_not_verified
import dev.kira.ui.designsystem.resources.lock_unlock_reason
import dev.kira.ui.designsystem.resources.machines_pair_done_page
import dev.kira.ui.designsystem.resources.mcp_add_done_page
import dev.kira.ui.designsystem.resources.more_options
import dev.kira.ui.designsystem.resources.needs_setup
import dev.kira.ui.designsystem.resources.no_conversations_yet
import dev.kira.ui.designsystem.resources.recent_conversations
import dev.kira.ui.designsystem.resources.reminder_follow_up
import dev.kira.ui.designsystem.resources.tab_memory
import dev.kira.ui.designsystem.resources.today_title
import dev.kira.ui.designsystem.resources.toggle_context_panel
import dev.kira.ui.designsystem.resources.workspace_overview
import dev.kira.ui.designsystem.security.KiraLockScreen
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraTheme
import dev.kira.ui.inbox.InboxScreen
import dev.kira.ui.machines.MachinesScreen
import dev.kira.ui.machines.PairMachineSheet
import dev.kira.ui.mcp.AddMcpServerSheet
import dev.kira.ui.mcp.McpServersScreen
import dev.kira.ui.memory.MemoryScreen
import dev.kira.ui.onboarding.OnboardingScreen
import dev.kira.ui.search.SearchScreen
import dev.kira.ui.settings.StoreRecoverySheet
import dev.kira.ui.settings.ModelSetupSheet
import dev.kira.ui.settings.SettingsScreen
import dev.kira.ui.voice.VoiceScreen
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * Root adaptive Kira R1 application shell backed by [KiraAppController] and the live encrypted
 * [KiraStore] (T-R1-UI-03..12).
 *
 * - Mobile (< 720dp): Ultra-clean 2-icon top bar (Search + NativeCmpKit overflow menu) and the
 *   signature floating charcoal pill navigation bar with vibrant cobalt active pill (Chats, Memory,
 *   Agents, Inbox).
 * - Desktop (>= 720dp): Full multi-pane workspace — left sidebar (New Chat, Search, Destinations,
 *   live Recent Conversations) + spacious center canvas + collapsible right Context Inspector
 *   (>= 920dp).
 */
@Composable
fun KiraApp(
    controller: KiraAppController? = remember { processKiraControllerOrNull() },
    /** `kira://` links from the host (a tapped reminder notification); each new value opens its destination. */
    deepLinks: StateFlow<String?>? = null,
    showGallery: Boolean = false,
    seedPopulated: Boolean = false,
    onDarkThemeChanged: ((Boolean) -> Unit)? = null,
    requestMicrophone: suspend () -> Boolean = { true },
    /**
     * Asks the platform to let Kira post notifications; called once a reminder exists. A host that needs no
     * runtime permission (or already has it) leaves it null or does nothing.
     */
    requestNotifications: (() -> Unit)? = null,
    voiceForeground: Boolean = true,
    /** The host's file picker for chat attachments (AT-CHAT-02); null hides the attach button. */
    pickFile: (suspend () -> FilePickResult)? = null,
    /** The host's save dialog for chat exports and backups (C-11, AT-BACKUP-01); null keeps them on the device. */
    saveFile: SaveFile? = null,
    /** The host's open dialog for any file type, used to restore a backup file; null hides restore from a file. */
    openBackupFile: (suspend () -> FilePickResult)? = null,
) {
    val attachScope = rememberCoroutineScope()
    val fileSaver: FileSaver? = remember(saveFile) {
        saveFile?.let { save ->
            FileSaver { name, mime, bytes ->
                when (save(name, mime, bytes)) {
                    FileSaveResult.SAVED -> FileSaveOutcome.SAVED
                    FileSaveResult.CANCELLED -> FileSaveOutcome.CANCELLED
                    FileSaveResult.FAILED -> FileSaveOutcome.FAILED
                }
            }
        }
    }
    // Recording asks for the microphone first; a refusal is explained in the chat instead of failing silently.
    val voiceActions: VoiceMessageActions = remember(controller, requestMicrophone) {
        val actions = controller?.voiceActions ?: return@remember VoiceMessageActions.None
        object : VoiceMessageActions by actions {
            override fun startRecording() {
                attachScope.launch {
                    if (requestMicrophone()) actions.startRecording() else controller?.reportMicrophoneDenied()
                }
            }
        }
    }
    val ui by (controller?.ui?.collectAsState() ?: remember { mutableStateOf(KiraUiSnapshot()) })
    var route by remember { mutableStateOf<KiraRoute>(KiraRoute.Chat()) }
    var agentsSubTab by remember { mutableStateOf(0) } // 0 = Workspaces, 1 = Tools
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showInspector by remember { mutableStateOf(true) }

    LaunchedEffect(controller, seedPopulated) {
        controller?.start(seedPopulated = seedPopulated)
    }
    val hasReminders = ui.inbox.reminders.isNotEmpty()
    LaunchedEffect(hasReminders) {
        if (hasReminders) requestNotifications?.invoke()
    }
    LaunchedEffect(deepLinks) {
        deepLinks?.collect { link -> if (link != null) route = DeepLinkRouter.resolve(link).route }
    }
    LaunchedEffect(ui.darkTheme) {
        onDarkThemeChanged?.invoke(ui.darkTheme)
    }
    LaunchedEffect(route, ui.locked, voiceForeground) {
        if (route != KiraRoute.Voice || ui.locked || !voiceForeground) controller?.endVoiceSession()
    }
    DisposableEffect(controller) {
        onDispose { controller?.endVoiceSession() }
    }
    // Retry a failed store open when the app comes back to the foreground, e.g. after the device's first unlock (#37).
    LaunchedEffect(controller) {
        KiraAppEvents.resumed.collect { controller?.onAppResumed() }
    }
    // App lock timer (T-R1-SEC-02): background and foreground transitions from the platform host.
    LaunchedEffect(controller) {
        KiraAppEvents.background.collect { controller?.onAppBackgrounded() }
    }
    LaunchedEffect(controller) {
        KiraAppEvents.foreground.collect { controller?.onAppForegrounded() }
    }

    KiraTheme(dark = ui.darkTheme) {
        ProvideKiraLocale(ui.language) {
            val strings = LocalKiraStrings.current
            val memoryNeedsAttention = ui.memory.pendingApprovals.isNotEmpty() || ui.memory.pendingConfirmations.isNotEmpty()

            // The picker's "Set up provider" opens the same setup form as Settings, preset to that provider.
            val setupRequest = ui.modelSetupRequest
            if (setupRequest != null && !ui.locked) {
                key(setupRequest) {
                    ModelSetupSheet(
                        onSave = { input -> controller?.configureModel(input) == true },
                        onDismiss = { controller?.clearModelSetupRequest() },
                        initialProvider = setupRequest.provider,
                        initialEndpoint = setupRequest.endpoint,
                    )
                }
            }
            // Pairing a T3 machine and adding an MCP server both finish in the browser (#55).
            val pairing = ui.machinePairing
            if (pairing != null && !ui.locked) {
                val donePage = stringResource(Res.string.machines_pair_done_page)
                PairMachineSheet(
                    state = pairing,
                    onPair = { input -> controller?.pairMachine(input, donePage) },
                    onCancelPairing = { controller?.cancelMachinePairing() },
                    onDismiss = { controller?.dismissMachinePairing() },
                )
            }
            val storeRecovery = ui.storeRecovery
            if (storeRecovery != null) {
                StoreRecoverySheet(
                    status = storeRecovery.status,
                    backupAvailable = storeRecovery.backupAvailable,
                    busy = storeRecovery.busy,
                    onRestore = { passphrase -> controller?.recoverFromBackup(passphrase) },
                    onDismiss = { controller?.dismissStoreRecovery() },
                    onRestoreFromFile = openBackupFile?.let { open -> { passphrase -> controller?.recoverFromBackup(passphrase, open) } },
                )
            }
            val mcpConnect = ui.mcpConnect
            if (mcpConnect != null && !ui.locked) {
                val donePage = stringResource(Res.string.mcp_add_done_page)
                AddMcpServerSheet(
                    state = mcpConnect,
                    onConnect = { input -> controller?.connectMcpServer(input, donePage) },
                    onCancelConnect = { controller?.cancelMcpConnect() },
                    onDismiss = { controller?.dismissMcpConnect() },
                )
            }
            when {
                ui.locked -> {
                    val reason = stringResource(Res.string.lock_unlock_reason)
                    KiraLockScreen(
                        onUnlock = { controller?.unlockApp(reason) },
                        message = if (ui.unlockFailed) stringResource(Res.string.lock_not_verified) else null,
                    )
                }
                showGallery && route is KiraRoute.Gallery -> ComponentGallery(onClose = { route = KiraRoute.Chat() })
                route is KiraRoute.Onboarding -> OnboardingScreen(
                    onSelectLanguage = { controller?.setLanguage(it) },
                    onComplete = { route = KiraRoute.Chat() },
                )
                else -> {
                    val followUpTitle = stringResource(Res.string.reminder_follow_up)
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Kira.colors.surface)
                            .safeDrawingPadding()
                            .testTag("kira.root"),
                    ) {
                        val expanded = maxWidth >= 720.dp
                        val canShowInspector = maxWidth >= 900.dp
                        val isSecondaryFullScreen = route is KiraRoute.Voice || route is KiraRoute.Search || route is KiraRoute.Settings
                        val density = LocalDensity.current
                        val ime = WindowInsets.ime
                        val keyboardVisible by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }

                        val bodyContent: @Composable (Modifier) -> Unit = { mod ->
                            Box(modifier = mod.background(Kira.colors.surface)) {
                                when (route) {
                                    is KiraRoute.Chat -> ChatScreen(
                                        // A store that can't open is explained in the user's language; Retry reopens it.
                                        state = ui.chat,
                                        onSelectSpace = { controller?.selectSpace(it) },
                                        onSelectChat = { controller?.selectChat(it) },
                                        onNewChat = { controller?.createNewChat() },
                                        onSend = { text -> controller?.sendMessageAsync(text) },
                                        onStop = { controller?.stopActiveTurn() },
                                        onRetry = {
                                            if (ui.storeIssue != null) controller?.retryStart() else controller?.retryLastTurn()
                                        },
                                        onOpenVoice = { route = KiraRoute.Voice },
                                        onRecoverStore = controller?.let { c -> { c.openStoreRecovery() } },
                                        onOpenSettings = { route = KiraRoute.Settings },
                                        onOpenSearch = { route = KiraRoute.Search() },
                                        onAttach = pickFile?.takeIf { controller != null }?.let { pick ->
                                            val attach: () -> Unit = {
                                                attachScope.launch {
                                                    when (val picked = pick()) {
                                                        is FilePickResult.Picked -> controller?.addAttachment(picked.file)
                                                        FilePickResult.Unreadable -> controller?.reportUnreadableAttachment()
                                                        FilePickResult.Cancelled -> Unit
                                                    }
                                                }
                                            }
                                            attach
                                        },
                                        onRemoveAttachment = { controller?.removePendingAttachment(it) },
                                        onSharedTextUsed = { controller?.consumeSharedText() },
                                        voiceActions = voiceActions,
                                        onCreateSpace = controller?.let { c ->
                                            val create: (String, Boolean) -> Unit = { name, isolated -> c.createSpace(name, isolated) }
                                            create
                                        },
                                        showRecentChats = !expanded,
                                        modelPicker = ui.modelPicker,
                                        modelActions = controller?.modelPicker ?: ModelPickerActions.None,
                                        organize = ui.chatOrganize,
                                        chatActions = controller?.chatActions ?: ChatActions.None,
                                        fileSaver = fileSaver?.takeIf { controller != null },
                                        focusMessageId = (route as KiraRoute.Chat).focusMessageId,
                                        onEditMessage = { id, text -> controller?.editMessage(id, text) },
                                        onRegenerate = { controller?.regenerateReply(it) },
                                        onSelectVersion = { controller?.showMessageVersion(it) },
                                    )
                                    is KiraRoute.Search -> SearchScreen(
                                        state = ui.search,
                                        onQueryChange = { controller?.updateSearch(query = it) },
                                        onRoleFilterChange = { controller?.updateSearch(roleFilter = it) },
                                        onToggleAttachmentOnly = { controller?.updateSearch(toggleAttachment = true) },
                                        onOpenHit = { cid, messageId ->
                                            controller?.selectChat(cid, messageId)
                                            route = KiraRoute.Chat(cid, focusMessageId = messageId)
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
                                                    onAddMachine = { controller?.openMachinePairing() },
                                                    onRefreshMachine = { controller?.refreshMachine(it) },
                                                    onSummarizeThread = { mid, tid -> controller?.summarizeThread(mid, tid) },
                                                    onRemoveMachine = { controller?.removeMachine(it) },
                                                    modifier = Modifier.weight(1f),
                                                )
                                            } else {
                                                McpServersScreen(
                                                    state = ui.mcp,
                                                    onAddServer = { controller?.openMcpConnect() },
                                                    onSetPolicy = { sid, tool, pol -> controller?.setMcpToolPolicy(sid, tool, pol) },
                                                    onApproveDigest = { sid, tool -> controller?.approveMcpDigest(sid, tool) },
                                                    onRemoveServer = { controller?.removeMcpServer(it) },
                                                    onRefreshTools = { controller?.refreshMcpTools(it) },
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                        }
                                    }
                                    KiraRoute.Voice -> VoiceScreen(
                                        state = ui.voice,
                                        onStartSession = { controller?.startVoiceSession(requestMicrophone) },
                                        onEndSession = { controller?.endVoiceSession() },
                                        onBargeIn = { controller?.triggerVoiceBargeIn() },
                                        onToggleMicrophone = { controller?.toggleVoiceMicrophone() },
                                        onOpenSettings = { route = KiraRoute.Settings },
                                        onClose = { route = KiraRoute.Chat() },
                                    )
                                    is KiraRoute.Inbox -> InboxScreen(
                                        state = ui.inbox,
                                        onNewReminder = { controller?.createQuickReminder(followUpTitle) },
                                        onSnoozeReminder = { controller?.snoozeReminder(it) },
                                        onDoneReminder = { controller?.markReminderDone(it) },
                                        onDismissInbox = { controller?.dismissInboxItem(it) },
                                    )
                                    KiraRoute.Settings -> {
                                        val lockOnReason = stringResource(Res.string.app_lock_on_reason)
                                        val lockOffReason = stringResource(Res.string.app_lock_off_reason)
                                        SettingsScreen(
                                            state = ui.settings,
                                            onSelectLanguage = { controller?.setLanguage(it) },
                                            onToggleDarkTheme = { controller?.setDarkTheme(it) },
                                            onToggleAppLock = { on -> controller?.setAppLockEnabled(on, if (on) lockOnReason else lockOffReason) },
                                            onToggleQuietHours = { controller?.setQuietHoursEnabled(it) },
                                            onExportBackup = { controller?.exportEncryptedBackup(it) },
                                            onRestoreBackup = { controller?.restoreEncryptedBackup(it) },
                                            onExportDiagnostics = { controller?.exportDiagnosticsSummary() },
                                            onOpenMcp = {
                                                agentsSubTab = 1
                                                route = KiraRoute.Mcp
                                            },
                                            onOpenGallery = { if (showGallery) route = KiraRoute.Gallery },
                                            onSaveModel = { controller?.configureModel(it) == true },
                                            showGallery = showGallery,
                                            onSaveBackupToFile = fileSaver?.takeIf { controller != null }?.let { saver ->
                                                { controller?.saveBackupToFile(saver) }
                                            },
                                            onRestoreBackupFromFile = openBackupFile?.takeIf { controller != null }?.let { open ->
                                                { passphrase -> controller?.restoreBackupFromFile(passphrase, open) }
                                            },
                                            onToggleMemorySearch = { controller?.setMemorySearchEnabled(it) },
                                        )
                                    }
                                    KiraRoute.Onboarding, KiraRoute.Gallery -> Unit
                                }
                            }
                        }

                        if (expanded) {
                            // True Multi-Pane Desktop Workspace: Left Sidebar | Active Canvas | Collapsible Context Inspector
                            Row(modifier = Modifier.fillMaxSize()) {
                                Column(
                                    modifier = Modifier
                                        .width(252.dp)
                                        .fillMaxHeight()
                                        .background(Kira.colors.surfaceVariant)
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    // Brand header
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
                                        KiraCircleIconButton(
                                            icon = if (ui.darkTheme) KiraIconKind.SUN else KiraIconKind.MOON,
                                            contentDescriptionText = if (ui.darkTheme) stringResource(Res.string.light_mode) else stringResource(Res.string.dark_mode),
                                            onClick = { controller?.setDarkTheme(!ui.darkTheme) },
                                            sizeDp = 30,
                                            modifier = Modifier.testTag("shell.theme"),
                                        )
                                    }

                                    // Prominent Cobalt New Chat pill CTA
                                    KiraPrimaryPillButton(
                                        text = strings.newChat,
                                        icon = KiraIconKind.PLUS,
                                        onClick = {
                                            controller?.createNewChat()
                                            route = KiraRoute.Chat()
                                        },
                                        modifier = Modifier.fillMaxWidth().testTag("sidebar.new-chat"),
                                    )

                                    // Inline search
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
                                        inputModifier = Modifier.testTag("nav.search"),
                                    )

                                    if (ui.chat.spaceNames.size > 1) {
                                        KiraSegmentedControl(
                                            options = ui.chat.spaceNames.map { localizedSpaceName(it) },
                                            selectedIndex = ui.chat.spaceNames.indexOf(ui.chat.activeSpace).coerceAtLeast(0),
                                            onSelect = { idx -> controller?.selectSpace(ui.chat.spaceNames[idx]) },
                                            modifier = Modifier.fillMaxWidth(),
                                            optionTagPrefix = "sidebar.space",
                                        )
                                    }

                                    // Primary destination rail with Cobalt active pills
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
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
                                            badge = if (ui.inbox.reminders.isNotEmpty()) "${ui.inbox.reminders.size}" else null,
                                            modifier = Modifier.testTag("nav.inbox"),
                                        )
                                    }

                                    KiraDivider()

                                    // Scrollable Recent Conversations
                                    Text(
                                        text = stringResource(Res.string.recent_conversations),
                                        style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                        color = Kira.colors.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 6.dp),
                                    )
                                    LazyColumn(
                                        modifier = Modifier.weight(1f).fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        if (ui.chat.chats.isEmpty()) {
                                            item {
                                                Text(
                                                    text = stringResource(Res.string.no_conversations_yet),
                                                    style = Kira.typography.caption,
                                                    color = Kira.colors.onSurfaceVariant.copy(alpha = 0.72f),
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                                )
                                            }
                                        } else {
                                            items(ui.chat.chats, key = { it.id }) { chat ->
                                                val selected = route is KiraRoute.Chat && ui.chat.activeChatId == chat.id
                                                Column(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .kiraClickable(
                                                            shape = RoundedCornerShape(9.dp),
                                                            role = Role.Button,
                                                            contentDescriptionText = chat.title,
                                                            selectedState = selected,
                                                            onClick = {
                                                                controller?.selectChat(chat.id)
                                                                route = KiraRoute.Chat(chat.id)
                                                            },
                                                        )
                                                        .background(if (selected) Kira.colors.surfaceElevated else Color.Transparent)
                                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                                ) {
                                                    Text(
                                                        text = localizedChatTitle(chat.title),
                                                        style = Kira.typography.label.copy(
                                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                        ),
                                                        color = if (selected) Kira.colors.onSurface else Kira.colors.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    if (chat.preview.isNotBlank()) {
                                                        Text(
                                                            text = chat.preview,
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

                                    KiraDivider()

                                    // Compact bottom utility links
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(modifier = Modifier.weight(1f)) {
                                            KiraNavItem(
                                                label = strings.tabVoice,
                                                icon = KiraIconKind.VOICE,
                                                selected = route is KiraRoute.Voice,
                                                onClick = { route = KiraRoute.Voice },
                                                modifier = Modifier.testTag("nav.voice"),
                                            )
                                        }
                                        KiraCircleIconButton(
                                            icon = KiraIconKind.SETTINGS,
                                            contentDescriptionText = strings.settingsTitle,
                                            onClick = { route = KiraRoute.Settings },
                                            active = route is KiraRoute.Settings,
                                            sizeDp = 34,
                                            modifier = Modifier.testTag("nav.settings"),
                                        )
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

                                Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(Kira.colors.borderSubtle))

                                // Center Active Content Pane + Desktop Workspace Header
                                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(44.dp)
                                            .padding(horizontal = 16.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        val activeTitle = when (route) {
                                            is KiraRoute.Chat -> {
                                                val currentChat = ui.chat.chats.firstOrNull { it.id == ui.chat.activeChatId }
                                                localizedChatTitle(currentChat?.title ?: strings.tabChat)
                                            }
                                            is KiraRoute.Memory -> strings.memoryTitle
                                            is KiraRoute.Machines -> strings.machinesTitle
                                            KiraRoute.Mcp -> strings.mcpTitle
                                            is KiraRoute.Inbox -> strings.inboxTitle
                                            KiraRoute.Voice -> strings.voiceTitle
                                            is KiraRoute.Search -> strings.tabSearch
                                            KiraRoute.Settings -> strings.settingsTitle
                                            else -> strings.appName
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = activeTitle,
                                                style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                                color = Kira.colors.onSurface,
                                            )
                                            KiraStatusPill(
                                                text = localizedSpaceName(ui.chat.activeSpace),
                                                tone = KiraPillTone.NEUTRAL,
                                            )
                                        }
                                        if (canShowInspector) {
                                            KiraCircleIconButton(
                                                icon = KiraIconKind.PANEL_RIGHT,
                                                contentDescriptionText = stringResource(Res.string.toggle_context_panel),
                                                onClick = { showInspector = !showInspector },
                                                active = showInspector,
                                                sizeDp = 30,
                                                modifier = Modifier.testTag("desktop.inspector.toggle"),
                                            )
                                        }
                                    }
                                    KiraDivider()
                                    bodyContent(Modifier.weight(1f).fillMaxWidth())
                                }

                                // Optional Right Context & Workspace Inspector on wide desktop windows
                                if (canShowInspector && showInspector) {
                                    Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(Kira.colors.borderSubtle))
                                    DesktopContextInspector(
                                        ui = ui,
                                        onOpenSettings = { route = KiraRoute.Settings },
                                        onOpenMemory = { route = KiraRoute.Memory },
                                        onOpenAgents = { route = KiraRoute.Machines() },
                                        onOpenInbox = { route = KiraRoute.Inbox() },
                                        modifier = Modifier.width(236.dp).fillMaxHeight(),
                                    )
                                }
                            }
                        } else {
                            // Mobile Shell: Simplified 2-Icon Top Bar + Content + Flagship Floating Cobalt Pill Nav Bar
                            Column(modifier = Modifier.fillMaxSize()) {
                                if (route !is KiraRoute.Voice) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(48.dp)
                                            .padding(horizontal = 14.dp),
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
                                                    contentDescriptionText = stringResource(Res.string.back),
                                                    onClick = { route = KiraRoute.Chat() },
                                                    sizeDp = 34,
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

                                        // Clean 2-icon header: Search + NativeCmpKit Overflow Menu (⋯)
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            if (route !is KiraRoute.Search) {
                                                KiraCircleIconButton(
                                                    icon = KiraIconKind.SEARCH,
                                                    contentDescriptionText = strings.tabSearch,
                                                    onClick = { route = KiraRoute.Search() },
                                                    sizeDp = 36,
                                                    modifier = Modifier.testTag("nav.search"),
                                                )
                                            }
                                            Box {
                                                KiraCircleIconButton(
                                                    icon = KiraIconKind.MORE,
                                                    contentDescriptionText = stringResource(Res.string.more_options),
                                                    onClick = { showOverflowMenu = true },
                                                    active = showOverflowMenu,
                                                    sizeDp = 36,
                                                    modifier = Modifier.testTag("shell.more"),
                                                )
                                                val menuItems = buildList {
                                                    add(
                                                        KiraMenuItem(
                                                            title = strings.newChat,
                                                            testTag = "menu.new-chat",
                                                            onClick = {
                                                                controller?.createNewChat()
                                                                route = KiraRoute.Chat()
                                                            },
                                                        ),
                                                    )
                                                    add(
                                                        KiraMenuItem(
                                                            title = if (ui.darkTheme) {
                                                                stringResource(Res.string.light_mode)
                                                            } else {
                                                                stringResource(Res.string.dark_mode)
                                                            },
                                                            testTag = "shell.theme",
                                                            onClick = { controller?.setDarkTheme(!ui.darkTheme) },
                                                        ),
                                                    )
                                                    if (route !is KiraRoute.Settings) {
                                                        add(
                                                            KiraMenuItem(
                                                                title = strings.settingsTitle,
                                                                testTag = "nav.settings",
                                                                onClick = { route = KiraRoute.Settings },
                                                            ),
                                                        )
                                                    }
                                                    if (showGallery) {
                                                        add(
                                                            KiraMenuItem(
                                                                title = stringResource(Res.string.load_sample_workspace),
                                                                testTag = "debug.seed-populated",
                                                                onClick = {
                                                                    controller?.seedPopulatedWorkspace()
                                                                    route = KiraRoute.Chat()
                                                                },
                                                            ),
                                                        )
                                                        add(
                                                            KiraMenuItem(
                                                                title = strings.galleryLabel,
                                                                testTag = "kira.open-gallery",
                                                                onClick = { route = KiraRoute.Gallery },
                                                            ),
                                                        )
                                                    }
                                                }
                                                KiraMenu(
                                                    expanded = showOverflowMenu,
                                                    onDismiss = { showOverflowMenu = false },
                                                    items = menuItems,
                                                )
                                            }
                                        }
                                    }
                                    KiraDivider()
                                }

                                bodyContent(Modifier.weight(1f).fillMaxWidth())

                                // Flagship Floating Cobalt-Pill Navigation Bar (matches reference design)
                                if (!isSecondaryFullScreen && !keyboardVisible) {
                                    KiraFloatingNavBar(
                                        destinations = listOf(
                                            KiraNavDestination(
                                                testTag = "nav.chat",
                                                label = strings.tabChat,
                                                icon = KiraIconKind.CHAT,
                                                selected = route is KiraRoute.Chat,
                                                onClick = { route = KiraRoute.Chat() },
                                            ),
                                            KiraNavDestination(
                                                testTag = "nav.memory",
                                                label = strings.tabMemory,
                                                icon = KiraIconKind.MEMORY,
                                                selected = route is KiraRoute.Memory,
                                                badgeDot = memoryNeedsAttention,
                                                onClick = { route = KiraRoute.Memory },
                                            ),
                                            KiraNavDestination(
                                                testTag = "nav.machines",
                                                label = strings.tabMachines,
                                                icon = KiraIconKind.MACHINES,
                                                selected = route is KiraRoute.Machines || route is KiraRoute.Mcp,
                                                onClick = { route = KiraRoute.Machines() },
                                            ),
                                            KiraNavDestination(
                                                testTag = "nav.inbox",
                                                label = strings.tabInbox,
                                                icon = KiraIconKind.INBOX,
                                                selected = route is KiraRoute.Inbox,
                                                badgeDot = ui.inbox.reminders.isNotEmpty() || ui.inbox.inboxItems.isNotEmpty(),
                                                onClick = { route = KiraRoute.Inbox() },
                                            ),
                                        ),
                                        modifier = Modifier.testTag("nav.floating-bar"),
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

@Composable
private fun DesktopContextInspector(
    ui: KiraUiSnapshot,
    onOpenSettings: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenAgents: () -> Unit,
    onOpenInbox: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val noModel = !ui.chat.modelConfigured

    Column(
        modifier = modifier
            .background(Kira.colors.surfaceVariant)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(Res.string.workspace_overview),
            style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
            color = Kira.colors.onSurfaceVariant,
        )

        KiraCard(containerColor = Kira.colors.surfaceElevated, onClick = onOpenSettings) {
            Text(
                text = stringResource(Res.string.active_model),
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
            )
            KiraStatusPill(
                text = if (noModel) (stringResource(Res.string.needs_setup)) else ui.chat.activeRouteLabel,
                tone = if (noModel) KiraPillTone.WARNING else KiraPillTone.SUCCESS,
                showDot = true,
            )
        }

        KiraCard(containerColor = Kira.colors.surfaceElevated) {
            KiraListRow(
                title = stringResource(Res.string.tab_memory),
                subtitle = stringResource(Res.string.inspector_memory_count, ui.memory.activeMemories.size, ui.memory.pendingApprovals.size),
                leadingIcon = KiraIconKind.MEMORY,
                iconTint = Kira.colors.primary,
                onClick = onOpenMemory,
            )
            KiraDivider()
            KiraListRow(
                title = stringResource(Res.string.agents_tools),
                subtitle = stringResource(Res.string.inspector_agents_count, ui.machines.machines.size, ui.mcp.servers.size),
                leadingIcon = KiraIconKind.MACHINES,
                iconTint = Kira.colors.primary,
                onClick = onOpenAgents,
            )
            KiraDivider()
            KiraListRow(
                title = stringResource(Res.string.today_title),
                subtitle = stringResource(Res.string.inspector_today_count, ui.inbox.reminders.size, ui.inbox.todayCalendarSummary.size),
                leadingIcon = KiraIconKind.CLOCK,
                iconTint = Kira.colors.primary,
                onClick = onOpenInbox,
            )
        }

        Spacer(Modifier.weight(1f))

        Text(
            text = stringResource(Res.string.encrypted_local_first_vault),
            style = Kira.typography.caption,
            color = Kira.colors.onSurfaceVariant.copy(alpha = 0.75f),
        )
    }
}
