package dev.kira.ui.settings

import dev.kira.ui.designsystem.components.KiraLayers
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraDialog
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.LocalKiraOverlayInsets
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.dark_mode
import dev.kira.ui.designsystem.resources.language_arabic
import dev.kira.ui.designsystem.resources.language_english
import dev.kira.ui.designsystem.resources.light_mode
import dev.kira.ui.designsystem.resources.settings_chat_naming_model
import dev.kira.ui.designsystem.resources.settings_chat_naming_model_auto
import dev.kira.ui.designsystem.resources.settings_chat_naming_model_subtitle
import dev.kira.ui.designsystem.resources.settings_clear_browser_data_action
import dev.kira.ui.designsystem.resources.settings_clear_browser_data_confirm_body
import dev.kira.ui.designsystem.resources.settings_clear_browser_data_confirm_title
import dev.kira.ui.designsystem.resources.settings_connect_a_model_provider
import dev.kira.ui.designsystem.resources.settings_context_balanced
import dev.kira.ui.designsystem.resources.settings_context_compact
import dev.kira.ui.designsystem.resources.settings_context_extended
import dev.kira.ui.designsystem.resources.settings_context_full
import dev.kira.ui.designsystem.resources.settings_debug_mode_title
import dev.kira.ui.designsystem.resources.settings_decision_model
import dev.kira.ui.designsystem.resources.settings_decision_model_off
import dev.kira.ui.designsystem.resources.settings_decision_model_subtitle
import dev.kira.ui.designsystem.resources.settings_default_chat_model
import dev.kira.ui.designsystem.resources.settings_default_chat_model_auto
import dev.kira.ui.designsystem.resources.settings_default_chat_model_subtitle
import dev.kira.ui.designsystem.resources.settings_execution_mode_auto
import dev.kira.ui.designsystem.resources.settings_execution_mode_device
import dev.kira.ui.designsystem.resources.settings_execution_mode_smart
import dev.kira.ui.designsystem.resources.settings_execution_revoke_confirm_body
import dev.kira.ui.designsystem.resources.settings_execution_revoke_confirm_title
import dev.kira.ui.designsystem.resources.settings_execution_revoke_keys
import dev.kira.ui.designsystem.resources.settings_fast_model
import dev.kira.ui.designsystem.resources.settings_fast_model_auto
import dev.kira.ui.designsystem.resources.settings_fast_model_subtitle
import dev.kira.ui.designsystem.resources.settings_group_appearance_title
import dev.kira.ui.designsystem.resources.settings_group_diagnostics_subtitle
import dev.kira.ui.designsystem.resources.settings_group_diagnostics_title
import dev.kira.ui.designsystem.resources.settings_group_execution_sync_subtitle
import dev.kira.ui.designsystem.resources.settings_group_execution_sync_title
import dev.kira.ui.designsystem.resources.settings_group_models_title
import dev.kira.ui.designsystem.resources.settings_group_privacy_subtitle
import dev.kira.ui.designsystem.resources.settings_group_privacy_title
import dev.kira.ui.designsystem.resources.settings_group_servers_subtitle
import dev.kira.ui.designsystem.resources.settings_group_servers_title
import dev.kira.ui.designsystem.resources.settings_group_voice_web_subtitle
import dev.kira.ui.designsystem.resources.settings_group_voice_web_title
import dev.kira.ui.designsystem.resources.settings_image_gen_model
import dev.kira.ui.designsystem.resources.settings_image_gen_model_auto
import dev.kira.ui.designsystem.resources.settings_image_gen_model_auto_detail
import dev.kira.ui.designsystem.resources.settings_image_gen_model_subtitle
import dev.kira.ui.designsystem.resources.settings_live_voice_model
import dev.kira.ui.designsystem.resources.settings_live_voice_model_subtitle
import dev.kira.ui.designsystem.resources.settings_section_ai
import dev.kira.ui.designsystem.resources.settings_section_app
import dev.kira.ui.designsystem.resources.settings_section_connections
import dev.kira.ui.designsystem.resources.settings_transcription_model
import dev.kira.ui.designsystem.resources.settings_transcription_model_subtitle
import dev.kira.ui.designsystem.resources.settings_version_subtitle
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraSpacing
import org.jetbrains.compose.resources.stringResource

enum class SettingsSection {
    ROOT,
    MODELS,
    VOICE_WEB,
    EXECUTION_SYNC,
    SERVERS,
    PRIVACY,
    APPEARANCE,
    DIAGNOSTICS,
}

@Immutable
data class EgressRowUi(
    val origin: String,
    val purpose: String,
    val result: String,
    val status: Int?,
)

/** The result of the last Settings action, shown as a status pill in the user's language. */
@Immutable
sealed interface SettingsStatus {
    @Immutable
    data class DiagnosticsReady(val characters: Int) : SettingsStatus

    @Immutable
    data object DiagnosticsFailed : SettingsStatus

    @Immutable
    data class BackupExported(val chats: Int, val memories: Int, val notes: Int, val kilobytes: Int) : SettingsStatus

    @Immutable
    data class BackupRestored(val chats: Int, val memories: Int, val notes: Int, val quarantined: Int) : SettingsStatus

    @Immutable
    data class BackupFailed(val reason: BackupFailure) : SettingsStatus

    /** The encrypted archive was written to the file the user chose. */
    @Immutable
    data object BackupSavedToFile : SettingsStatus

    /** The save dialog reported a write failure; the device's own backup is unchanged. */
    @Immutable
    data object BackupFileSaveFailed : SettingsStatus

    /** App lock was switched; [on] is the new state. */
    @Immutable
    data class AppLockChanged(val on: Boolean) : SettingsStatus

    /** App lock was left as it was. */
    @Immutable
    data class AppLockUnchanged(val reason: AppLockFailure) : SettingsStatus

    /** Persisted live browser cookies & storage were wiped cleanly. */
    @Immutable
    data object BrowserDataCleared : SettingsStatus

    /** Clearing persisted live browser data failed. */
    @Immutable
    data object BrowserDataClearFailed : SettingsStatus
}

/** Whether this device can offer app lock (T-R1-SEC-02). */
enum class AppLockSupport {
    AVAILABLE,

    /** The platform supports it, but the device has no screen lock. The switch is shown disabled with a hint. */
    NEEDS_SCREEN_LOCK,

    /** No user-authentication prompt on this platform build. The switch is not shown. */
    UNSUPPORTED,
}

/** Why an app lock change did not happen. */
enum class AppLockFailure { CANCELLED, NOT_VERIFIED, NEEDS_SCREEN_LOCK }

@Immutable
data class UsageOverviewUi(
    val calls7d: Int = 0,
    val tokens7d: Long = 0L,
    val cachedTokens7d: Long = 0L,
    val costMicros7d: Long = 0L,
    val calls30d: Int = 0,
    val tokens30d: Long = 0L,
    val costMicros30d: Long = 0L,
    val monthlyBudgetDollars: Int? = null,
    val cachedTokens30d: Long = 0L,
)

@Immutable
data class SettingsModelOptionUi(
    val key: String,
    val label: String,
    val detail: String,
)

@Immutable
data class BrowserSecretItemUi(
    val key: String,
    val domain: String = "",
    val label: String = "",
)

@Immutable
data class ExecutionDaemonOptionUi(
    val id: String,
    val label: String,
    val online: Boolean = false,
)

@Immutable
data class SettingsScreenState(
    val appVersion: String = "1.0.0-rc.2",
    val darkTheme: Boolean = true,
    val appLockEnabled: Boolean = false,
    val appLockSupport: AppLockSupport = AppLockSupport.UNSUPPORTED,
    val quietHoursEnabled: Boolean = false,
    /** When true, recorded voice messages send immediately after transcription instead of previewing text first. */
    val voiceDirectSend: Boolean = false,
    /** Memory search by meaning is on: memories and memory searches are embedded (T-R1-MEM-04). */
    val memorySearchOn: Boolean = false,
    /** The provider that embeds them, named before it is turned on; null hides the switch (no provider can). */
    val memorySearchProvider: String? = null,
    val egressLog: List<EgressRowUi> = emptyList(),
    val status: SettingsStatus? = null,
    val activeModel: String? = null,
    val defaultChatModel: String? = null,
    val defaultChatModelKey: String? = null,
    val defaultChatModelOptions: List<SettingsModelOptionUi> = emptyList(),
    val fastModel: String? = null,
    val fastModelKey: String? = null,
    val fastModelOptions: List<SettingsModelOptionUi> = emptyList(),
    val imageGenModel: String? = null,
    val imageGenModelKey: String? = null,
    val imageGenModelOptions: List<SettingsModelOptionUi> = emptyList(),
    val chatNamingModel: String? = null,
    val chatNamingModelKey: String? = null,
    val chatNamingModelOptions: List<SettingsModelOptionUi> = emptyList(),
    val chatNamingRules: String = "",
    val chatNamingAutoRename: Boolean = false,
    val liveVoiceModel: String? = null,
    val liveVoiceModelKey: String? = null,
    val liveVoiceModelOptions: List<SettingsModelOptionUi> = emptyList(),
    val transcriptionModel: String? = null,
    val transcriptionModelKey: String? = null,
    val transcriptionModelOptions: List<SettingsModelOptionUi> = emptyList(),
    val decisionModelEnabled: Boolean = false,
    val decisionModel: String? = null,
    val decisionModelKey: String? = null,
    val decisionModelOptions: List<SettingsModelOptionUi> = emptyList(),
    /** Optional BYOK search provider (`"brave"`, `"tavily"`, `"exa"`, `"searxng"`, or null for built-in open web). */
    val webSearchProvider: String? = null,
    val webSearchKeyConfigured: Boolean = false,
    val webSearchBaseUrl: String? = null,
    val webSearchExclusiveMode: Boolean = false,
    val thinkingEffort: String = "low",
    /** Exact thinking effort levels supported by the active chat model; empty when unsupported. */
    val supportedThinkingEfforts: List<String> = emptyList(),
    /** When true, completed reminders and fully-checked checklist notes are deleted automatically. */
    val autoDeleteCompleted: Boolean = false,
    /** When true, display minimal estimated API cost beneath each assistant reply in chat. */
    val showMessageCost: Boolean = false,
    val usage: UsageOverviewUi = UsageOverviewUi(),
    /** True once this device holds an encrypted backup that can be restored. */
    val backupAvailable: Boolean = false,
    val backupBusy: Boolean = false,
    /** Latest exported redacted diagnostics bundle text, ready for Copy or Save/Share. */
    val diagnosticsBundleText: String? = null,
    /** True on platforms with a Tier 1 on-device live browser (iOS / Android). */
    val liveBrowserSupported: Boolean = false,
    /** Explicit opt-in: allow Kira to execute browser commits/submits autonomously without HITL confirmation prompts. */
    val browserFullAutonomy: Boolean = false,
    /** Encrypted credentials stored in the device Browser Secrets Vault (keys & domains only, never plaintext). */
    val browserSecrets: List<BrowserSecretItemUi> = emptyList(),
    /** Optional on-device offline voice & embedding packs shown in Settings when supplied. */
    val offlinePacks: List<OfflinePackRowUi> = emptyList(),
    /** User-configurable chat history context window preset (`compact`, `balanced`, `extended`, `full`). */
    val chatContextSize: String = "balanced",
    /** Deep Debugging Mode (structured JSONL ring buffer). */
    val deepDebugMode: Boolean = false,
    val debugDiskBytes: Long = 0L,
    val debugSinkEnabled: Boolean = false,
    val debugSinkUrl: String = "",
    val debugSinkTokenConfigured: Boolean = false,
    val debugSinkSentLines: Long = 0L,
    val debugSinkDroppedLines: Long = 0L,
    val debugSinkLastError: String? = null,
    val debugSinkUploading: Boolean = false,
    /** Closed-app E2EE push relay configuration & registration state. */
    val pushRelayUrl: String = "",
    val pushRelayCustomUrl: String = "",
    val pushNativeStatus: String = "",
    val redactLockScreen: Boolean = false,
    val reminderSoundStyle: String = "ringtone",
    val pushTestStatus: String? = null,
    val hasPairedDaemons: Boolean = false,
    /** Hybrid VPS daemon execution & incremental chat sync settings. */
    val turnExecutionMode: String = "auto_daemon",
    val primaryExecutionDaemonId: String? = null,
    val executionDaemons: List<ExecutionDaemonOptionUi> = emptyList(),
    val offlineFallbackPolicy: String = "auto_phone",
    val chatSyncPolicy: String = "keep_synced",
    val backgroundTurnNotifyPolicy: String = "every_turn",
    val backgroundTurnNotifyThresholdSecs: Int = 15,
    val executionSyncStatus: String? = null,
    /** Master 1-tap Full Autonomous Mode preset + granular autonomy policies (`full` | `ask` | `readonly`). */
    val fullAutonomyMaster: Boolean = false,
    val execPolicy: String = "ask",
    val scriptRunPolicy: String = "ask",
    val scriptPatchPolicy: String = "ask",
    val webhookPolicy: String = "ask",
    val routineAgentPolicy: String = "full",
)

/**
 * Apple-style grouped drill-down Settings & Privacy Audit view with full English and Arabic localization.
 */
@Composable
fun SettingsScreen(
    state: SettingsScreenState,
    onSelectLanguage: (KiraLanguage) -> Unit,
    onToggleDarkTheme: (Boolean) -> Unit,
    onToggleAppLock: (Boolean) -> Unit,
    onToggleQuietHours: (Boolean) -> Unit,
    onToggleVoiceDirectSend: (Boolean) -> Unit = {},
    onExportBackup: (passphrase: String) -> Unit,
    onRestoreBackup: (passphrase: String) -> Unit,
    onExportDiagnostics: () -> Unit,
    onOpenMcp: () -> Unit,
    onOpenGallery: () -> Unit,
    onSaveModel: suspend (ModelSetupInput) -> Boolean,
    showGallery: Boolean = true,
    /** Saves the device's backup to a file the user picks; null hides the button. */
    onSaveBackupToFile: (() -> Unit)? = null,
    /** Restores a backup file the user picks with this passphrase; null hides the button. */
    onRestoreBackupFromFile: ((passphrase: String) -> Unit)? = null,
    onToggleMemorySearch: (Boolean) -> Unit = {},
    onSetMonthlyBudgetDollars: ((Int?) -> Unit)? = null,
    onSelectDefaultChatModel: (String?) -> Unit = {},
    onSelectFastModel: (String?) -> Unit = {},
    onSelectImageGenModel: (String?) -> Unit = {},
    onSelectChatNamingModel: (String?) -> Unit = {},
    onSaveChatNamingRules: (String) -> Unit = {},
    onToggleChatNamingAutoRename: (Boolean) -> Unit = {},
    onToggleDecisionModelEnabled: (Boolean) -> Unit = {},
    onSelectDecisionModel: (String?) -> Unit = {},
    onSelectLiveVoiceModel: (String) -> Unit = {},
    onSelectTranscriptionModel: (String) -> Unit = {},
    onSaveWebSearchConfig: ((provider: String?, apiKey: String, baseUrl: String?, exclusiveMode: Boolean) -> Unit)? = null,
    onSelectThinkingEffort: (String) -> Unit = {},
    onSelectChatContextSize: (String) -> Unit = {},
    onToggleAutoDeleteCompleted: (Boolean) -> Unit = {},
    onToggleShowMessageCost: (Boolean) -> Unit = {},
    onSaveDiagnosticsToFile: (() -> Unit)? = null,
    onClearBrowserSessionData: (() -> Unit)? = null,
    onToggleBrowserFullAutonomy: ((Boolean) -> Unit)? = null,
    onSaveBrowserSecret: ((key: String, value: String, domain: String) -> Unit)? = null,
    onDeleteBrowserSecret: ((key: String) -> Unit)? = null,
    onDownloadOfflinePack: (String) -> Unit = {},
    onToggleOfflinePack: (String, Boolean) -> Unit = { _, _ -> },
    onRemoveOfflinePack: (String) -> Unit = {},
    onOpenMachines: (() -> Unit)? = null,
    onOpenDaemonSetup: (() -> Unit)? = null,
    onToggleDeepDebugMode: (Boolean) -> Unit = {},
    onSaveDebugSinkConfig: (enabled: Boolean, url: String, bearerToken: String?) -> Unit = { _, _, _ -> },
    onUploadDebugLogsNow: () -> Unit = {},
    onClearDebugLogs: () -> Unit = {},
    onSavePushRelayUrl: (String) -> Unit = {},
    onToggleRedactLockScreen: (Boolean) -> Unit = {},
    onSelectReminderSoundStyle: (String) -> Unit = {},
    onSendTestDaemonPush: () -> Unit = {},
    onSelectTurnExecutionMode: (String) -> Unit = {},
    onSelectPrimaryExecutionDaemon: (String?) -> Unit = {},
    onSelectOfflineFallbackPolicy: (String) -> Unit = {},
    onSelectChatSyncPolicy: (String) -> Unit = {},
    onSelectBackgroundTurnNotifyPolicy: (String) -> Unit = {},
    onSelectBackgroundTurnNotifyThresholdSecs: (Int) -> Unit = {},
    onSyncDaemonChatsNow: () -> Unit = {},
    onRevokeDaemonExecutionKeys: () -> Unit = {},
    onToggleFullAutonomyMaster: (Boolean) -> Unit = {},
    onSelectGranularAutonomyPolicy: (policyKey: String, mode: String) -> Unit = { _, _ -> },
    section: SettingsSection = SettingsSection.ROOT,
    onSelectSection: (SettingsSection) -> Unit = {},
    modifier: Modifier = Modifier,
    onOpenOnboarding: (() -> Unit)? = null,
    openModelSetup: Boolean = false,
) {
    val strings = LocalKiraStrings.current
    val lang = LocalKiraLanguage.current
    val colors = Kira.colors
    var showModelSetup by remember(openModelSetup) { mutableStateOf(openModelSetup) }
    var showBackup by remember { mutableStateOf(false) }
    var confirmClearBrowserData by remember { mutableStateOf(false) }
    var confirmRevokeExecutionKeys by remember { mutableStateOf(false) }
    var activeModelSheet by remember { mutableStateOf<String?>(null) }
    val diagnosticsStatus = state.status?.takeIf { it is SettingsStatus.DiagnosticsReady || it is SettingsStatus.DiagnosticsFailed }
    val floatingStatus = state.status?.takeUnless { it == diagnosticsStatus }
    val diagnosticsResultPosition = remember { BringIntoViewRequester() }
    var revealDiagnosticsResult by remember { mutableStateOf(false) }

    val overlay = LocalKiraOverlayInsets.current
    val sectionListState = remember(section) { LazyListState() }
    Box(
        modifier = modifier.fillMaxSize().testTag("settings.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            state = sectionListState,
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxSize()
                .testTag("settings.list"),
            contentPadding = PaddingValues(
                start = KiraSpacing.l,
                end = KiraSpacing.l,
                top = overlay.calculateTopPadding() + KiraSpacing.m,
                bottom = overlay.calculateBottomPadding() + KiraSpacing.l + if (floatingStatus != null) 56.dp else 0.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (section) {
                SettingsSection.ROOT -> {
                    item(key = "group-ai", contentType = "settings-group") {
                        val contextLabel = settingsContextSizeLabel(state.chatContextSize)
                        val modelsSummary = buildString {
                            append(state.activeModel ?: stringResource(Res.string.settings_connect_a_model_provider))
                            append(" · ")
                            append(contextLabel)
                        }
                        val voiceWebSummary = state.liveVoiceModel
                            ?: stringResource(Res.string.settings_group_voice_web_subtitle)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsSectionLabel(stringResource(Res.string.settings_section_ai))
                            KiraCard {
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_group_models_title),
                                    subtitle = modelsSummary,
                                    icon = KiraIconKind.SPARKLES,
                                    badgeTint = colors.primary,
                                    onClick = { onSelectSection(SettingsSection.MODELS) },
                                    modifier = Modifier.testTag("settings.group.models"),
                                )
                                KiraDivider()
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_group_voice_web_title),
                                    subtitle = voiceWebSummary,
                                    icon = KiraIconKind.VOICE,
                                    badgeTint = colors.accent,
                                    onClick = { onSelectSection(SettingsSection.VOICE_WEB) },
                                    modifier = Modifier.testTag("settings.group.voice-web"),
                                )
                            }
                        }
                    }
                    item(key = "group-connectivity", contentType = "settings-group") {
                        val execSummary = when (state.turnExecutionMode.lowercase()) {
                            "on_device_only" -> stringResource(Res.string.settings_execution_mode_device)
                            "smart_offload" -> stringResource(Res.string.settings_execution_mode_smart)
                            else -> {
                                val primaryName = state.executionDaemons
                                    .firstOrNull { it.id == state.primaryExecutionDaemonId }?.label
                                    ?: state.executionDaemons.firstOrNull { it.online }?.label
                                if (primaryName != null) {
                                    "${stringResource(Res.string.settings_execution_mode_auto)} · $primaryName"
                                } else {
                                    stringResource(Res.string.settings_group_execution_sync_subtitle)
                                }
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsSectionLabel(stringResource(Res.string.settings_section_connections))
                            KiraCard {
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_group_execution_sync_title),
                                    subtitle = execSummary,
                                    icon = KiraIconKind.REFRESH,
                                    badgeTint = colors.primary,
                                    onClick = { onSelectSection(SettingsSection.EXECUTION_SYNC) },
                                    modifier = Modifier.testTag("settings.group.execution-sync"),
                                )
                                KiraDivider()
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_group_servers_title),
                                    subtitle = stringResource(Res.string.settings_group_servers_subtitle),
                                    icon = KiraIconKind.MCP,
                                    badgeTint = colors.success,
                                    onClick = { onSelectSection(SettingsSection.SERVERS) },
                                    modifier = Modifier.testTag("settings.group.servers"),
                                )
                                KiraDivider()
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_group_privacy_title),
                                    subtitle = stringResource(Res.string.settings_group_privacy_subtitle),
                                    icon = KiraIconKind.LOCK,
                                    badgeTint = colors.warning,
                                    onClick = { onSelectSection(SettingsSection.PRIVACY) },
                                    modifier = Modifier.testTag("settings.group.privacy"),
                                )
                            }
                        }
                    }
                    item(key = "group-app", contentType = "settings-group") {
                        val appearanceSummary = buildString {
                            append(stringResource(if (state.darkTheme) Res.string.dark_mode else Res.string.light_mode))
                            append(" · ")
                            append(stringResource(if (lang == KiraLanguage.EN) Res.string.language_english else Res.string.language_arabic))
                        }
                        val diagSummary = if (state.deepDebugMode) {
                            "${state.appVersion} · ${stringResource(Res.string.settings_debug_mode_title)}"
                        } else {
                            stringResource(Res.string.settings_group_diagnostics_subtitle)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsSectionLabel(stringResource(Res.string.settings_section_app))
                            KiraCard {
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_group_appearance_title),
                                    subtitle = appearanceSummary,
                                    icon = KiraIconKind.SETTINGS,
                                    badgeTint = colors.primary,
                                    onClick = { onSelectSection(SettingsSection.APPEARANCE) },
                                    modifier = Modifier.testTag("settings.group.appearance"),
                                )
                                KiraDivider()
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_group_diagnostics_title),
                                    subtitle = diagSummary,
                                    icon = KiraIconKind.SHIELD,
                                    badgeTint = colors.onSurfaceVariant,
                                    onClick = { onSelectSection(SettingsSection.DIAGNOSTICS) },
                                    modifier = Modifier.testTag("settings.group.diagnostics"),
                                )
                            }
                        }
                    }
                    item(key = "version-footer", contentType = "version-footer") {
                        Text(
                            text = stringResource(Res.string.settings_version_subtitle, state.appVersion),
                            style = Kira.typography.caption,
                            color = colors.onSurfaceVariant.copy(alpha = 0.72f),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                SettingsSection.MODELS -> modelsSettingsSection(
                    state = state,
                    onOpenModelSetup = { showModelSetup = true },
                    onOpenSheet = { activeModelSheet = it },
                    onToggleDecisionModelEnabled = onToggleDecisionModelEnabled,
                    onSelectThinkingEffort = onSelectThinkingEffort,
                    onSelectChatContextSize = onSelectChatContextSize,
                    onToggleShowMessageCost = onToggleShowMessageCost,
                    onSetMonthlyBudgetDollars = onSetMonthlyBudgetDollars,
                )

                SettingsSection.VOICE_WEB -> voiceWebSettingsSection(
                    state = state,
                    onOpenSheet = { activeModelSheet = it },
                    onToggleVoiceDirectSend = onToggleVoiceDirectSend,
                    hasWebSearchConfig = onSaveWebSearchConfig != null,
                    onToggleBrowserFullAutonomy = onToggleBrowserFullAutonomy,
                    hasBrowserSecrets = onSaveBrowserSecret != null,
                    onDownloadOfflinePack = onDownloadOfflinePack,
                    onToggleOfflinePack = onToggleOfflinePack,
                    onRemoveOfflinePack = onRemoveOfflinePack,
                )

                SettingsSection.EXECUTION_SYNC -> executionSyncSettingsSection(
                    state = state,
                    onSelectTurnExecutionMode = onSelectTurnExecutionMode,
                    onSelectPrimaryExecutionDaemon = onSelectPrimaryExecutionDaemon,
                    onSelectOfflineFallbackPolicy = onSelectOfflineFallbackPolicy,
                    onSelectChatSyncPolicy = onSelectChatSyncPolicy,
                    onSelectBackgroundTurnNotifyPolicy = onSelectBackgroundTurnNotifyPolicy,
                    onSelectBackgroundTurnNotifyThresholdSecs = onSelectBackgroundTurnNotifyThresholdSecs,
                    onSyncDaemonChatsNow = onSyncDaemonChatsNow,
                    onRequestRevokeExecutionKeys = { confirmRevokeExecutionKeys = true },
                    onToggleFullAutonomyMaster = onToggleFullAutonomyMaster,
                    onSelectGranularAutonomyPolicy = onSelectGranularAutonomyPolicy,
                )

                SettingsSection.SERVERS -> serversSettingsSection(
                    onOpenMcp = onOpenMcp,
                    onOpenDaemonSetup = onOpenDaemonSetup,
                    onOpenMachines = onOpenMachines,
                )

                SettingsSection.PRIVACY -> privacyBackupSettingsSection(
                    state = state,
                    onToggleAppLock = onToggleAppLock,
                    onToggleMemorySearch = onToggleMemorySearch,
                    onToggleAutoDeleteCompleted = onToggleAutoDeleteCompleted,
                    onOpenBackup = { showBackup = true },
                    onRequestClearBrowserData = if (onClearBrowserSessionData != null) {
                        { confirmClearBrowserData = true }
                    } else {
                        null
                    },
                )

                SettingsSection.APPEARANCE -> appearanceSettingsSection(
                    state = state,
                    lang = lang,
                    onSelectLanguage = onSelectLanguage,
                    onToggleDarkTheme = onToggleDarkTheme,
                    onToggleQuietHours = onToggleQuietHours,
                    onOpenPushSheet = { activeModelSheet = "push_notifications_sheet" },
                )

                SettingsSection.DIAGNOSTICS -> diagnosticsSettingsSection(
                    state = state,
                    diagnosticsStatus = diagnosticsStatus,
                    diagnosticsResultPosition = diagnosticsResultPosition,
                    revealDiagnosticsResult = revealDiagnosticsResult,
                    onRevealHandled = { revealDiagnosticsResult = false },
                    showGallery = showGallery,
                    onToggleDeepDebugMode = onToggleDeepDebugMode,
                    onClearDebugLogs = onClearDebugLogs,
                    onOpenDebugSinkSheet = { activeModelSheet = "debug_sink_sheet" },
                    onExportDiagnostics = {
                        onExportDiagnostics()
                        revealDiagnosticsResult = true
                    },
                    onSaveDiagnosticsToFile = onSaveDiagnosticsToFile,
                    onOpenOnboarding = onOpenOnboarding,
                    onOpenGallery = onOpenGallery,
                )
            }

            item(key = "bottom-spacer", contentType = "spacer") { Spacer(Modifier.height(8.dp)) }
        }
        floatingStatus?.let { status ->
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        horizontal = KiraSpacing.l,
                        vertical = overlay.calculateBottomPadding() + KiraSpacing.m,
                    )
                    .clip(RoundedCornerShape(19.dp))
                    .background(KiraLayers.card)
                    .padding(4.dp),
            ) {
                SettingsStatusPill(status, modifier = Modifier.testTag("settings.status"))
            }
        }
    }
    if (confirmRevokeExecutionKeys) {
        KiraDialog(
            title = stringResource(Res.string.settings_execution_revoke_confirm_title),
            text = stringResource(Res.string.settings_execution_revoke_confirm_body),
            confirmText = stringResource(Res.string.settings_execution_revoke_keys),
            dismissText = strings.cancel,
            destructive = true,
            onConfirm = {
                confirmRevokeExecutionKeys = false
                onRevokeDaemonExecutionKeys()
            },
            onDismiss = { confirmRevokeExecutionKeys = false },
            modifier = Modifier.testTag("settings.execution.revoke-keys.dialog"),
        )
    }
    if (confirmClearBrowserData && onClearBrowserSessionData != null) {
        KiraDialog(
            title = stringResource(Res.string.settings_clear_browser_data_confirm_title),
            text = stringResource(Res.string.settings_clear_browser_data_confirm_body),
            confirmText = stringResource(Res.string.settings_clear_browser_data_action),
            dismissText = strings.cancel,
            destructive = true,
            onConfirm = {
                confirmClearBrowserData = false
                onClearBrowserSessionData()
            },
            onDismiss = { confirmClearBrowserData = false },
            modifier = Modifier.testTag("settings.browser.clear-data.dialog"),
        )
    }
    if (showModelSetup) {
        ModelSetupSheet(onSave = onSaveModel, onDismiss = { showModelSetup = false })
    }
    if (showBackup) {
        BackupSheet(
            status = state.status,
            backupAvailable = state.backupAvailable,
            busy = state.backupBusy,
            onExport = onExportBackup,
            onRestore = onRestoreBackup,
            onSaveToFile = onSaveBackupToFile,
            onRestoreFromFile = onRestoreBackupFromFile,
            onDismiss = { showBackup = false },
        )
    }
    when (activeModelSheet) {
        "default_chat" -> SettingsModelPickerSheet(
            title = stringResource(Res.string.settings_default_chat_model),
            subtitle = stringResource(Res.string.settings_default_chat_model_subtitle),
            options = state.defaultChatModelOptions,
            selectedKey = state.defaultChatModelKey,
            nullOptionLabel = stringResource(Res.string.settings_default_chat_model_auto),
            nullOptionDetail = stringResource(Res.string.settings_default_chat_model_subtitle),
            onSelect = { key ->
                onSelectDefaultChatModel(key)
                activeModelSheet = null
            },
            onDismiss = { activeModelSheet = null },
        )
        "fast_model" -> SettingsModelPickerSheet(
            title = stringResource(Res.string.settings_fast_model),
            subtitle = stringResource(Res.string.settings_fast_model_subtitle),
            options = state.fastModelOptions,
            selectedKey = state.fastModelKey,
            nullOptionLabel = stringResource(Res.string.settings_fast_model_auto),
            nullOptionDetail = stringResource(Res.string.settings_fast_model_subtitle),
            onSelect = { key ->
                onSelectFastModel(key)
                activeModelSheet = null
            },
            onDismiss = { activeModelSheet = null },
        )
        "image_gen_model" -> SettingsModelPickerSheet(
            title = stringResource(Res.string.settings_image_gen_model),
            subtitle = stringResource(Res.string.settings_image_gen_model_subtitle),
            options = state.imageGenModelOptions,
            selectedKey = state.imageGenModelKey,
            nullOptionLabel = stringResource(Res.string.settings_image_gen_model_auto),
            nullOptionDetail = stringResource(Res.string.settings_image_gen_model_auto_detail),
            onSelect = { key ->
                onSelectImageGenModel(key)
                activeModelSheet = null
            },
            onDismiss = { activeModelSheet = null },
        )
        "chat_naming_sheet" -> SettingsChatNamingSheet(
            modelLabel = state.chatNamingModel ?: stringResource(Res.string.settings_chat_naming_model_auto),
            autoRename = state.chatNamingAutoRename,
            rules = state.chatNamingRules,
            onPickModel = { activeModelSheet = "chat_naming_model" },
            onToggleAutoRename = onToggleChatNamingAutoRename,
            onSaveRules = onSaveChatNamingRules,
            onDismiss = { activeModelSheet = null },
        )
        "push_notifications_sheet" -> SettingsPushNotificationsSheet(
            relayUrl = state.pushRelayUrl,
            customRelayUrl = state.pushRelayCustomUrl,
            nativeStatus = state.pushNativeStatus,
            redactLockScreen = state.redactLockScreen,
            reminderSoundStyle = state.reminderSoundStyle,
            testStatus = state.pushTestStatus,
            hasPairedDaemons = state.hasPairedDaemons,
            onToggleRedactLockScreen = onToggleRedactLockScreen,
            onSelectReminderSoundStyle = onSelectReminderSoundStyle,
            onSaveRelayUrl = onSavePushRelayUrl,
            onSendTestPush = onSendTestDaemonPush,
            onDismiss = { activeModelSheet = null },
        )
        "debug_sink_sheet" -> SettingsDebugSinkSheet(
            enabled = state.debugSinkEnabled,
            url = state.debugSinkUrl,
            tokenConfigured = state.debugSinkTokenConfigured,
            sentLines = state.debugSinkSentLines,
            droppedLines = state.debugSinkDroppedLines,
            lastError = state.debugSinkLastError,
            uploading = state.debugSinkUploading,
            onSaveConfig = onSaveDebugSinkConfig,
            onUploadNow = onUploadDebugLogsNow,
            onDismiss = { activeModelSheet = null },
        )
        "chat_naming_model" -> SettingsModelPickerSheet(
            title = stringResource(Res.string.settings_chat_naming_model),
            subtitle = stringResource(Res.string.settings_chat_naming_model_subtitle),
            options = state.chatNamingModelOptions,
            selectedKey = state.chatNamingModelKey,
            nullOptionLabel = stringResource(Res.string.settings_chat_naming_model_auto),
            nullOptionDetail = stringResource(Res.string.settings_chat_naming_model_subtitle),
            onSelect = { key ->
                onSelectChatNamingModel(key)
                activeModelSheet = null
            },
            onDismiss = { activeModelSheet = null },
        )
        "decision_model" -> SettingsModelPickerSheet(
            title = stringResource(Res.string.settings_decision_model),
            subtitle = stringResource(Res.string.settings_decision_model_subtitle),
            options = state.decisionModelOptions,
            selectedKey = if (state.decisionModelEnabled) state.decisionModelKey else null,
            nullOptionLabel = stringResource(Res.string.settings_decision_model_off),
            nullOptionDetail = stringResource(Res.string.settings_decision_model_subtitle),
            onSelect = { key ->
                onSelectDecisionModel(key)
                activeModelSheet = null
            },
            onDismiss = { activeModelSheet = null },
        )
        "browser_secrets" -> if (onSaveBrowserSecret != null) {
            BrowserSecretsVaultSheet(
                secrets = state.browserSecrets,
                onSave = onSaveBrowserSecret,
                onDelete = { onDeleteBrowserSecret?.invoke(it) },
                onDismiss = { activeModelSheet = null },
            )
        }
        "web_search" -> if (onSaveWebSearchConfig != null) {
            SettingsWebSearchSheet(
                currentProvider = state.webSearchProvider,
                keyConfigured = state.webSearchKeyConfigured,
                currentBaseUrl = state.webSearchBaseUrl,
                currentExclusiveMode = state.webSearchExclusiveMode,
                onSave = { provider, apiKey, baseUrl, exclusive ->
                    onSaveWebSearchConfig(provider, apiKey, baseUrl, exclusive)
                    activeModelSheet = null
                },
                onDismiss = { activeModelSheet = null },
            )
        }
        "live_voice" -> SettingsModelPickerSheet(
            title = stringResource(Res.string.settings_live_voice_model),
            subtitle = stringResource(Res.string.settings_live_voice_model_subtitle),
            options = state.liveVoiceModelOptions,
            selectedKey = state.liveVoiceModelKey,
            nullOptionLabel = null,
            nullOptionDetail = null,
            onSelect = { key ->
                if (key != null) onSelectLiveVoiceModel(key)
                activeModelSheet = null
            },
            onDismiss = { activeModelSheet = null },
        )
        "transcription" -> SettingsModelPickerSheet(
            title = stringResource(Res.string.settings_transcription_model),
            subtitle = stringResource(Res.string.settings_transcription_model_subtitle),
            options = state.transcriptionModelOptions,
            selectedKey = state.transcriptionModelKey,
            nullOptionLabel = null,
            nullOptionDetail = null,
            onSelect = { key ->
                if (key != null) onSelectTranscriptionModel(key)
                activeModelSheet = null
            },
            onDismiss = { activeModelSheet = null },
        )
    }
}

@Composable
internal fun SettingsIconBadge(
    icon: KiraIconKind,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    Box(
        modifier = modifier
            .size(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(tint.copy(alpha = if (colors.isDark) 0.20f else 0.10f)),
        contentAlignment = Alignment.Center,
    ) {
        KiraVectorIcon(kind = icon, tint = tint, size = 18.dp)
    }
}

@Composable
internal fun SettingsSectionLabel(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
        color = Kira.colors.onSurfaceVariant,
        modifier = modifier
            .padding(horizontal = 6.dp)
            .semantics { heading() },
    )
}

@Composable
internal fun SettingsGroupRow(
    title: String,
    subtitle: String?,
    icon: KiraIconKind,
    badgeTint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showChevron: Boolean = true,
) {
    val colors = Kira.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .kiraClickable(shape = RoundedCornerShape(10.dp), role = Role.Button, onClick = onClick)
            .heightIn(min = 54.dp)
            .padding(horizontal = 2.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsIconBadge(icon = icon, tint = badgeTint)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                    color = colors.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (showChevron) {
            KiraVectorIcon(kind = KiraIconKind.CHEVRON_RIGHT, tint = colors.onSurfaceVariant.copy(alpha = 0.65f), size = 15.dp)
        }
    }
}

@Composable
internal fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f).padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                color = Kira.colors.onSurface,
            )
            Text(
                text = subtitle,
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
            )
        }
        KiraSwitch(checked, onCheckedChange, modifier = Modifier.testTag(testTag), enabled = enabled, label = title)
    }
}

@Composable
internal fun settingsContextSizeLabel(key: String): String = when (key.lowercase()) {
    "compact" -> stringResource(Res.string.settings_context_compact)
    "extended" -> stringResource(Res.string.settings_context_extended)
    "full" -> stringResource(Res.string.settings_context_full)
    else -> stringResource(Res.string.settings_context_balanced)
}

@Composable
fun settingsSectionTitle(section: SettingsSection): String = when (section) {
    SettingsSection.ROOT -> LocalKiraStrings.current.settingsTitle
    SettingsSection.MODELS -> stringResource(Res.string.settings_group_models_title)
    SettingsSection.VOICE_WEB -> stringResource(Res.string.settings_group_voice_web_title)
    SettingsSection.EXECUTION_SYNC -> stringResource(Res.string.settings_group_execution_sync_title)
    SettingsSection.SERVERS -> stringResource(Res.string.settings_group_servers_title)
    SettingsSection.PRIVACY -> stringResource(Res.string.settings_group_privacy_title)
    SettingsSection.APPEARANCE -> stringResource(Res.string.settings_group_appearance_title)
    SettingsSection.DIAGNOSTICS -> stringResource(Res.string.settings_group_diagnostics_title)
}
