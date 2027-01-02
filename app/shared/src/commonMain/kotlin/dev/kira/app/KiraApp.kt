package dev.kira.app

import dev.kira.ui.kit.files.FileSaveOutcome
import dev.kira.ui.kit.files.FileSaver
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.zIndex
import dev.kira.ui.kit.components.dismissPlatformKeyboard
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import dev.kira.app.di.processKiraControllerOrNull
import dev.kira.core.logging.KiraLog
import dev.kira.core.logging.LogCategory
import dev.kira.ui.chat.ChatActions
import dev.kira.ui.chat.ChatListItemUi
import dev.kira.ui.chat.ChatScreen
import dev.kira.ui.chat.ChatsDirectoryScreen
import dev.kira.ui.chat.ModelPickerActions
import dev.kira.ui.chat.ThreadDirectorySheet
import dev.kira.ui.chat.VoiceMessageActions
import dev.kira.ui.chat.effectiveThreadStatus
import dev.kira.ui.chat.threadStatusLabel
import dev.kira.ui.chat.threadStatusTone
import dev.kira.ui.designsystem.components.KiraLayers
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraMobileScaffold
import dev.kira.ui.designsystem.components.LocalKiraModalCount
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
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.LocalKiraOverlayInsets
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.gallery.ComponentGallery
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.i18n.ProvideKiraLocale
import dev.kira.ui.designsystem.i18n.localizedChatTitle
import dev.kira.ui.designsystem.i18n.localizedSpaceName
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.active_model
import dev.kira.ui.designsystem.resources.agents_tools
import dev.kira.ui.designsystem.resources.assistants_title
import dev.kira.ui.designsystem.resources.chat_private_new
import dev.kira.ui.designsystem.resources.app_lock_off_reason
import dev.kira.ui.designsystem.resources.app_lock_on_reason
import dev.kira.ui.designsystem.resources.back
import dev.kira.ui.designsystem.resources.dark_mode
import dev.kira.ui.designsystem.resources.encrypted_local_first_vault
import dev.kira.ui.designsystem.resources.inspector_agents_count
import dev.kira.ui.designsystem.resources.inspector_memory_count
import dev.kira.ui.designsystem.resources.inspector_today_count
import dev.kira.ui.designsystem.resources.light_mode
import dev.kira.ui.designsystem.resources.clear_sample_workspace
import dev.kira.ui.designsystem.resources.load_sample_workspace
import dev.kira.ui.designsystem.resources.lock_not_verified
import dev.kira.ui.designsystem.resources.lock_unlock_reason
import dev.kira.ui.designsystem.resources.machines_pair_done_page
import dev.kira.ui.designsystem.resources.mcp_add_done_page
import dev.kira.ui.designsystem.resources.more_options
import dev.kira.ui.designsystem.resources.needs_setup
import dev.kira.ui.designsystem.resources.tab_chats
import dev.kira.ui.designsystem.resources.tab_home
import dev.kira.ui.designsystem.resources.tab_memory
import dev.kira.ui.designsystem.resources.tab_workspaces
import dev.kira.ui.designsystem.resources.threads_empty
import dev.kira.ui.designsystem.resources.threads_focused_section
import dev.kira.ui.designsystem.resources.threads_search_placeholder
import dev.kira.ui.designsystem.resources.today_title
import dev.kira.ui.designsystem.resources.toggle_context_panel
import dev.kira.ui.designsystem.resources.workspace_overview
import dev.kira.ui.designsystem.security.KiraLockScreen
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraTheme
import dev.kira.ui.inbox.InboxScreen
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import dev.kira.ui.chat.RemoteBrowserCallbacks
import dev.kira.ui.chat.RemoteBrowserCanvas
import dev.kira.ui.chat.RemoteViewportMode
import dev.kira.ui.machines.DaemonSetupSheet
import dev.kira.ui.machines.MachinesScreen
import dev.kira.ui.machines.PairMachineSheet
import dev.kira.ui.mcp.AddMcpServerSheet
import dev.kira.ui.mcp.McpServersScreen
import dev.kira.ui.memory.MemoryEditResult
import dev.kira.ui.memory.MemoryScreen
import dev.kira.ui.onboarding.OnboardingScreen
import dev.kira.ui.search.SearchScreen
import dev.kira.ui.settings.StoreRecoverySheet
import dev.kira.ui.settings.ModelSetupSheet
import dev.kira.ui.settings.SettingsScreen
import dev.kira.ui.settings.SettingsSection
import dev.kira.ui.settings.settingsSectionTitle
import dev.kira.ui.voice.VoiceScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * Root adaptive Kira R1 application shell backed by [KiraAppController] and the live encrypted
 * [KiraStore] (T-R1-UI-03..12).
 *
 * - Compact windows use NativeCmpKit top and tab bars. The keyboard takes the bottom tab bar’s space.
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
    seedVisualTour: Boolean = false,
    guideFirstLaunch: Boolean = false,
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
    /** Full native attachment pickers (`Camera`, `Photos`, `Files`). Takes precedence over [pickFile]. */
    attachmentPickers: AttachmentPickers? = null,
    /** Opens the OS app-settings page when a permission (such as Camera) was previously denied. */
    openAppSettings: (() -> Unit)? = null,
    /** The host's save dialog for chat exports and backups (C-11, AT-BACKUP-01); null keeps them on the device. */
    saveFile: SaveFile? = null,
    /** The host's open dialog for any file type, used to restore a backup file; null hides restore from a file. */
    openBackupFile: (suspend () -> FilePickResult)? = null,
) {
    val attachScope = rememberCoroutineScope()
    val effectivePickers: AttachmentPickers? = remember(attachmentPickers, pickFile) {
        attachmentPickers ?: pickFile?.let { AttachmentPickers(pickFiles = it) }
    }
    fun launchAttachmentPicker(picker: suspend () -> FilePickResult) {
        val ctrl = controller ?: return
        attachScope.launch {
            ctrl.setAttachmentBusy(true)
            try {
                when (val picked = picker()) {
                    is FilePickResult.Picked -> ctrl.addAttachment(picked.file)
                    is FilePickResult.PickedMany -> ctrl.addAttachments(picked.files)
                    FilePickResult.PermissionDenied -> {
                        ctrl.setAttachmentBusy(false)
                        ctrl.reportCameraPermissionDenied()
                    }
                    FilePickResult.Unavailable -> {
                        ctrl.setAttachmentBusy(false)
                        ctrl.reportCameraUnavailable()
                    }
                    FilePickResult.Unreadable -> {
                        ctrl.setAttachmentBusy(false)
                        ctrl.reportUnreadableAttachment()
                    }
                    FilePickResult.Cancelled -> ctrl.setAttachmentBusy(false)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                ctrl.setAttachmentBusy(false)
                throw e
            } catch (_: Throwable) {
                ctrl.setAttachmentBusy(false)
                ctrl.reportUnreadableAttachment()
            }
        }
    }
    val rootClipboard = LocalClipboardManager.current
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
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
                    if (requestMicrophone()) actions.startRecording() else controller.reportMicrophoneDenied()
                }
            }
        }
    }
    val ui by (controller?.ui?.collectAsState() ?: remember { mutableStateOf(KiraUiSnapshot()) })
    val navigationState = remember(controller) {
        mutableStateOf(KiraShellNavigationMemory.consumeFor(controller))
    }
    var navigation by navigationState
    LaunchedEffect(controller, navigation) {
        if (controller != null) {
            KiraShellNavigationMemory.owner = controller
            KiraShellNavigationMemory.last = navigation
        }
    }
    val route = navigation.current
    val navigate: (KiraRoute) -> Unit = remember(navigationState) {
        { target ->
            val current = navigationState.value
            if (target != current.current) {
                KiraLog.trace(LogCategory.UI, "Nav", "open_${target::class.simpleName}")
            }
            navigationState.value = current.open(target)
        }
    }
    val openSubscreen: (KiraRoute) -> Unit = remember(navigationState) {
        { target ->
            navigationState.value = navigationState.value.openSubscreen(target)
        }
    }
    val modalCount = remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val keyboardVisible by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val canLeave = !ui.locked && ui.modelSetupRequest == null && ui.machinePairing == null && ui.daemonSetup == null && ui.remoteBrowserCanvas == null && ui.mcpConnect == null && ui.storeRecovery == null
    // Hardware back dismisses IME first; top-bar Back and edge-swipe clear IME and pop in one tap.
    val goBack: () -> Unit = {
        when (navigation.backAction(route, !canLeave || modalCount.intValue > 0, keyboardVisible)) {
            ShellBackAction.None -> Unit
            ShellBackAction.HideKeyboard -> {
                focus.clearFocus()
                keyboard?.hide()
            }
            ShellBackAction.Return -> navigation = navigation.backFrom(route)
        }
    }
    val onTopBarBack: () -> Unit = {
        focus.clearFocus()
        keyboard?.hide()
        if (navigation.canGoBack) {
            KiraLog.trace(LogCategory.UI, "Nav", "back_from_${route::class.simpleName}")
            navigation = navigation.backFrom(route)
        }
    }
    // Windows own modal dismissal. A completed platform gesture or toolbar action shares this route callback.
    if (LocalNavigationEventDispatcherOwner.current != null) {
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = ui.remoteBrowserCanvas != null,
            onBackCompleted = { controller?.returnBrowserControl() },
        )
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = ui.remoteBrowserCanvas == null && navigation.canGoBack && canLeave && modalCount.intValue == 0,
            onBackCompleted = goBack,
        )
    }
    var showInspector by remember { mutableStateOf(true) }
    var openModelSetupFromGuide by remember { mutableStateOf(false) }

    // FrameWatchdog intentionally does NOT run a continuous `while (true) { withFrameNanos }` loop:
    // an always-on frame callback forces Skia/Metal CADisplayLink to render at 60-120 FPS even while idle,
    // causing severe battery drain and thermal throttling on iOS. Compose must idle at 0 FPS when nothing animates.

    LaunchedEffect(ui.offerOnboarding, guideFirstLaunch, seedPopulated) {
        if (guideFirstLaunch && ui.offerOnboarding && !seedPopulated && deepLinks?.value == null && route is KiraRoute.Chat) {
            navigation = KiraShellNavigation(KiraRoute.Onboarding)
        }
    }
    LaunchedEffect(route) {
        if (route != KiraRoute.Settings && route !is KiraRoute.SettingsSectionRoute) openModelSetupFromGuide = false
    }

    LaunchedEffect(controller, showGallery, seedPopulated, seedVisualTour) {
        controller?.isDebugBuild = showGallery
        controller?.start(seedPopulated = seedPopulated, seedVisualTour = seedVisualTour)
    }
    val hasReminders = ui.inbox.reminders.isNotEmpty()
    val hasDaemons = ui.machines.daemons.isNotEmpty()
    LaunchedEffect(hasReminders, hasDaemons, seedPopulated) {
        if ((hasReminders || hasDaemons) && !seedPopulated) requestNotifications?.invoke()
    }
    LaunchedEffect(deepLinks, ui.ready) {
        if (!ui.ready) return@LaunchedEffect
        deepLinks?.collect { link ->
            if (link != null) {
                (deepLinks as? MutableStateFlow<String?>)?.compareAndSet(link, null)
                if (showGallery && link.trim().equals("kira://seed-visual-tour", ignoreCase = true)) {
                    controller?.seedPopulatedWorkspace(includeVisualTourExtras = true)
                    navigation = KiraShellNavigation(KiraRoute.Chat())
                    return@collect
                }
                val resolvedLink = DeepLinkRouter.resolve(link)
                val target = resolvedLink.route
                when {
                    target is KiraRoute.Chat && resolvedLink.action == "new" -> {
                        controller?.createNewChat()
                        navigation = KiraShellNavigation(KiraRoute.Chat())
                    }
                    target is KiraRoute.Chat && resolvedLink.action == "home" -> {
                        controller?.openHomeChat()
                        navigation = KiraShellNavigation(KiraRoute.Chat())
                    }
                    target is KiraRoute.Chat && target.chatId != null -> {
                        if (!target.spaceId.isNullOrBlank()) {
                            controller?.selectSpace(target.spaceId)
                        }
                        controller?.selectChat(target.chatId)
                        navigation = KiraShellNavigation(target)
                    }
                    target is KiraRoute.Voice && resolvedLink.action == "start" -> {
                        navigation = KiraShellNavigation(KiraRoute.Voice)
                        controller?.startVoiceSession(requestMicrophone)
                    }
                    target is KiraRoute.Inbox && target.reminderId != null -> {
                        when (target.action) {
                            "snooze" -> controller?.snoozeReminder(target.reminderId, target.snoozeMinutes ?: 15L)
                            "done" -> controller?.markReminderDone(target.reminderId)
                        }
                        navigation = KiraShellNavigation(target)
                    }
                    else -> navigation = KiraShellNavigation(target)
                }
            }
        }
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

    KiraTheme(dark = ui.darkTheme) {
        ProvideShellLocale(ui.language, modalCount) {
            val strings = LocalKiraStrings.current
            val memoryNeedsAttention = ui.memory.pendingApprovals.isNotEmpty() || ui.memory.pendingConfirmations.isNotEmpty()
            var showAssistantsSheet by remember { mutableStateOf(false) }
            var showThreadDirectory by remember { mutableStateOf(false) }
            val homeChat = remember(ui.chat.chats) { ui.chat.chats.firstOrNull { it.isHome } }
            val focusedThreads = remember(ui.chat.chats) { ui.chat.chats.filter { !it.isHome } }
            val threadsNeedAttention = remember(focusedThreads) {
                focusedThreads.any { chat ->
                    val st = effectiveThreadStatus(chat)
                    st == "running" || st == "waiting_approval"
                }
            }

            if (showThreadDirectory && !ui.locked) {
                ThreadDirectorySheet(
                    chats = ui.chat.chats,
                    activeChatId = ui.chat.activeChatId,
                    onSelectChat = { chatId ->
                        controller?.selectChat(chatId)
                        navigate(KiraRoute.Chat(chatId))
                    },
                    onNewThread = {
                        controller?.createNewChat()
                        navigate(KiraRoute.Chat())
                    },
                    onOpenHome = {
                        controller?.openHomeChat()
                        navigate(KiraRoute.Chat())
                    },
                    onDismiss = { showThreadDirectory = false },
                )
            }

            if (showAssistantsSheet && !ui.locked) {
                AssistantsRoutinesSheet(
                    state = ui.assistants,
                    onSaveAssistant = { h, n, p -> controller?.saveAssistant(h, n, p) },
                    onDeleteAssistant = { controller?.deleteAssistant(it) },
                    onSaveRoutine = { n, steps -> controller?.saveRoutine(n, steps) },
                    onRunRoutine = { controller?.runRoutine(it) },
                    onDeleteRoutine = { controller?.deleteRoutine(it) },
                    onOpenAutomations = { controller?.openAutomationsHub() },
                    onDismiss = { showAssistantsSheet = false },
                )
            }

            if (ui.showAutomationsHub && !ui.locked) {
                ScriptsAutomationsSheet(
                    state = ui.automations,
                    onRefresh = { controller?.refreshAutomationsHub() },
                    onToggleRoutineEnabled = { did, rid, enabled -> controller?.toggleDaemonRoutineEnabled(did, rid, enabled) },
                    onUpdateNotifyPolicy = { did, rid, policy -> controller?.updateDaemonRoutineNotifyPolicy(did, rid, policy) },
                    onRunRoutineNow = { did, rid -> controller?.runDaemonRoutineNow(did, rid) },
                    onDeleteRoutine = { did, rid -> controller?.deleteDaemonRoutine(did, rid) },
                    onRunScriptNow = { script -> controller?.runReusableScript(script) },
                    onScheduleScript = { script, daemonId, name, cronExpr, notifyPolicy, argsJson ->
                        controller?.scheduleReusableScript(script, daemonId, name, cronExpr, notifyPolicy, argsJson)
                    },
                    onScheduleScriptWithOptions = { script, daemonId, name, cronExpr, notifyPolicy, priority, maxStoredRuns, argsJson ->
                        controller?.scheduleReusableScript(script, daemonId, name, cronExpr, notifyPolicy, argsJson, priority, maxStoredRuns)
                    },
                    onUpdateRoutineSettings = { did, rid, prio, cap ->
                        controller?.updateDaemonRoutineSettings(did, rid, prio, cap)
                    },
                    onOpenRoutineHistory = { did, rid, title, daemonLabel ->
                        controller?.openScheduleHistory(did, rid, title, daemonLabel)
                    },
                    onSaveScript = { id, name, desc, runtime, source, daemonId ->
                        controller?.saveReusableScript(id, name, desc, runtime, source, daemonId)
                    },
                    onDeleteScript = { script -> controller?.deleteReusableScript(script) },
                    onClearPrefillDraft = { controller?.clearAutomationsPrefillDraft() },
                    onRowOperation = controller?.let { c -> { row, op -> c.executeAutomationOperation(row, op) } },
                    onDismiss = { controller?.dismissAutomationsHub() },
                )
            }

            val scheduleHistory = ui.scheduleHistory
            if (scheduleHistory != null && !ui.locked) {
                ScheduleHistorySheet(
                    state = scheduleHistory,
                    onLoadMore = { controller?.loadMoreScheduleHistory() },
                    onUpdateSettings = { prio, cap ->
                        controller?.updateDaemonRoutineSettings(scheduleHistory.daemonId, scheduleHistory.scheduleId, prio, cap)
                    },
                    onDismiss = { controller?.dismissScheduleHistory() },
                )
            }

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
            val daemonSetup = ui.daemonSetup
            if (daemonSetup != null && !ui.locked) {
                val clipboard = LocalClipboardManager.current
                DaemonSetupSheet(
                    state = daemonSetup,
                    onProbeSshHostKey = { host, port -> controller?.probeDaemonSshHostKey(host, port) },
                    onInstallViaSsh = { input -> controller?.installDaemonViaSsh(input) },
                    onConnectTailscale = { input -> controller?.connectDaemonTailscale(input) },
                    onScanLan = { controller?.scanDaemonLan() },
                    onSelectLanHost = { host -> controller?.selectDaemonLanHost(host) },
                    onClaimPairingUrl = { url -> controller?.claimDaemonPairingUrl(url) },
                    onCopyText = { text -> clipboard.setText(AnnotatedString(text)) },
                    onDismiss = { controller?.dismissDaemonSetup() },
                    initialTab = dev.kira.ui.machines.DaemonSetupTab.QR_URL,
                    onRelayUrlChange = { url -> controller?.setDaemonDefaultRelayUrl(url) },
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
            val remoteBrowser = ui.remoteBrowserCanvas
            LaunchedEffect(remoteBrowser != null) {
                // Cleanly drop focus & dismiss native keyboard whenever entering or leaving remote browser takeover.
                focus.clearFocus(force = true)
                keyboard?.hide()
                dismissPlatformKeyboard()
            }
            Box(modifier = Modifier.fillMaxSize()) {
            when {
                ui.locked -> {
                    val reason = stringResource(Res.string.lock_unlock_reason)
                    KiraLockScreen(
                        onUnlock = { controller?.unlockApp(reason) },
                        message = if (ui.unlockFailed) stringResource(Res.string.lock_not_verified) else null,
                    )
                }
                showGallery && route is KiraRoute.Gallery -> ComponentGallery(onClose = goBack)
                route is KiraRoute.Onboarding -> OnboardingScreen(
                    onSelectLanguage = { controller?.setLanguage(it) },
                    initialStep = ui.onboardingStep,
                    onStepChanged = { controller?.setOnboardingStep(it) },
                    onBack = if (navigation.hasParent) goBack else null,
                    onSkip = {
                        controller?.skipOnboarding()
                        if (navigation.hasParent) {
                            goBack()
                        } else {
                            navigation = KiraShellNavigation(KiraRoute.Chat())
                        }
                    },
                    onComplete = {
                        controller?.finishOnboarding()
                        if (navigation.hasParent) goBack() else navigate(KiraRoute.Chat())
                    },
                    onSetUpModel = {
                        controller?.finishOnboarding()
                        openModelSetupFromGuide = true
                        if (navigation.hasParent) {
                            onTopBarBack()
                        } else {
                            navigation = KiraShellNavigation(KiraRoute.Settings)
                                .openSubscreen(KiraRoute.SettingsSectionRoute(SettingsSection.MODELS))
                        }
                    },
                    onQuickConnect = controller?.let { c ->
                        { providerId, apiKey -> c.quickConnectProvider(providerId, apiKey) }
                    },
                )
                else -> {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(KiraLayers.canvas)
                            .testTag("kira.root"),
                    ) {
                        val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 2f)
                        val expanded = maxWidth >= 720.dp
                        val viewportHeight = maxHeight
                        val canShowInspector = maxWidth >= (900 + 300 * (fontScale - 1)).dp

                        val bodyContent: @Composable (Modifier) -> Unit = { mod ->
                            Box(modifier = mod.background(KiraLayers.canvas)) {
                                when (route) {
                                    is KiraRoute.Chat -> ChatScreen(
                                        // A store that can't open is explained in the user's language; Retry reopens it.
                                        state = ui.chat,
                                        liveOverlayFlow = controller?.liveStreamingOverlay,
                                        onSelectSpace = remember(controller) { { id -> controller?.selectSpace(id) } },
                                        onSelectChat = remember(controller) { { id -> controller?.selectChat(id) } },
                                        onNewChat = remember(controller) { { controller?.createNewChat() } },
                                        onSend = remember(controller) { { text -> controller?.sendMessageAsync(text) } },
                                        onStop = remember(controller) { { controller?.stopActiveTurn() } },
                                        onRetry = remember(controller, ui.storeIssue) {
                                            { if (ui.storeIssue != null) controller?.retryStart() else controller?.retryLastTurn() }
                                        },
                                        onOpenVoice = remember(navigate) { { navigate(KiraRoute.Voice) } },
                                        onRecoverStore = remember(controller) { controller?.let { c -> { c.openStoreRecovery() } } },
                                        onOpenSettings = remember(openSubscreen) { { openSubscreen(KiraRoute.Settings) } },
                                        onOpenSearch = remember(navigate) { { navigate(KiraRoute.Search()) } },
                                        onAttach = remember(controller, effectivePickers) {
                                            effectivePickers?.pickFiles?.takeIf { controller != null }?.let { pick ->
                                                { launchAttachmentPicker(pick) }
                                            }
                                        },
                                        onAttachCamera = remember(controller, effectivePickers) {
                                            effectivePickers?.pickCamera?.takeIf { controller != null }?.let { pick ->
                                                { launchAttachmentPicker(pick) }
                                            }
                                        },
                                        onAttachPhotos = remember(controller, effectivePickers) {
                                            effectivePickers?.pickPhotos?.takeIf { controller != null }?.let { pick ->
                                                { launchAttachmentPicker(pick) }
                                            }
                                        },
                                        onOpenAppSettings = openAppSettings,
                                        onRemoveAttachment = remember(controller) { { id -> controller?.removePendingAttachment(id) } },
                                        onOpenThread = remember(controller, navigate) {
                                            { threadId ->
                                                controller?.selectChat(threadId)
                                                navigate(KiraRoute.Chat(threadId))
                                            }
                                        },
                                        onKeepThreadInMain = remember(controller) { { threadId -> controller?.keepThreadInMain(threadId) } },
                                        onBackToHome = remember(controller, navigate) {
                                            controller?.let { c ->
                                                {
                                                    c.openParentChat()
                                                    navigate(KiraRoute.Chat())
                                                }
                                            }
                                        },
                                        onSharedTextUsed = remember(controller) { { controller?.consumeSharedText() } },
                                        voiceActions = voiceActions,
                                        onCreateSpace = remember(controller) {
                                            controller?.let { c ->
                                                val create: (String, Boolean) -> Unit = { name, isolated -> c.createSpace(name, isolated) }
                                                create
                                            }
                                        },
                                        showRecentChats = !expanded,
                                        modelPicker = ui.modelPicker,
                                        modelActions = controller?.modelPicker ?: ModelPickerActions.None,
                                        organize = ui.chatOrganize,
                                        chatActions = controller?.chatActions ?: ChatActions.None,
                                        fileSaver = fileSaver?.takeIf { controller != null },
                                        focusMessageId = route.focusMessageId,
                                        onEditMessage = remember(controller) { { id, text -> controller?.editMessage(id, text) } },
                                        onRegenerate = remember(controller) { { id -> controller?.regenerateReply(id) } },
                                        onSelectVersion = remember(controller) { { id -> controller?.showMessageVersion(id) } },
                                        onExcludeMessageFromContext = remember(controller) {
                                            { id, excluded, includeReply ->
                                                controller?.setMessageExcludedFromContext(id, excluded, includeReply)
                                            }
                                        },
                                        onDeleteMessageFromChat = remember(controller) {
                                            { id, includeReply ->
                                                controller?.deleteMessageFromChat(id, includeReply)
                                            }
                                        },
                                        onDraftChanged = remember(controller) { { text -> controller?.updateChatDraft(text) } },
                                        onFlushDraft = remember(controller) { { controller?.flushChatDrafts() } },
                                        onCancelQueuedFollowUp = remember(controller) { { controller?.cancelQueuedFollowUp() } },
                                        onApproveEffect = remember(controller) { { id -> controller?.approveEffect(id, createStandingRule = false) } },
                                        onApproveEffectAlways = remember(controller) { { id -> controller?.approveEffect(id, createStandingRule = true) } },
                                        onApproveEffectSession = remember(controller) { { id -> controller?.approveEffectSession(id) } },
                                        onEnableWorkspaceFullAutonomy = remember(controller) { { id -> controller?.enableWorkspaceFullAutonomy(id) } },
                                        onDenyEffect = remember(controller) { { id -> controller?.denyEffect(id) } },
                                        onConfirmMemory = remember(controller) { { id -> controller?.confirmMemory(id) } },
                                        onForgetMemory = remember(controller) { { id -> controller?.forgetMemory(id) } },
                                        onSlashNavigate = remember(controller, navigate, openSubscreen) {
                                            { action ->
                                                when (action) {
                                                    "new" -> controller?.createNewChat()
                                                    "private" -> controller?.createNewPrivateChat()
                                                    "assistants" -> showAssistantsSheet = true
                                                    "memory" -> navigate(KiraRoute.Memory)
                                                    "mcp" -> navigate(KiraRoute.Mcp)
                                                    "t3" -> navigate(KiraRoute.Machines())
                                                    "browser" -> controller?.openLiveBrowser()
                                                    "voice" -> navigate(KiraRoute.Voice)
                                                    "settings" -> openSubscreen(KiraRoute.Settings)
                                                }
                                            }
                                        },
                                        resolveCitation = remember(controller) { { cite -> controller?.resolveCitation(cite) } },
                                        onBrowserTakeControl = remember(controller) { { controller?.takeBrowserControl() } },
                                        onBrowserReturnControl = remember(controller) { { controller?.returnBrowserControl() } },
                                        onBrowserClose = remember(controller) { { controller?.closeLiveBrowser() } },
                                        onBrowserSyncToWorkspace = remember(controller) {
                                            controller?.let { c -> { c.syncBrowserSessionToWorkspace() } }
                                        },
                                        onSubmitBrowserSecret = remember(controller) {
                                            { key, value, domain, ref, snapId ->
                                                controller?.submitInlineBrowserSecret(key, value, domain, ref, snapId)
                                            }
                                        },
                                        onDismissBrowserSecret = remember(controller) { { controller?.dismissInlineBrowserSecret() } },
                                        onContinueMessage = remember(controller) { { id -> controller?.continueStepLimitMessage(id, marathon = false) } },
                                        onContinueUntilFinished = remember(controller) { { id -> controller?.continueStepLimitMessage(id, marathon = true) } },
                                        onOpenAutomations = remember(controller) { { controller?.openAutomationsHub() } },
                                        onStopChatAutomation = remember(controller) { { did, rid -> controller?.toggleDaemonRoutineEnabled(did, rid, false) } },
                                        onSaveMessageAsScript = remember(controller) { { msg -> controller?.openSaveScriptFromMessage(msg) } },
                                        onRichUiAction = remember(controller, uriHandler, rootClipboard, navigate) {
                                            { actionType, payload, label ->
                                                val normalized = actionType.trim().lowercase()
                                                when (normalized) {
                                                    "open_url", "url" -> {
                                                        if (payload.startsWith("https://") || payload.startsWith("http://")) {
                                                            runCatching { uriHandler.openUri(payload) }
                                                        }
                                                    }
                                                    "copy" -> {
                                                        if (payload.isNotBlank()) {
                                                            rootClipboard.setText(androidx.compose.ui.text.AnnotatedString(payload))
                                                        }
                                                    }
                                                    "open_sheet", "navigate", "open_route" -> when (payload.trim().lowercase()) {
                                                        "automations", "scripts" -> controller?.openAutomationsHub()
                                                        "settings" -> navigate(KiraRoute.Settings)
                                                        "memory" -> navigate(KiraRoute.Memory)
                                                        "workspaces", "machines" -> navigate(KiraRoute.Machines())
                                                        "chats" -> navigate(KiraRoute.Chats)
                                                        else -> Unit
                                                    }
                                                    "routine_action" -> {
                                                        // Open Automations control center instead of sending an unintended chat prompt (P1-28).
                                                        controller?.openAutomationsHub()
                                                    }
                                                    "send_prompt", "prompt", "reply" -> {
                                                        val promptText = payload.trim().ifEmpty { label.trim() }
                                                        if (promptText.isNotEmpty()) {
                                                            controller?.sendMessageAsync(promptText)
                                                        }
                                                    }
                                                    else -> Unit
                                                }
                                            }
                                        },
                                        onExportBugReportSlice = remember(controller, fileSaver) {
                                            { slice -> controller?.exportBugReportSlice(slice, fileSaver) }
                                        },
                                        debugReportsEnabled = showGallery,
                                        onOpenScheduleHistory = remember(controller) {
                                            { did, sid, title, label ->
                                                controller?.openScheduleHistory(did, sid, title, label)
                                            }
                                        },
                                        loadAttachmentBytes = remember(controller) {
                                            { sha: String -> controller?.loadAttachmentBytes(sha) }
                                        },
                                    )
                                    KiraRoute.Chats -> ChatsDirectoryScreen(
                                        chats = ui.chat.chats,
                                        activeChatId = ui.chat.activeChatId,
                                        onSelectChat = { chatId ->
                                            controller?.selectChat(chatId)
                                            navigate(KiraRoute.Chat(chatId))
                                        },
                                        onNewChat = {
                                            controller?.createNewChat()
                                            navigate(KiraRoute.Chat())
                                        },
                                        onOpenHome = {
                                            controller?.openHomeChat()
                                            navigate(KiraRoute.Chat())
                                        },
                                        onTogglePinChats = { ids -> controller?.togglePinChats(ids) },
                                        onRenameChat = { id, title -> controller?.renameChat(id, title) },
                                        onAiRenameChats = { ids -> controller?.aiRenameChats(ids) },
                                        onArchiveChats = { ids, cascade -> controller?.archiveChats(ids, cascade) },
                                        onDeleteChats = { ids, cascade -> controller?.deleteChats(ids, cascade) },
                                        aiRenamingChatIds = ui.chat.aiRenamingChatIds,
                                    )
                                    is KiraRoute.Search -> SearchScreen(
                                        state = ui.search,
                                        onQueryChange = { controller?.updateSearch(query = it) },
                                        onRoleFilterChange = { controller?.updateSearch(roleFilter = it) },
                                        onToggleAttachmentOnly = { controller?.updateSearch(toggleAttachment = true) },
                                        onOpenHit = { cid, messageId ->
                                            controller?.selectChat(cid, messageId)
                                            navigate(KiraRoute.Chat(cid, focusMessageId = messageId))
                                        },
                                    )
                                    KiraRoute.Memory -> {
                                        val space = ui.chat.activeSpace
                                        fun memoryIsVisible(memoryId: String): Boolean {
                                            val current = controller?.ui?.value ?: return false
                                            return current.ready && !current.locked && current.chat.activeSpace == space &&
                                                current.memory.containsMemory(memoryId)
                                        }
                                        key(controller, space, ui.ready) {
                                            MemoryScreen(
                                                state = ui.memory,
                                                onConfirmMemory = { controller?.confirmMemory(it) },
                                                onForgetMemory = { controller?.forgetMemory(it) },
                                                onApproveEffect = { controller?.approveEffect(it, createStandingRule = false) },
                                                onApproveEffectAlways = { controller?.approveEffect(it, createStandingRule = true) },
                                                onApproveEffectSession = { controller?.approveEffectSession(it) },
                                                onEnableWorkspaceFullAutonomy = { controller?.enableWorkspaceFullAutonomy(it) },
                                                onDenyEffect = { controller?.denyEffect(it) },
                                                readDetail = { id ->
                                                    if (memoryIsVisible(id)) {
                                                        controller?.memoryDetail(id)?.takeIf { memoryIsVisible(id) }
                                                    } else {
                                                        null
                                                    }
                                                },
                                                onEditMemory = { id, value ->
                                                    when {
                                                        controller == null -> MemoryEditResult.FAILED
                                                        !memoryIsVisible(id) -> MemoryEditResult.NOT_FOUND
                                                        else -> controller.editMemory(id, value)
                                                    }
                                                },
                                                onOpenSource = { id, chatId, messageId ->
                                                    if (memoryIsVisible(id)) {
                                                        controller?.selectChat(chatId, messageId)
                                                        navigate(KiraRoute.Chat(chatId, focusMessageId = messageId))
                                                    }
                                                },
                                                onAddMemory = { type, text -> controller?.addManualMemory(type, text) },
                                                onTogglePinMemory = { id, pinned -> controller?.togglePinMemory(id, pinned) },
                                                onToggleLearningPaused = { paused -> controller?.setMemoryLearningPaused(paused) },
                                                onExportMemories = { controller?.exportMemoriesJson() },
                                                onCreateNote = { title, body -> controller?.createNote(title, body) },
                                                onToggleChecklistItem = { itemId, done -> controller?.toggleChecklistItem(itemId, done) },
                                                onDeleteNote = { noteId -> controller?.deleteNote(noteId) },
                                                onDeleteKnowledgeDoc = { docId -> controller?.deleteKnowledgeDocument(docId) },
                                                onUpdateLifeItemStatus = { id, status -> controller?.updateLifeItemStatus(id, status) },
                                                onDeleteLifeItem = { id -> controller?.deleteLifeItem(id) },
                                                onMarkReminderDone = { id -> controller?.markReminderDone(id) },
                                                onSnoozeReminder = { id, mins -> controller?.snoozeReminder(id, mins.toLong()) },
                                                onDeleteReminder = { id -> controller?.deleteReminder(id) },
                                                onRestoreTrashedItem = { kind, id -> controller?.restoreTrashedItem(kind, id) },
                                                onDeleteTrashedPermanently = { kind, id -> controller?.deleteTrashedPermanently(kind, id) },
                                                onEmptyTrash = { controller?.emptyTrash() },
                                                onSaveSkill = { draft -> controller?.saveSkill(draft) },
                                                onImportSkill = { md -> controller?.importSkillMarkdown(md) },
                                                onToggleSkillActivation = { id, always -> controller?.toggleSkillActivation(id, always) },
                                                onPromoteSkill = { id -> controller?.promoteSkill(id) },
                                                onDemoteSkill = { id -> controller?.demoteSkill(id) },
                                                onDeleteSkill = { id -> controller?.deleteSkill(id) },
                                            )
                                        }
                                    }
                                    is KiraRoute.Machines, KiraRoute.Mcp -> {
                                        val selectedTab = if (route is KiraRoute.Mcp) 1 else 0
                                        val outerOverlay = LocalKiraOverlayInsets.current
                                        Column(modifier = Modifier.fillMaxSize()) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(
                                                        start = 16.dp,
                                                        end = 16.dp,
                                                        top = outerOverlay.calculateTopPadding() + 8.dp,
                                                        bottom = 8.dp,
                                                    ),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                KiraSegmentedControl(
                                                    options = listOf(strings.machinesTitle, strings.mcpTitle),
                                                    selectedIndex = selectedTab,
                                                    onSelect = { idx ->
                                                        navigation = navigation.switchPeer(if (idx == 0) KiraRoute.Machines() else KiraRoute.Mcp)
                                                    },
                                                    modifier = Modifier.fillMaxWidth(),
                                                    optionTagPrefix = "agents.tab",
                                                )
                                            }
                                            CompositionLocalProvider(
                                                LocalKiraOverlayInsets provides PaddingValues(bottom = outerOverlay.calculateBottomPadding()),
                                            ) {
                                                if (selectedTab == 0) {
                                                    MachinesScreen(
                                                        state = ui.machines,
                                                        onAddMachine = { controller?.openMachinePairing() },
                                                        onAddDaemon = { controller?.openDaemonSetup() },
                                                        onRefreshMachine = { controller?.refreshMachine(it) },
                                                        onRefreshDaemon = { controller?.refreshDaemon(it) },
                                                        onCheckDaemonUpdate = { controller?.checkDaemonUpdate(it) },
                                                        onUpdateDaemon = { controller?.selfUpdateDaemon(it) },
                                                        onUpdateDaemonConnection = { id, user, pass, relay ->
                                                            controller?.updateDaemonConnection(id, user, pass, relay)
                                                        },
                                                        onToggleDaemonFullAutonomy = { id, enabled ->
                                                            controller?.setDaemonFullAutonomy(id, enabled)
                                                        },
                                                        readThreadItems = { machineId, threadId -> controller?.readThreadItems(machineId, threadId).orEmpty() },
                                                        onSummarizeThread = { mid, tid -> controller?.summarizeThread(mid, tid) },
                                                        onRemoveMachine = { controller?.removeMachine(it) },
                                                        onRemoveDaemon = { controller?.removeDaemon(it) },
                                                        onUnquarantineMachine = { controller?.unquarantineMachine(it) },
                                                        onSetModeLimit = { mid, mode -> controller?.setMachineModeLimit(mid, mode) },
                                                        onOpenAutomations = { controller?.openAutomationsHub() },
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
                                                        onReEnableServer = { controller?.reEnableMcpServer(it) },
                                                        onUnquarantineServer = { controller?.unquarantineMcpServer(it) },
                                                        onSetServerTrusted = { sid, trusted -> controller?.setMcpServerTrusted(sid, trusted) },
                                                        onDisable = { controller?.disableMcpServer(it) },
                                                        onSyncToDaemon = { controller?.syncMcpServerToDaemon(it) },
                                                        onRunSavedScript = { controller?.runSavedScript(it) },
                                                        onSetSavedScriptTrusted = { id, trusted -> controller?.setSavedScriptTrusted(id, trusted) },
                                                        onDeleteSavedScript = { controller?.deleteSavedScript(it) },
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    KiraRoute.Voice -> VoiceScreen(
                                        state = ui.voice,
                                        onStartSession = { controller?.startVoiceSession(requestMicrophone) },
                                        onEndSession = { controller?.endVoiceSession() },
                                        onBargeIn = { controller?.triggerVoiceBargeIn() },
                                        onToggleMicrophone = { controller?.toggleVoiceMicrophone() },
                                        onOpenSettings = {
                                            navigation = navigation.openSubscreen(KiraRoute.SettingsSectionRoute(SettingsSection.MODELS))
                                        },
                                        onClose = onTopBarBack,
                                        showTopBar = !expanded,
                                    )
                                    is KiraRoute.Inbox -> InboxScreen(
                                        state = ui.inbox,
                                        onNewReminder = { title, localIso, zoneId -> controller?.createReminder(title, localIso, zoneId) ?: false },
                                        onSnoozeReminder = { controller?.snoozeReminder(it) },
                                        onDoneReminder = { controller?.markReminderDone(it) },
                                        onDismissInbox = { controller?.dismissInboxItem(it) },
                                        showHeaderTitle = expanded,
                                    )
                                    KiraRoute.Settings, is KiraRoute.SettingsSectionRoute -> {
                                        val lockOnReason = stringResource(Res.string.app_lock_on_reason)
                                        val lockOffReason = stringResource(Res.string.app_lock_off_reason)
                                        val activeSection = (route as? KiraRoute.SettingsSectionRoute)?.section ?: SettingsSection.ROOT
                                        SettingsScreen(
                                            state = ui.settings,
                                            onSelectLanguage = { controller?.setLanguage(it) },
                                            onToggleDarkTheme = { controller?.setDarkTheme(it) },
                                            onToggleAppLock = { on -> controller?.setAppLockEnabled(on, if (on) lockOnReason else lockOffReason) },
                                            onToggleQuietHours = { controller?.setQuietHoursEnabled(it) },
                                            onToggleVoiceDirectSend = { controller?.setVoiceDirectSend(it) },
                                            onExportBackup = { controller?.exportEncryptedBackup(it) },
                                            onRestoreBackup = { controller?.restoreEncryptedBackup(it) },
                                            onExportDiagnostics = { controller?.exportDiagnosticsSummary() },
                                            onOpenMcp = {
                                                navigation = navigation.openSubscreen(KiraRoute.Mcp)
                                            },
                                            onOpenMachines = {
                                                navigation = navigation.openSubscreen(KiraRoute.Machines())
                                            },
                                            onOpenDaemonSetup = { controller?.openDaemonSetup() },
                                            onOpenGallery = { if (showGallery) navigate(KiraRoute.Gallery) },
                                            onSaveModel = { controller?.configureModel(it) == true },
                                            showGallery = showGallery,
                                            onSaveBackupToFile = fileSaver?.takeIf { controller != null }?.let { saver ->
                                                { controller?.saveBackupToFile(saver) }
                                            },
                                            onRestoreBackupFromFile = openBackupFile?.takeIf { controller != null }?.let { open ->
                                                { passphrase -> controller?.restoreBackupFromFile(passphrase, open) }
                                            },
                                            openModelSetup = openModelSetupFromGuide,
                                            onOpenOnboarding = {
                                                controller?.resumeOnboarding()
                                                navigation = navigation.openSubscreen(KiraRoute.Onboarding)
                                            },
                                            onToggleMemorySearch = { controller?.setMemorySearchEnabled(it) },
                                            onSetMonthlyBudgetDollars = { controller?.setMonthlyBudgetDollars(it) },
                                            onSelectDefaultChatModel = { controller?.setDefaultChatModel(it) },
                                            onSelectFastModel = { controller?.setFastModel(it) },
                                            onSelectImageGenModel = { controller?.setImageGenModel(it) },
                                            onSelectChatNamingModel = { controller?.setChatNamingModel(it) },
                                            onSaveChatNamingRules = { controller?.setChatNamingRules(it) },
                                            onToggleChatNamingAutoRename = { controller?.setChatNamingAutoRename(it) },
                                            onToggleDecisionModelEnabled = { controller?.setDecisionModelEnabled(it) },
                                            onSelectDecisionModel = { controller?.setDecisionModel(it) },
                                            onSelectLiveVoiceModel = { controller?.setLiveVoiceModel(it) },
                                            onSelectTranscriptionModel = { controller?.setTranscriptionModel(it) },
                                            onSaveWebSearchConfig = { provider, apiKey, baseUrl, exclusive ->
                                                controller?.setWebSearchConfig(provider, apiKey, baseUrl, exclusive)
                                            },
                                            onSelectThinkingEffort = { controller?.setThinkingEffort(it) },
                                            onSelectChatContextSize = { controller?.setChatContextSize(it) },
                                            onToggleAutoDeleteCompleted = { controller?.setAutoDeleteCompleted(it) },
                                            onToggleShowMessageCost = { controller?.setShowMessageCost(it) },
                                            onSaveDiagnosticsToFile = fileSaver?.takeIf { controller != null }?.let { saver ->
                                                { controller?.saveDiagnosticsToFile(saver) }
                                            },
                                            onClearBrowserSessionData = { controller?.clearBrowserSessionData() },
                                            onToggleBrowserFullAutonomy = { controller?.setBrowserFullAutonomy(it) },
                                            onToggleFullAutonomyMaster = { controller?.setFullAutonomyMaster(it) },
                                            onSelectGranularAutonomyPolicy = { k, m -> controller?.setGranularAutonomyPolicy(k, m) },
                                            onSaveBrowserSecret = { key, value, domain ->
                                                controller?.saveBrowserSecret(key, value, domain)
                                            },
                                            onDeleteBrowserSecret = { key ->
                                                controller?.deleteBrowserSecret(key)
                                            },
                                            onToggleDeepDebugMode = { controller?.setDeepDebugMode(it) },
                                            onSaveDebugSinkConfig = { enabled, url, token ->
                                                controller?.saveDebugSinkConfig(enabled, url, token)
                                            },
                                            onUploadDebugLogsNow = { controller?.uploadDebugLogsNow() },
                                            onClearDebugLogs = { controller?.clearDebugLogs() },
                                            onSavePushRelayUrl = { url -> controller?.setPushRelayUrl(url) },
                                            onToggleRedactLockScreen = { enabled -> controller?.setRedactLockScreen(enabled) },
                                            onSelectReminderSoundStyle = { style -> controller?.setReminderSoundStyle(style) },
                                            onSendTestDaemonPush = { controller?.sendTestDaemonPush() },
                                            onSelectTurnExecutionMode = { mode -> controller?.setTurnExecutionMode(mode) },
                                            onSelectPrimaryExecutionDaemon = { id -> controller?.setPrimaryExecutionDaemon(id) },
                                            onSelectOfflineFallbackPolicy = { policy -> controller?.setOfflineFallbackPolicy(policy) },
                                            onSelectChatSyncPolicy = { policy -> controller?.setChatSyncPolicy(policy) },
                                            onSelectBackgroundTurnNotifyPolicy = { policy -> controller?.setBackgroundTurnNotifyPolicy(policy) },
                                            onSelectBackgroundTurnNotifyThresholdSecs = { secs -> controller?.setBackgroundTurnNotifyThresholdSecs(secs) },
                                            onSyncDaemonChatsNow = { controller?.syncDaemonChatsNow() },
                                            onRevokeDaemonExecutionKeys = { controller?.revokeDaemonExecutionKeys() },
                                            section = activeSection,
                                            onSelectSection = { target ->
                                                if (target == SettingsSection.ROOT) {
                                                    navigate(KiraRoute.Settings)
                                                } else {
                                                    navigation = navigation.openSubscreen(KiraRoute.SettingsSectionRoute(target))
                                                }
                                            },
                                        )
                                    }
                                    KiraRoute.Onboarding, KiraRoute.Gallery -> Unit
                                }
                            }
                        }

                        if (expanded) {
                            // True Multi-Pane Desktop Workspace: Left Sidebar | Active Canvas | Collapsible Context Inspector
                            Row(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
                                Column(
                                    modifier = Modifier
                                        .width(252.dp)
                                        .fillMaxHeight()
                                        .background(KiraLayers.card)
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    var sidebarThreadFilter by remember { mutableStateOf("") }
                                    val visibleSidebarThreads = remember(focusedThreads, sidebarThreadFilter) {
                                        val q = sidebarThreadFilter.trim().lowercase()
                                        if (q.isEmpty()) focusedThreads
                                        else focusedThreads.filter {
                                            it.title.lowercase().contains(q) ||
                                                it.preview.lowercase().contains(q) ||
                                                it.summaryReceipt.orEmpty().lowercase().contains(q)
                                        }
                                    }
                                    LazyColumn(
                                        modifier = Modifier.weight(1f).fillMaxWidth().testTag("sidebar.destinations"),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        item(key = "sidebar-brand", contentType = "sidebar-brand") {
                                            // Brand header
                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Row(
                                                    modifier = Modifier.weight(1f),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    KiraLogoMark(size = 40.dp, modifier = Modifier.testTag("sidebar.brand"))
                                                    Text(
                                                        text = strings.appName,
                                                        style = Kira.typography.title,
                                                        color = Kira.colors.onSurface,
                                                        modifier = Modifier.weight(1f).testTag("kira.placeholder"),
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
                                        }

                                        item(key = "sidebar-new-chat", contentType = "sidebar-cta") {
                                            // Prominent Cobalt New Chat pill CTA
                                            KiraPrimaryPillButton(
                                                text = strings.newChat,
                                                icon = KiraIconKind.PLUS,
                                                onClick = {
                                                    controller?.createNewChat()
                                                    navigate(KiraRoute.Chat())
                                                },
                                                modifier = Modifier.fillMaxWidth().testTag("sidebar.new-chat"),
                                            )
                                        }

                                        item(key = "sidebar-search", contentType = "sidebar-search") {
                                            // Inline search
                                            KiraTextField(
                                                value = ui.search.query,
                                                onValueChange = { q ->
                                                    controller?.updateSearch(query = q)
                                                    if (q.isNotEmpty() && route !is KiraRoute.Search) {
                                                        navigate(KiraRoute.Search(q))
                                                    }
                                                },
                                                placeholder = strings.tabSearch,
                                                leadingIcon = KiraIconKind.SEARCH,
                                                singleLine = true,
                                                inputModifier = Modifier.testTag("nav.search"),
                                            )
                                        }

                                        if (ui.chat.spaceNames.size > 1) {
                                            item(key = "sidebar-space", contentType = "sidebar-nav") {
                                                var spacesOpen by remember { mutableStateOf(false) }
                                                Box {
                                                    KiraNavItem(
                                                        label = localizedSpaceName(ui.chat.activeSpace),
                                                        icon = KiraIconKind.LAYERS,
                                                        selected = false,
                                                        onClick = { spacesOpen = true },
                                                        modifier = Modifier.testTag("sidebar.space"),
                                                    )
                                                    KiraMenu(
                                                        expanded = spacesOpen,
                                                        onDismiss = { spacesOpen = false },
                                                        items = ui.chat.spaceNames.mapIndexed { index, name ->
                                                            KiraMenuItem(localizedSpaceName(name), testTag = "sidebar.space.$index") {
                                                                spacesOpen = false
                                                                controller?.selectSpace(name)
                                                            }
                                                        },
                                                    )
                                                }
                                            }
                                        }

                                        item(key = "sidebar-nav-chat", contentType = "sidebar-nav") {
                                            KiraNavItem(
                                                label = strings.tabChat,
                                                icon = KiraIconKind.CHAT,
                                                selected = route is KiraRoute.Chat,
                                                onClick = { navigate(KiraRoute.Chat()) },
                                                modifier = Modifier.testTag("nav.chat"),
                                            )
                                        }
                                        item(key = "sidebar-nav-memory", contentType = "sidebar-nav") {
                                            KiraNavItem(
                                                label = strings.tabMemory,
                                                icon = KiraIconKind.MEMORY,
                                                selected = route is KiraRoute.Memory,
                                                onClick = { navigate(KiraRoute.Memory) },
                                                badge = if (memoryNeedsAttention) "!" else null,
                                                modifier = Modifier.testTag("nav.memory"),
                                            )
                                        }
                                        item(key = "sidebar-nav-machines", contentType = "sidebar-nav") {
                                            KiraNavItem(
                                                label = strings.tabMachines,
                                                icon = KiraIconKind.MACHINES,
                                                selected = route is KiraRoute.Machines || route is KiraRoute.Mcp,
                                                onClick = { navigate(KiraRoute.Machines()) },
                                                modifier = Modifier.testTag("nav.machines"),
                                            )
                                        }
                                        item(key = "sidebar-nav-inbox", contentType = "sidebar-nav") {
                                            KiraNavItem(
                                                label = strings.tabInbox,
                                                icon = KiraIconKind.INBOX,
                                                selected = route is KiraRoute.Inbox,
                                                onClick = { navigate(KiraRoute.Inbox()) },
                                                badge = if (ui.inbox.reminders.isNotEmpty()) "${ui.inbox.reminders.size}" else null,
                                                modifier = Modifier.testTag("nav.inbox"),
                                            )
                                        }

                                        item(key = "sidebar-divider", contentType = "sidebar-divider") { KiraDivider() }

                                        homeChat?.let { home ->
                                            item(key = "sidebar-home", contentType = "sidebar-home") {
                                                // Pinned Main Kira Home Stream
                                                val homeSelected = route is KiraRoute.Chat && ui.chat.activeChatId == home.id
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .testTag("sidebar.main-kira")
                                                        .clip(RoundedCornerShape(10.dp))
                                                        .background(
                                                            if (homeSelected) Kira.colors.navPill.copy(alpha = 0.16f)
                                                            else KiraLayers.raised,
                                                        )
                                                        .kiraClickable(
                                                            shape = RoundedCornerShape(10.dp),
                                                            role = Role.Button,
                                                            contentDescriptionText = localizedChatTitle(home.title, isHome = true),
                                                            selectedState = homeSelected,
                                                            onClick = {
                                                                controller?.selectChat(home.id)
                                                                navigate(KiraRoute.Chat(home.id))
                                                            },
                                                        )
                                                        .padding(horizontal = 10.dp, vertical = 9.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    KiraVectorIcon(
                                                        kind = KiraIconKind.SPARKLES,
                                                        tint = Kira.colors.primary,
                                                        size = 16.dp,
                                                    )
                                                    Column(
                                                        modifier = Modifier.weight(1f),
                                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                                    ) {
                                                        Text(
                                                            text = localizedChatTitle(home.title, isHome = true),
                                                            style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                                            color = Kira.colors.onSurface,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        if (home.preview.isNotBlank()) {
                                                            Text(
                                                                text = home.preview,
                                                                style = Kira.typography.caption,
                                                                color = Kira.colors.onSurfaceVariant,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        item(key = "sidebar-threads-header", contentType = "sidebar-threads-header") {
                                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(
                                                    text = stringResource(Res.string.threads_focused_section),
                                                    style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                                    color = Kira.colors.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                                if (focusedThreads.size >= 4) {
                                                    KiraTextField(
                                                        value = sidebarThreadFilter,
                                                        onValueChange = { sidebarThreadFilter = it },
                                                        placeholder = stringResource(Res.string.threads_search_placeholder),
                                                        leadingIcon = KiraIconKind.SEARCH,
                                                        singleLine = true,
                                                        inputModifier = Modifier.testTag("sidebar.threads.filter"),
                                                    )
                                                }
                                            }
                                        }

                                        if (visibleSidebarThreads.isEmpty()) {
                                            item(key = "sidebar-threads-empty", contentType = "sidebar-empty") {
                                                Text(
                                                    text = stringResource(Res.string.threads_empty),
                                                    style = Kira.typography.caption,
                                                    color = Kira.colors.onSurfaceVariant.copy(alpha = 0.72f),
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                                )
                                            }
                                        } else {
                                            items(
                                                items = visibleSidebarThreads,
                                                key = { chat -> "sidebar-chat-${chat.id}" },
                                                contentType = { "sidebar-chat" },
                                            ) { chat ->
                                                val selected = route is KiraRoute.Chat && ui.chat.activeChatId == chat.id
                                                val status = effectiveThreadStatus(chat)
                                                Column(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .testTag("sidebar.chat.${chat.id}")
                                                        .kiraClickable(
                                                            shape = RoundedCornerShape(9.dp),
                                                            role = Role.Button,
                                                            contentDescriptionText = localizedChatTitle(chat.title),
                                                            selectedState = selected,
                                                            onClick = {
                                                                controller?.selectChat(chat.id)
                                                                navigate(KiraRoute.Chat(chat.id))
                                                            },
                                                        )
                                                        .background(if (selected) KiraLayers.raised else Color.Transparent)
                                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                                ) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        if (status == "running" || status == "waiting_approval") {
                                                            Box(
                                                                modifier = Modifier
                                                                    .size(7.dp)
                                                                    .clip(CircleShape)
                                                                    .background(if (status == "waiting_approval") Kira.colors.warning else Kira.colors.primary),
                                                            )
                                                        }
                                                        Text(
                                                            text = localizedChatTitle(chat.title),
                                                            style = Kira.typography.label.copy(
                                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                            ),
                                                            color = if (selected) Kira.colors.onSurface else Kira.colors.onSurfaceVariant,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                            modifier = Modifier.weight(1f),
                                                        )
                                                    }
                                                    val sub = chat.summaryReceipt?.takeIf { it.isNotBlank() } ?: chat.preview
                                                    if (sub.isNotBlank()) {
                                                        Text(
                                                            text = sub,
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
                                                onClick = { navigate(KiraRoute.Voice) },
                                                modifier = Modifier.testTag("nav.voice"),
                                            )
                                        }
                                        KiraCircleIconButton(
                                            icon = KiraIconKind.SETTINGS,
                                            contentDescriptionText = strings.settingsTitle,
                                            onClick = { navigate(KiraRoute.Settings) },
                                            active = route is KiraRoute.Settings || route is KiraRoute.SettingsSectionRoute,
                                            sizeDp = 34,
                                            modifier = Modifier.testTag("nav.settings"),
                                        )
                                        if (showGallery) {
                                            KiraCircleIconButton(
                                                icon = KiraIconKind.LAYERS,
                                                contentDescriptionText = strings.galleryLabel,
                                                onClick = { navigate(KiraRoute.Gallery) },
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
                                            .heightIn(min = 44.dp)
                                            .padding(horizontal = 12.dp, vertical = 2.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        val activeTitle = when (route) {
                                            is KiraRoute.Chat -> {
                                                val currentChat = ui.chat.chats.firstOrNull { it.id == ui.chat.activeChatId }
                                                localizedChatTitle(
                                                    currentChat?.title ?: strings.tabChat,
                                                    isHome = currentChat?.isHome == true,
                                                )
                                            }
                                            KiraRoute.Chats -> stringResource(Res.string.tab_chats)
                                            is KiraRoute.Memory -> strings.memoryTitle
                                            is KiraRoute.Machines -> strings.machinesTitle
                                            KiraRoute.Mcp -> strings.mcpTitle
                                            is KiraRoute.Inbox -> strings.inboxTitle
                                            KiraRoute.Voice -> strings.voiceTitle
                                            is KiraRoute.Search -> strings.tabSearch
                                            KiraRoute.Settings -> strings.settingsTitle
                                            is KiraRoute.SettingsSectionRoute -> settingsSectionTitle(route.section)
                                            else -> strings.appName
                                        }
                                        Row(
                                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            if (navigation.canGoBack) {
                                                KiraCircleIconButton(
                                                    icon = KiraIconKind.BACK,
                                                    contentDescriptionText = stringResource(Res.string.back),
                                                    onClick = onTopBarBack,
                                                    sizeDp = 30,
                                                    modifier = Modifier.testTag("shell.back"),
                                                )
                                            }
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                Text(
                                                    text = activeTitle,
                                                    style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                                    color = Kira.colors.onSurface,
                                                )
                                                // In a short landscape conversation, the Space chooser already names this Space.
                                                if (route !is KiraRoute.Chat || viewportHeight >= 480.dp) {
                                                    Text(
                                                        text = localizedSpaceName(ui.chat.activeSpace),
                                                        style = Kira.typography.caption,
                                                        color = Kira.colors.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(contentAlignment = Alignment.TopEnd) {
                                                KiraCircleIconButton(
                                                    icon = KiraIconKind.THREADS,
                                                    contentDescriptionText = strings.threadsTitle,
                                                    onClick = { showThreadDirectory = true },
                                                    sizeDp = 30,
                                                    modifier = Modifier.testTag("nav.threads"),
                                                )
                                                if (threadsNeedAttention) {
                                                    Box(
                                                        modifier = Modifier
                                                            .padding(top = 6.dp, end = 6.dp)
                                                            .size(7.dp)
                                                            .clip(CircleShape)
                                                            .background(Kira.colors.primary)
                                                            .testTag("nav.threads.badge"),
                                                    )
                                                }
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
                                    }
                                    KiraDivider()
                                    bodyContent(Modifier.weight(1f).fillMaxWidth())
                                }

                                // Optional Right Context & Workspace Inspector on wide desktop windows
                                if (canShowInspector && showInspector) {
                                    Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(Kira.colors.borderSubtle))
                                    DesktopContextInspector(
                                        ui = ui,
                                        onOpenSettings = { navigate(KiraRoute.Settings) },
                                        onOpenMemory = { navigate(KiraRoute.Memory) },
                                        onOpenAgents = { navigate(KiraRoute.Machines()) },
                                        onOpenInbox = { navigate(KiraRoute.Inbox()) },
                                        modifier = Modifier.width(236.dp).fillMaxHeight(),
                                    )
                                }
                            }
                        } else {
                            val menuItems = buildList {
                                add(
                                    KiraMenuItem(
                                        title = strings.newChat,
                                        testTag = "menu.new-chat",
                                        icon = KiraIconKind.PLUS,
                                        onClick = {
                                            controller?.createNewChat()
                                            navigate(KiraRoute.Chat())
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
                                        icon = if (ui.darkTheme) KiraIconKind.SUN else KiraIconKind.MOON,
                                        onClick = { controller?.setDarkTheme(!ui.darkTheme) },
                                    ),
                                )
                                add(
                                    KiraMenuItem(
                                        title = strings.tabInbox,
                                        testTag = "nav.inbox",
                                        icon = KiraIconKind.INBOX,
                                        onClick = { navigation = navigation.openSubscreen(KiraRoute.Inbox()) },
                                    ),
                                )
                                add(
                                    KiraMenuItem(
                                        title = stringResource(Res.string.chat_private_new),
                                        testTag = "nav.private-chat",
                                        icon = KiraIconKind.LOCK,
                                        onClick = {
                                            controller?.createNewPrivateChat()
                                            navigate(KiraRoute.Chat())
                                        },
                                    ),
                                )
                                add(
                                    KiraMenuItem(
                                        title = stringResource(Res.string.assistants_title),
                                        testTag = "nav.assistants",
                                        icon = KiraIconKind.SPARKLES,
                                        onClick = { showAssistantsSheet = true },
                                    ),
                                )
                                if (showGallery) {
                                    add(
                                        KiraMenuItem(
                                            title = stringResource(Res.string.load_sample_workspace),
                                            testTag = "debug.seed-populated",
                                            onClick = {
                                                controller?.seedPopulatedWorkspace()
                                                navigate(KiraRoute.Chat())
                                            },
                                        ),
                                    )
                                    if (ui.hasSampleWorkspace) {
                                        add(
                                            KiraMenuItem(
                                                title = stringResource(Res.string.clear_sample_workspace),
                                                destructive = true,
                                                icon = KiraIconKind.DELETE,
                                                testTag = "debug.clear-sample",
                                                onClick = {
                                                    controller?.clearSampleWorkspace()
                                                    navigate(KiraRoute.Chat())
                                                },
                                            ),
                                        )
                                    }
                                    add(
                                        KiraMenuItem(
                                            title = strings.galleryLabel,
                                            testTag = "kira.open-gallery",
                                            onClick = { navigate(KiraRoute.Gallery) },
                                        ),
                                    )
                                }
                            }
                            val isPrimaryTabRoute = (
                                route is KiraRoute.Chat ||
                                    route is KiraRoute.Chats ||
                                    route is KiraRoute.Memory ||
                                    route is KiraRoute.Machines ||
                                    route is KiraRoute.Mcp ||
                                    route is KiraRoute.Settings
                                ) && !navigation.hasParent
                            val showBottomTabs = isPrimaryTabRoute && !keyboardVisible && remoteBrowser == null
                            val homeLabel = stringResource(Res.string.tab_home)
                            val chatsLabel = stringResource(Res.string.tab_chats)
                            val workspacesLabel = stringResource(Res.string.tab_workspaces)
                            val bottomDestinations = if (showBottomTabs) {
                                listOf(
                                    KiraNavDestination(
                                        testTag = "nav.chat",
                                        label = homeLabel,
                                        icon = KiraIconKind.HOME,
                                        selected = route is KiraRoute.Chat,
                                        onClick = {
                                            focus.clearFocus()
                                            keyboard?.hide()
                                            if (route is KiraRoute.Chat && !ui.chat.isHomeChat) {
                                                controller?.openHomeChat()
                                            }
                                            navigate(KiraRoute.Chat())
                                        },
                                    ),
                                    KiraNavDestination(
                                        testTag = "nav.threads",
                                        label = chatsLabel,
                                        icon = KiraIconKind.CHAT,
                                        selected = route is KiraRoute.Chats,
                                        badgeDot = threadsNeedAttention,
                                        onClick = {
                                            focus.clearFocus()
                                            keyboard?.hide()
                                            navigate(KiraRoute.Chats)
                                        },
                                    ),
                                    KiraNavDestination(
                                        testTag = "nav.memory",
                                        label = strings.tabMemory,
                                        icon = KiraIconKind.MEMORY,
                                        selected = route is KiraRoute.Memory,
                                        badgeDot = memoryNeedsAttention || ui.inbox.reminders.isNotEmpty() || ui.inbox.inboxItems.isNotEmpty(),
                                        onClick = {
                                            focus.clearFocus()
                                            keyboard?.hide()
                                            navigate(KiraRoute.Memory)
                                        },
                                    ),
                                    KiraNavDestination(
                                        testTag = "nav.machines",
                                        label = workspacesLabel,
                                        icon = KiraIconKind.MACHINES,
                                        selected = route is KiraRoute.Machines || route is KiraRoute.Mcp,
                                        onClick = {
                                            focus.clearFocus()
                                            keyboard?.hide()
                                            navigate(KiraRoute.Machines())
                                        },
                                    ),
                                    KiraNavDestination(
                                        testTag = "nav.settings",
                                        label = strings.tabSettings,
                                        icon = KiraIconKind.SETTINGS,
                                        selected = route is KiraRoute.Settings,
                                        onClick = {
                                            focus.clearFocus()
                                            keyboard?.hide()
                                            navigate(KiraRoute.Settings)
                                        },
                                    ),
                                )
                            } else {
                                emptyList()
                            }
                            val isSettingsDetail = route is KiraRoute.SettingsSectionRoute
                            KiraMobileScaffold(
                                compactTabLabels = fontScale >= 1.5f && maxWidth < 280.dp * fontScale,
                                title = when (route) {
                                    is KiraRoute.Search -> strings.tabSearch
                                    KiraRoute.Chats -> chatsLabel
                                    KiraRoute.Settings -> strings.settingsTitle
                                    is KiraRoute.SettingsSectionRoute -> settingsSectionTitle(route.section)
                                    KiraRoute.Memory -> strings.memoryTitle
                                    is KiraRoute.Machines -> workspacesLabel
                                    KiraRoute.Mcp -> strings.mcpTitle
                                    is KiraRoute.Inbox -> strings.inboxTitle
                                    else -> strings.appName
                                },
                                backLabel = stringResource(Res.string.back),
                                searchLabel = strings.tabSearch,
                                moreLabel = stringResource(Res.string.more_options),
                                showTopBar = route != KiraRoute.Voice && remoteBrowser == null,
                                onBack = if (navigation.canGoBack) onTopBarBack else null,
                                onSearch = if (route is KiraRoute.Search || isSettingsDetail) null else ({ navigate(KiraRoute.Search()) }),
                                menu = if (isSettingsDetail) emptyList() else menuItems,
                                destinations = bottomDestinations,
                                inlineChatActions = route is KiraRoute.Chat && !navigation.canGoBack &&
                                    !ui.chat.isHomeChat && ui.chat.activeChatId != null && ui.chatOrganize.title.isNotBlank() &&
                                    controller != null && fontScale < 1.45f && viewportHeight >= 420.dp,
                                reverseScrollCollapse = route is KiraRoute.Chat,
                                scrollResetKey = if (route is KiraRoute.Chat) (ui.chat.activeChatId to ui.chat.messages.isEmpty()) else route,
                                content = bodyContent,
                            )
                        }
                    }
                }
            }
            if (remoteBrowser != null && !ui.locked) {
                // Render RemoteBrowserCanvas as a full-screen overlay ABOVE KiraMobileScaffold instead of
                // disposing/remounting NativeCmpKit's AdaptiveScaffold (UIKit UITabBarController/UINavigationController),
                // preventing the iOS UIKit responder-chain freeze when returning control back to Kira.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(20f)
                        .background(KiraLayers.canvas),
                ) {
                    val remoteBrowserCallbacks = remember(controller) {
                        object : RemoteBrowserCallbacks {
                            override fun onTap(cssX: Double, cssY: Double) {
                                controller?.remoteBrowserTap(cssX, cssY)
                            }

                            override fun onScroll(cssX: Double, cssY: Double, deltaX: Double, deltaY: Double) {
                                controller?.remoteBrowserScroll(cssX, cssY, deltaX, deltaY)
                            }

                            override fun onInsertText(text: String) {
                                controller?.remoteBrowserInsertText(text)
                            }

                            override fun onKey(key: String) {
                                controller?.remoteBrowserKey(key)
                            }

                            override fun onToggleViewport(mode: RemoteViewportMode) {
                                controller?.remoteBrowserToggleViewport(mode)
                            }

                            override fun onContinueOnPhone(url: String) {
                                controller?.remoteBrowserContinueOnPhone(url)
                            }

                            override fun onDoneHandBack() {
                                controller?.returnBrowserControl()
                            }
                        }
                    }
                    RemoteBrowserCanvas(
                        state = remoteBrowser,
                        callbacks = remoteBrowserCallbacks,
                    )
                }
            }
            }
        }
    }
}

@Composable
private fun ProvideShellLocale(
    language: KiraLanguage,
    modalCount: MutableIntState,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalKiraModalCount provides modalCount) {
        ProvideKiraLocale(language, content)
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
            .background(KiraLayers.card)
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(Res.string.workspace_overview),
            style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
            color = Kira.colors.onSurfaceVariant,
        )

        KiraCard(containerColor = KiraLayers.raised, onClick = onOpenSettings) {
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

        KiraCard(containerColor = KiraLayers.raised) {
            KiraListRow(
                title = stringResource(Res.string.tab_memory),
                subtitle = stringResource(
                    Res.string.inspector_memory_count,
                    ui.memory.activeMemories.size,
                    ui.memory.pendingApprovals.size + ui.memory.pendingConfirmations.size,
                ),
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

        Text(
            text = stringResource(Res.string.encrypted_local_first_vault),
            style = Kira.typography.caption,
            color = Kira.colors.onSurfaceVariant.copy(alpha = 0.75f),
        )
    }
}

/**
 * Retains the active shell route across iOS `ComposeUIViewController` surface rebuilds triggered on
 * background memory warnings so recreating Skia's Metal context never drops the user back to Home.
 */
internal object KiraShellNavigationMemory {
    var owner: KiraAppController? = null
    var last: KiraShellNavigation? = null
    var restoreOnce: Boolean = false

    fun armSurfaceRebuild() {
        restoreOnce = true
    }

    fun consumeFor(controller: KiraAppController?): KiraShellNavigation {
        val shouldRestore = restoreOnce && controller != null && owner === controller
        restoreOnce = false
        return if (shouldRestore) (last ?: KiraShellNavigation()) else KiraShellNavigation()
    }
}
