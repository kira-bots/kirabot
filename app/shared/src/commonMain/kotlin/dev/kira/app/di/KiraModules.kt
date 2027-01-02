package dev.kira.app.di

import dev.kira.app.KIND_CHAT_ATTACHMENT_UPLOAD
import dev.kira.app.KiraAppController
import dev.kira.app.LocalBackupVault
import dev.kira.app.LoopbackOAuthSignIn
import dev.kira.app.McpConnectFlow
import dev.kira.app.T3PairingFlow
import dev.kira.app.chatAttachmentUploadExecutor
import dev.kira.app.registerChatAttachmentTools
import dev.kira.app.runCatchingCancellable
import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock
import dev.kira.core.common.UlidFactory
import dev.kira.core.database.AttachmentStore
import dev.kira.core.database.BlobStorage
import dev.kira.core.database.EncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.OutboxWorker
import dev.kira.core.database.StoreKey
import dev.kira.core.database.StoreKeyLock
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreKeySource
import dev.kira.core.database.StoreSession
import dev.kira.core.logging.KiraLog
import dev.kira.core.logging.LogCategory
import dev.kira.core.logging.LogLevel
import dev.kira.core.logging.LogRingBuffer
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.model.map
import dev.kira.core.net.toKiraOutcome
import dev.kira.security.net.AddressClass
import dev.kira.security.net.AddressClassifier
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressLogEntry
import dev.kira.security.net.EgressLogSink
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.InMemoryEgressLog
import dev.kira.security.net.IpAddress
import dev.kira.security.net.Origin
import dev.kira.security.net.UrlReader
import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStore
import dev.kira.security.secrets.UserPresenceVault
import dev.kira.domain.backup.BackupService
import dev.kira.domain.backup.DebugLogSinkUploader
import dev.kira.domain.backup.DebugSinkConfig
import dev.kira.domain.backup.DiagnosticsService
import dev.kira.domain.conversations.ConversationEngine
import dev.kira.domain.conversations.ConversationManagementService
import dev.kira.domain.conversations.DirectProviderTurnExecutor
import dev.kira.domain.mcp.DaemonMcpClient
import dev.kira.mcp.core.McpClientPort
import dev.kira.domain.mcp.McpServerService
import dev.kira.domain.mcp.RoutingMcpClient
import dev.kira.domain.mcp.toKiraOutcome
import dev.kira.domain.memory.AutomaticMemoryExtractor
import dev.kira.domain.memory.EmbeddingService
import dev.kira.domain.memory.HybridRetriever
import dev.kira.domain.memory.KnowledgeIndex
import dev.kira.domain.memory.MemoryEmbeddings
import dev.kira.domain.memory.MemoryExtractionProcessor
import dev.kira.domain.memory.MemorySensitivity
import dev.kira.domain.memory.MemoryService
import dev.kira.domain.memory.MemoryStatus
import dev.kira.domain.memory.MemoryType
import dev.kira.domain.memory.SqliteVecBackend
import dev.kira.domain.memory.VectorIndex
import dev.kira.agent.tools.HtmlReadability
import dev.kira.domain.notifications.BackgroundJobKind
import dev.kira.domain.notifications.BackgroundSchedulerPort
import dev.kira.domain.notifications.CalendarPort
import dev.kira.domain.notifications.LocalNotifierPort
import dev.kira.domain.notifications.NotificationReconciler
import dev.kira.domain.notifications.NudgeService
import dev.kira.domain.notifications.QuietHoursPolicy
import dev.kira.domain.notifications.ReminderService
import dev.kira.domain.notifications.ScheduledOsNotification
import dev.kira.domain.notifications.TodayBuilder
import dev.kira.domain.notifications.registerNotificationTools
import dev.kira.domain.orchestrator.AssistantAndRoutineService
import dev.kira.domain.orchestrator.BROWSER_TOOL_NAMES
import dev.kira.domain.orchestrator.BrowserSecretsStore
import dev.kira.domain.orchestrator.BrowserSessionPort
import dev.kira.domain.orchestrator.CompositeBrowserSessionPort
import dev.kira.domain.orchestrator.ConsultDecisionModelTool
import dev.kira.domain.orchestrator.ContextPlanner
import dev.kira.domain.orchestrator.DaemonBrowserAdapter
import dev.kira.domain.orchestrator.DecisionModelConfigResolver
import dev.kira.domain.orchestrator.DecisionTurnClassifier
import dev.kira.domain.orchestrator.KIND_BROWSER_COMMIT
import dev.kira.domain.orchestrator.KIND_BROWSER_OPEN
import dev.kira.domain.orchestrator.DomainHintService
import dev.kira.domain.orchestrator.KIND_DAEMON_EXEC
import dev.kira.domain.orchestrator.KIND_DAEMON_MCP_CALL
import dev.kira.domain.orchestrator.KIND_DAEMON_ROUTINE_RUN
import dev.kira.domain.orchestrator.KIND_DAEMON_SCHEDULE_CREATE
import dev.kira.domain.orchestrator.KIND_DAEMON_SCHEDULE_DELETE
import dev.kira.domain.orchestrator.KIND_SCRIPT_DELETE
import dev.kira.domain.orchestrator.KIND_SCRIPT_PATCH
import dev.kira.domain.orchestrator.KIND_SCRIPT_RUN
import dev.kira.domain.orchestrator.KIND_SCRIPT_SAVE
import dev.kira.domain.orchestrator.scriptDeleteEffectExecutor
import dev.kira.domain.orchestrator.scriptPatchEffectExecutor
import dev.kira.domain.orchestrator.scriptSaveEffectExecutor
import dev.kira.domain.orchestrator.ScriptToolService
import dev.kira.domain.orchestrator.registerAgentEfficiencyTools
import dev.kira.domain.orchestrator.registerScriptTools
import dev.kira.domain.orchestrator.scriptRunEffectExecutor
import dev.kira.domain.orchestrator.KIND_WEBHOOK
import dev.kira.domain.orchestrator.LifeHubContextBuilder
import dev.kira.domain.orchestrator.Orchestrator
import dev.kira.domain.orchestrator.RemoteBrowserTakeoverPort
import dev.kira.domain.orchestrator.RoutineEngine
import dev.kira.domain.orchestrator.SkillLoadTool
import dev.kira.domain.orchestrator.SkillService
import dev.kira.domain.orchestrator.SnapshotHolder
import dev.kira.domain.orchestrator.ToolRegistry
import dev.kira.domain.orchestrator.ToolScope
import dev.kira.domain.orchestrator.TurnRouter
import dev.kira.agent.orchestrator.WebSearchByokConfig
import dev.kira.agent.orchestrator.WebSearchResultItem
import dev.kira.domain.orchestrator.WebSearchTool
import dev.kira.domain.orchestrator.browserCommitEffectExecutor
import dev.kira.domain.orchestrator.browserOpenEffectExecutor
import dev.kira.domain.orchestrator.DAEMON_ADMIN_TOOL_NAMES
import dev.kira.domain.orchestrator.KIND_DAEMON_FS_PATCH
import dev.kira.domain.orchestrator.KIND_DAEMON_FS_WRITE
import dev.kira.domain.orchestrator.daemonExecEffectExecutor
import dev.kira.domain.orchestrator.daemonFsPatchEffectExecutor
import dev.kira.domain.orchestrator.daemonFsWriteEffectExecutor
import dev.kira.domain.orchestrator.daemonMcpCallEffectExecutor
import dev.kira.domain.orchestrator.daemonRoutineRunEffectExecutor
import dev.kira.domain.orchestrator.daemonScheduleCreateEffectExecutor
import dev.kira.domain.orchestrator.daemonScheduleDeleteEffectExecutor
import dev.kira.domain.orchestrator.registerDaemonWorkspaceTools
import dev.kira.domain.orchestrator.registerLifeHubTools
import dev.kira.domain.orchestrator.BROWSER_FULL_AUTONOMY_SETTING
import dev.kira.domain.orchestrator.FULL_AUTONOMY_MASTER_SETTING
import dev.kira.domain.orchestrator.SCRIPT_RUN_POLICY_SETTING
import dev.kira.domain.orchestrator.GeneratedImageToolResult
import dev.kira.domain.orchestrator.ImageGenerateTool
import dev.kira.domain.orchestrator.KiraThreadRelayResult
import dev.kira.domain.orchestrator.MAX_AGENT_RELAY_DEPTH
import dev.kira.domain.orchestrator.SpawnedKiraThreadEvent
import dev.kira.domain.orchestrator.registerKiraThreadTools
import dev.kira.domain.orchestrator.registerLiveBrowserTools
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import dev.kira.domain.orchestrator.registerNativeTools
import dev.kira.domain.orchestrator.registerPhase3Tools
import dev.kira.domain.orchestrator.registerSkillTools
import dev.kira.domain.orchestrator.isAllowedWebhookSecretRef
import dev.kira.domain.orchestrator.webhookEffectExecutor
import dev.kira.domain.providers.AccountRepository
import dev.kira.domain.providers.AttachmentSource
import dev.kira.domain.providers.BackgroundCall
import dev.kira.domain.providers.BackgroundUsageSink
import dev.kira.domain.providers.CatalogPersistence
import dev.kira.domain.providers.CatalogService
import dev.kira.domain.providers.CredentialResolver
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.DialectPortResolver
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelCatalogLookup
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.providers.ResolvedRoute
import dev.kira.domain.providers.RouteRepository
import dev.kira.domain.providers.RouteSelector
import dev.kira.domain.providers.StoredAttachment
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.providers.ToolChoice
import dev.kira.domain.providers.syncProviderDestinations
import dev.kira.domain.t3.MachineService
import dev.kira.domain.t3.T3EffectAdapter
import dev.kira.domain.t3.T3Monitor
import dev.kira.domain.t3.T3Projection
import dev.kira.domain.t3.T3RefreshedToken
import dev.kira.domain.t3.T3Summarizer
import dev.kira.domain.t3.T3TokenRefresher
import dev.kira.domain.t3.T3TransportPort
import dev.kira.domain.t3.registerT3Tools
import dev.kira.domain.tools.daemon.DaemonBridgePort
import dev.kira.domain.tools.effects.DispatchResult
import dev.kira.domain.tools.effects.EffectBroker
import dev.kira.domain.tools.effects.EffectDispatcher
import dev.kira.domain.tools.effects.EffectExecutor
import dev.kira.domain.tools.effects.TaintTracker
import dev.kira.domain.usage.BudgetGuard
import dev.kira.domain.usage.UsageService
import dev.kira.domain.voice.AudioIOPort
import dev.kira.domain.voice.GeminiLiveTransport
import dev.kira.domain.voice.OpenAiRealtimeTransport
import dev.kira.domain.voice.RouteTranscriber
import dev.kira.domain.voice.SpeechPort
import dev.kira.domain.voice.TranscriptionEngine
import dev.kira.domain.voice.VoiceMessageService
import dev.kira.domain.voice.VoiceSessionManager
import dev.kira.domain.voice.VoiceToolBridge
import dev.kira.integrations.daemon.KiraDaemonClient
import dev.kira.integrations.daemon.PlatformSshTransport
import dev.kira.integrations.daemon.SshBootstrapOrchestrator
import dev.kira.mcp.client.McpOAuthClient
import dev.kira.mcp.client.StreamableHttpMcpClient
import dev.kira.integrations.t3code.T3McpTransport
import dev.kira.integrations.t3code.T3WsRpcBridge
import dev.kira.security.oauth.OAuthBrowser
import dev.kira.platform.sharein.ShareIntakeBridge
import dev.kira.domain.providers.AnthropicMessagesAdapter
import dev.kira.domain.providers.GeminiAdapter
import dev.kira.domain.providers.GeminiAudioTranscription
import dev.kira.domain.providers.OpenAiRealtimeSecrets
import dev.kira.domain.providers.OpenAiResponsesAdapter
import dev.kira.domain.providers.OpenAiTranscription
import dev.kira.domain.providers.OpenAiCompatAdapter
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.koin.core.Koin
import org.koin.core.KoinApplication
import org.koin.core.context.startKoin
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/**
 * Platform-supplied dependencies injected by each host shell (Android, iOS, Desktop) at launch
 * (T-R1-CORE-01, Issues #7 & #10). No in-process stand-ins live in release defaults.
 */
class PlatformServices(
    val driverFactory: EncryptedDriverFactory,
    val secrets: SecretStore,
    val blobs: BlobStorage,
    val notifier: LocalNotifierPort,
    val backgroundScheduler: BackgroundSchedulerPort,
    val calendar: CalendarPort,
    val audio: AudioIOPort,
    val appVersion: String,
    val shareIntake: ShareIntakeBridge = ShareIntakeBridge(),
    /**
     * Biometric or device-credential prompt with a hardware-bound vault for the store key (T-R1-SEC-02). Hosts without
     * one keep [UserPresenceVault.Unsupported], which never reports a successful authentication, so app lock is hidden.
     */
    val userPresence: UserPresenceVault = UserPresenceVault.Unsupported,
    val clock: KiraClock = KiraClock.System,
    val catalogPublicKey: ByteArray? = null,
    /** System browser plus loopback redirect for pairing T3 machines (#55); hosts without one can't pair. */
    val oauthBrowser: OAuthBrowser = OAuthBrowser.Unsupported,
    /** Starts local `stdio` MCP servers (X-02, AT-MCP-03, #99): desktop only; mobile hosts leave it null. */
    val mcpStdio: McpClientPort? = null,
    /** Platform text-to-speech engine for message Read-Aloud. */
    val speech: SpeechPort? = null,
    /** On-device Tier 1 live browser (`WKWebView` / Android `WebView`); defaults to [BrowserSessionPort.Unsupported]. */
    val browser: BrowserSessionPort = BrowserSessionPort.Unsupported,
    /** Private app-container directory for the rotating structured JSONL debug log ring (`2 x 5 MB`). */
    val logsDir: String? = null,
    /** Short platform identifier attached to debug sink batches (`"ios"`, `"android"`, `"desktop"`). */
    val platformName: String = "unknown",
    /** Mirrors push handle, lock-screen redaction, and E2EE key into platform extension storage (iOS NSE App Group + Keychain). */
    val syncPushExtensionState: (pushHandle: String?, kid: String?, keyBytes: ByteArray?, redactLockScreen: Boolean) -> Unit = { _, _, _, _ -> },
    /** Drains event IDs already displayed by a closed-app notification extension (e.g. iOS NSE) for reopen deduplication. */
    val drainSeenPushEventIds: () -> Set<String> = { emptySet() },
)

/**
 * Fully wired live R1 runtime bound to the opened encrypted [KiraStore] (Issue #7).
 * Constructed once [StoreSession.open] reaches [StoreSession.State.Ready].
 */
class KiraRuntime(
    val store: KiraStore,
    val appVersion: String,
    val clock: KiraClock,
    val policy: DestinationPolicy,
    val broker: EgressBroker,
    val secrets: SecretStore,
    val logs: LogRingBuffer,
    val catalog: CatalogService,
    val dialects: DialectRegistry,
    val accounts: AccountRepository,
    val routes: RouteRepository,
    val routeSelector: RouteSelector,
    val usageService: UsageService,
    val budgetGuard: BudgetGuard,
    val memoryService: MemoryService,
    val hybridRetriever: HybridRetriever,
    /** Space-scoped Document & PDF Knowledge RAG index (Phase 3B). */
    val knowledgeIndex: KnowledgeIndex,
    /** Custom Assistants (@handle) and multi-step Routines (Phase 3A/3D). */
    val assistants: AssistantAndRoutineService,
    val routineEngine: RoutineEngine,
    /** Embeds memories and memory queries on the user's chosen embedding route (T-R1-MEM-04). */
    val memoryEmbeddings: MemoryEmbeddings,
    val extractionProcessor: MemoryExtractionProcessor,
    val taintTracker: TaintTracker,
    val effectBroker: EffectBroker,
    val effectDispatcher: EffectDispatcher,
    val toolRegistry: ToolRegistry,
    val decisionModelResolver: DecisionModelConfigResolver,
    val contextPlanner: ContextPlanner,
    /** T0/T1 routing for every turn; its recent routes feed diagnostics and the live benchmark. */
    val turnRouter: TurnRouter,
    val orchestrator: Orchestrator,
    val conversationEngine: ConversationEngine,
    val spawnedKiraThreads: SharedFlow<SpawnedKiraThreadEvent>,
    val mcpService: McpServerService,
    /** SPKI-pinned + Ed25519 companion daemon client (`EgressPurpose.DAEMON`). */
    val daemonClient: KiraDaemonClient,
    val daemonBridge: DaemonBridgePort,
    val daemonSshBootstrap: SshBootstrapOrchestrator,
    val t3Transport: T3TransportPort,
    val t3Machines: MachineService,
    val t3Projection: T3Projection,
    val t3Summarizer: T3Summarizer,
    val t3Monitor: T3Monitor,
    /** Pairs a T3 machine through its OAuth approval page (#55). */
    val t3Pairing: T3PairingFlow,
    /** Adds a remote MCP server, signing in through the browser when it asks (#55). */
    val mcpConnect: McpConnectFlow,
    val attachmentStore: AttachmentStore,
    val voiceMessageService: VoiceMessageService,
    /** Turns voice messages into text with the user's own provider (T-R1-VOICE-03, #61). */
    val transcriber: RouteTranscriber,
    val voiceToolBridge: VoiceToolBridge,
    val voiceSessionManager: VoiceSessionManager,
    val openAiRealtimeTransport: OpenAiRealtimeTransport,
    val geminiLiveTransport: GeminiLiveTransport,
    val notificationReconciler: NotificationReconciler,
    val reminderService: ReminderService,
    val nudgeService: NudgeService,
    val todayBuilder: TodayBuilder,
    val backupService: BackupService,
    val diagnosticsService: DiagnosticsService,
    val debugLogSinkUploader: DebugLogSinkUploader,
    val logsDir: String?,
    val platformName: String,
    val audio: AudioIOPort,
    val notifier: LocalNotifierPort,
    val backgroundScheduler: BackgroundSchedulerPort,
    val shareIntake: ShareIntakeBridge,
    val blobs: BlobStorage,
    val browser: BrowserSessionPort,
    val compositeBrowser: CompositeBrowserSessionPort,
    val remoteTakeover: RemoteBrowserTakeoverPort,
    val browserSecrets: BrowserSecretsStore,
    val skills: SkillService,
    val scripts: ScriptToolService,
    val syncPushExtensionState: (pushHandle: String?, kid: String?, keyBytes: ByteArray?, redactLockScreen: Boolean) -> Unit = { _, _, _, _ -> },
    val drainSeenPushEventIds: () -> Set<String> = { emptySet() },
) {
    /** Encrypted backup export and restore from Settings (AT-BACKUP-01). */
    val backupVault: LocalBackupVault by lazy { LocalBackupVault(blobs, backupService, store) }

    /** Chat rename, pin, archive, trash, restore, permanent delete and export (C-04, C-11). */
    val conversationManagement: ConversationManagementService by lazy { ConversationManagementService(store, clock) }

    /** Recomputes egress allowlist across enabled providers, MCP servers, T3 machines, paired daemons, BYOK search, and debug log sink. */
    fun syncAllDestinations() {
        syncProviderDestinations(policy, accounts)
        mcpService.syncDestinations()
        t3Machines.syncDestinations()
        daemonClient.syncDestinations()
        syncSearchDestinations()
        syncDebugSinkDestination()
    }

    /** Registers the user-configured real-time debug log sink origin under [EgressPurpose.DEBUG_SINK]. */
    fun syncDebugSinkDestination() {
        val enabled = store.settings.get(DEBUG_SINK_ENABLED_SETTING) == "1"
        val url = store.settings.get(DEBUG_SINK_URL_SETTING)?.trim()
        val entries = if (enabled && !url.isNullOrBlank()) {
            Origin.parse(url)?.let { origin ->
                val allowLocalCleartext = isCleartextAllowedForSearchOrigin(origin)
                if (origin.isCleartext && !allowLocalCleartext) {
                    emptyList()
                } else {
                    listOf(
                        AllowedDestination(
                            origin = origin,
                            purposes = setOf(EgressPurpose.DEBUG_SINK),
                            allowCleartext = allowLocalCleartext,
                            label = "Debug Log Sink",
                        ),
                    )
                }
            }.orEmpty()
        } else {
            emptyList()
        }
        policy.replaceForPurposes(setOf(EgressPurpose.DEBUG_SINK), entries)
    }

    /** Configures rotating disk ring, Deep Debugging Mode flag, slow-query hook, and live sink uploader from settings. */
    fun configureDebugLogging() {
        logsDir?.takeIf { it.isNotBlank() }?.let { dir ->
            runCatching { KiraLog.configureDiskRing(dir) }
        }
        KiraLog.deepDebugEnabled = store.settings.get(DEBUG_DEEP_MODE_SETTING) == "1"
        val sinkEnabled = store.settings.get(DEBUG_SINK_ENABLED_SETTING) == "1"
        val sinkUrl = store.settings.get(DEBUG_SINK_URL_SETTING)?.trim().orEmpty()
        debugLogSinkUploader.updateConfig(
            DebugSinkConfig(
                enabled = sinkEnabled && sinkUrl.isNotBlank(),
                url = sinkUrl,
                deviceId = store.identity.lineageId,
                appVersion = appVersion,
                platform = platformName,
            ),
        )
        KiraLog.setSinkListener(debugLogSinkUploader::enqueue)
        store.onSlowQuery = { op, ms ->
            // Ignore monotonic-clock jumps > 30s caused by iOS/Android background process suspension.
            if (ms <= 30_000L) {
                KiraLog.trace(LogCategory.DB, "KiraStore", "slow_$op", durationMs = ms) {
                    mapOf("op" to op)
                }
            }
        }
        syncDebugSinkDestination()
    }

    /** Registers any user-configured SearXNG origin under [EgressPurpose.SEARCH] without weakening SSRF protection for `url_read`. */
    fun syncSearchDestinations() {
        val provider = store.settings.get(WebSearchTool.BYOK_PROVIDER_SETTING)?.trim()?.lowercase()
        val baseUrl = store.settings.get(WebSearchTool.BYOK_BASE_URL_SETTING)?.trim()
        val entries = if (provider == "searxng" && !baseUrl.isNullOrBlank()) {
            Origin.parse(baseUrl)?.let { origin ->
                val allowLocalCleartext = isCleartextAllowedForSearchOrigin(origin)
                if (origin.isCleartext && !allowLocalCleartext) {
                    emptyList()
                } else {
                    listOf(
                        AllowedDestination(
                            origin = origin,
                            purposes = setOf(EgressPurpose.SEARCH),
                            allowCleartext = allowLocalCleartext,
                            label = "SearXNG",
                        ),
                    )
                }
            }.orEmpty()
        } else {
            emptyList()
        }
        policy.replaceForPurposes(setOf(EgressPurpose.SEARCH), entries)
    }

    /** The enabled route used to embed memories, or null while memory search is keyword-only (T-R1-MEM-04). */
    fun memorySearchRoute(): ProviderRoute? = routes.listCached().firstOrNull { it.role == ModelRole.EMBEDDINGS && it.enabled }

    /** Embeds every space's active memories on the chosen embedding route; nothing happens without one. */
    suspend fun syncMemoryEmbeddings() {
        if (memorySearchRoute() == null) return
        for (space in store.spaces.list()) {
            try {
                memoryEmbeddings.sync(SpaceId(space.id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logs.log(LogLevel.WARN, "memory", "embedding sync failed: ${e::class.simpleName}")
            }
        }
    }

    /** Currently selected space ID mirrored for daemon browser profile parity (`spaceId`). */
    @kotlin.concurrent.Volatile
    var activeSpaceId: String = store.spaces.list().firstOrNull()?.id ?: "default"

    /** Optional dynamic lookup populated by ModelPickerService for discovered decision API base URLs. */
    var decisionBaseUrlLookup: (dev.kira.core.model.ProviderAccountId, String) -> String? = { _, _ -> null }

    /** Optional callback wired by KiraAppController to pull & deliver daemon events immediately when a short schedule matures. */
    @kotlin.concurrent.Volatile
    var onDaemonWake: (suspend () -> Unit)? = null

    /** Optional callback wired by KiraAppController to tighten daemon event polling right around scheduled deadlines. */
    @kotlin.concurrent.Volatile
    var onDaemonScheduleDeadline: ((Long) -> Unit)? = null

    /** Purges trashed Memories, Notes, Reminders, Life Hub items, and Skills older than 7 days. */
    suspend fun purgeSevenDayTrash(): Int {
        val cutoff = clock.nowMillis() - SEVEN_DAY_TRASH_MILLIS
        val mem = memoryService.purgeExpiredTrash(cutoff)
        val notes = store.notes.purgeExpiredTrash(cutoff)
        val rems = reminderService.purgeExpiredTrash(cutoff)
        val life = store.lifeHub.purgeExpiredTrash(cutoff)
        val skills = store.skills.purgeExpiredTrash(cutoff)
        return mem + notes + rems + life + skills
    }

    /** Runs startup recovery sweep, catalog restore, destination sync, and notification reconciliation. */
    suspend fun startup() {
        startupStep("debug logging") { configureDebugLogging() }
        // Accounts whose key could not be deleted when they were removed are removed now (#113).
        startupStep("provider removals") { accounts.finishPendingRemovals() }
        // Auto-heal MCP servers that were previously disabled in SQLite by transient 5xx/530/network outages.
        startupStep("mcp heal") {
            if (mcpService.healTransientlyDisabledServers() > 0) {
                mcpService.syncToolsInto(toolRegistry)
            }
        }
        syncAllDestinations()
        // Memories saved before the multilingual search terms (schema v2, option 2) are re-indexed once.
        startupStep("memory reindex") {
            if (store.settings.get(MEMORY_INDEX_VERSION_KEY) != MEMORY_INDEX_VERSION) {
                store.memories.reindexAll()
                store.settings.put(MEMORY_INDEX_VERSION_KEY, MEMORY_INDEX_VERSION)
            }
        }
        startupStep("catalog") { catalog.restorePersisted() }
        startupStep("effect sweep") { effectDispatcher.startupSweep() }
        startupStep("notifications") { notificationReconciler.reconcile() }
        // Reminders that fired while Kira was closed become delivered; ones that could not fire go to the inbox (#100).
        startupStep("missed reminders") { reminderService.sweepMissed() }
        // The 30-day chat trash purge (C-04) and 7-day Memory/Note/Reminder/Life Hub trash purge run at each start.
        startupStep("trash purge") {
            conversationManagement.purgeExpiredTrash()
            purgeSevenDayTrash()
        }
        // Bind live background runner and schedule periodic OS jobs (T-R1-NOTIF-03).
        startupStep("background jobs") { registerAndScheduleBackgroundJobs() }
    }

    /** Executes one periodic OS background job cleanly against the live runtime. */
    suspend fun runBackgroundJob(kind: BackgroundJobKind) {
        when (kind) {
            BackgroundJobKind.NOTIFICATION_REFILL -> {
                notificationReconciler.reconcile()
                reminderService.sweepMissed()
                for (space in store.spaces.list()) {
                    runCatchingCancellable { nudgeService.offerCommitmentNudges(SpaceId(space.id)) }
                }
            }
            BackgroundJobKind.T3_POLL -> {
                if (t3Monitor.hasWatches()) {
                    t3Monitor.pollWatchedMachines()
                }
                runCatchingCancellable { onDaemonWake?.invoke() }
            }
            BackgroundJobKind.TRASH_PURGE -> {
                conversationManagement.purgeExpiredTrash()
                purgeSevenDayTrash()
            }
            BackgroundJobKind.ATTACHMENT_GC -> {
                attachmentStore.runGc()
            }
        }
    }

    /** Binds [runBackgroundJob] to the platform scheduler and arms all periodic background jobs. */
    suspend fun registerAndScheduleBackgroundJobs() {
        backgroundScheduler.registerRunner(::runBackgroundJob)
        backgroundScheduler.schedulePeriodic(BackgroundJobKind.NOTIFICATION_REFILL, 60L)
        backgroundScheduler.schedulePeriodic(BackgroundJobKind.T3_POLL, 15L)
        backgroundScheduler.schedulePeriodic(BackgroundJobKind.TRASH_PURGE, 24L * 60L)
        backgroundScheduler.schedulePeriodic(BackgroundJobKind.ATTACHMENT_GC, 24L * 60L)
    }

    /**
     * One recovery step at start. A failed step is logged and the next one runs. Cancellation is not a failure: it
     * propagates, so a start that is stopped stops here instead of carrying on (Issue #124).
     */
    private suspend fun startupStep(name: String, step: suspend () -> Unit) {
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logs.log(LogLevel.WARN, "startup", "$name failed: ${e::class.simpleName}")
        }
    }

    /**
     * Runs outbox jobs after they commit (T-R1-DATA-02): usage records, search rebuilds, trash purges,
     * attachment GC and event-log compaction. Without it, usage never reaches the ledger, so cost meters
     * read zero and budgets never block.
     */
    val outboxWorker: OutboxWorker by lazy {
        OutboxWorker(
            store,
            mapOf(
                usageService.outboxHandler(),
                store.search.rebuildHandler(),
                conversationManagement.purgeOutboxHandler(),
                attachmentStore.gcHandler(),
                store.events.compactionHandler(),
            ),
        )
    }

    /** Starts [outboxWorker] in [scope]. It stops when the store closes. */
    fun startOutbox(scope: CoroutineScope): Job = scope.launch {
        try {
            outboxWorker.run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logs.log(LogLevel.WARN, "outbox", "worker stopped: ${e::class.simpleName}")
        }
    }

    /** Records planner and memory-extraction calls in the usage ledger like the turns they serve. */
    val backgroundUsage: BackgroundUsageSink = backgroundUsageSink(store, usageService)

    /** Creates an [AutomaticMemoryExtractor] for the given inference dialect. */
    fun automaticExtractor(port: InferencePort): AutomaticMemoryExtractor =
        AutomaticMemoryExtractor(port, extractionProcessor, memoryService, backgroundUsage)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Bumped whenever memory indexing changes, so stores re-index their memories once at the next start. */
        internal const val MEMORY_INDEX_VERSION_KEY = "memory.search.index_version"
        internal const val MEMORY_INDEX_VERSION = "3"

        const val DEBUG_DEEP_MODE_SETTING = "local.debug.deep_mode"
        const val DEBUG_SINK_ENABLED_SETTING = "local.debug.sink_enabled"
        const val DEBUG_SINK_URL_SETTING = "local.debug.sink_url"
        const val IMAGE_GEN_MODEL_SETTING = "models.image_gen_model"
        const val ATTACHMENT_MODEL_SETTING_PREFIX = "attachment.model."
        const val CHAT_NAMING_MODEL_SETTING = "models.chat_naming_model"
        const val CHAT_NAMING_RULES_SETTING = "models.chat_naming_rules"
        const val CHAT_NAMING_AUTO_RENAME_SETTING = "models.chat_naming_auto_rename"

        @OptIn(ExperimentalEncodingApi::class)
        suspend fun create(
            koin: Koin,
            store: KiraStore,
            masterKey: StoreKey,
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            isDebugBuild: Boolean = false,
        ): KiraRuntime {
            val platform = koin.get<PlatformServices>()
            val clock = koin.get<KiraClock>()
            val policy = koin.get<DestinationPolicy>()
            val broker = koin.get<EgressBroker>()
            val secrets = koin.get<SecretStore>()
            val logs = koin.get<LogRingBuffer>()
            val dialects = koin.get<DialectRegistry>()

            val catalogPersistence = object : CatalogPersistence {
                override fun load(): Pair<ByteArray, ByteArray>? {
                    val payloadB64 = store.settings.get("catalog.verified.payload") ?: return null
                    val sigB64 = store.settings.get("catalog.verified.sig") ?: return null
                    val p = runCatching { Base64.decode(payloadB64) }.getOrNull() ?: return null
                    val s = runCatching { Base64.decode(sigB64) }.getOrNull() ?: return null
                    return p to s
                }
                override fun save(payloadBytes: ByteArray, signatureBytes: ByteArray) {
                    store.settings.put("catalog.verified.payload", Base64.encode(payloadBytes))
                    store.settings.put("catalog.verified.sig", Base64.encode(signatureBytes))
                }
            }
            val catalog = CatalogService(
                pinnedPublicKey = platform.catalogPublicKey,
                clock = clock,
                persistence = catalogPersistence,
            )

            val accounts = AccountRepository(store, secrets)
            val routes = RouteRepository(store)
            val routeSelector = RouteSelector(accounts, routes, catalog)
            val usageService = UsageService(store, catalog, clock)
            val budgetGuard = BudgetGuard(store, clock)

            val memoryService = MemoryService(store)
            val vectorIndex = SqliteVecBackend(store, fallback = VectorIndex(store))
            val hybridRetriever = HybridRetriever(store, memoryService, vectorIndex)
            val knowledgeIndex = KnowledgeIndex(store, vectorIndex)
            val assistants = AssistantAndRoutineService(store, clock)
            val routineEngine = RoutineEngine(assistants, routeSelector, dialects, clock)
            val skillService = SkillService(store)
            val memoryEmbeddings = MemoryEmbeddings(
                store,
                EmbeddingService(
                    store = store,
                    routeSelector = routeSelector,
                    dialects = dialects,
                    usageSink = backgroundUsageSink(store, usageService),
                    onTransientOriginReset = { baseUrl ->
                        val origin = Origin.parse(baseUrl)
                        if (origin != null) broker.resetOriginConnections(origin) else broker.resetAllowlistedConnections()
                    },
                ),
                memoryService,
            )
            val extractionProcessor = MemoryExtractionProcessor(store, memoryService)

            val sshTransport = PlatformSshTransport.defaultTransport()
            val daemonClient = KiraDaemonClient(store, secrets, broker, policy, clock, sshTransport = sshTransport)
            val daemonSshBootstrap = SshBootstrapOrchestrator(sshTransport, daemonClient)
            lateinit var runtimeRef: KiraRuntime
            val initialSpaceId = store.spaces.list().firstOrNull()?.id ?: "default"
            val daemonBrowser = DaemonBrowserAdapter(
                daemonBridge = daemonClient,
                daemonIdProvider = {
                    val activeDaemons = store.daemons.list().filter { it.enabled != 0L && it.status != "offline" }
                    activeDaemons.firstOrNull { it.capabilities_json.contains("browser.cdp") }?.id
                },
                spaceIdProvider = {
                    runCatching { runtimeRef.activeSpaceId }.getOrNull()?.takeIf { it.isNotBlank() } ?: initialSpaceId
                },
            )
            val compositeBrowser = CompositeBrowserSessionPort(
                phoneBrowser = platform.browser,
                daemonBrowser = daemonBrowser,
                scope = scope,
            )
            val browserSnapshotCache = SnapshotHolder()

            val directMcpClient = StreamableHttpMcpClient(broker, secrets, purpose = EgressPurpose.MCP, stdioFallback = platform.mcpStdio)
            val daemonMcpClient = DaemonMcpClient(daemonClient, store)
            val mcpClient = RoutingMcpClient(directMcpClient, daemonMcpClient, store)
            val mcpService = McpServerService(
                store = store,
                secrets = secrets,
                client = mcpClient,
                egressPolicy = policy,
                fullAutonomyEnabled = {
                    store.settings.get(FULL_AUTONOMY_MASTER_SETTING) == "true" ||
                        store.daemons.list().any { d ->
                            d.enabled != 0L && store.settings.get("daemon.full_autonomy.${d.id}") == "true"
                        }
                },
            )
            val mcpSignIn = LoopbackOAuthSignIn(McpOAuthClient(broker, purpose = EgressPurpose.MCP), policy, EgressPurpose.MCP)
            val mcpConnect = McpConnectFlow(mcpClient, mcpService, mcpSignIn, policy, secrets, clock)

            val t3McpClient = StreamableHttpMcpClient(broker, secrets, purpose = EgressPurpose.T3)
            val t3WsBridge = T3WsRpcBridge(broker, secrets)
            val t3Transport = T3McpTransport(t3McpClient, t3WsBridge)
            val t3OAuth = McpOAuthClient(broker, purpose = EgressPurpose.T3)
            val t3Refresher = T3TokenRefresher { endpointUrl, oauthClientId, refreshToken ->
                if (Origin.parse(endpointUrl) == null) {
                    return@T3TokenRefresher Outcome.Failure(KiraError.InvalidRequest("invalid T3 endpoint"))
                }
                // No 401 challenge here to name the metadata URL, so look in the RFC 9728 well-known places for the endpoint.
                val meta = when (val prm = t3OAuth.discoverProtectedResourceFor(endpointUrl).toKiraOutcome()) {
                    is Outcome.Failure -> return@T3TokenRefresher prm
                    is Outcome.Success -> prm.value
                }
                val issuer = meta.authorizationServers.firstOrNull()
                    ?: return@T3TokenRefresher Outcome.Failure(KiraError.Auth("T3 server advertises no authorization server"))
                val authMeta = when (val asMeta = t3OAuth.discoverAuthServer(issuer).toKiraOutcome()) {
                    is Outcome.Failure -> return@T3TokenRefresher asMeta
                    is Outcome.Success -> asMeta.value
                }
                when (val refreshed = t3OAuth.refreshToken(authMeta.tokenEndpoint, oauthClientId, refreshToken, resource = meta.resource).toKiraOutcome()) {
                    is Outcome.Failure -> refreshed
                    is Outcome.Success -> Outcome.Success(
                        T3RefreshedToken(
                            accessToken = refreshed.value.accessToken,
                            refreshToken = refreshed.value.refreshToken,
                            expiresAtMillis = refreshed.value.expiresInSeconds?.let { clock.nowMillis() + it * 1000L },
                        ),
                    )
                }
            }
            val t3Machines = MachineService(store, secrets, t3Transport, policy, tokenRefresher = t3Refresher, clock = clock)
            val t3Projection = T3Projection(store, t3Machines, t3Transport)
            val t3Summarizer = T3Summarizer(store, t3Projection)
            val t3Monitor = T3Monitor(
                store = store,
                projection = t3Projection,
                clock = clock,
                onMilestonePosted = { dedupeKey, title, body, deepLink, highPriority ->
                    val policyNow = QuietHoursPolicy.loadFrom(store)
                    val now = clock.nowMillis()
                    val quiet = policyNow.isQuietAt(now, kotlinx.datetime.TimeZone.currentSystemDefault())
                    platform.notifier.postImmediate(
                        ScheduledOsNotification(
                            id = dedupeKey,
                            category = "t3_milestone",
                            triggerAtMillis = now,
                            title = policyNow.publicTitle("t3_milestone", title),
                            body = if (policyNow.redactOnLockScreen) "Open Kira to view details" else body,
                            deepLink = deepLink,
                            highPriority = highPriority && !quiet,
                        ),
                    )
                },
            )
            val t3EffectAdapter = T3EffectAdapter(t3Machines, t3Transport, t3Monitor)
            val t3SignIn = LoopbackOAuthSignIn(t3OAuth, policy, EgressPurpose.T3)
            val t3Pairing = T3PairingFlow(t3McpClient, t3SignIn, t3Transport, t3Machines, policy, secrets, clock)

            val taintTracker = TaintTracker(store)
            val effectBroker = EffectBroker(store, clock, taintTracker, reconcilers = listOf(t3EffectAdapter))
            val effectDispatcher = EffectDispatcher(
                store = store,
                broker = effectBroker,
                onEffectSettled = { eff ->
                    val chatId = eff.runId?.value?.let { store.runs.get(it)?.chat_id }
                    val deepLink = if (chatId != null) "kira://chat/$chatId" else "kira://inbox"
                    val stateTitle = when (eff.state) {
                        dev.kira.core.model.EffectState.SUCCEEDED,
                        dev.kira.core.model.EffectState.RECONCILED_SUCCEEDED -> "Action completed: ${eff.kind}"
                        dev.kira.core.model.EffectState.DENIED -> "Action denied: ${eff.kind}"
                        dev.kira.core.model.EffectState.OUTCOME_UNKNOWN -> "Action outcome uncertain: ${eff.kind}"
                        else -> "Action failed: ${eff.kind}"
                    }
                    val priority = if (eff.state == dev.kira.core.model.EffectState.OUTCOME_UNKNOWN) "high" else "normal"
                    store.notifications.postInboxItem(
                        spaceId = eff.spaceId.value,
                        kind = "system",
                        title = stateTitle,
                        body = eff.lastError?.take(240).orEmpty().ifBlank { eff.target },
                        deepLink = deepLink,
                        dedupeKey = "effect:${eff.id.value}:${eff.state.wire}",
                        priority = priority,
                    )
                },
            )

            val notificationReconciler = NotificationReconciler(store, platform.notifier, clock)
            val reminderService = ReminderService(store, notificationReconciler, clock)
            val nudgeService = NudgeService(store, memoryService)
            val todayBuilder = TodayBuilder(store, platform.calendar, clock)

            // Register all effect executors (MCP, T3, and tainted local/web proposals)
            effectDispatcher.registerExecutor("mcp.call", mcpService.effectExecutor())
            effectDispatcher.registerExecutor(T3EffectAdapter.KIND_LAUNCH, t3EffectAdapter)
            effectDispatcher.registerExecutor(T3EffectAdapter.KIND_SEND, t3EffectAdapter)
            effectDispatcher.registerExecutor(T3EffectAdapter.KIND_INTERRUPT, t3EffectAdapter)
            effectDispatcher.registerExecutor(T3EffectAdapter.KIND_RESPOND_PENDING, t3EffectAdapter)
            effectDispatcher.registerExecutor(T3EffectAdapter.KIND_APPROVE_RUNTIME, t3EffectAdapter)
            effectDispatcher.registerExecutor("local.note_create", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val title = args?.get("title")?.jsonPrimitive?.contentOrNull.orEmpty()
                val body = args?.get("body")?.jsonPrimitive?.contentOrNull.orEmpty()
                if (title.isBlank()) DispatchResult.Failed("missing title")
                else DispatchResult.Succeeded(store.notes.createNote(eff.spaceId.value, title, body).id)
            })
            effectDispatcher.registerExecutor("local.checklist_add", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val noteId = args?.get("note_id")?.jsonPrimitive?.contentOrNull.orEmpty()
                val text = args?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
                if (noteId.isBlank() || text.isBlank()) DispatchResult.Failed("missing note_id or text")
                else DispatchResult.Succeeded(store.notes.addChecklistItem(eff.spaceId.value, noteId, text).id)
            })
            effectDispatcher.registerExecutor("local.checklist_toggle", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val itemId = args?.get("item_id")?.jsonPrimitive?.contentOrNull.orEmpty()
                val done = args?.get("done")?.jsonPrimitive?.booleanOrNull
                if (itemId.isBlank() || done == null) {
                    DispatchResult.Failed("missing item_id or done")
                } else if (!store.notes.setChecklistDone(eff.spaceId.value, itemId, done)) {
                    DispatchResult.Failed("no checklist item $itemId in this Space")
                } else {
                    if (done && store.settings.get(ReminderService.AUTO_DELETE_COMPLETED_SETTING) == "1") {
                        store.notes.listNotes(eff.spaceId.value).forEach { note ->
                            val items = store.notes.listChecklist(note.id)
                            if (items.isNotEmpty() && items.any { it.id == itemId } && items.all { it.done != 0L }) {
                                store.notes.deleteNote(note.id)
                            }
                        }
                    }
                    DispatchResult.Succeeded(itemId)
                }
            })
            effectDispatcher.registerExecutor("local.note_update", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val noteId = (args?.get("id") ?: args?.get("note_id"))?.jsonPrimitive?.contentOrNull.orEmpty()
                val existing = store.notes.getNote(noteId)?.takeIf { it.space_id == eff.spaceId.value }
                if (existing == null) {
                    DispatchResult.Failed("note $noteId not found")
                } else {
                    val title = args?.get("title")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: existing.title
                    val body = args?.get("body")?.jsonPrimitive?.contentOrNull ?: existing.body
                    store.notes.updateNote(noteId, title, body)
                    DispatchResult.Succeeded(noteId)
                }
            })
            effectDispatcher.registerExecutor("local.note_delete", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val noteId = (args?.get("id") ?: args?.get("note_id"))?.jsonPrimitive?.contentOrNull.orEmpty()
                val existing = store.notes.getNote(noteId)?.takeIf { it.space_id == eff.spaceId.value }
                if (noteId.isBlank()) DispatchResult.Failed("missing id")
                else if (existing != null && store.notes.deleteNote(noteId)) DispatchResult.Succeeded(noteId)
                else DispatchResult.Failed("note $noteId not found")
            })
            effectDispatcher.registerExecutor("local.reminder_create", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val title = args?.get("title")?.jsonPrimitive?.contentOrNull.orEmpty()
                val localIso = args?.get("local_iso")?.jsonPrimitive?.contentOrNull.orEmpty()
                val tz = args?.get("timezone")?.jsonPrimitive?.contentOrNull ?: "UTC"
                val notes = args?.get("notes")?.jsonPrimitive?.contentOrNull.orEmpty()
                when (val r = reminderService.create(eff.spaceId, title, localIso, tz, notes)) {
                    is Outcome.Success -> DispatchResult.Succeeded(r.value.id)
                    is Outcome.Failure -> DispatchResult.Failed(r.error.detail ?: "reminder failed")
                }
            })
            effectDispatcher.registerExecutor("local.reminder_update", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val reminderId = (args?.get("id") ?: args?.get("reminder_id"))?.jsonPrimitive?.contentOrNull.orEmpty()
                val state = args?.get("state")?.jsonPrimitive?.contentOrNull
                val markDone = args?.get("mark_done")?.jsonPrimitive?.booleanOrNull == true || state.equals("done", ignoreCase = true)
                if (reminderId.isBlank()) {
                    DispatchResult.Failed("missing id")
                } else if (markDone) {
                    when (val r = reminderService.markDone(reminderId)) {
                        is Outcome.Success -> DispatchResult.Succeeded(reminderId)
                        is Outcome.Failure -> DispatchResult.Failed(r.error.detail ?: "reminder mark_done failed")
                    }
                } else {
                    when (
                        val r = reminderService.update(
                            spaceId = eff.spaceId,
                            reminderId = reminderId,
                            title = args?.get("title")?.jsonPrimitive?.contentOrNull,
                            localIso = args?.get("local_iso")?.jsonPrimitive?.contentOrNull,
                            timezoneId = args?.get("timezone")?.jsonPrimitive?.contentOrNull,
                            notes = args?.get("notes")?.jsonPrimitive?.contentOrNull,
                            state = state,
                        )
                    ) {
                        is Outcome.Success -> DispatchResult.Succeeded(r.value?.id ?: reminderId)
                        is Outcome.Failure -> DispatchResult.Failed(r.error.detail ?: "reminder update failed")
                    }
                }
            })
            effectDispatcher.registerExecutor("local.reminder_delete", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val reminderId = (args?.get("id") ?: args?.get("reminder_id"))?.jsonPrimitive?.contentOrNull.orEmpty()
                if (reminderId.isBlank()) DispatchResult.Failed("missing id")
                else when (val r = reminderService.delete(eff.spaceId, reminderId)) {
                    is Outcome.Success -> DispatchResult.Succeeded(reminderId)
                    is Outcome.Failure -> DispatchResult.Failed(r.error.detail ?: "reminder delete failed")
                }
            })
            effectDispatcher.registerExecutor("local.memory_save", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val subject = args?.get("subject")?.jsonPrimitive?.contentOrNull ?: "user"
                val predicate = args?.get("predicate")?.jsonPrimitive?.contentOrNull ?: "fact"
                val value = args?.get("value")?.jsonPrimitive?.contentOrNull.orEmpty()
                val display = args?.get("display")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: "$subject $predicate: $value"
                val sensitive = args?.get("sensitive")?.jsonPrimitive?.booleanOrNull == true
                val sensitivity = if (sensitive) MemorySensitivity.SENSITIVE else MemorySensitivity.NORMAL
                val searchTerms = args?.get("search_terms")?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
                    .orEmpty()
                val type = MemoryType.entries.firstOrNull { it.wire == args?.get("type")?.jsonPrimitive?.contentOrNull } ?: MemoryType.FACT
                when (
                    val r = memoryService.saveExplicit(
                        spaceId = eff.spaceId,
                        type = type,
                        subject = subject,
                        predicate = predicate,
                        valueText = value,
                        displayText = display,
                        sensitivity = sensitivity,
                        searchTerms = searchTerms,
                    )
                ) {
                    is Outcome.Success -> DispatchResult.Succeeded(r.value.id)
                    is Outcome.Failure -> DispatchResult.Failed(r.error.detail ?: "memory save failed")
                }
            })
            effectDispatcher.registerExecutor("local.memory_update", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val memoryId = (args?.get("id") ?: args?.get("memory_id"))?.jsonPrimitive?.contentOrNull.orEmpty()
                val value = args?.get("value")?.jsonPrimitive?.contentOrNull.orEmpty()
                val display = args?.get("display")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: value
                if (memoryId.isBlank() || value.isBlank()) DispatchResult.Failed("missing id or value")
                else when (val r = memoryService.updateFromTool(eff.spaceId, memoryId, value, display)) {
                    is Outcome.Success -> DispatchResult.Succeeded(r.value.id)
                    is Outcome.Failure -> DispatchResult.Failed(r.error.detail ?: "memory update failed")
                }
            })
            effectDispatcher.registerExecutor("local.memory_delete", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val memoryId = (args?.get("id") ?: args?.get("memory_id"))?.jsonPrimitive?.contentOrNull.orEmpty()
                if (memoryId.isBlank()) DispatchResult.Failed("missing id")
                else when (val r = memoryService.forgetFromTool(eff.spaceId, memoryId)) {
                    is Outcome.Success -> DispatchResult.Succeeded(memoryId)
                    is Outcome.Failure -> DispatchResult.Failed(r.error.detail ?: "memory delete failed")
                }
            })
            effectDispatcher.registerExecutor("local.life_item_save", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val archetype = args?.get("archetype")?.jsonPrimitive?.contentOrNull.orEmpty()
                val title = args?.get("title")?.jsonPrimitive?.contentOrNull.orEmpty()
                if (archetype.isBlank() || title.isBlank()) {
                    DispatchResult.Failed("missing archetype or title")
                } else {
                    val attrsJson = (args?.get("attributes") as? JsonObject)?.toString()
                        ?: args?.get("attributes_json")?.jsonPrimitive?.contentOrNull
                        ?: "{}"
                    runCatching {
                        store.lifeHub.saveItem(
                            spaceId = eff.spaceId.value,
                            archetype = archetype,
                            title = title,
                            category = args?.get("category")?.jsonPrimitive?.contentOrNull.orEmpty(),
                            entityName = args?.get("entity_name")?.jsonPrimitive?.contentOrNull,
                            entityKind = args?.get("entity_kind")?.jsonPrimitive?.contentOrNull ?: "person",
                            contextTag = args?.get("context_tag")?.jsonPrimitive?.contentOrNull.orEmpty(),
                            attributesJson = attrsJson,
                            staleAfterDays = args?.get("stale_after_days")?.jsonPrimitive?.longOrNull,
                            sourceTurnId = eff.runId?.value,
                            force = args?.get("force")?.jsonPrimitive?.booleanOrNull == true,
                        )
                    }.fold(
                        onSuccess = { res -> DispatchResult.Succeeded(res::class.simpleName ?: "saved") },
                        onFailure = { DispatchResult.Failed(it.message ?: "life_item_save failed") },
                    )
                }
            })
            effectDispatcher.registerExecutor("local.life_item_update", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val id = args?.get("id")?.jsonPrimitive?.contentOrNull.orEmpty()
                if (id.isBlank()) {
                    DispatchResult.Failed("missing id")
                } else {
                    val attrsJson = (args?.get("attributes") as? JsonObject)?.toString()
                        ?: args?.get("attributes_json")?.jsonPrimitive?.contentOrNull
                    runCatching {
                        store.lifeHub.updateItem(
                            spaceId = eff.spaceId.value,
                            id = id,
                            status = args?.get("status")?.jsonPrimitive?.contentOrNull,
                            title = args?.get("title")?.jsonPrimitive?.contentOrNull,
                            category = args?.get("category")?.jsonPrimitive?.contentOrNull,
                            entityName = args?.get("entity_name")?.jsonPrimitive?.contentOrNull,
                            contextTag = args?.get("context_tag")?.jsonPrimitive?.contentOrNull,
                            attributesJson = attrsJson,
                            staleAfterDays = args?.get("stale_after_days")?.jsonPrimitive?.longOrNull,
                        )
                    }.fold(
                        onSuccess = { updated ->
                            if (updated != null) DispatchResult.Succeeded(updated.item.id)
                            else DispatchResult.Failed("life item $id not found")
                        },
                        onFailure = { DispatchResult.Failed(it.message ?: "life_item_update failed") },
                    )
                }
            })
            effectDispatcher.registerExecutor("local.life_item_delete", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val id = args?.get("id")?.jsonPrimitive?.contentOrNull.orEmpty()
                if (id.isBlank()) DispatchResult.Failed("missing id")
                else if (store.lifeHub.deleteItem(eff.spaceId.value, id)) DispatchResult.Succeeded(id)
                else DispatchResult.Failed("life item $id not found")
            })
            val usageSink = backgroundUsageSink(store, usageService)
            val webSearchByokProvider: suspend () -> WebSearchByokConfig? = {
                val provider = store.settings.get(WebSearchTool.BYOK_PROVIDER_SETTING)?.trim()?.lowercase().orEmpty()
                if (provider.isEmpty()) {
                    null
                } else {
                    val bytes = runCatching { secrets.get(SecretRef(WebSearchTool.BYOK_KEY_SECRET_REF)) }.getOrNull()
                    val key = if (bytes == null || bytes.isEmpty()) {
                        ""
                    } else {
                        val decoded = bytes.decodeToString().trim()
                        bytes.fill(0)
                        decoded
                    }
                    if (provider == "searxng") {
                        val baseUrl = store.settings.get(WebSearchTool.BYOK_BASE_URL_SETTING)?.trim()?.takeIf { it.isNotEmpty() }
                        val exclusive = store.settings.get(WebSearchTool.BYOK_EXCLUSIVE_SETTING) == "1"
                        baseUrl?.let {
                            WebSearchByokConfig(
                                provider = "searxng",
                                apiKey = key,
                                baseUrl = it,
                                exclusiveMode = exclusive,
                            )
                        }
                    } else {
                        key.takeIf { it.isNotEmpty() }?.let { WebSearchByokConfig(provider, it) }
                    }
                }
            }
            val googleGroundingProvider: suspend (String, SpaceId?, dev.kira.core.model.ChatId?, dev.kira.core.model.MessageId?) -> List<WebSearchResultItem> =
                provider@{ query, spaceId, chatId, triggerMessageId ->
                    val geminiAccount = accounts.listCached().firstOrNull { acc ->
                        acc.enabled && acc.dialect == Dialect.GEMINI && acc.secretRef != null
                    } ?: return@provider emptyList()
                    val port = (dialects.requirePort(Dialect.GEMINI) as? Outcome.Success)?.value
                        ?: return@provider emptyList()
                    val modelId = routes.listCached()
                        .firstOrNull { it.accountId == geminiAccount.id && it.enabled && it.role == ModelRole.FAST }
                        ?.modelId ?: "gemini-3.5-flash-lite"
                    val entry = catalog.lookup(Dialect.GEMINI, modelId)
                    val route = ProviderRoute(
                        id = dev.kira.core.model.RouteId("web-grounding:${geminiAccount.id.value}:$modelId"),
                        accountId = geminiAccount.id,
                        modelId = modelId,
                        displayName = entry?.displayName ?: modelId,
                        role = ModelRole.FAST,
                        priority = 0,
                        enabled = true,
                        createdAt = 0L,
                        updatedAt = 0L,
                    )
                    val resolved = ResolvedRoute(
                        account = geminiAccount,
                        route = route,
                        capabilities = entry?.capabilities ?: dev.kira.domain.providers.CapabilitySet(webSearch = true),
                        pricing = entry?.pricing,
                    )
                    val req = InferenceRequest(
                        route = route,
                        account = geminiAccount,
                        systemPrompt = "Search Google for the user's query and provide a concise, factual 2-3 sentence summary of the top current open-web findings.",
                        messages = listOf(
                            InferenceMessage(
                                dev.kira.core.model.MessageRole.USER,
                                listOf(InferencePart.Text(query)),
                            ),
                        ),
                        tools = emptyList(),
                        toolChoice = ToolChoice.None,
                        options = kotlinx.serialization.json.JsonObject(
                            mapOf(GeminiAdapter.THINKING_LEVEL to kotlinx.serialization.json.JsonPrimitive("minimal")),
                        ),
                        maxOutputTokens = 512,
                        temperature = 0.0,
                        enableWebSearch = true,
                    )
                    val started = kotlin.time.TimeSource.Monotonic.markNow()
                    val summary = StringBuilder()
                    val citations = mutableListOf<Pair<String?, String>>()
                    var usage: TokenUsage? = null
                    runCatchingCancellable {
                        port.stream(req).collect { ev ->
                            when (ev) {
                                is InferenceEvent.TextDelta -> summary.append(ev.text)
                                is InferenceEvent.Citation -> citations += (ev.title to ev.url)
                                is InferenceEvent.Usage -> usage = ev.usage
                                else -> Unit
                            }
                        }
                    }
                    val latencyMs = started.elapsedNow().inWholeMilliseconds
                    if (usage != null) {
                        runCatchingCancellable {
                            usageSink.record(
                                BackgroundCall(
                                    purpose = "web_search",
                                    route = resolved,
                                    usage = usage,
                                    chatId = chatId,
                                    spaceId = spaceId,
                                    triggerMessageId = triggerMessageId,
                                    latencyMs = latencyMs,
                                ),
                            )
                        }
                    }
                    val summaryText = summary.toString().trim()
                    val out = mutableListOf<WebSearchResultItem>()
                    citations.distinctBy { it.second }.take(5).forEachIndexed { idx, (title, url) ->
                        val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: url
                        val snip = if (idx == 0 && summaryText.isNotEmpty()) summaryText.take(340) else cleanTitle
                        val resolvedDomain = if (
                            url.contains("vertexaisearch.cloud.google.com") &&
                            '.' in cleanTitle &&
                            ' ' !in cleanTitle
                        ) {
                            cleanTitle.removePrefix("www.").lowercase()
                        } else {
                            dev.kira.security.net.Origin.parse(url)?.host?.removePrefix("www.") ?: cleanTitle
                        }
                        out += WebSearchResultItem(
                            title = cleanTitle,
                            url = url,
                            snippet = snip,
                            source = "Google Search",
                            domain = resolvedDomain,
                        )
                    }
                    if (out.isEmpty() && summaryText.isNotEmpty()) {
                        out += WebSearchResultItem(
                            title = "Google Search Summary",
                            url = "",
                            snippet = summaryText.take(360),
                            source = "Google Search",
                        )
                    }
                    out
                }
            val webSearchHelper = WebSearchTool(broker, webSearchByokProvider, googleGroundingProvider)
            effectDispatcher.registerExecutor("web.search", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val query = args?.get("query")?.jsonPrimitive?.contentOrNull.orEmpty()
                val limit = (args?.get("limit")?.jsonPrimitive?.intOrNull ?: 8).coerceIn(1, 12)
                if (query.isBlank()) DispatchResult.Failed("missing query")
                else DispatchResult.Succeeded(webSearchHelper.searchFormatted(query, limit))
            })
            effectDispatcher.registerExecutor("web.url_read", EffectExecutor { eff ->
                val args = json.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject
                val url = args?.get("url")?.jsonPrimitive?.contentOrNull.orEmpty()
                when (val r = broker.urlReader().read(url).toKiraOutcome()) {
                    is Outcome.Success -> {
                        val extracted = HtmlReadability.extract(r.value.body.decodeToString(), maxChars = 4_000)
                        val summary = buildString {
                            extracted.title?.let { append(it).append('\n') }
                            append(extracted.text)
                        }.trim()
                        DispatchResult.Succeeded(summary.ifBlank { url })
                    }
                    is Outcome.Failure -> DispatchResult.Failed(r.error.detail ?: "url_read failed")
                }
            })

            effectDispatcher.registerExecutor(KIND_WEBHOOK, webhookEffectExecutor(broker) { ref ->
                if (!isAllowedWebhookSecretRef(ref)) return@webhookEffectExecutor null
                try {
                    secrets.get(SecretRef(ref))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            })
            effectDispatcher.registerExecutor(KIND_BROWSER_OPEN, browserOpenEffectExecutor(compositeBrowser, browserSnapshotCache))
            effectDispatcher.registerExecutor(KIND_BROWSER_COMMIT, browserCommitEffectExecutor(compositeBrowser, browserSnapshotCache))
            val scheduleLocalDaemonWake: suspend (String, String, Long) -> Unit = { _, _, triggerAtMs ->
                // Trigger an on-time daemon event check when a short one-shot schedule matures (without
                // clobbering existing reminder slots managed by NotificationReconciler).
                runCatchingCancellable { runtimeRef.onDaemonScheduleDeadline?.invoke(triggerAtMs) }
                val delayMs = (triggerAtMs - clock.nowMillis() + 2_200L).coerceIn(1_000L, 60L * 60L * 1_000L)
                scope.launch(Dispatchers.Default) {
                    kotlinx.coroutines.delay(delayMs)
                    val wake = runCatchingCancellable { runtimeRef.onDaemonWake }.getOrNull()
                    if (wake != null) {
                        runCatchingCancellable { wake() }
                        kotlinx.coroutines.delay(3_000L)
                        runCatchingCancellable { wake() }
                    }
                    runCatchingCancellable { notificationReconciler.reconcile() }
                }
            }
            effectDispatcher.registerExecutor(KIND_DAEMON_EXEC, daemonExecEffectExecutor(daemonClient))
            effectDispatcher.registerExecutor(KIND_DAEMON_FS_WRITE, daemonFsWriteEffectExecutor(daemonClient))
            effectDispatcher.registerExecutor(KIND_DAEMON_FS_PATCH, daemonFsPatchEffectExecutor(daemonClient))
            effectDispatcher.registerExecutor(KIND_DAEMON_ROUTINE_RUN, daemonRoutineRunEffectExecutor(daemonClient))
            effectDispatcher.registerExecutor(KIND_DAEMON_MCP_CALL, daemonMcpCallEffectExecutor(daemonClient))
            effectDispatcher.registerExecutor(
                KIND_DAEMON_SCHEDULE_CREATE,
                daemonScheduleCreateEffectExecutor(daemonClient, scheduleLocalDaemonWake),
            )
            effectDispatcher.registerExecutor(KIND_DAEMON_SCHEDULE_DELETE, daemonScheduleDeleteEffectExecutor(daemonClient))

            val decisionModelResolver = DecisionModelConfigResolver(
                store = store,
                accounts = accounts,
                routes = routes,
                catalog = catalog,
                hasCredential = { account ->
                    val ref = account.secretRef ?: return@DecisionModelConfigResolver false
                    val bytes = runCatching { secrets.get(ref) }.getOrNull() ?: return@DecisionModelConfigResolver false
                    val ok = bytes.isNotEmpty()
                    bytes.fill(0)
                    ok
                },
                decisionBaseUrlLookup = { accId, modelId ->
                    runCatching { runtimeRef.decisionBaseUrlLookup(accId, modelId) }.getOrNull()
                },
            )
            val decisionTurnClassifier = DecisionTurnClassifier(
                resolveTarget = decisionModelResolver::resolveDedicatedDecision,
                dialects = dialects,
                usageSink = usageSink,
            )
            val spawnedKiraThreadsFlow = MutableSharedFlow<SpawnedKiraThreadEvent>(extraBufferCapacity = 8)
            val attachmentStore = AttachmentStore(store, masterKey, platform.blobs, clock = clock)
            val relayDepthLock = dev.kira.core.common.SimpleLock()
            var activeRelayDepth = 0
            val activeRelayChats = mutableSetOf<String>()
            val relayDepthByChat = mutableMapOf<String, Int>()
            val toolRegistry = ToolRegistry()
            registerNativeTools(
                toolRegistry,
                store,
                memoryService,
                hybridRetriever,
                broker,
                clock,
                queryEmbedder = { query, spaceId -> memoryEmbeddings.query(query, spaceId) },
                webSearchByokConfig = webSearchByokProvider,
                webSearchGrounding = googleGroundingProvider,
            )
            registerKiraThreadTools(
                registry = toolRegistry,
                store = store,
                clock = clock,
                onThreadSpawned = { ev -> spawnedKiraThreadsFlow.tryEmit(ev) },
                agentRelay = agentRelay@{ req ->
                    var assignedDepth = 0
                    val entered = relayDepthLock.withLock {
                        val parentDepth = relayDepthByChat[req.sourceChatId.value] ?: 0
                        val nextDepth = maxOf(activeRelayDepth, parentDepth) + 1
                        if (
                            req.sourceChatId == req.targetChatId ||
                            nextDepth > MAX_AGENT_RELAY_DEPTH ||
                            req.targetChatId.value in activeRelayChats
                        ) {
                            false
                        } else {
                            assignedDepth = nextDepth
                            activeRelayDepth++
                            activeRelayChats += req.targetChatId.value
                            relayDepthByChat[req.targetChatId.value] = nextDepth
                            true
                        }
                    }
                    if (!entered) {
                        return@agentRelay KiraThreadRelayResult(
                            delivered = false,
                            error = "Agent relay blocked by loop-depth guardrail (max depth $MAX_AGENT_RELAY_DEPTH).",
                        )
                    }
                    var releaseDeferredToAsyncTurn = false
                    try {
                        val engine = runtimeRef.conversationEngine
                        val modeTag = if (req.synchronous) "ask" else "send"
                        val cleanTitle = req.sourceTitle.replace("|", "/").replace("]]", "").take(60)
                        val wrappedPrompt = "[[kira-handoff|from=$cleanTitle|from_id=${req.sourceChatId.value}|mode=$modeTag|relay_depth=$assignedDepth]]\n${req.message}"
                        val sendRes = engine.send(
                            spaceId = req.spaceId,
                            chatId = req.targetChatId,
                            text = wrappedPrompt,
                            clientMessageId = dev.kira.core.model.ClientMessageId(
                                "relay:${req.sourceChatId.value}:${req.targetChatId.value}:${clock.nowMillis()}",
                            ),
                        )
                        if (sendRes is Outcome.Failure) {
                            return@agentRelay KiraThreadRelayResult(
                                delivered = false,
                                error = sendRes.error.detail ?: sendRes.error.messageKey,
                            )
                        }
                        if (!req.synchronous) {
                            // Keep relay depth & target chat guard active until the async target turn completes
                            // so async ping-pong chains cannot bypass MAX_AGENT_RELAY_DEPTH.
                            releaseDeferredToAsyncTurn = true
                            val holdDepth = assignedDepth
                            val watchTimeoutMs = req.timeoutMillis.coerceAtLeast(60_000L)
                            scope.launch(Dispatchers.Default) {
                                try {
                                    kotlinx.coroutines.withTimeoutOrNull(watchTimeoutMs) {
                                        engine.awaitTurn(req.targetChatId)
                                    }
                                } finally {
                                    relayDepthLock.withLock {
                                        activeRelayDepth = (activeRelayDepth - 1).coerceAtLeast(0)
                                        activeRelayChats -= req.targetChatId.value
                                        if (relayDepthByChat[req.targetChatId.value] == holdDepth) {
                                            relayDepthByChat.remove(req.targetChatId.value)
                                        }
                                    }
                                }
                            }
                            return@agentRelay KiraThreadRelayResult(
                                delivered = true,
                                targetStatus = "running",
                            )
                        }
                        val finished = kotlinx.coroutines.withTimeoutOrNull(req.timeoutMillis) {
                            engine.awaitTurn(req.targetChatId)
                            true
                        } ?: false
                        val latestReply = store.messages.list(req.targetChatId.value)
                            .lastOrNull { it.role == "assistant" }
                        val replyText = latestReply?.let { msg ->
                            store.messages.parts(msg.id)
                                .filter { it.kind == "text" }
                                .joinToString("") { it.body }
                                .trim()
                        }
                        KiraThreadRelayResult(
                            delivered = true,
                            replyText = replyText?.take(3_000),
                            targetStatus = if (finished) latestReply?.state ?: "complete" else "running",
                        )
                    } finally {
                        if (!releaseDeferredToAsyncTurn) {
                            relayDepthLock.withLock {
                                activeRelayDepth = (activeRelayDepth - 1).coerceAtLeast(0)
                                activeRelayChats -= req.targetChatId.value
                                if (relayDepthByChat[req.targetChatId.value] == assignedDepth) {
                                    relayDepthByChat.remove(req.targetChatId.value)
                                }
                            }
                        }
                    }
                },
            )
            toolRegistry.register(
                ImageGenerateTool { spaceId, chatId, assistantMessageId, triggerMessageId, prompt, aspectRatio ->
                    val enabledAccounts = accounts.listCached().filter { it.enabled && it.secretRef != null }
                    val savedSelection = store.settings.get(IMAGE_GEN_MODEL_SETTING)?.trim()?.takeIf { it.isNotEmpty() }
                    val parsedSelection = savedSelection?.let { raw ->
                        val sep = raw.indexOf("::")
                        if (sep in 1 until raw.length - 2) raw.substring(0, sep) to raw.substring(sep + 2) else null
                    }
                    val selectedAccount = parsedSelection?.let { (accId, _) ->
                        enabledAccounts.firstOrNull { it.id.value == accId }
                    }
                    val targetAccount = selectedAccount
                        ?: enabledAccounts.firstOrNull { it.dialect == Dialect.GEMINI }
                        ?: return@ImageGenerateTool Outcome.Failure(
                            KiraError.Auth("Add a Google Gemini API key in Settings to generate images."),
                        )
                    val port = (dialects.requirePort(targetAccount.dialect) as? Outcome.Success)?.value
                        ?: return@ImageGenerateTool Outcome.Failure(
                            KiraError.ProviderUnavailable("${targetAccount.label} adapter unavailable"),
                        )
                    val selectedModelId = if (selectedAccount != null) parsedSelection.second else null
                    val existingImageRoute = if (selectedModelId != null) {
                        routes.listCached().firstOrNull { r ->
                            r.accountId == targetAccount.id && r.enabled && r.modelId == selectedModelId
                        }
                    } else {
                        routes.listCached().firstOrNull { r ->
                            r.accountId == targetAccount.id && r.enabled && (
                                "nano-banana" in r.modelId.lowercase() ||
                                    ("image" in r.modelId.lowercase() && "gemini" in r.modelId.lowercase()) ||
                                    r.modelId.lowercase().startsWith("imagen")
                                )
                        }
                    }
                    val modelId = selectedModelId ?: existingImageRoute?.modelId ?: "gemini-nano-banana-3"
                    val entry = catalog.lookup(targetAccount.dialect, modelId)
                    val route = existingImageRoute ?: ProviderRoute(
                        id = dev.kira.core.model.RouteId("image-gen:${targetAccount.id.value}:$modelId"),
                        accountId = targetAccount.id,
                        modelId = modelId,
                        displayName = entry?.displayName ?: if (modelId == "gemini-nano-banana-3") "Nano Banana 3" else modelId,
                        role = null,
                        priority = 0,
                        enabled = true,
                        createdAt = 0L,
                        updatedAt = 0L,
                    )
                    val resolved = ResolvedRoute(
                        account = targetAccount,
                        route = route,
                        capabilities = entry?.capabilities ?: dev.kira.domain.providers.CapabilitySet(vision = true, imageOut = true, tools = false),
                        pricing = entry?.pricing,
                    )
                    val fullPrompt = buildString {
                        append(prompt)
                        if (!aspectRatio.isNullOrBlank()) append("\nAspect ratio: $aspectRatio")
                    }
                    val req = InferenceRequest(
                        route = route,
                        account = targetAccount,
                        messages = listOf(
                            InferenceMessage(
                                role = dev.kira.core.model.MessageRole.USER,
                                parts = listOf(InferencePart.Text(fullPrompt)),
                            ),
                        ),
                        tools = emptyList(),
                        toolChoice = ToolChoice.None,
                    )
                    val started = kotlin.time.TimeSource.Monotonic.markNow()
                    var generatedImage: InferenceEvent.GeneratedImage? = null
                    val captionBuf = StringBuilder()
                    var usage: TokenUsage? = null
                    var streamError: KiraError? = null
                    port.stream(req).collect { ev ->
                        when (ev) {
                            is InferenceEvent.GeneratedImage -> if (generatedImage == null) generatedImage = ev
                            is InferenceEvent.TextDelta -> captionBuf.append(ev.text)
                            is InferenceEvent.Usage -> usage = ev.usage
                            is InferenceEvent.Failed -> streamError = ev.error
                            else -> Unit
                        }
                    }
                    val latencyMs = started.elapsedNow().inWholeMilliseconds
                    val img = generatedImage ?: return@ImageGenerateTool Outcome.Failure(
                        streamError ?: KiraError.ProviderUnavailable("Image model returned no image bytes."),
                    )
                    val decoded = runCatching { Base64.decode(img.base64Data) }.getOrNull()
                        ?.takeIf { it.isNotEmpty() }
                        ?: return@ImageGenerateTool Outcome.Failure(KiraError.Storage("Failed to decode generated image."))
                    val stored = when (val put = attachmentStore.put(spaceId = spaceId.value, mimeType = img.mimeType, rawBytes = decoded)) {
                        is Outcome.Success -> put.value
                        is Outcome.Failure -> return@ImageGenerateTool put
                    }
                    val ext = when {
                        img.mimeType.contains("jpeg", ignoreCase = true) || img.mimeType.contains("jpg", ignoreCase = true) -> "jpg"
                        img.mimeType.contains("webp", ignoreCase = true) -> "webp"
                        else -> "png"
                    }
                    val fileName = "kira-image-${stored.sha256.take(8)}.$ext"
                    val resolvedModelLabel = route.displayName.ifBlank { modelId }
                    runCatching {
                        store.settings.putQuiet("$ATTACHMENT_MODEL_SETTING_PREFIX${stored.sha256}", resolvedModelLabel)
                    }
                    if (!assistantMessageId.isNullOrBlank()) {
                        runCatching {
                            store.messages.attachPart(assistantMessageId, dev.kira.core.model.PartKind.ATTACHMENT.wire, fileName, stored.sha256)
                        }
                    }
                    val finalUsage = (usage ?: TokenUsage()).let { u ->
                        if (u.generatedImageCount > 0) u else u.copy(generatedImageCount = 1)
                    }
                    runCatching {
                        usageSink.record(
                            BackgroundCall(
                                purpose = "image_generate",
                                route = resolved,
                                usage = finalUsage,
                                chatId = chatId,
                                spaceId = spaceId,
                                triggerMessageId = triggerMessageId?.let { dev.kira.core.model.MessageId(it) },
                                latencyMs = latencyMs,
                            ),
                        )
                    }
                    Outcome.Success(
                        GeneratedImageToolResult(
                            sha256 = stored.sha256,
                            fileName = fileName,
                            mimeType = img.mimeType,
                            modelLabel = resolvedModelLabel,
                            caption = captionBuf.toString().trim().takeIf { it.isNotBlank() },
                        ),
                    )
                },
            )
            registerLifeHubTools(toolRegistry, store, clock)
            toolRegistry.register(
                ConsultDecisionModelTool(
                    resolveRoute = decisionModelResolver::resolve,
                    dialects = dialects,
                    usageSink = usageSink,
                ),
            )
            registerNotificationTools(toolRegistry, reminderService, platform.calendar, clock)
            registerPhase3Tools(toolRegistry, knowledgeIndex, assistants, routineEngine, routeSelector, dialects)
            val browserSecrets = BrowserSecretsStore(store, secrets, clock)
            registerLiveBrowserTools(
                registry = toolRegistry,
                browserPort = compositeBrowser,
                cache = browserSnapshotCache,
                fullAutonomyEnabled = {
                    store.settings.get(FULL_AUTONOMY_MASTER_SETTING) == "true" ||
                        store.settings.get(BROWSER_FULL_AUTONOMY_SETTING) == "true"
                },
                secretsStore = browserSecrets,
            )
            registerSkillTools(toolRegistry, skillService)
            registerDaemonWorkspaceTools(
                registry = toolRegistry,
                store = store,
                bridge = daemonClient,
                clock = clock,
                onLocalWakeScheduled = scheduleLocalDaemonWake,
            )
            val scriptService = ScriptToolService(
                store = store,
                broker = broker,
                daemonBridge = daemonClient,
                toolLookup = { toolName -> toolRegistry.get(toolName) },
                allToolsLookup = { toolRegistry.allTools() },
                fullAutonomyEnabled = {
                    store.settings.get(FULL_AUTONOMY_MASTER_SETTING) == "true" ||
                        store.settings.get(SCRIPT_RUN_POLICY_SETTING) == "full"
                },
                clock = clock,
            )
            registerScriptTools(toolRegistry, scriptService)
            effectDispatcher.registerExecutor(KIND_SCRIPT_RUN, scriptRunEffectExecutor(scriptService))
            effectDispatcher.registerExecutor(KIND_SCRIPT_PATCH, scriptPatchEffectExecutor(scriptService))
            effectDispatcher.registerExecutor(KIND_SCRIPT_SAVE, scriptSaveEffectExecutor(scriptService))
            effectDispatcher.registerExecutor(KIND_SCRIPT_DELETE, scriptDeleteEffectExecutor(scriptService))
            toolRegistry.register(dev.kira.domain.orchestrator.KiraPresentUiTool())
            dev.kira.domain.orchestrator.registerDebugDiagnosticsTools(
                registry = toolRegistry,
                store = store,
                daemonBridge = daemonClient,
                browserPort = compositeBrowser,
                clock = clock,
                isDebugBuild = isDebugBuild,
            )
            val domainHintService = DomainHintService(store = store, clock = clock)
            registerAgentEfficiencyTools(
                registry = toolRegistry,
                toolLookup = { toolName -> toolRegistry.get(toolName) },
                hints = domainHintService,
            )
            dev.kira.domain.orchestrator.registerDeferredToolCatalogTools(
                registry = toolRegistry,
                toolLookup = { toolName -> toolRegistry.get(toolName) },
                allToolsLookup = { toolRegistry.allTools() },
            )
            mcpService.registerToolsInto(toolRegistry)
            registerT3Tools(toolRegistry, t3Summarizer, t3Projection, t3Machines, t3Transport)

            val contextPlanner = ContextPlanner(routeSelector, dialects, usageSink = usageSink)
            // T0 then, when enabled, dedicated Decision Model (`gemini-decision-2`, `jev-1.16`, etc.) or T1 decide
            // each turn's retrieval and tools (T-R1-ORCH-02).
            val turnRouter = TurnRouter(
                planner = contextPlanner,
                decisionClassifier = decisionTurnClassifier,
                hasMcpServers = { store.mcp.listServers().any { it.enabled != 0L && it.quarantined == 0L } },
                hasT3Machines = { t3Machines.listMachines().any { it.quarantined == 0L } },
                hasDaemons = { store.daemons.list().any { it.enabled != 0L } },
                debugDiagnosticsEnabled = { isDebugBuild },
                knownEntities = { space ->
                    store.memories.listVisible(space.value, memoryService.isIsolated(space), MemoryStatus.ACTIVE.wire)
                        .mapTo(mutableSetOf()) { it.subject }
                        .filterTo(mutableSetOf()) { it.length >= 3 && it != "user" }
                },
                knownT3Names = { t3Machines.listMachines().mapTo(mutableSetOf()) { it.label } },
                // Only memories this space may see: an isolated space with none of its own sends its turns to T1
                // only when T0 asks.
                hasMemories = { space ->
                    store.memories.listVisible(space.value, memoryService.isIsolated(space), MemoryStatus.ACTIVE.wire).isNotEmpty()
                },
                hasSpaceDocs = { space -> knowledgeIndex.hasDocuments(space) },
                browserSupported = { compositeBrowser.supported },
                activeBrowserSession = { compositeBrowser.session.value != null },
                persistedScopesForChat = { chatId ->
                    buildSet {
                        if (compositeBrowser.session.value?.ownerChatId == chatId.value) {
                            add(ToolScope.BROWSER)
                        }
                        runCatching { store.runs.toolCallsForChat(chatId.value) }
                            .getOrDefault(emptyList())
                            .forEach { tc ->
                                val toolName = tc.tool
                                when {
                                    toolName in BROWSER_TOOL_NAMES || toolName.startsWith("browser_") -> add(ToolScope.BROWSER)
                                    toolName in DAEMON_ADMIN_TOOL_NAMES -> {
                                        add(ToolScope.DAEMON)
                                        add(ToolScope.DAEMON_ADMIN)
                                    }
                                    toolName.startsWith("daemon_") -> add(ToolScope.DAEMON)
                                    toolName.startsWith("mcp_") || toolName.contains("__") -> add(ToolScope.MCP)
                                    toolName.startsWith("t3_") -> add(ToolScope.T3)
                                    isDebugBuild && toolName.startsWith("kira_debug_") -> add(ToolScope.DEBUG_DIAGNOSTICS)
                                }
                            }
                    }
                },
            )
            effectDispatcher.registerExecutor(
                KIND_CHAT_ATTACHMENT_UPLOAD,
                chatAttachmentUploadExecutor(attachmentStore, broker, mcpService, t3Machines),
            )
            registerChatAttachmentTools(toolRegistry, store, mcpService, t3Machines)
            val pdfTexts = PdfTextCache()
            val orchestrator = Orchestrator(
                store = store,
                dialects = dialects,
                registry = toolRegistry,
                effectBroker = effectBroker.gateway,
                taintTracker = taintTracker,
                clock = clock,
                allowedScopesProvider = turnRouter::scopesFor,
                preApprovedExecutor = effectDispatcher::executorFor,
                preconfiguredToolParams = { space, tool -> assistants.preconfiguredParamsFor(space, tool) },
                toolFilter = { space, _, defs ->
                    val hasDocs = knowledgeIndex.hasDocuments(space)
                    val hasAssistants = assistants.listAssistants().isNotEmpty()
                    val hasRoutines = assistants.listRoutines().isNotEmpty()
                    // Forensic Audit P1: keep chat_attachments_* stable per Space (never gated per-chat)
                    // so attaching a file mid-chat does not mutate tool declarations and bust KV prefix cache.
                    val hasUploadTarget = t3Machines.listMachines().any { it.quarantined == 0L } ||
                        store.mcp.listServers().any { it.enabled != 0L && it.quarantined == 0L }
                    val hasDecisionModel = decisionModelResolver.resolve() != null
                    val hasGeminiImageBackend = accounts.listCached().any { it.enabled && it.dialect == Dialect.GEMINI && it.secretRef != null }
                    val hasSkills = skillService.hasSkills(space)
                    val hasSavedScripts = scriptService.listScripts().isNotEmpty()
                    val hasAutomationSurface = compositeBrowser.supported ||
                        store.daemons.list().any { it.enabled != 0L } ||
                        store.mcp.listServers().any { it.enabled != 0L && it.quarantined == 0L }
                    val browserSupported = compositeBrowser.supported
                    defs.filter { def ->
                        when (def.name) {
                            "knowledge_search" -> hasDocs
                            "handoff_assistant" -> hasAssistants
                            "run_routine" -> hasRoutines
                            "chat_attachments_list" -> true
                            "chat_attachment_upload" -> hasUploadTarget
                            ConsultDecisionModelTool.TOOL_NAME -> hasDecisionModel
                            ImageGenerateTool.TOOL_NAME -> hasGeminiImageBackend
                            SkillLoadTool.TOOL_NAME -> hasSkills
                            in BROWSER_TOOL_NAMES, "domain_hint_save", "domain_hint_get" -> browserSupported
                            "kira_script_save", "kira_script_run", "kira_script_list", "kira_script_inspect", "kira_script_patch", "kira_script_update", "kira_script_delete" -> hasSavedScripts || hasAutomationSurface
                            else -> true
                        }
                    }.sortedBy { it.name }
                },
                slashSkillMatcher = { space, text -> skillService.matchSlashInvocation(space, text) },
                onTransientNetworkReset = { broker.resetAllowlistedConnections() },
                onTransientOriginReset = { baseUrl ->
                    val origin = Origin.parse(baseUrl)
                    if (origin != null) broker.resetOriginConnections(origin) else broker.resetAllowlistedConnections()
                },
                // Files on user messages reach the model through the encrypted attachment store (T-R1-CORE-05).
                // A PDF also carries its locally extracted text, which a model without native PDF input reads instead
                // (Issue #134).
                attachments = object : AttachmentSource {
                    override suspend fun peekMimeType(spaceId: SpaceId, sha256: String): String? =
                        attachmentStore.getMetadata(sha256, spaceId.value)?.mime

                    override suspend fun load(spaceId: SpaceId, sha256: String): Outcome<StoredAttachment> {
                        val meta = attachmentStore.getMetadata(sha256, spaceId.value)
                            ?: return Outcome.Failure(KiraError.InvalidRequest("attachment not in this space"))
                        return attachmentStore.getBytes(sha256, spaceId.value).map { bytes ->
                            val text = if (meta.mime.equals("application/pdf", ignoreCase = true)) pdfTexts.textOf(sha256, bytes) else null
                            StoredAttachment(mimeType = meta.mime, bytes = bytes, extractedText = text, pageCount = meta.pages?.toInt())
                        }
                    }
                },
            )
            val conversationEngine = ConversationEngine(
                store = store,
                routeSelector = routeSelector,
                turnExecutor = orchestrator,
                usageService = usageService,
                budgetGuard = budgetGuard,
                scope = scope,
                // Without the retriever the engine never adds relevant memories to the prompt (Issue #35).
                retriever = hybridRetriever,
                retrievalGate = turnRouter,
                queryEmbedder = { query, spaceId -> memoryEmbeddings.query(query, spaceId) },
                turnQueryEmbedder = { query, spaceId, chatId, triggerMessageId ->
                    memoryEmbeddings.query(query, spaceId, chatId, triggerMessageId)
                },
                turnQueryBatchEmbedder = { queries, spaceId, chatId, triggerMessageId ->
                    memoryEmbeddings.queryBatch(queries, spaceId, chatId, triggerMessageId)
                },
                // Hard cases only: a turn that needed memory and found none asks the planner model for new queries.
                queryRewriter = contextPlanner,
                knowledgeSearch = { space, query ->
                    if (!knowledgeIndex.hasDocuments(space)) emptyList()
                    else knowledgeIndex.search(space, query, maxResults = 4).map { "${it.citationTag} ${it.chunk.text}" }
                },
                lifeHubContextProvider = { space, text, now ->
                    LifeHubContextBuilder.build(store, space, text, now)
                },
                spaceSkillsProvider = { space ->
                    val skillsBlock = skillService.buildCachedSystemSkillBlock(space)
                    val scriptsBlock = scriptService.buildSavedScriptsPromptBlock()
                    listOfNotNull(skillsBlock, scriptsBlock)
                        .filter { it.isNotBlank() }
                        .joinToString("\n\n")
                        .takeIf { it.isNotBlank() }
                },
                contextCompactor = { space, chat, prevSummary, evicted ->
                    // Use a dedicated FAST route for rolling compaction so we never stall or contend with the MAIN model on single-route setups.
                    val route = routeSelector.resolveAll()
                        .filter { it.route.role == ModelRole.FAST }
                        .minByOrNull { it.route.priority }
                        ?: return@ConversationEngine null
                    val port = (dialects.requirePort(route.account.dialect) as? Outcome.Success)?.value
                        ?: return@ConversationEngine null
                    val prompt = buildString {
                        if (!prevSummary.isNullOrBlank()) {
                            appendLine("Previous conversation checkpoint:")
                            appendLine(prevSummary.take(2_400))
                            appendLine()
                        }
                        appendLine("Newly compacted messages:")
                        evicted.forEach { m ->
                            appendLine("${m.role.wire}: ${m.text.replace('\n', ' ').trim().take(500)}")
                        }
                    }
                    val req = dev.kira.domain.providers.InferenceRequest(
                        route = route.route,
                        account = route.account,
                        systemPrompt = "Update the structured rolling conversation checkpoint concisely (under 2400 characters) in the conversation's language. " +
                            "Merge previous checkpoint facts with the newly compacted turns. Preserve key decisions, early facts, names, preferences, URLs, code identifiers, numbers, and open tasks. Return only bullet points.",
                        messages = listOf(
                            dev.kira.domain.providers.InferenceMessage(
                                role = dev.kira.core.model.MessageRole.USER,
                                parts = listOf(dev.kira.domain.providers.InferencePart.Text(prompt)),
                            ),
                        ),
                        options = port.decisionProfile.reasoningOptionsFor(route.route.modelId),
                        maxOutputTokens = 1_400,
                        temperature = 0.2,
                    )
                    val out = StringBuilder()
                    var usage: dev.kira.domain.providers.TokenUsage? = null
                    port.stream(req).collect { ev ->
                        when (ev) {
                            is dev.kira.domain.providers.InferenceEvent.TextDelta -> out.append(ev.text)
                            is dev.kira.domain.providers.InferenceEvent.Usage -> usage = ev.usage
                            else -> Unit
                        }
                    }
                    usage?.let { u ->
                        runCatching {
                            usageSink.record(
                                dev.kira.domain.providers.BackgroundCall(
                                    purpose = "context_compaction",
                                    route = route,
                                    usage = u,
                                    chatId = chat,
                                    spaceId = space,
                                ),
                            )
                        }
                    }
                    out.toString().trim().takeIf { it.isNotBlank() }
                },
                generatedImageSaver = { space, mimeType, bytes ->
                    when (val res = attachmentStore.put(spaceId = space.value, mimeType = mimeType, rawBytes = bytes)) {
                        is Outcome.Success -> res.value.sha256
                        is Outcome.Failure -> null
                    }
                },
                toolTokenEstimator = { space, chat, text ->
                    val scopes = turnRouter.scopesFor(space, chat, text)
                    val defs = dev.kira.domain.orchestrator.CacheStableToolCatalog.partition(
                        toolRegistry.definitionsFor(scopes),
                    ).directTools
                    val bytes = defs.sumOf { d ->
                        d.name.encodeToByteArray().size +
                            d.description.encodeToByteArray().size +
                            d.inputSchema.toString().encodeToByteArray().size + 48
                    }
                    (bytes / 4L).coerceAtLeast(0L)
                },
            )

            val voiceMessageService = VoiceMessageService(store, attachmentStore, platform.speech)
            val openAiTranscription = koin.get<OpenAiTranscription>()
            val geminiTranscription = koin.get<GeminiAudioTranscription>()
            val transcriber = RouteTranscriber(
                accounts = accounts::listCached,
                routes = routes::listCached,
                openAi = TranscriptionEngine { account, model, audio, mime, language, vocabulary ->
                    openAiTranscription.transcribe(account, model, audio, "voice-message.${mime.substringAfter('/')}", mime, language, vocabulary)
                },
                gemini = TranscriptionEngine { account, model, audio, mime, language, vocabulary ->
                    geminiTranscription.transcribe(account, model, Base64.encode(audio), mime, language, vocabulary)
                },
            )
            val voiceToolBridge = VoiceToolBridge(toolRegistry, effectBroker.proposer, taintTracker)
            val voiceSessionManager = VoiceSessionManager(platform.audio, voiceToolBridge, clock, usageService)
            val openAiRealtimeTransport = OpenAiRealtimeTransport(broker)
            val geminiLiveTransport = GeminiLiveTransport(broker)

            val backupService = BackupService(clock)
            val diagnosticsService = DiagnosticsService(store, logs, platform.appVersion, clock)
            val debugLogSinkUploader = DebugLogSinkUploader(
                broker = broker,
                secretStore = secrets,
                scope = scope,
                initialConfig = DebugSinkConfig(
                    enabled = false,
                    url = "",
                    deviceId = store.identity.lineageId,
                    appVersion = platform.appVersion,
                    platform = platform.platformName,
                ),
                clock = clock,
                spkiPinProvider = { origin ->
                    store.daemons.list()
                        .firstOrNull { Origin.parse(it.endpoint_url) == origin }
                        ?.spki_sha256
                },
            )

            runtimeRef = KiraRuntime(
                store = store,
                appVersion = platform.appVersion,
                clock = clock,
                policy = policy,
                broker = broker,
                secrets = secrets,
                logs = logs,
                catalog = catalog,
                dialects = dialects,
                accounts = accounts,
                routes = routes,
                routeSelector = routeSelector,
                usageService = usageService,
                budgetGuard = budgetGuard,
                memoryService = memoryService,
                hybridRetriever = hybridRetriever,
                knowledgeIndex = knowledgeIndex,
                assistants = assistants,
                routineEngine = routineEngine,
                memoryEmbeddings = memoryEmbeddings,
                extractionProcessor = extractionProcessor,
                taintTracker = taintTracker,
                effectBroker = effectBroker,
                effectDispatcher = effectDispatcher,
                toolRegistry = toolRegistry,
                decisionModelResolver = decisionModelResolver,
                contextPlanner = contextPlanner,
                turnRouter = turnRouter,
                orchestrator = orchestrator,
                conversationEngine = conversationEngine,
                spawnedKiraThreads = spawnedKiraThreadsFlow.asSharedFlow(),
                mcpService = mcpService,
                daemonClient = daemonClient,
                daemonBridge = daemonClient,
                daemonSshBootstrap = daemonSshBootstrap,
                t3Transport = t3Transport,
                t3Machines = t3Machines,
                t3Projection = t3Projection,
                t3Summarizer = t3Summarizer,
                t3Monitor = t3Monitor,
                t3Pairing = t3Pairing,
                mcpConnect = mcpConnect,
                attachmentStore = attachmentStore,
                voiceMessageService = voiceMessageService,
                transcriber = transcriber,
                voiceToolBridge = voiceToolBridge,
                voiceSessionManager = voiceSessionManager,
                openAiRealtimeTransport = openAiRealtimeTransport,
                geminiLiveTransport = geminiLiveTransport,
                notificationReconciler = notificationReconciler,
                reminderService = reminderService,
                nudgeService = nudgeService,
                todayBuilder = todayBuilder,
                backupService = backupService,
                diagnosticsService = diagnosticsService,
                debugLogSinkUploader = debugLogSinkUploader,
                logsDir = platform.logsDir,
                platformName = platform.platformName,
                audio = platform.audio,
                notifier = platform.notifier,
                backgroundScheduler = platform.backgroundScheduler,
                shareIntake = platform.shareIntake,
                blobs = platform.blobs,
                browser = compositeBrowser,
                compositeBrowser = compositeBrowser,
                remoteTakeover = daemonBrowser,
                browserSecrets = browserSecrets,
                skills = skillService,
                scripts = scriptService,
                syncPushExtensionState = platform.syncPushExtensionState,
                drainSeenPushEventIds = platform.drainSeenPushEventIds,
            )
            return runtimeRef
        }
    }
}

/** Time, ids, secrets, egress broker and the store (architecture §3: modules per layer, composed here). */
fun foundationModule(platform: PlatformServices): Module = module {
    single { platform }
    single { platform.clock }
    single { UlidFactory(nowMillis = get<KiraClock>()::nowMillis) }
    single { platform.secrets }
    single { platform.driverFactory }
    single { platform.blobs }
    single { platform.notifier }
    single { platform.backgroundScheduler }
    single { platform.calendar }
    single { platform.audio }
    single { platform.shareIntake }
    single { platform.userPresence }
    single { platform.browser }
    single { DestinationPolicy() }
    single { LogRingBuffer().also { KiraLog.attach(it) } }
    single { InMemoryEgressLog() }
    single<StoreKeySource> { StoreKeyProvider(get(), platform.userPresence) }
    single { StoreKeyLock(get(), platform.userPresence) }
    single {
        KiraStoreOpener(
            factory = get(),
            keys = get(),
            appVersion = platform.appVersion,
            clock = get<KiraClock>()::nowMillis,
        )
    }
    single { StoreSession(get()) }
    single<EgressLogSink> {
        val mem = get<InMemoryEgressLog>()
        val session = get<StoreSession>()
        EgressLogSink { entry: EgressLogEntry ->
            mem.record(entry)
            if (entry.purpose != EgressPurpose.DEBUG_SINK) {
                val fields = buildMap {
                    put("purpose", entry.purpose.name)
                    put("result", entry.result.name)
                    entry.status?.let { put("status", it.toString()) }
                    entry.denialReason?.let { put("denial", it.name) }
                }
                val status = entry.status
                val msg = "${entry.method} ${entry.origin}"
                when {
                    entry.result == dev.kira.security.net.EgressResult.BLOCKED ->
                        KiraLog.e(LogCategory.NET, "Egress", msg, kv = fields)
                    entry.result == dev.kira.security.net.EgressResult.FAILED || (status != null && status >= 500) ->
                        KiraLog.e(LogCategory.NET, "Egress", msg, kv = fields)
                    status != null && status >= 400 ->
                        KiraLog.w(LogCategory.NET, "Egress", msg, kv = fields)
                    else ->
                        KiraLog.trace(LogCategory.NET, "Egress", msg) { fields }
                }
            }
            (session.state.value as? StoreSession.State.Ready)?.data?.let { data ->
                runCatching {
                    data.recordEgress(
                        at = entry.atEpochMillis,
                        purpose = entry.purpose.name,
                        origin = entry.origin,
                        method = entry.method,
                        result = entry.result.name,
                        status = entry.status,
                        requestBytes = entry.requestBytes,
                        responseBytes = entry.responseBytes,
                        denialReason = entry.denialReason?.name,
                    )
                }
            }
        }
    }
    single { EgressBroker(policy = get(), log = get(), nowMillis = get<KiraClock>()::nowMillis) }
}

/** Provider core and all four R1 dialect adapters (T-R1-PROV-01..05). */
fun providersModule(catalogPublicKey: ByteArray? = null): Module = module {
    single { CatalogService(pinnedPublicKey = catalogPublicKey, clock = get()) } bind ModelCatalogLookup::class
    single { CredentialResolver(secrets = get()) }
    single { OpenAiResponsesAdapter(broker = get(), credentials = get()) } bind InferencePort::class
    single { AnthropicMessagesAdapter(broker = get(), credentials = get()) } bind InferencePort::class
    single { GeminiAdapter(broker = get(), credentials = get()) } bind InferencePort::class
    single { OpenAiCompatAdapter(broker = get(), credentials = get()) } bind InferencePort::class
    single { OpenAiTranscription(broker = get(), credentials = get()) }
    single { OpenAiRealtimeSecrets(broker = get(), credentials = get()) }
    single { GeminiAudioTranscription(broker = get(), credentials = get()) }
    single { DialectRegistry(getAll<InferencePort>()) } bind DialectPortResolver::class
}

/** Every module of the app, in dependency order. */
fun kiraModules(platform: PlatformServices): List<Module> = listOf(
    foundationModule(platform),
    providersModule(platform.catalogPublicKey),
)

private val kiraKoinLock = SimpleLock()
private var activeKiraKoin: Koin? = null

/** Returns the active process-wide [Koin] instance if [startKira] / [startKiraOnce] has run. */
fun currentKiraKoinOrNull(): Koin? = kiraKoinLock.withLock { activeKiraKoin }

private var processController: Pair<Koin, KiraAppController>? = null

/**
 * The one [KiraAppController] for [koin] in this process (#91). Android recreates its activity on rotation and other
 * configuration changes; a controller per composition started a second runtime, engine and set of workers, and the
 * new one could not stop a reply the old one was still streaming.
 */
fun processKiraController(koin: Koin): KiraAppController = kiraKoinLock.withLock {
    processController?.takeIf { it.first === koin }?.second
        ?: KiraAppController(koin).also { processController = koin to it }
}

/** The process's controller for the active graph, or null before [startKira] / [startKiraOnce] has run. */
fun processKiraControllerOrNull(): KiraAppController? = currentKiraKoinOrNull()?.let(::processKiraController)

/** Starts the process-wide graph. Called once by each shell at launch. */
fun startKira(platform: PlatformServices, extra: List<Module> = emptyList()): KoinApplication =
    startKoin { modules(kiraModules(platform) + extra) }.also { app ->
        kiraKoinLock.withLock { activeKiraKoin = app.koin }
    }

/** Idempotent process-wide starter safe across Android Activity recreations and all KMP targets. */
fun startKiraOnce(platform: PlatformServices, extra: List<Module> = emptyList()): Koin =
    kiraKoinLock.withLock {
        activeKiraKoin ?: startKoin { modules(kiraModules(platform) + extra) }.koin.also { activeKiraKoin = it }
    }

/** A graph that is not registered globally, for tests and previews. */
fun isolatedKira(platform: PlatformServices, extra: List<Module> = emptyList()): KoinApplication =
    koinApplication { modules(kiraModules(platform) + extra) }

/** Queues a usage record for each [BackgroundCall], in the space of its chat when it names no space. */
internal fun backgroundUsageSink(store: KiraStore, usageService: UsageService) = BackgroundUsageSink { call ->
    val usage = call.usage ?: return@BackgroundUsageSink
    val space = call.spaceId ?: call.chatId?.let { store.chats.get(it.value)?.space_id }?.let(::SpaceId)
    if (space != null) {
        usageService.enqueueRecord(
            dedupeKey = "${call.purpose}:${store.newId()}",
            spaceId = space,
            chatId = call.chatId,
            runId = null,
            accountId = call.route.account.id,
            routeId = call.route.route.id,
            dialect = call.route.account.dialect,
            modelId = call.route.route.modelId,
            usage = usage,
            triggerMessageId = call.triggerMessageId?.value,
            purpose = call.purpose,
            latencyMs = call.latencyMs,
            costMicrosOverride = call.costMicrosOverride,
        )
    }
}

internal const val SEVEN_DAY_TRASH_MILLIS: Long = 7L * 24L * 60L * 60L * 1000L

/**
 * Allows cleartext HTTP only for explicitly local/private/Tailscale SearXNG hosts.
 * Never allows cleartext for public internet hosts or link-local metadata addresses (`169.254.169.254`, `fe80::`).
 */
internal fun isCleartextAllowedForSearchOrigin(origin: Origin): Boolean {
    val host = origin.host
    val parsedIp = IpAddress.parse(host)
    if (parsedIp != null) {
        return when (AddressClassifier.classify(parsedIp)) {
            AddressClass.LOOPBACK,
            AddressClass.PRIVATE,
            AddressClass.SHARED_CGNAT,
            AddressClass.UNIQUE_LOCAL,
            -> true
            else -> false
        }
    }
    return host == "localhost" ||
        host.endsWith(".local") ||
        host.endsWith(".lan") ||
        host.endsWith(".home.arpa") ||
        host.endsWith(".ts.net")
}

