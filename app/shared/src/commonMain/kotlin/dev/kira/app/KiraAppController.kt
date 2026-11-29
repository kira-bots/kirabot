package dev.kira.app

import dev.kira.app.di.KiraRuntime
import dev.kira.core.database.SearchQuery
import dev.kira.core.database.StoreSession
import dev.kira.core.logging.LogLevel
import dev.kira.core.logging.LogRingBuffer
import dev.kira.core.model.ChatId
import dev.kira.core.model.EffectId
import dev.kira.core.model.MessageId
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.domain.mcp.McpToolPolicyKind
import dev.kira.domain.notifications.QuietHoursPolicy
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.voice.LiveVoiceState
import dev.kira.domain.voice.VoiceCostMeter
import dev.kira.ui.chat.ChatListItemUi
import dev.kira.ui.chat.ChatMessageUi
import dev.kira.ui.chat.ChatScreenState
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.security.AppLockController
import dev.kira.ui.inbox.InboxItemUi
import dev.kira.ui.inbox.InboxScreenState
import dev.kira.ui.inbox.ReminderUi
import dev.kira.ui.machines.MachineUi
import dev.kira.ui.machines.MachinesScreenState
import dev.kira.ui.machines.T3ThreadUi
import dev.kira.ui.mcp.McpScreenState
import dev.kira.ui.mcp.McpServerUi
import dev.kira.ui.mcp.McpToolUi
import dev.kira.ui.memory.MemoryItemUi
import dev.kira.ui.memory.MemoryScreenState
import dev.kira.ui.memory.PendingApprovalUi
import dev.kira.ui.search.SearchHitUi
import dev.kira.ui.search.SearchScreenState
import dev.kira.ui.settings.EgressRowUi
import dev.kira.ui.settings.SettingsScreenState
import dev.kira.ui.voice.VoiceScreenState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.koin.core.Koin
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

data class KiraUiSnapshot(
    val ready: Boolean = false,
    val locked: Boolean = false,
    val darkTheme: Boolean = true,
    val language: KiraLanguage = KiraLanguage.EN,
    val chat: ChatScreenState = ChatScreenState(),
    val search: SearchScreenState = SearchScreenState(),
    val memory: MemoryScreenState = MemoryScreenState(),
    val machines: MachinesScreenState = MachinesScreenState(),
    val mcp: McpScreenState = McpScreenState(),
    val voice: VoiceScreenState = VoiceScreenState(),
    val inbox: InboxScreenState = InboxScreenState(),
    val settings: SettingsScreenState = SettingsScreenState(),
    /** Set while the encrypted store cannot be opened; the UI shows its localized message and a Retry (Issue #37). */
    val storeIssue: StoreIssue? = null,
)

/**
 * Live application state controller connecting all Kira R1 screens to the real encrypted [KiraStore]
 * and wired [KiraRuntime] domain services (Issue #7).
 */
class KiraAppController(
    private val koin: Koin,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val _ui = MutableStateFlow(KiraUiSnapshot())
    val ui: StateFlow<KiraUiSnapshot> = _ui.asStateFlow()

    private var runtime: KiraRuntime? = null
    private val startMutex = Mutex()
    private var appLock: AppLockController? = null
    private var activeSpaceId: SpaceId? = null
    private var activeChatId: ChatId? = null
    private val voiceMeter = VoiceCostMeter()

    val currentRuntime: KiraRuntime? get() = runtime

    /**
     * Opens the encrypted store via [StoreSession], wires [KiraRuntime], and starts observing store commits.
     * Safe to call again after a failure: calls are serialized, a failed open changes no data, and a later
     * successful call builds the runtime exactly once (Issue #37).
     */
    suspend fun start(): KiraRuntime? = startMutex.withLock { startLocked() }

    /** Retries opening the store, for the Retry action on the store banner. */
    fun retryStart(): Job = scope.launch { start() }

    /** Called when the app returns to the foreground: retries a store open that failed earlier. */
    fun onAppResumed() {
        if (runtime == null && _ui.value.storeIssue != null) retryStart()
    }

    private suspend fun startLocked(): KiraRuntime? {
        runtime?.let { return it }
        val session = koin.get<StoreSession>()
        val opened = session.open()
        if (opened !is StoreSession.State.Ready) {
            val issue = StoreIssue.from(opened) ?: StoreIssue.FAILED
            koin.getOrNull<LogRingBuffer>()?.log(LogLevel.WARN, "store", "open failed: ${StoreIssue.diagnostic(opened)}")
            _ui.update { it.copy(storeIssue = issue) }
            return null
        }
        _ui.update { it.copy(storeIssue = null) }
        val rt = KiraRuntime.create(koin, opened.data.store, scope)
        runtime = rt
        rt.startup()

        val lockEnabled = rt.store.settings.get("app_lock.enabled")?.toBooleanStrictOrNull() ?: false
        val dark = rt.store.settings.get("ui.theme.dark")?.toBooleanStrictOrNull() ?: true
        val lang = if (rt.store.settings.get("ui.language") == "ar") KiraLanguage.AR else KiraLanguage.EN
        val lock = AppLockController(enabled = lockEnabled, timeoutMillis = 60_000L, nowMillis = rt.clock::nowMillis)
        appLock = lock

        val spaces = rt.store.spaces.list()
        val initialSpace = spaces.firstOrNull()?.let { SpaceId(it.id) }
        activeSpaceId = initialSpace
        if (initialSpace != null) {
            val existingChats = rt.store.chats.list(initialSpace.value, state = "active", limit = 50)
            activeChatId = existingChats.firstOrNull()?.let { ChatId(it.id) }
                ?: ChatId(rt.store.chats.create(initialSpace.value, "General").id)
        }

        _ui.update {
            it.copy(
                ready = true,
                locked = lock.locked.value,
                darkTheme = dark,
                language = lang,
            )
        }
        refreshAll()

        scope.launch {
            rt.store.changes.collect { refreshAll() }
        }
        scope.launch {
            lock.locked.collect { isLocked -> _ui.update { it.copy(locked = isLocked) } }
        }
        return rt
    }

    /** Unlocks the app lock gate using the platform [BiometricAuthenticator]. */
    fun unlockApp() {
        val rt = runtime ?: return
        val lock = appLock ?: return
        scope.launch { lock.unlock(rt.biometricAuthenticator) }
    }

    fun selectSpace(spaceName: String) {
        val rt = runtime ?: return
        val match = rt.store.spaces.list().firstOrNull { it.name == spaceName } ?: return
        activeSpaceId = SpaceId(match.id)
        val chats = rt.store.chats.list(match.id, state = "active", limit = 50)
        activeChatId = chats.firstOrNull()?.let { ChatId(it.id) }
            ?: ChatId(rt.store.chats.create(match.id, "General").id)
        scope.launch { refreshAll() }
    }

    fun selectChat(chatId: String) {
        activeChatId = ChatId(chatId)
        scope.launch { refreshAll() }
    }

    fun createNewChat() {
        val rt = runtime ?: return
        val sid = activeSpaceId ?: return
        val created = rt.store.chats.create(sid.value, "New chat")
        activeChatId = ChatId(created.id)
        scope.launch { refreshAll() }
    }

    /** Sends a user message through [ConversationEngine], persisting to SQLCipher and streaming any configured route. */
    suspend fun sendMessage(text: String) {
        val rt = runtime ?: return
        val sid = activeSpaceId ?: return
        val cid = activeChatId ?: ChatId(rt.store.chats.create(sid.value, text.take(40)).id).also { activeChatId = it }
        val res = rt.conversationEngine.send(sid, cid, text)
        when (res) {
            is Outcome.Success -> {
                _ui.update { it.copy(chat = it.chat.copy(errorBanner = null)) }
                rt.conversationEngine.awaitTurn(cid)
            }
            is Outcome.Failure -> {
                _ui.update { it.copy(chat = it.chat.copy(errorBanner = res.error.detail ?: res.error.toString())) }
            }
        }
        refreshAll()
    }

    fun sendMessageAsync(text: String) {
        scope.launch { sendMessage(text) }
    }

    fun stopActiveTurn() {
        val rt = runtime ?: return
        val cid = activeChatId ?: return
        scope.launch {
            rt.conversationEngine.cancel(cid)
            refreshAll()
        }
    }

    fun retryLastTurn() {
        val rt = runtime ?: return
        val sid = activeSpaceId ?: return
        val cid = activeChatId ?: return
        val lastUser = rt.store.messages.list(cid.value).lastOrNull { it.role == "user" } ?: return
        scope.launch {
            rt.conversationEngine.retry(sid, cid, MessageId(lastUser.id))
            rt.conversationEngine.awaitTurn(cid)
            refreshAll()
        }
    }

    fun updateSearch(query: String? = null, roleFilter: String? = _ui.value.search.roleFilter, toggleAttachment: Boolean = false) {
        val prev = _ui.value.search
        val nextQuery = query ?: prev.query
        val nextAttach = if (toggleAttachment) !prev.hasAttachmentOnly else prev.hasAttachmentOnly
        val rt = runtime
        val sid = activeSpaceId
        val hits = if (rt != null && sid != null && nextQuery.isNotBlank()) {
            rt.store.search.search(
                SearchQuery(
                    spaceId = sid.value,
                    text = nextQuery,
                    role = roleFilter,
                    hasAttachment = nextAttach,
                    limit = 50,
                ),
            ).map { hit ->
                val chatTitle = rt.store.chats.get(hit.chatId)?.title ?: "Chat"
                SearchHitUi(hit.messageId, hit.chatId, chatTitle, hit.role, hit.snippet)
            }
        } else {
            emptyList()
        }
        _ui.update {
            it.copy(
                search = SearchScreenState(
                    query = nextQuery,
                    roleFilter = roleFilter,
                    hasAttachmentOnly = nextAttach,
                    hits = hits,
                ),
            )
        }
    }

    fun confirmMemory(memoryId: String) {
        val rt = runtime ?: return
        scope.launch {
            rt.memoryService.confirm(memoryId)
            refreshAll()
        }
    }

    fun forgetMemory(memoryId: String) {
        val rt = runtime ?: return
        val sid = activeSpaceId ?: return
        scope.launch {
            rt.memoryService.forget(sid, memoryId)
            refreshAll()
        }
    }

    fun approveEffect(effectId: String, createStandingRule: Boolean = false) {
        val rt = runtime ?: return
        scope.launch {
            val eff = rt.store.effects.get(effectId)
            if (createStandingRule && eff != null) {
                rt.store.effects.addStandingRule(eff.space_id, eff.kind, eff.target, expiresAt = null)
            }
            rt.effectDispatcher.approveAndDispatch(EffectId(effectId))
            refreshAll()
        }
    }

    fun denyEffect(effectId: String) {
        val rt = runtime ?: return
        scope.launch {
            rt.effectDispatcher.denyAndSettle(EffectId(effectId))
            refreshAll()
        }
    }

    fun refreshMachine(machineId: String) {
        val rt = runtime ?: return
        scope.launch {
            rt.t3Projection.refreshMachine(machineId)
            refreshAll()
        }
    }

    fun summarizeThread(machineId: String, threadId: String) {
        val rt = runtime ?: return
        scope.launch {
            rt.t3Summarizer.summarizeChanges(machineId, threadId)
            refreshAll()
        }
    }

    fun removeMachine(machineId: String) {
        val rt = runtime ?: return
        scope.launch {
            rt.t3Machines.removeMachine(machineId)
            refreshAll()
        }
    }

    fun setMcpToolPolicy(serverId: String, toolName: String, policyWire: String) {
        val rt = runtime ?: return
        val sid = activeSpaceId ?: return
        val kind = McpToolPolicyKind.entries.firstOrNull { it.wire == policyWire } ?: return
        scope.launch {
            rt.mcpService.setToolPolicy(sid, serverId, toolName, kind)
            refreshAll()
        }
    }

    fun approveMcpDigest(serverId: String, toolName: String) {
        val rt = runtime ?: return
        scope.launch {
            rt.mcpService.approveDigest(serverId, toolName)
            refreshAll()
        }
    }

    fun removeMcpServer(serverId: String) {
        val rt = runtime ?: return
        scope.launch {
            rt.mcpService.removeServer(serverId)
            refreshAll()
        }
    }

    fun startVoiceSession() {
        val rt = runtime ?: return
        val routeOutcome = rt.routeSelector.select(ModelRole.VOICE_LIVE)
        if (routeOutcome is Outcome.Failure) {
            _ui.update {
                it.copy(voice = it.voice.copy(sessionState = "Configure a live voice route in Settings", active = false))
            }
            return
        }
        val resolved = (routeOutcome as Outcome.Success).value
        _ui.update {
            it.copy(
                voice = it.voice.copy(
                    sessionState = "Listening",
                    active = true,
                    micActive = true,
                    routeLabel = "${resolved.account.label} · ${resolved.route.displayName}",
                ),
            )
        }
    }

    fun endVoiceSession() {
        val rt = runtime ?: return
        rt.audio.stopPlaybackNow()
        rt.audio.stopCapture()
        _ui.update { it.copy(voice = it.voice.copy(sessionState = "Idle", active = false, micActive = false)) }
    }

    fun triggerVoiceBargeIn() {
        val rt = runtime ?: return
        rt.audio.stopPlaybackNow()
        _ui.update { it.copy(voice = it.voice.copy(sessionState = "Listening")) }
    }

    @OptIn(ExperimentalTime::class)
    fun createQuickReminder() {
        val rt = runtime ?: return
        val sid = activeSpaceId ?: return
        scope.launch {
            val tz = TimeZone.currentSystemDefault()
            val targetMs = rt.clock.nowMillis() + 3_600_000L
            val iso = Instant.fromEpochMilliseconds(targetMs).toLocalDateTime(tz).toString()
            rt.reminderService.create(sid, "Follow up", iso, tz.id)
            refreshAll()
        }
    }

    fun snoozeReminder(reminderId: String) {
        val rt = runtime ?: return
        scope.launch {
            rt.reminderService.snooze(reminderId, 15L)
            refreshAll()
        }
    }

    fun markReminderDone(reminderId: String) {
        val rt = runtime ?: return
        scope.launch {
            rt.reminderService.markDone(reminderId)
            refreshAll()
        }
    }

    fun dismissInboxItem(itemId: String) {
        val rt = runtime ?: return
        rt.store.notifications.dismissInboxItem(itemId)
        scope.launch { refreshAll() }
    }

    fun setDarkTheme(dark: Boolean) {
        runtime?.store?.settings?.put("ui.theme.dark", dark.toString())
        _ui.update { it.copy(darkTheme = dark, settings = it.settings.copy(darkTheme = dark)) }
    }

    fun setLanguage(language: KiraLanguage) {
        runtime?.store?.settings?.put("ui.language", if (language == KiraLanguage.AR) "ar" else "en")
        _ui.update { it.copy(language = language) }
    }

    fun setAppLockEnabled(enabled: Boolean) {
        val rt = runtime ?: return
        rt.store.settings.put("app_lock.enabled", enabled.toString())
        appLock = AppLockController(enabled = enabled, timeoutMillis = 60_000L, nowMillis = rt.clock::nowMillis)
        _ui.update { it.copy(settings = it.settings.copy(appLockEnabled = enabled)) }
    }

    fun setQuietHoursEnabled(enabled: Boolean) {
        val rt = runtime ?: return
        val prev = QuietHoursPolicy.loadFrom(rt.store)
        prev.copy(enabled = enabled).saveTo(rt.store)
        scope.launch {
            rt.notificationReconciler.reconcile()
            refreshAll()
        }
    }

    fun exportDiagnosticsSummary() {
        val rt = runtime ?: return
        val msg = when (val res = rt.diagnosticsService.exportRedactedBundle()) {
            is Outcome.Success -> "Redacted diagnostics ready (${res.value.redactedLogs.length} chars)"
            is Outcome.Failure -> "Diagnostics export failed: ${res.error.detail}"
        }
        _ui.update { it.copy(settings = it.settings.copy(statusMessage = msg)) }
    }

    fun exportBackupNotice() {
        val rt = runtime ?: return
        scope.launch {
            val snap = rt.store.backups.captureSnapshot()
            val msg = "Backup ready: ${snap.chats.size} chats, ${snap.memories.size} memories, ${snap.notes.size} notes"
            _ui.update { it.copy(settings = it.settings.copy(statusMessage = msg)) }
        }
    }

    suspend fun refreshAll() {
        val rt = runtime ?: return
        val spaces = rt.store.spaces.list()
        val sid = activeSpaceId ?: spaces.firstOrNull()?.let { SpaceId(it.id) }?.also { activeSpaceId = it } ?: return
        val activeSpaceName = spaces.firstOrNull { it.id == sid.value }?.name ?: "Personal"
        val chats = rt.store.chats.list(sid.value, state = "active", limit = 100)
        val cid = activeChatId?.takeIf { id -> chats.any { it.id == id.value } }
            ?: chats.firstOrNull()?.let { ChatId(it.id) }?.also { activeChatId = it }

        val msgUis = if (cid != null) {
            rt.store.messages.list(cid.value).map { m ->
                val parts = rt.store.messages.parts(m.id)
                val body = parts.filter { it.kind == "text" }.joinToString("\n") { it.body }
                val citations = parts.filter { it.kind == "citation" }.map { it.ref ?: it.body }
                ChatMessageUi(
                    id = m.id,
                    roleLabel = if (m.role == "user") "You" else "Kira",
                    isUser = m.role == "user",
                    text = body,
                    stateLabel = m.state.takeIf { it != "complete" },
                    citations = citations,
                )
            }
        } else {
            emptyList()
        }
        val activeRouteLabel = (rt.routeSelector.select(ModelRole.MAIN) as? Outcome.Success)
            ?.value?.let { "${it.account.label} · ${it.route.displayName}" }
            ?: "No model route configured"

        val activeMems = rt.memoryService.listActive(sid).map {
            MemoryItemUi(it.id, it.type.wire, it.scope.wire, it.displayText, it.status.wire, it.sensitivity.wire == "sensitive")
        }
        val pendingMems = rt.memoryService.listPendingConfirmation(sid).map {
            MemoryItemUi(it.id, it.type.wire, it.scope.wire, it.displayText, it.status.wire, it.sensitivity.wire == "sensitive")
        }
        val pendingApprovals = rt.effectBroker.approvalSheet.pending(sid).first().map { pa ->
            PendingApprovalUi(
                effectId = pa.effect.id.value,
                kind = pa.effect.kind,
                target = pa.effect.target,
                ceoJson = pa.effect.ceoJson,
                tainted = pa.reason.name.contains("TAINT", ignoreCase = true),
                expired = rt.clock.nowMillis() >= pa.expiresAt,
            )
        }

        val machines = rt.store.t3.listMachines()
        val machineUis = machines.map { m ->
            MachineUi(m.id, m.label, m.endpoint_url, m.status, m.mode_limit, rt.store.t3.listThreads(m.id).size)
        }
        val threadUis = machines.flatMap { m ->
            rt.store.t3.listThreads(m.id).map { t ->
                val cp = rt.store.t3.getCheckpoint(m.id, t.thread_id)
                val bullets = cp?.summary_text?.lines()?.filter { it.isNotBlank() }.orEmpty()
                T3ThreadUi(m.id, t.thread_id, t.title, t.status, bullets)
            }
        }

        val mcpServers = rt.store.mcp.listServers().map { srv ->
            val tools = rt.store.mcp.listTools(srv.id).map { t ->
                val pol = rt.mcpService.effectivePolicy(sid, t).wire
                McpToolUi(srv.id, t.tool_name, t.description, pol, t.digest_changed != 0L)
            }
            McpServerUi(srv.id, srv.label, srv.transport, srv.endpoint, srv.enabled != 0L, srv.quarantined != 0L, tools)
        }

        val today = rt.todayBuilder.build(sid)
        val quietPolicy = QuietHoursPolicy.loadFrom(rt.store)
        val appLockEnabled = rt.store.settings.get("app_lock.enabled")?.toBooleanStrictOrNull() ?: false
        val egressRows = rt.store.egressLog.listRecent(50).map {
            EgressRowUi(it.origin, it.purpose, it.result, it.status?.toInt())
        }
        val voiceState = rt.voiceSessionManager.state.value
        val costSnap = voiceMeter.snapshot.value

        _ui.update { prev ->
            prev.copy(
                chat = prev.chat.copy(
                    spaceNames = spaces.map { it.name }.ifEmpty { listOf("Personal") },
                    activeSpace = activeSpaceName,
                    chats = chats.map { ChatListItemUi(it.id, it.title ?: "Untitled", activeSpaceName, it.pinned != 0L) },
                    activeChatId = cid?.value,
                    activeRouteLabel = activeRouteLabel,
                    messages = msgUis,
                    streaming = msgUis.any { it.stateLabel == "streaming" },
                ),
                memory = MemoryScreenState(activeMems, pendingMems, pendingApprovals),
                machines = MachinesScreenState(machineUis, threadUis),
                mcp = McpScreenState(servers = mcpServers, stdioSupported = false),
                voice = prev.voice.copy(
                    sessionState = when (voiceState) {
                        LiveVoiceState.IDLE -> if (prev.voice.active) "Listening" else "Idle"
                        else -> voiceState.name.lowercase().replaceFirstChar { c -> c.uppercase() }
                    },
                    micActive = rt.audio.micActive.value || prev.voice.micActive,
                    costFormatted = "$${((costSnap.costMicros / 10_000L) / 100.0)}",
                    softCapWarned = costSnap.softCapReached,
                ),
                inbox = InboxScreenState(
                    todayCalendarSummary = today.calendarEvents.map { "${it.title} (${it.calendarName})" },
                    reminders = rt.store.notifications.listReminders(sid.value).map {
                        ReminderUi(it.id, it.title, it.local_iso, it.state)
                    },
                    inboxItems = today.inboxItems.map {
                        InboxItemUi(it.id, it.kind, it.title, it.body, it.priority)
                    },
                ),
                settings = prev.settings.copy(
                    appVersion = rt.appVersion,
                    darkTheme = prev.darkTheme,
                    appLockEnabled = appLockEnabled,
                    quietHoursEnabled = quietPolicy.enabled,
                    egressLog = egressRows,
                ),
            )
        }
    }
}
