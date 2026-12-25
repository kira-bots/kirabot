@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDialog
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraListRow
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.LocalKiraOverlayInsets
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.browser_secrets_add
import dev.kira.ui.designsystem.resources.browser_secrets_domain_label
import dev.kira.ui.designsystem.resources.browser_secrets_empty
import dev.kira.ui.designsystem.resources.browser_secrets_key_label
import dev.kira.ui.designsystem.resources.browser_secrets_saved_count
import dev.kira.ui.designsystem.resources.browser_secrets_subtitle
import dev.kira.ui.designsystem.resources.browser_secrets_title
import dev.kira.ui.designsystem.resources.browser_secrets_value_label
import androidx.compose.ui.graphics.Color
import dev.kira.ui.designsystem.resources.settings_chat_naming_sheet_title
import dev.kira.ui.designsystem.resources.settings_chat_naming_summary_auto
import dev.kira.ui.designsystem.resources.settings_chat_naming_summary_manual
import dev.kira.ui.designsystem.resources.settings_debug_sink_summary_off
import dev.kira.ui.designsystem.resources.settings_debug_sink_summary_on
import dev.kira.ui.designsystem.resources.settings_push_needs_apns
import dev.kira.ui.designsystem.resources.settings_push_needs_relay
import dev.kira.ui.designsystem.resources.settings_push_ready_summary
import dev.kira.ui.designsystem.resources.settings_section_ai
import dev.kira.ui.designsystem.resources.settings_section_app
import dev.kira.ui.designsystem.resources.settings_section_behavior
import dev.kira.ui.designsystem.resources.settings_section_connections
import dev.kira.ui.designsystem.resources.settings_section_debugging
import dev.kira.ui.designsystem.resources.settings_section_display
import dev.kira.ui.designsystem.resources.settings_section_notifications
import dev.kira.ui.designsystem.resources.settings_section_provider
import dev.kira.ui.designsystem.resources.settings_section_roles
import dev.kira.ui.designsystem.resources.settings_section_support
import dev.kira.ui.designsystem.resources.setup_guide
import dev.kira.ui.designsystem.resources.app_lock
import dev.kira.ui.designsystem.resources.app_lock_needs_screen_lock
import dev.kira.ui.designsystem.resources.app_lock_warning
import dev.kira.ui.designsystem.resources.create_a_redacted_troubleshooting_report_wit
import dev.kira.ui.designsystem.resources.dark_appearance
import dev.kira.ui.designsystem.resources.dark_mode
import dev.kira.ui.designsystem.resources.export_an_encrypted_snapshot_of_your
import dev.kira.ui.designsystem.resources.hold_non_urgent_reminder_notifications_overn
import dev.kira.ui.designsystem.resources.inspect_design_primitives_dark_mode_and
import dev.kira.ui.designsystem.resources.language
import dev.kira.ui.designsystem.resources.language_arabic
import dev.kira.ui.designsystem.resources.language_english
import dev.kira.ui.designsystem.resources.light_mode
import dev.kira.ui.designsystem.resources.low_glare_charcoal_theme_for_comfortable
import dev.kira.ui.designsystem.resources.manage_connected_tool_servers_and_approval
import dev.kira.ui.designsystem.resources.memory_search_by_meaning
import dev.kira.ui.designsystem.resources.memory_search_by_meaning_detail
import dev.kira.ui.designsystem.resources.model_setup
import dev.kira.ui.designsystem.resources.no_outbound_network_requests_recorded_yet
import dev.kira.ui.designsystem.resources.outbound_connections_made_by_kira_hosts
import dev.kira.ui.designsystem.resources.preferences
import dev.kira.ui.designsystem.resources.quiet_hours
import dev.kira.ui.designsystem.resources.require_biometric_or_device_unlock_when
import dev.kira.ui.designsystem.resources.close
import dev.kira.ui.designsystem.resources.code_copy
import dev.kira.ui.designsystem.resources.daemon_setup_subtitle
import dev.kira.ui.designsystem.resources.daemon_setup_title
import dev.kira.ui.designsystem.resources.diagnostics_copied
import dev.kira.ui.designsystem.resources.diagnostics_save_file
import dev.kira.ui.designsystem.resources.settings_auto_delete_completed_subtitle
import dev.kira.ui.designsystem.resources.settings_auto_delete_completed_title
import dev.kira.ui.designsystem.resources.settings_browser_full_autonomy_subtitle
import dev.kira.ui.designsystem.resources.settings_browser_full_autonomy_title
import dev.kira.ui.designsystem.resources.settings_chat_naming_auto_subtitle
import dev.kira.ui.designsystem.resources.settings_chat_naming_auto_title
import dev.kira.ui.designsystem.resources.settings_chat_naming_model
import dev.kira.ui.designsystem.resources.settings_chat_naming_model_auto
import dev.kira.ui.designsystem.resources.settings_chat_naming_model_subtitle
import dev.kira.ui.designsystem.resources.settings_chat_naming_rules_placeholder
import dev.kira.ui.designsystem.resources.settings_chat_naming_rules_save
import dev.kira.ui.designsystem.resources.settings_chat_naming_rules_saved
import dev.kira.ui.designsystem.resources.settings_chat_naming_rules_subtitle
import dev.kira.ui.designsystem.resources.settings_chat_naming_rules_title
import dev.kira.ui.designsystem.resources.settings_clear_browser_data_action
import dev.kira.ui.designsystem.resources.settings_clear_browser_data_confirm_body
import dev.kira.ui.designsystem.resources.settings_clear_browser_data_confirm_title
import dev.kira.ui.designsystem.resources.settings_clear_browser_data_subtitle
import dev.kira.ui.designsystem.resources.settings_clear_browser_data_title
import dev.kira.ui.designsystem.resources.settings_connect_a_model_provider
import dev.kira.ui.designsystem.resources.settings_decision_model
import dev.kira.ui.designsystem.resources.settings_decision_model_enabled_subtitle
import dev.kira.ui.designsystem.resources.settings_decision_model_enabled_title
import dev.kira.ui.designsystem.resources.settings_decision_model_off
import dev.kira.ui.designsystem.resources.settings_decision_model_subtitle
import dev.kira.ui.designsystem.resources.settings_default_chat_model
import dev.kira.ui.designsystem.resources.settings_default_chat_model_auto
import dev.kira.ui.designsystem.resources.settings_default_chat_model_subtitle
import dev.kira.ui.designsystem.resources.settings_fast_model
import dev.kira.ui.designsystem.resources.settings_fast_model_auto
import dev.kira.ui.designsystem.resources.settings_fast_model_subtitle
import dev.kira.ui.designsystem.resources.settings_image_gen_model
import dev.kira.ui.designsystem.resources.settings_image_gen_model_auto
import dev.kira.ui.designsystem.resources.settings_image_gen_model_auto_detail
import dev.kira.ui.designsystem.resources.settings_image_gen_model_subtitle
import dev.kira.ui.designsystem.resources.settings_live_voice_model
import dev.kira.ui.designsystem.resources.settings_live_voice_model_subtitle
import dev.kira.ui.designsystem.resources.settings_models_voice_section
import dev.kira.ui.designsystem.resources.settings_no_models_available
import dev.kira.ui.designsystem.resources.settings_notif_sound_ringtone
import dev.kira.ui.designsystem.resources.settings_notif_sound_standard
import dev.kira.ui.designsystem.resources.settings_notif_sound_subtitle
import dev.kira.ui.designsystem.resources.settings_notif_sound_title
import dev.kira.ui.designsystem.resources.settings_push_advanced_toggle
import dev.kira.ui.designsystem.resources.settings_push_builtin_active
import dev.kira.ui.designsystem.resources.settings_push_redact_subtitle
import dev.kira.ui.designsystem.resources.settings_push_redact_title
import dev.kira.ui.designsystem.resources.settings_push_relay_placeholder
import dev.kira.ui.designsystem.resources.settings_push_relay_url
import dev.kira.ui.designsystem.resources.settings_push_save
import dev.kira.ui.designsystem.resources.settings_push_status_active
import dev.kira.ui.designsystem.resources.settings_push_status_fallback
import dev.kira.ui.designsystem.resources.settings_push_subtitle
import dev.kira.ui.designsystem.resources.settings_push_test
import dev.kira.ui.designsystem.resources.settings_push_title
import dev.kira.ui.designsystem.resources.settings_push_use_default
import dev.kira.ui.designsystem.resources.settings_show_message_cost_subtitle
import dev.kira.ui.designsystem.resources.settings_show_message_cost_title
import dev.kira.ui.designsystem.resources.settings_thinking_effort
import dev.kira.ui.designsystem.resources.settings_thinking_effort_subtitle
import dev.kira.ui.designsystem.resources.settings_thinking_not_supported
import dev.kira.ui.designsystem.resources.settings_transcription_model
import dev.kira.ui.designsystem.resources.settings_transcription_model_subtitle
import dev.kira.ui.designsystem.resources.settings_usage_budget_label
import dev.kira.ui.designsystem.resources.settings_usage_budget_off
import dev.kira.ui.designsystem.resources.settings_usage_cached
import dev.kira.ui.designsystem.resources.settings_usage_call_tokens_one
import dev.kira.ui.designsystem.resources.settings_usage_calls_tokens
import dev.kira.ui.designsystem.resources.settings_usage_subtitle
import dev.kira.ui.designsystem.resources.settings_usage_title
import dev.kira.ui.designsystem.resources.settings_usage_window_30d
import dev.kira.ui.designsystem.resources.settings_usage_window_7d
import dev.kira.ui.designsystem.resources.settings_context_balanced
import dev.kira.ui.designsystem.resources.settings_context_compact
import dev.kira.ui.designsystem.resources.settings_context_extended
import dev.kira.ui.designsystem.resources.settings_context_full
import dev.kira.ui.designsystem.resources.settings_context_size_subtitle
import dev.kira.ui.designsystem.resources.settings_context_size_title
import dev.kira.ui.designsystem.resources.settings_debug_clear_logs
import dev.kira.ui.designsystem.resources.settings_debug_export_full
import dev.kira.ui.designsystem.resources.settings_debug_mode_subtitle
import dev.kira.ui.designsystem.resources.settings_debug_mode_title
import dev.kira.ui.designsystem.resources.settings_debug_sink_dropped_fmt
import dev.kira.ui.designsystem.resources.settings_debug_sink_save
import dev.kira.ui.designsystem.resources.settings_debug_sink_sent_fmt
import dev.kira.ui.designsystem.resources.settings_debug_sink_subtitle
import dev.kira.ui.designsystem.resources.settings_debug_sink_title
import dev.kira.ui.designsystem.resources.settings_debug_sink_token_label
import dev.kira.ui.designsystem.resources.settings_debug_sink_upload_now
import dev.kira.ui.designsystem.resources.settings_debug_sink_url_label
import dev.kira.ui.designsystem.resources.settings_debug_sink_url_placeholder
import dev.kira.ui.designsystem.resources.settings_group_appearance_subtitle
import dev.kira.ui.designsystem.resources.settings_group_appearance_title
import dev.kira.ui.designsystem.resources.settings_group_diagnostics_subtitle
import dev.kira.ui.designsystem.resources.settings_group_diagnostics_title
import dev.kira.ui.designsystem.resources.settings_group_execution_sync_subtitle
import dev.kira.ui.designsystem.resources.settings_group_execution_sync_title
import dev.kira.ui.designsystem.resources.settings_execution_fallback_phone
import dev.kira.ui.designsystem.resources.settings_execution_fallback_subtitle
import dev.kira.ui.designsystem.resources.settings_execution_fallback_title
import dev.kira.ui.designsystem.resources.settings_execution_fallback_wait
import dev.kira.ui.designsystem.resources.settings_execution_mode_auto
import dev.kira.ui.designsystem.resources.settings_execution_mode_auto_desc
import dev.kira.ui.designsystem.resources.settings_execution_mode_device
import dev.kira.ui.designsystem.resources.settings_execution_mode_device_desc
import dev.kira.ui.designsystem.resources.settings_execution_mode_smart
import dev.kira.ui.designsystem.resources.settings_execution_mode_smart_desc
import dev.kira.ui.designsystem.resources.settings_execution_mode_subtitle
import dev.kira.ui.designsystem.resources.settings_execution_mode_title
import dev.kira.ui.designsystem.resources.settings_execution_no_daemons
import dev.kira.ui.designsystem.resources.settings_execution_notify_approvals
import dev.kira.ui.designsystem.resources.settings_execution_notify_every
import dev.kira.ui.designsystem.resources.settings_execution_notify_longer_fmt
import dev.kira.ui.designsystem.resources.settings_execution_notify_subtitle
import dev.kira.ui.designsystem.resources.settings_execution_notify_title
import dev.kira.ui.designsystem.resources.settings_execution_primary_auto
import dev.kira.ui.designsystem.resources.settings_execution_primary_daemon_subtitle
import dev.kira.ui.designsystem.resources.settings_execution_primary_daemon_title
import dev.kira.ui.designsystem.resources.settings_execution_revoke_confirm_body
import dev.kira.ui.designsystem.resources.settings_execution_revoke_confirm_title
import dev.kira.ui.designsystem.resources.settings_execution_revoke_keys
import dev.kira.ui.designsystem.resources.settings_execution_revoke_subtitle
import dev.kira.ui.designsystem.resources.settings_execution_security_section
import dev.kira.ui.designsystem.resources.settings_execution_sync_ephemeral
import dev.kira.ui.designsystem.resources.settings_execution_sync_keep
import dev.kira.ui.designsystem.resources.settings_execution_sync_now
import dev.kira.ui.designsystem.resources.settings_execution_sync_policy_subtitle
import dev.kira.ui.designsystem.resources.settings_execution_sync_policy_title
import dev.kira.ui.designsystem.resources.settings_execution_threshold_label_fmt
import dev.kira.ui.designsystem.resources.settings_group_models_subtitle
import dev.kira.ui.designsystem.resources.settings_group_models_title
import dev.kira.ui.designsystem.resources.settings_group_privacy_subtitle
import dev.kira.ui.designsystem.resources.settings_group_privacy_title
import dev.kira.ui.designsystem.resources.settings_group_servers_subtitle
import dev.kira.ui.designsystem.resources.settings_group_servers_title
import dev.kira.ui.designsystem.resources.settings_group_voice_web_subtitle
import dev.kira.ui.designsystem.resources.settings_group_voice_web_title
import dev.kira.ui.designsystem.resources.settings_version_subtitle
import dev.kira.ui.designsystem.resources.settings_web_search_clear
import dev.kira.ui.designsystem.resources.settings_web_search_default
import dev.kira.ui.designsystem.resources.settings_web_search_exclusive_subtitle
import dev.kira.ui.designsystem.resources.settings_web_search_exclusive_title
import dev.kira.ui.designsystem.resources.settings_web_search_key_placeholder
import dev.kira.ui.designsystem.resources.settings_web_search_provider_none
import dev.kira.ui.designsystem.resources.settings_web_search_provider_plus_open_web
import dev.kira.ui.designsystem.resources.settings_web_search_save
import dev.kira.ui.designsystem.resources.settings_web_search_searxng
import dev.kira.ui.designsystem.resources.settings_web_search_searxng_hint
import dev.kira.ui.designsystem.resources.settings_web_search_subtitle
import dev.kira.ui.designsystem.resources.settings_web_search_title
import dev.kira.ui.designsystem.resources.settings_web_search_url_placeholder
import dev.kira.ui.designsystem.resources.thinking_high
import dev.kira.ui.designsystem.resources.thinking_low
import dev.kira.ui.designsystem.resources.thinking_max
import dev.kira.ui.designsystem.resources.thinking_medium
import dev.kira.ui.designsystem.resources.thinking_minimal
import dev.kira.ui.designsystem.resources.thinking_none
import dev.kira.ui.designsystem.resources.thinking_xhigh
import dev.kira.ui.designsystem.resources.tools_data
import dev.kira.ui.designsystem.resources.voice_direct_send_subtitle
import dev.kira.ui.designsystem.resources.voice_direct_send_title
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing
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
sealed interface SettingsStatus {
    data class DiagnosticsReady(val characters: Int) : SettingsStatus

    data object DiagnosticsFailed : SettingsStatus

    data class BackupExported(val chats: Int, val memories: Int, val notes: Int, val kilobytes: Int) : SettingsStatus

    data class BackupRestored(val chats: Int, val memories: Int, val notes: Int, val quarantined: Int) : SettingsStatus

    data class BackupFailed(val reason: BackupFailure) : SettingsStatus

    /** The encrypted archive was written to the file the user chose. */
    data object BackupSavedToFile : SettingsStatus

    /** The save dialog reported a write failure; the device's own backup is unchanged. */
    data object BackupFileSaveFailed : SettingsStatus

    /** App lock was switched; [on] is the new state. */
    data class AppLockChanged(val on: Boolean) : SettingsStatus

    /** App lock was left as it was. */
    data class AppLockUnchanged(val reason: AppLockFailure) : SettingsStatus

    /** Persisted live browser cookies & storage were wiped cleanly. */
    data object BrowserDataCleared : SettingsStatus

    /** Clearing persisted live browser data failed. */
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
    val sectionListState = remember(section) { androidx.compose.foundation.lazy.LazyListState() }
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
                    item(key = "group-ai") {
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
                            KiraCard(containerColor = colors.surfaceVariant) {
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
                    item(key = "group-connectivity") {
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
                            KiraCard(containerColor = colors.surfaceVariant) {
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
                    item(key = "group-app") {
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
                            KiraCard(containerColor = colors.surfaceVariant) {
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
                    item(key = "version-footer") {
                        Text(
                            text = stringResource(Res.string.settings_version_subtitle, state.appVersion),
                            style = Kira.typography.caption,
                            color = colors.onSurfaceVariant.copy(alpha = 0.72f),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                SettingsSection.MODELS -> {
                    item(key = "models-entry") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsSectionLabel(stringResource(Res.string.settings_section_provider))
                            KiraCard(containerColor = colors.surfaceVariant) {
                                SettingsGroupRow(
                                    title = stringResource(Res.string.model_setup),
                                    subtitle = state.activeModel ?: stringResource(Res.string.settings_connect_a_model_provider),
                                    icon = if (state.activeModel == null) KiraIconKind.PLUS else KiraIconKind.EDIT,
                                    badgeTint = colors.primary,
                                    onClick = { showModelSetup = true },
                                    modifier = Modifier.testTag("settings.models"),
                                )
                            }
                        }
                    }
                    item(key = "models-roles") {
                        val namingModeLabel = stringResource(
                            if (state.chatNamingAutoRename) Res.string.settings_chat_naming_summary_auto else Res.string.settings_chat_naming_summary_manual,
                        )
                        val namingSummary = buildString {
                            append(state.chatNamingModel ?: stringResource(Res.string.settings_chat_naming_model_auto))
                            append(" · ")
                            append(namingModeLabel)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsSectionLabel(stringResource(Res.string.settings_section_roles))
                            KiraCard(containerColor = colors.surfaceVariant) {
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_default_chat_model),
                                    subtitle = state.defaultChatModel ?: stringResource(Res.string.settings_default_chat_model_auto),
                                    icon = KiraIconKind.SPARKLES,
                                    badgeTint = colors.primary,
                                    onClick = { activeModelSheet = "default_chat" },
                                    modifier = Modifier.testTag("settings.default-chat-model"),
                                )
                                KiraDivider()
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_fast_model),
                                    subtitle = state.fastModel ?: stringResource(Res.string.settings_fast_model_auto),
                                    icon = KiraIconKind.CLOCK,
                                    badgeTint = colors.accent,
                                    onClick = { activeModelSheet = "fast_model" },
                                    modifier = Modifier.testTag("settings.fast-model"),
                                )
                                KiraDivider()
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_image_gen_model),
                                    subtitle = state.imageGenModel ?: stringResource(Res.string.settings_image_gen_model_auto),
                                    icon = KiraIconKind.PHOTO,
                                    badgeTint = colors.success,
                                    onClick = { activeModelSheet = "image_gen_model" },
                                    modifier = Modifier.testTag("settings.image-gen-model"),
                                )
                                KiraDivider()
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_chat_naming_sheet_title),
                                    subtitle = namingSummary,
                                    icon = KiraIconKind.EDIT,
                                    badgeTint = colors.warning,
                                    onClick = { activeModelSheet = "chat_naming_sheet" },
                                    modifier = Modifier.testTag("settings.chat-naming.open"),
                                )
                                KiraDivider()
                                SettingsToggleRow(
                                    title = stringResource(Res.string.settings_decision_model_enabled_title),
                                    subtitle = stringResource(Res.string.settings_decision_model_enabled_subtitle),
                                    checked = state.decisionModelEnabled,
                                    onCheckedChange = onToggleDecisionModelEnabled,
                                    testTag = "settings.decision-model.enabled",
                                )
                                KiraDivider()
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_decision_model),
                                    subtitle = if (state.decisionModelEnabled) {
                                        state.decisionModel ?: stringResource(Res.string.settings_decision_model_off)
                                    } else {
                                        stringResource(Res.string.settings_decision_model_off)
                                    },
                                    icon = KiraIconKind.SPARKLES,
                                    badgeTint = colors.primary,
                                    onClick = { activeModelSheet = "decision_model" },
                                    modifier = Modifier.testTag("settings.decision-model"),
                                )
                            }
                        }
                    }
                    item(key = "models-config") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsSectionLabel(stringResource(Res.string.settings_section_behavior))
                            KiraCard(containerColor = colors.surfaceVariant) {
                                val effortValues = state.supportedThinkingEfforts
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = stringResource(Res.string.settings_thinking_effort),
                                        style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                                        color = colors.onSurface,
                                    )
                                    Text(
                                        text = if (effortValues.isEmpty()) {
                                            stringResource(Res.string.settings_thinking_not_supported)
                                        } else {
                                            stringResource(Res.string.settings_thinking_effort_subtitle)
                                        },
                                        style = Kira.typography.caption,
                                        color = colors.onSurfaceVariant,
                                        modifier = if (effortValues.isEmpty()) Modifier.testTag("settings.thinking.unsupported") else Modifier,
                                    )
                                    when {
                                        effortValues.size == 1 -> {
                                            KiraStatusPill(
                                                text = settingsThinkingEffortLabel(effortValues.first()),
                                                tone = KiraPillTone.ACCENT,
                                                modifier = Modifier.testTag("settings.thinking.${effortValues.first()}"),
                                            )
                                        }
                                        effortValues.size in 2..4 -> {
                                            val effortLabels = effortValues.map { settingsThinkingEffortLabel(it) }
                                            val selectedEffortIdx = effortValues.indexOf(state.thinkingEffort.lowercase()).coerceAtLeast(0)
                                            KiraSegmentedControl(
                                                options = effortLabels,
                                                selectedIndex = selectedEffortIdx,
                                                onSelect = { idx -> onSelectThinkingEffort(effortValues[idx]) },
                                                modifier = Modifier.fillMaxWidth(),
                                                optionTagPrefix = "settings.thinking",
                                            )
                                        }
                                        effortValues.size >= 5 -> {
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                effortValues.forEach { effort ->
                                                    KiraChip(
                                                        label = settingsThinkingEffortLabel(effort),
                                                        selected = state.thinkingEffort.equals(effort, ignoreCase = true),
                                                        onClick = { onSelectThinkingEffort(effort) },
                                                        modifier = Modifier.testTag("settings.thinking.$effort"),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                KiraDivider()
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = stringResource(Res.string.settings_context_size_title),
                                        style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                                        color = colors.onSurface,
                                    )
                                    Text(
                                        text = stringResource(Res.string.settings_context_size_subtitle),
                                        style = Kira.typography.caption,
                                        color = colors.onSurfaceVariant,
                                    )
                                    val presetKeys = listOf("compact", "balanced", "extended", "full")
                                    val presetLabels = listOf(
                                        stringResource(Res.string.settings_context_compact),
                                        stringResource(Res.string.settings_context_balanced),
                                        stringResource(Res.string.settings_context_extended),
                                        stringResource(Res.string.settings_context_full),
                                    )
                                    val selectedPresetIdx = presetKeys.indexOf(state.chatContextSize.lowercase()).let { if (it >= 0) it else 1 }
                                    KiraSegmentedControl(
                                        options = presetLabels,
                                        selectedIndex = selectedPresetIdx,
                                        onSelect = { idx -> onSelectChatContextSize(presetKeys[idx]) },
                                        modifier = Modifier.fillMaxWidth(),
                                        optionTagPrefix = "settings.context-size",
                                    )
                                }
                                KiraDivider()
                                SettingsToggleRow(
                                    title = stringResource(Res.string.settings_show_message_cost_title),
                                    subtitle = stringResource(Res.string.settings_show_message_cost_subtitle),
                                    checked = state.showMessageCost,
                                    onCheckedChange = onToggleShowMessageCost,
                                    testTag = "settings.show-message-cost",
                                )
                            }
                        }
                    }
                    item(key = "usage") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(Res.string.settings_usage_title),
                                style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                            KiraCard(
                                containerColor = colors.surfaceVariant,
                                modifier = Modifier.testTag("settings.usage.card"),
                            ) {
                                Text(
                                    text = stringResource(Res.string.settings_usage_subtitle),
                                    style = Kira.typography.caption,
                                    color = colors.onSurfaceVariant,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    UsageWindowMetric(
                                        label = stringResource(Res.string.settings_usage_window_7d),
                                        costMicros = state.usage.costMicros7d,
                                        calls = state.usage.calls7d,
                                        tokens = state.usage.tokens7d,
                                        cachedTokens = state.usage.cachedTokens7d,
                                        modifier = Modifier.weight(1f),
                                    )
                                    UsageWindowMetric(
                                        label = stringResource(Res.string.settings_usage_window_30d),
                                        costMicros = state.usage.costMicros30d,
                                        calls = state.usage.calls30d,
                                        tokens = state.usage.tokens30d,
                                        cachedTokens = 0L,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (onSetMonthlyBudgetDollars != null) {
                                    KiraDivider()
                                    Text(
                                        text = stringResource(Res.string.settings_usage_budget_label),
                                        style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                        color = colors.onSurface,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        listOf<Int?>(null, 10, 25, 50, 100).forEach { limit ->
                                            KiraChip(
                                                label = if (limit == null) stringResource(Res.string.settings_usage_budget_off) else "$$limit",
                                                selected = state.usage.monthlyBudgetDollars == limit,
                                                onClick = { onSetMonthlyBudgetDollars(limit) },
                                                modifier = Modifier.testTag("settings.budget.${limit ?: "off"}"),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                SettingsSection.VOICE_WEB -> {
                    item(key = "voice-web-card") {
                        KiraCard(containerColor = colors.surfaceVariant) {
                            KiraListRow(
                                title = stringResource(Res.string.settings_live_voice_model),
                                subtitle = state.liveVoiceModel ?: stringResource(Res.string.settings_no_models_available),
                                leadingIcon = KiraIconKind.VOICE,
                                showChevron = true,
                                onClick = { activeModelSheet = "live_voice" },
                                modifier = Modifier.testTag("settings.live-voice-model"),
                            )
                            KiraDivider()
                            KiraListRow(
                                title = stringResource(Res.string.settings_transcription_model),
                                subtitle = state.transcriptionModel ?: stringResource(Res.string.settings_no_models_available),
                                leadingIcon = KiraIconKind.MIC,
                                showChevron = true,
                                onClick = { activeModelSheet = "transcription" },
                                modifier = Modifier.testTag("settings.transcription-model"),
                            )
                            KiraDivider()
                            SettingsToggleRow(
                                title = stringResource(Res.string.voice_direct_send_title),
                                subtitle = stringResource(Res.string.voice_direct_send_subtitle),
                                checked = state.voiceDirectSend,
                                onCheckedChange = onToggleVoiceDirectSend,
                                testTag = "settings.voice-direct-send",
                            )
                            if (onSaveWebSearchConfig != null) {
                                KiraDivider()
                                val webSub = when {
                                    state.webSearchProvider.equals("searxng", ignoreCase = true) && !state.webSearchBaseUrl.isNullOrBlank() ->
                                        if (state.webSearchExclusiveMode) {
                                            "SearXNG (${state.webSearchBaseUrl})"
                                        } else {
                                            stringResource(Res.string.settings_web_search_provider_plus_open_web, "SearXNG")
                                        }
                                    state.webSearchKeyConfigured && !state.webSearchProvider.isNullOrBlank() ->
                                        stringResource(
                                            Res.string.settings_web_search_provider_plus_open_web,
                                            state.webSearchProvider.replaceFirstChar { it.uppercase() },
                                        )
                                    else -> stringResource(Res.string.settings_web_search_default)
                                }
                                KiraListRow(
                                    title = stringResource(Res.string.settings_web_search_title),
                                    subtitle = webSub,
                                    leadingIcon = KiraIconKind.GLOBE,
                                    showChevron = true,
                                    onClick = { activeModelSheet = "web_search" },
                                    modifier = Modifier.testTag("settings.web-search"),
                                )
                            }
                            if (onToggleBrowserFullAutonomy != null) {
                                KiraDivider()
                                SettingsToggleRow(
                                    title = stringResource(Res.string.settings_browser_full_autonomy_title),
                                    subtitle = stringResource(Res.string.settings_browser_full_autonomy_subtitle),
                                    checked = state.browserFullAutonomy,
                                    onCheckedChange = onToggleBrowserFullAutonomy,
                                    testTag = "settings.browser.full-autonomy",
                                )
                            }
                            if (onSaveBrowserSecret != null) {
                                KiraDivider()
                                KiraListRow(
                                    title = stringResource(Res.string.browser_secrets_title),
                                    subtitle = if (state.browserSecrets.isEmpty()) {
                                        stringResource(Res.string.browser_secrets_subtitle)
                                    } else {
                                        stringResource(Res.string.browser_secrets_saved_count, state.browserSecrets.size)
                                    },
                                    leadingIcon = KiraIconKind.LOCK,
                                    showChevron = true,
                                    onClick = { activeModelSheet = "browser_secrets" },
                                    modifier = Modifier.testTag("settings.browser.secrets"),
                                )
                            }
                        }
                    }
                    if (state.offlinePacks.isNotEmpty()) {
                        item(key = "offline-packs") {
                            OfflinePacksSection(
                                packs = state.offlinePacks,
                                onDownload = onDownloadOfflinePack,
                                onToggleEnabled = onToggleOfflinePack,
                                onRemove = onRemoveOfflinePack,
                            )
                        }
                    }
                }

                SettingsSection.EXECUTION_SYNC -> {
                    item(key = "execution-mode-card") {
                        val modeOptions = listOf(
                            "auto_daemon" to stringResource(Res.string.settings_execution_mode_auto),
                            "smart_offload" to stringResource(Res.string.settings_execution_mode_smart),
                            "on_device_only" to stringResource(Res.string.settings_execution_mode_device),
                        )
                        val modeIdx = modeOptions.indexOfFirst {
                            it.first.equals(state.turnExecutionMode, ignoreCase = true)
                        }.coerceAtLeast(0)
                        val modeDesc = when (modeOptions[modeIdx].first) {
                            "smart_offload" -> stringResource(Res.string.settings_execution_mode_smart_desc)
                            "on_device_only" -> stringResource(Res.string.settings_execution_mode_device_desc)
                            else -> stringResource(Res.string.settings_execution_mode_auto_desc)
                        }
                        KiraCard(containerColor = colors.surfaceVariant) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = stringResource(Res.string.settings_execution_mode_title),
                                    style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurface,
                                )
                                Text(
                                    text = stringResource(Res.string.settings_execution_mode_subtitle),
                                    style = Kira.typography.caption,
                                    color = colors.onSurfaceVariant,
                                )
                                KiraSegmentedControl(
                                    options = modeOptions.map { it.second },
                                    selectedIndex = modeIdx,
                                    onSelect = { idx -> onSelectTurnExecutionMode(modeOptions[idx].first) },
                                    modifier = Modifier.fillMaxWidth().testTag("settings.execution.mode"),
                                )
                                Text(
                                    text = modeDesc,
                                    style = Kira.typography.caption,
                                    color = colors.primary,
                                )
                            }
                        }
                    }

                    item(key = "execution-workspace-card") {
                        KiraCard(containerColor = colors.surfaceVariant) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = stringResource(Res.string.settings_execution_primary_daemon_title),
                                    style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurface,
                                )
                                Text(
                                    text = stringResource(Res.string.settings_execution_primary_daemon_subtitle),
                                    style = Kira.typography.caption,
                                    color = colors.onSurfaceVariant,
                                )
                                if (state.executionDaemons.isEmpty()) {
                                    Text(
                                        text = stringResource(Res.string.settings_execution_no_daemons),
                                        style = Kira.typography.caption,
                                        color = colors.onSurfaceVariant,
                                    )
                                } else {
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth().testTag("settings.execution.primary"),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        KiraChip(
                                            label = stringResource(Res.string.settings_execution_primary_auto),
                                            selected = state.primaryExecutionDaemonId.isNullOrBlank(),
                                            onClick = { onSelectPrimaryExecutionDaemon(null) },
                                            modifier = Modifier.testTag("settings.execution.primary.auto"),
                                        )
                                        state.executionDaemons.forEach { d ->
                                            val label = if (d.online) "${d.label} · ●" else d.label
                                            KiraChip(
                                                label = label,
                                                selected = state.primaryExecutionDaemonId == d.id,
                                                onClick = { onSelectPrimaryExecutionDaemon(d.id) },
                                                modifier = Modifier.testTag("settings.execution.primary.${d.id}"),
                                            )
                                        }
                                    }
                                }

                                KiraDivider()

                                Text(
                                    text = stringResource(Res.string.settings_execution_fallback_title),
                                    style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurface,
                                )
                                Text(
                                    text = stringResource(Res.string.settings_execution_fallback_subtitle),
                                    style = Kira.typography.caption,
                                    color = colors.onSurfaceVariant,
                                )
                                val fallbackOptions = listOf(
                                    "auto_phone" to stringResource(Res.string.settings_execution_fallback_phone),
                                    "wait_or_ask" to stringResource(Res.string.settings_execution_fallback_wait),
                                )
                                val fallbackIdx = fallbackOptions.indexOfFirst {
                                    it.first.equals(state.offlineFallbackPolicy, ignoreCase = true)
                                }.coerceAtLeast(0)
                                KiraSegmentedControl(
                                    options = fallbackOptions.map { it.second },
                                    selectedIndex = fallbackIdx,
                                    onSelect = { idx -> onSelectOfflineFallbackPolicy(fallbackOptions[idx].first) },
                                    modifier = Modifier.fillMaxWidth().testTag("settings.execution.fallback"),
                                )
                            }
                        }
                    }

                    item(key = "execution-sync-notify-card") {
                        KiraCard(containerColor = colors.surfaceVariant) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = stringResource(Res.string.settings_execution_sync_policy_title),
                                    style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurface,
                                )
                                Text(
                                    text = stringResource(Res.string.settings_execution_sync_policy_subtitle),
                                    style = Kira.typography.caption,
                                    color = colors.onSurfaceVariant,
                                )
                                val syncOptions = listOf(
                                    "keep_synced" to stringResource(Res.string.settings_execution_sync_keep),
                                    "ephemeral_offload" to stringResource(Res.string.settings_execution_sync_ephemeral),
                                )
                                val syncIdx = syncOptions.indexOfFirst {
                                    it.first.equals(state.chatSyncPolicy, ignoreCase = true)
                                }.coerceAtLeast(0)
                                KiraSegmentedControl(
                                    options = syncOptions.map { it.second },
                                    selectedIndex = syncIdx,
                                    onSelect = { idx -> onSelectChatSyncPolicy(syncOptions[idx].first) },
                                    modifier = Modifier.fillMaxWidth().testTag("settings.execution.sync-policy"),
                                )

                                KiraDivider()

                                Text(
                                    text = stringResource(Res.string.settings_execution_notify_title),
                                    style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurface,
                                )
                                Text(
                                    text = stringResource(Res.string.settings_execution_notify_subtitle),
                                    style = Kira.typography.caption,
                                    color = colors.onSurfaceVariant,
                                )
                                val notifyOptions = listOf(
                                    "every_turn" to stringResource(Res.string.settings_execution_notify_every),
                                    "longer_than_n" to stringResource(
                                        Res.string.settings_execution_notify_longer_fmt,
                                        state.backgroundTurnNotifyThresholdSecs,
                                    ),
                                    "approvals_errors_only" to stringResource(Res.string.settings_execution_notify_approvals),
                                )
                                val notifyIdx = notifyOptions.indexOfFirst {
                                    it.first.equals(state.backgroundTurnNotifyPolicy, ignoreCase = true)
                                }.coerceAtLeast(0)
                                KiraSegmentedControl(
                                    options = notifyOptions.map { it.second },
                                    selectedIndex = notifyIdx,
                                    onSelect = { idx -> onSelectBackgroundTurnNotifyPolicy(notifyOptions[idx].first) },
                                    modifier = Modifier.fillMaxWidth().testTag("settings.execution.notify-policy"),
                                )
                                if (notifyOptions[notifyIdx].first == "longer_than_n") {
                                    Text(
                                        text = stringResource(
                                            Res.string.settings_execution_threshold_label_fmt,
                                            state.backgroundTurnNotifyThresholdSecs,
                                        ),
                                        style = Kira.typography.caption,
                                        color = colors.primary,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        listOf(5, 15, 30, 60).forEach { secs ->
                                            KiraChip(
                                                label = "${secs}s",
                                                selected = state.backgroundTurnNotifyThresholdSecs == secs,
                                                onClick = { onSelectBackgroundTurnNotifyThresholdSecs(secs) },
                                                modifier = Modifier.testTag("settings.execution.threshold.$secs"),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "execution-actions-card") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsSectionLabel(stringResource(Res.string.settings_execution_security_section))
                            KiraCard(containerColor = colors.surfaceVariant) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = stringResource(Res.string.settings_execution_revoke_subtitle),
                                        style = Kira.typography.caption,
                                        color = colors.onSurfaceVariant,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        KiraButton(
                                            text = stringResource(Res.string.settings_execution_sync_now),
                                            icon = KiraIconKind.REFRESH,
                                            style = KiraButtonStyle.Secondary,
                                            enabled = state.executionDaemons.isNotEmpty(),
                                            onClick = onSyncDaemonChatsNow,
                                            modifier = Modifier.testTag("settings.execution.sync-now"),
                                        )
                                        KiraButton(
                                            text = stringResource(Res.string.settings_execution_revoke_keys),
                                            icon = KiraIconKind.SHIELD,
                                            style = KiraButtonStyle.Destructive,
                                            enabled = state.executionDaemons.isNotEmpty(),
                                            onClick = { confirmRevokeExecutionKeys = true },
                                            modifier = Modifier.testTag("settings.execution.revoke-keys"),
                                        )
                                    }
                                    state.executionSyncStatus?.takeIf { it.isNotBlank() }?.let { statusText ->
                                        KiraStatusPill(
                                            text = statusText,
                                            tone = KiraPillTone.ACCENT,
                                            modifier = Modifier.testTag("settings.execution.status"),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                SettingsSection.SERVERS -> {
                    item(key = "servers-card") {
                        KiraCard(containerColor = colors.surfaceVariant) {
                            KiraListRow(
                                title = strings.mcpTitle,
                                subtitle = stringResource(Res.string.manage_connected_tool_servers_and_approval),
                                leadingIcon = KiraIconKind.MCP,
                                showChevron = true,
                                onClick = onOpenMcp,
                                modifier = Modifier.testTag("settings.mcp"),
                            )
                            onOpenDaemonSetup?.let { openDaemon ->
                                KiraDivider()
                                KiraListRow(
                                    title = stringResource(Res.string.daemon_setup_title),
                                    subtitle = stringResource(Res.string.daemon_setup_subtitle),
                                    leadingIcon = KiraIconKind.MACHINES,
                                    showChevron = true,
                                    onClick = openDaemon,
                                    modifier = Modifier.testTag("settings.daemon"),
                                )
                            }
                            onOpenMachines?.let { openMachines ->
                                KiraDivider()
                                KiraListRow(
                                    title = strings.machinesTitle,
                                    subtitle = stringResource(Res.string.settings_group_servers_subtitle),
                                    leadingIcon = KiraIconKind.MACHINES,
                                    showChevron = true,
                                    onClick = openMachines,
                                    modifier = Modifier.testTag("settings.machines"),
                                )
                            }
                        }
                    }
                }

                SettingsSection.PRIVACY -> {
                    item(key = "privacy-card") {
                        KiraCard(containerColor = colors.surfaceVariant) {
                            var needsDivider = false
                            if (state.appLockSupport != AppLockSupport.UNSUPPORTED || state.appLockEnabled) {
                                val needsScreenLock = state.appLockSupport == AppLockSupport.NEEDS_SCREEN_LOCK && !state.appLockEnabled
                                SettingsToggleRow(
                                    title = stringResource(Res.string.app_lock),
                                    subtitle = stringResource(
                                        if (needsScreenLock) Res.string.app_lock_needs_screen_lock else Res.string.require_biometric_or_device_unlock_when,
                                    ),
                                    checked = state.appLockEnabled,
                                    onCheckedChange = onToggleAppLock,
                                    testTag = "settings.applock",
                                    enabled = !needsScreenLock,
                                )
                                if (state.appLockEnabled) {
                                    Text(
                                        text = stringResource(Res.string.app_lock_warning),
                                        style = Kira.typography.caption,
                                        color = colors.onSurfaceVariant,
                                        modifier = Modifier.testTag("settings.applock.warning"),
                                    )
                                }
                                needsDivider = true
                            }
                            state.memorySearchProvider?.let { provider ->
                                if (needsDivider) KiraDivider()
                                SettingsToggleRow(
                                    title = stringResource(Res.string.memory_search_by_meaning),
                                    subtitle = stringResource(Res.string.memory_search_by_meaning_detail, provider),
                                    checked = state.memorySearchOn,
                                    onCheckedChange = onToggleMemorySearch,
                                    testTag = "settings.memory-search",
                                )
                                needsDivider = true
                            }
                            if (needsDivider) KiraDivider()
                            SettingsToggleRow(
                                title = stringResource(Res.string.settings_auto_delete_completed_title),
                                subtitle = stringResource(Res.string.settings_auto_delete_completed_subtitle),
                                checked = state.autoDeleteCompleted,
                                onCheckedChange = onToggleAutoDeleteCompleted,
                                testTag = "settings.auto-delete-completed",
                            )
                            KiraDivider()
                            KiraListRow(
                                title = strings.backupTitle,
                                subtitle = stringResource(Res.string.export_an_encrypted_snapshot_of_your),
                                leadingIcon = KiraIconKind.LOCK,
                                showChevron = true,
                                onClick = { showBackup = true },
                                modifier = Modifier.testTag("settings.backup"),
                            )
                            if (state.liveBrowserSupported && onClearBrowserSessionData != null) {
                                KiraDivider()
                                KiraListRow(
                                    title = stringResource(Res.string.settings_clear_browser_data_title),
                                    subtitle = stringResource(Res.string.settings_clear_browser_data_subtitle),
                                    leadingIcon = KiraIconKind.GLOBE,
                                    showChevron = false,
                                    onClick = { confirmClearBrowserData = true },
                                    modifier = Modifier.testTag("settings.browser.clear-data"),
                                )
                            }
                        }
                    }
                    item(key = "egress-header") {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            SettingsSectionLabel(strings.privacyViewTitle)
                            Text(
                                text = stringResource(Res.string.outbound_connections_made_by_kira_hosts),
                                style = Kira.typography.caption,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp),
                            )
                        }
                    }
                    if (state.egressLog.isEmpty()) {
                        item(key = "egress-empty") {
                            KiraCard(containerColor = colors.surfaceVariant) {
                                Text(
                                    text = stringResource(Res.string.no_outbound_network_requests_recorded_yet),
                                    style = Kira.typography.body,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        val recent = state.egressLog.take(25)
                        itemsIndexed(recent) { idx, row ->
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    KiraStatusPill(row.purpose, tone = KiraPillTone.ACCENT)
                                    KiraStatusPill(
                                        text = row.result,
                                        tone = when (row.result.uppercase()) {
                                            "BLOCKED", "DENIED", "FAILED", "ERROR" -> KiraPillTone.DANGER
                                            "COMPLETED", "OK", "ALLOWED" -> KiraPillTone.SUCCESS
                                            else -> KiraPillTone.WARNING
                                        },
                                        showDot = true,
                                    )
                                    row.status?.let { KiraStatusPill("HTTP $it") }
                                }
                                Text(
                                    text = row.origin,
                                    style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                    color = colors.onSurfaceVariant,
                                )
                                if (idx < recent.lastIndex) {
                                    Spacer(Modifier.height(4.dp))
                                    KiraDivider()
                                }
                            }
                        }
                    }
                }

                SettingsSection.APPEARANCE -> {
                    item(key = "appearance-card") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsSectionLabel(stringResource(Res.string.settings_section_display))
                            KiraCard(containerColor = colors.surfaceVariant) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = stringResource(Res.string.language),
                                        style = Kira.typography.label.copy(fontWeight = FontWeight.Medium),
                                        color = colors.onSurface,
                                    )
                                    KiraSegmentedControl(
                                        options = listOf(stringResource(Res.string.language_english), stringResource(Res.string.language_arabic)),
                                        selectedIndex = if (lang == KiraLanguage.EN) 0 else 1,
                                        onSelect = { idx -> onSelectLanguage(if (idx == 0) KiraLanguage.EN else KiraLanguage.AR) },
                                        modifier = Modifier.fillMaxWidth(),
                                        optionTagPrefix = "settings.lang",
                                    )
                                }
                                KiraDivider()
                                SettingsToggleRow(
                                    title = stringResource(Res.string.dark_appearance),
                                    subtitle = stringResource(Res.string.low_glare_charcoal_theme_for_comfortable),
                                    checked = state.darkTheme,
                                    onCheckedChange = onToggleDarkTheme,
                                    testTag = "settings.dark",
                                )
                            }
                        }
                    }
                    item(key = "notifications-card") {
                        val isPushRegistered = state.pushNativeStatus.startsWith("registered:")
                        val pushSummary = when {
                            isPushRegistered && state.pushRelayUrl.isNotBlank() ->
                                stringResource(Res.string.settings_push_ready_summary)
                            !isPushRegistered && state.pushNativeStatus.startsWith("fallback") ->
                                stringResource(Res.string.settings_push_needs_apns)
                            state.pushRelayUrl.isBlank() ->
                                stringResource(Res.string.settings_push_needs_relay)
                            else -> stringResource(Res.string.settings_push_status_fallback)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsSectionLabel(stringResource(Res.string.settings_section_notifications))
                            KiraCard(containerColor = colors.surfaceVariant) {
                                SettingsToggleRow(
                                    title = stringResource(Res.string.quiet_hours),
                                    subtitle = stringResource(Res.string.hold_non_urgent_reminder_notifications_overn),
                                    checked = state.quietHoursEnabled,
                                    onCheckedChange = onToggleQuietHours,
                                    testTag = "settings.quiet",
                                )
                                KiraDivider()
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_push_title),
                                    subtitle = pushSummary,
                                    icon = KiraIconKind.INBOX,
                                    badgeTint = if (isPushRegistered && state.pushRelayUrl.isNotBlank()) colors.success else colors.warning,
                                    onClick = { activeModelSheet = "push_notifications_sheet" },
                                    modifier = Modifier.testTag("settings.push.open"),
                                )
                            }
                        }
                    }
                }

                SettingsSection.DIAGNOSTICS -> {
                    item(key = "diag-debug-mode") {
                        val sinkSummary = if (state.debugSinkEnabled && state.debugSinkUrl.isNotBlank()) {
                            stringResource(Res.string.settings_debug_sink_summary_on)
                        } else {
                            stringResource(Res.string.settings_debug_sink_summary_off)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsSectionLabel(stringResource(Res.string.settings_section_debugging))
                            KiraCard(containerColor = colors.surfaceVariant) {
                                SettingsToggleRow(
                                    title = stringResource(Res.string.settings_debug_mode_title),
                                    subtitle = stringResource(Res.string.settings_debug_mode_subtitle),
                                    checked = state.deepDebugMode,
                                    onCheckedChange = onToggleDeepDebugMode,
                                    testTag = "settings.debug.mode",
                                )
                                if (state.debugDiskBytes > 0L) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        KiraStatusPill(
                                            text = "${(state.debugDiskBytes / 1024L).coerceAtLeast(1L)} KB",
                                            tone = KiraPillTone.ACCENT,
                                            modifier = Modifier.testTag("settings.debug.ring-size"),
                                        )
                                        KiraButton(
                                            text = stringResource(Res.string.settings_debug_clear_logs),
                                            onClick = onClearDebugLogs,
                                            style = KiraButtonStyle.Secondary,
                                            icon = KiraIconKind.DELETE,
                                            modifier = Modifier.testTag("settings.debug.clear"),
                                        )
                                    }
                                }
                                KiraDivider()
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_debug_sink_title),
                                    subtitle = sinkSummary,
                                    icon = KiraIconKind.SHARE,
                                    badgeTint = if (state.debugSinkEnabled) colors.primary else colors.onSurfaceVariant,
                                    onClick = { activeModelSheet = "debug_sink_sheet" },
                                    modifier = Modifier.testTag("settings.debug.sink.open"),
                                )
                            }
                        }
                    }
                    item(key = "diag-export-card") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsSectionLabel(stringResource(Res.string.settings_section_support))
                            KiraCard(containerColor = colors.surfaceVariant) {
                                SettingsGroupRow(
                                    title = stringResource(Res.string.settings_debug_export_full),
                                    subtitle = stringResource(Res.string.create_a_redacted_troubleshooting_report_wit),
                                    icon = KiraIconKind.SHIELD,
                                    badgeTint = colors.primary,
                                    onClick = {
                                        onExportDiagnostics()
                                        revealDiagnosticsResult = true
                                    },
                                    modifier = Modifier.testTag("settings.diagnostics"),
                                )
                                diagnosticsStatus?.let { result ->
                                    val clipboard = LocalClipboardManager.current
                                    var diagnosticsCopied by remember(state.diagnosticsBundleText) { mutableStateOf(false) }
                                    Column(
                                        modifier = Modifier
                                            .padding(horizontal = 6.dp)
                                            .bringIntoViewRequester(diagnosticsResultPosition),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        SettingsStatusPill(
                                            result,
                                            modifier = Modifier
                                                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                                        )
                                        val bundleText = state.diagnosticsBundleText
                                        if (result is SettingsStatus.DiagnosticsReady && !bundleText.isNullOrBlank()) {
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                KiraButton(
                                                    text = stringResource(if (diagnosticsCopied) Res.string.diagnostics_copied else Res.string.code_copy),
                                                    onClick = {
                                                        clipboard.setText(AnnotatedString(bundleText))
                                                        diagnosticsCopied = true
                                                    },
                                                    style = KiraButtonStyle.Secondary,
                                                    icon = if (diagnosticsCopied) KiraIconKind.CHECK else KiraIconKind.COPY,
                                                    modifier = Modifier.testTag("settings.diagnostics.copy"),
                                                )
                                                onSaveDiagnosticsToFile?.let { saveFile ->
                                                    KiraButton(
                                                        text = stringResource(Res.string.diagnostics_save_file),
                                                        onClick = saveFile,
                                                        style = KiraButtonStyle.Secondary,
                                                        icon = KiraIconKind.SHARE,
                                                        modifier = Modifier.testTag("settings.diagnostics.save"),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    LaunchedEffect(revealDiagnosticsResult, result) {
                                        if (revealDiagnosticsResult) {
                                            diagnosticsResultPosition.bringIntoView()
                                            revealDiagnosticsResult = false
                                        }
                                    }
                                }
                                onOpenOnboarding?.let { open ->
                                    KiraDivider()
                                    SettingsGroupRow(
                                        title = stringResource(Res.string.setup_guide),
                                        subtitle = null,
                                        icon = KiraIconKind.SPARKLES,
                                        badgeTint = colors.accent,
                                        onClick = open,
                                        modifier = Modifier.testTag("settings.onboarding"),
                                    )
                                }
                                if (showGallery) {
                                    KiraDivider()
                                    SettingsGroupRow(
                                        title = strings.galleryLabel,
                                        subtitle = stringResource(Res.string.inspect_design_primitives_dark_mode_and),
                                        icon = KiraIconKind.LAYERS,
                                        badgeTint = colors.onSurfaceVariant,
                                        onClick = onOpenGallery,
                                        modifier = Modifier.testTag("settings.gallery"),
                                    )
                                }
                            }
                        }
                    }
                    item(key = "diag-version") {
                        Text(
                            text = stringResource(Res.string.settings_version_subtitle, state.appVersion),
                            style = Kira.typography.caption,
                            color = colors.onSurfaceVariant.copy(alpha = 0.72f),
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                    }
                }
            }

            item(key = "bottom-spacer") { Spacer(Modifier.height(8.dp)) }
        }
        floatingStatus?.let { status ->
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        horizontal = KiraSpacing.l,
                        vertical = overlay.calculateBottomPadding() + KiraSpacing.m,
                    )
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.surfaceElevated)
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
private fun settingsThinkingEffortLabel(effort: String): String = when (effort.lowercase()) {
    "none" -> stringResource(Res.string.thinking_none)
    "minimal" -> stringResource(Res.string.thinking_minimal)
    "low" -> stringResource(Res.string.thinking_low)
    "medium" -> stringResource(Res.string.thinking_medium)
    "high" -> stringResource(Res.string.thinking_high)
    "xhigh" -> stringResource(Res.string.thinking_xhigh)
    "max" -> stringResource(Res.string.thinking_max)
    else -> effort.replaceFirstChar { it.uppercase() }
}

@Composable
private fun SettingsModelPickerSheet(
    title: String,
    subtitle: String,
    options: List<SettingsModelOptionUi>,
    selectedKey: String?,
    nullOptionLabel: String?,
    nullOptionDetail: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = Kira.colors
    KiraSheet(onDismiss = onDismiss, modifier = Modifier.testTag("settings.model-picker.sheet")) { close ->
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, style = Kira.typography.title, color = colors.onSurface)
                    Text(subtitle, style = Kira.typography.caption, color = colors.onSurfaceVariant)
                }
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = close,
                    sizeDp = 34,
                )
            }
            if (nullOptionLabel == null && options.isEmpty()) {
                Text(
                    text = stringResource(Res.string.settings_no_models_available),
                    style = Kira.typography.body,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (nullOptionLabel != null) {
                        item(key = "auto") {
                            val selected = selectedKey == null
                            SettingsModelPickerRow(
                                label = nullOptionLabel,
                                detail = nullOptionDetail.orEmpty(),
                                selected = selected,
                                onClick = { onSelect(null) },
                                modifier = Modifier.testTag("settings.model-picker.auto"),
                            )
                        }
                    }
                    items(options, key = { it.key }) { opt ->
                        SettingsModelPickerRow(
                            label = opt.label,
                            detail = opt.detail,
                            selected = selectedKey == opt.key,
                            onClick = { onSelect(opt.key) },
                            modifier = Modifier.testTag("settings.model-picker.${opt.key}"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsModelPickerRow(
    label: String,
    detail: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) colors.accent.copy(alpha = 0.12f) else colors.surfaceVariant)
            .then(if (selected) Modifier.border(1.dp, colors.accent.copy(alpha = 0.72f), shape) else Modifier)
            .kiraClickable(shape = shape, role = Role.RadioButton, selectedState = selected, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label,
                style = Kira.typography.body.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    textDirection = TextDirection.Content,
                ),
                color = colors.onSurface,
            )
            if (detail.isNotBlank()) {
                Text(
                    text = detail,
                    style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                    color = colors.onSurfaceVariant,
                )
            }
        }
        if (selected) {
            Box(
                modifier = Modifier.size(22.dp).background(colors.accent, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                KiraVectorIcon(kind = KiraIconKind.CHECK, tint = colors.onNavPill, size = 13.dp)
            }
        }
    }
}

@Composable
private fun SettingsSectionLabel(title: String) {
    Text(
        text = title,
        style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
        color = Kira.colors.onSurfaceVariant.copy(alpha = 0.82f),
        modifier = Modifier.padding(horizontal = 6.dp),
    )
}

@Composable
private fun SettingsGroupRow(
    title: String,
    subtitle: String?,
    icon: KiraIconKind,
    badgeTint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .kiraClickable(shape = RoundedCornerShape(10.dp), role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 4.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(badgeTint.copy(alpha = if (colors.isDark) 0.16f else 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            KiraVectorIcon(kind = icon, tint = badgeTint, size = 16.dp)
        }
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
                    maxLines = 2,
                )
            }
        }
        KiraVectorIcon(kind = KiraIconKind.CHEVRON_RIGHT, tint = colors.onSurfaceVariant.copy(alpha = 0.65f), size = 15.dp)
    }
}

@Composable
private fun SettingsChatNamingSheet(
    modelLabel: String,
    autoRename: Boolean,
    rules: String,
    onPickModel: () -> Unit,
    onToggleAutoRename: (Boolean) -> Unit,
    onSaveRules: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = Kira.colors
    var rulesDraft by remember(rules) { mutableStateOf(rules) }
    var rulesSavedFlash by remember { mutableStateOf(false) }
    val rulesDirty = rulesDraft.trim() != rules.trim()
    KiraSheet(onDismiss = onDismiss, preferHalfHeight = false, modifier = Modifier.testTag("settings.chat-naming.sheet")) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(Res.string.settings_chat_naming_sheet_title),
                    style = Kira.typography.title,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = close,
                    sizeDp = 32,
                )
            }
            KiraCard(containerColor = colors.surfaceVariant) {
                KiraListRow(
                    title = stringResource(Res.string.settings_chat_naming_model),
                    subtitle = modelLabel,
                    leadingIcon = KiraIconKind.EDIT,
                    showChevron = true,
                    onClick = onPickModel,
                    modifier = Modifier.testTag("settings.chat-naming-model"),
                )
                KiraDivider()
                SettingsToggleRow(
                    title = stringResource(Res.string.settings_chat_naming_auto_title),
                    subtitle = stringResource(Res.string.settings_chat_naming_auto_subtitle),
                    checked = autoRename,
                    onCheckedChange = onToggleAutoRename,
                    testTag = "settings.chat-naming.auto",
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(Res.string.settings_chat_naming_rules_title),
                    style = Kira.typography.label.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface,
                )
                Text(
                    text = stringResource(Res.string.settings_chat_naming_rules_subtitle),
                    style = Kira.typography.caption,
                    color = colors.onSurfaceVariant,
                )
                KiraTextField(
                    value = rulesDraft,
                    onValueChange = {
                        rulesDraft = it
                        rulesSavedFlash = false
                    },
                    placeholder = stringResource(Res.string.settings_chat_naming_rules_placeholder),
                    singleLine = false,
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                    inputModifier = Modifier.testTag("settings.chat-naming.rules"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    KiraButton(
                        text = stringResource(Res.string.settings_chat_naming_rules_save),
                        icon = KiraIconKind.CHECK,
                        enabled = rulesDirty,
                        onClick = {
                            onSaveRules(rulesDraft.trim())
                            rulesSavedFlash = true
                        },
                        modifier = Modifier.testTag("settings.chat-naming.save"),
                    )
                    if (rulesSavedFlash && !rulesDirty) {
                        Text(
                            text = stringResource(Res.string.settings_chat_naming_rules_saved),
                            style = Kira.typography.caption,
                            color = colors.success,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsPushNotificationsSheet(
    relayUrl: String,
    customRelayUrl: String,
    nativeStatus: String,
    redactLockScreen: Boolean,
    reminderSoundStyle: String,
    testStatus: String?,
    hasPairedDaemons: Boolean,
    onToggleRedactLockScreen: (Boolean) -> Unit,
    onSelectReminderSoundStyle: (String) -> Unit,
    onSaveRelayUrl: (String) -> Unit,
    onSendTestPush: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = Kira.colors
    var relayDraft by remember(customRelayUrl) { mutableStateOf(customRelayUrl) }
    var showAdvanced by remember(customRelayUrl) { mutableStateOf(customRelayUrl.isNotBlank()) }
    val isRegistered = nativeStatus.startsWith("registered:")
    val missingApns = !isRegistered && nativeStatus.startsWith("fallback")
    KiraSheet(onDismiss = onDismiss, preferHalfHeight = false, modifier = Modifier.testTag("settings.push.sheet")) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(Res.string.settings_push_title),
                        style = Kira.typography.title,
                        color = colors.onSurface,
                    )
                    Text(
                        text = stringResource(Res.string.settings_push_subtitle),
                        style = Kira.typography.caption,
                        color = colors.onSurfaceVariant,
                    )
                }
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = close,
                    sizeDp = 32,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                KiraStatusPill(
                    text = stringResource(
                        if (isRegistered && relayUrl.isNotBlank()) Res.string.settings_push_status_active else Res.string.settings_push_status_fallback,
                    ),
                    tone = if (isRegistered && relayUrl.isNotBlank()) KiraPillTone.SUCCESS else KiraPillTone.WARNING,
                    showDot = true,
                )
            }
            if (missingApns) {
                Text(
                    text = stringResource(Res.string.settings_push_needs_apns),
                    style = Kira.typography.caption,
                    color = colors.warning,
                )
            } else if (customRelayUrl.isBlank() && relayUrl.isNotBlank()) {
                Text(
                    text = stringResource(Res.string.settings_push_builtin_active),
                    style = Kira.typography.caption,
                    color = colors.onSurfaceVariant,
                )
            } else if (relayUrl.isBlank()) {
                Text(
                    text = stringResource(Res.string.settings_push_needs_relay),
                    style = Kira.typography.caption,
                    color = colors.onSurfaceVariant,
                )
            }
            KiraCard(containerColor = colors.surfaceVariant) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(Res.string.settings_notif_sound_title),
                        style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurface,
                    )
                    Text(
                        text = stringResource(Res.string.settings_notif_sound_subtitle),
                        style = Kira.typography.caption,
                        color = colors.onSurfaceVariant,
                    )
                    KiraSegmentedControl(
                        options = listOf(
                            stringResource(Res.string.settings_notif_sound_ringtone),
                            stringResource(Res.string.settings_notif_sound_standard),
                        ),
                        selectedIndex = if (reminderSoundStyle.equals("standard", ignoreCase = true)) 1 else 0,
                        onSelect = { idx ->
                            onSelectReminderSoundStyle(if (idx == 1) "standard" else "ringtone")
                        },
                        modifier = Modifier.fillMaxWidth().testTag("settings.push.sound"),
                    )
                }
            }
            KiraCard(containerColor = colors.surfaceVariant) {
                SettingsToggleRow(
                    title = stringResource(Res.string.settings_push_redact_title),
                    subtitle = stringResource(Res.string.settings_push_redact_subtitle),
                    checked = redactLockScreen,
                    onCheckedChange = onToggleRedactLockScreen,
                    testTag = "settings.push.redact",
                )
            }
            if (hasPairedDaemons && relayUrl.isNotBlank()) {
                KiraButton(
                    text = stringResource(Res.string.settings_push_test),
                    onClick = onSendTestPush,
                    style = KiraButtonStyle.Primary,
                    modifier = Modifier.fillMaxWidth().testTag("settings.push.test"),
                )
            }
            testStatus?.takeIf { it.isNotBlank() }?.let { statusText ->
                Text(
                    text = statusText,
                    style = Kira.typography.caption,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.testTag("settings.push.status"),
                )
            }
            KiraCard(containerColor = colors.surfaceVariant) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .kiraClickable(onClick = { showAdvanced = !showAdvanced })
                        .padding(vertical = 4.dp)
                        .testTag("settings.push.advanced.toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(Res.string.settings_push_advanced_toggle),
                        style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurfaceVariant,
                    )
                    KiraVectorIcon(
                        kind = if (showAdvanced) KiraIconKind.CHEVRON_DOWN else KiraIconKind.CHEVRON_RIGHT,
                        tint = colors.onSurfaceVariant,
                        size = 16.dp,
                    )
                }
                if (showAdvanced) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(Res.string.settings_push_relay_url),
                            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                            color = colors.onSurfaceVariant,
                        )
                        KiraTextField(
                            value = relayDraft,
                            onValueChange = { relayDraft = it },
                            placeholder = stringResource(Res.string.settings_push_relay_placeholder),
                            singleLine = true,
                            inputModifier = Modifier.testTag("settings.push.relay-url"),
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            KiraButton(
                                text = stringResource(Res.string.settings_push_save),
                                onClick = { onSaveRelayUrl(relayDraft) },
                                style = KiraButtonStyle.Primary,
                                modifier = Modifier.testTag("settings.push.save"),
                            )
                            if (customRelayUrl.isNotBlank()) {
                                KiraButton(
                                    text = stringResource(Res.string.settings_push_use_default),
                                    onClick = {
                                        relayDraft = ""
                                        onSaveRelayUrl("")
                                    },
                                    style = KiraButtonStyle.Secondary,
                                    modifier = Modifier.testTag("settings.push.reset-default"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsDebugSinkSheet(
    enabled: Boolean,
    url: String,
    tokenConfigured: Boolean,
    sentLines: Long,
    droppedLines: Long,
    lastError: String?,
    uploading: Boolean,
    onSaveConfig: (enabled: Boolean, url: String, bearerToken: String?) -> Unit,
    onUploadNow: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = Kira.colors
    var sinkUrlDraft by remember(url) { mutableStateOf(url) }
    var sinkTokenDraft by remember { mutableStateOf("") }
    KiraSheet(onDismiss = onDismiss, preferHalfHeight = false, modifier = Modifier.testTag("settings.debug.sink.sheet")) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(Res.string.settings_debug_sink_title),
                    style = Kira.typography.title,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = close,
                    sizeDp = 32,
                )
            }
            KiraCard(containerColor = colors.surfaceVariant) {
                SettingsToggleRow(
                    title = stringResource(Res.string.settings_debug_sink_title),
                    subtitle = stringResource(Res.string.settings_debug_sink_subtitle),
                    checked = enabled,
                    onCheckedChange = { on ->
                        onSaveConfig(on, sinkUrlDraft.trim(), sinkTokenDraft.takeIf { it.isNotBlank() })
                    },
                    testTag = "settings.debug.sink.enabled",
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(Res.string.settings_debug_sink_url_label),
                    style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurfaceVariant,
                )
                KiraTextField(
                    value = sinkUrlDraft,
                    onValueChange = { sinkUrlDraft = it },
                    placeholder = stringResource(Res.string.settings_debug_sink_url_placeholder),
                    singleLine = true,
                    inputModifier = Modifier.testTag("settings.debug.sink.url"),
                )
                Text(
                    text = stringResource(Res.string.settings_debug_sink_token_label),
                    style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurfaceVariant,
                )
                KiraTextField(
                    value = sinkTokenDraft,
                    onValueChange = { sinkTokenDraft = it },
                    placeholder = if (tokenConfigured) "••••••••" else stringResource(Res.string.settings_debug_sink_token_label),
                    singleLine = true,
                    password = true,
                    inputModifier = Modifier.testTag("settings.debug.sink.token"),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    KiraButton(
                        text = stringResource(Res.string.settings_debug_sink_save),
                        onClick = {
                            onSaveConfig(enabled, sinkUrlDraft.trim(), sinkTokenDraft.takeIf { it.isNotBlank() })
                            sinkTokenDraft = ""
                        },
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.testTag("settings.debug.sink.save"),
                    )
                    if (url.isNotBlank()) {
                        KiraButton(
                            text = stringResource(Res.string.settings_debug_sink_upload_now),
                            onClick = onUploadNow,
                            enabled = !uploading,
                            style = KiraButtonStyle.Primary,
                            icon = KiraIconKind.SHARE,
                            modifier = Modifier.testTag("settings.debug.sink.upload"),
                        )
                    }
                }
                if (sentLines > 0L || droppedLines > 0L || !lastError.isNullOrBlank()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        KiraStatusPill(
                            text = stringResource(Res.string.settings_debug_sink_sent_fmt, sentLines),
                            tone = KiraPillTone.SUCCESS,
                        )
                        if (droppedLines > 0L) {
                            KiraStatusPill(
                                text = stringResource(Res.string.settings_debug_sink_dropped_fmt, droppedLines),
                                tone = KiraPillTone.WARNING,
                            )
                        }
                        lastError?.let { err ->
                            KiraStatusPill(err, tone = KiraPillTone.DANGER)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(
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
private fun UsageWindowMetric(
    label: String,
    costMicros: Long,
    calls: Int,
    tokens: Long,
    cachedTokens: Long,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
            color = Kira.colors.onSurfaceVariant,
        )
        Text(
            text = formatUsdMicros(costMicros),
            style = Kira.typography.title,
            color = Kira.colors.onSurface,
        )
        Text(
            text = stringResource(
                if (calls == 1) Res.string.settings_usage_call_tokens_one else Res.string.settings_usage_calls_tokens,
                calls,
                formatCompactTokens(tokens),
            ),
            style = Kira.typography.caption,
            color = Kira.colors.onSurfaceVariant,
        )
        if (cachedTokens > 0L) {
            Text(
                text = stringResource(Res.string.settings_usage_cached, formatCompactTokens(cachedTokens)),
                style = Kira.typography.caption,
                color = Kira.colors.primary,
            )
        }
    }
}

private fun formatUsdMicros(micros: Long): String {
    val cents = (micros.coerceAtLeast(0L) + 5_000L) / 10_000L
    val dollars = cents / 100L
    val remCents = (cents % 100L).toString().padStart(2, '0')
    return "$$dollars.$remCents"
}

private fun formatCompactTokens(tokens: Long): String = when {
    tokens >= 1_000_000L -> "${tokens / 1_000_000L}.${(tokens % 1_000_000L) / 100_000L}M"
    tokens >= 1_000L -> "${tokens / 1_000L}.${(tokens % 1_000L) / 100L}k"
    else -> tokens.toString()
}

@Composable
private fun SettingsWebSearchSheet(
    currentProvider: String?,
    keyConfigured: Boolean,
    currentBaseUrl: String? = null,
    currentExclusiveMode: Boolean = false,
    onSave: (provider: String?, apiKey: String, baseUrl: String?, exclusiveMode: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = Kira.colors
    var selectedProvider by remember(currentProvider) { mutableStateOf(currentProvider ?: "none") }
    var apiKey by remember { mutableStateOf("") }
    var baseUrl by remember(currentBaseUrl) { mutableStateOf(currentBaseUrl.orEmpty()) }
    var exclusiveMode by remember(currentExclusiveMode) { mutableStateOf(currentExclusiveMode) }
    val isSearxng = selectedProvider == "searxng"
    val validSearxngUrl = baseUrl.trim().let { u ->
        (u.startsWith("http://", ignoreCase = true) || u.startsWith("https://", ignoreCase = true)) && u.length > 10
    }
    val hasExistingConfig = keyConfigured || (currentProvider == "searxng" && !currentBaseUrl.isNullOrBlank())
    KiraSheet(onDismiss = onDismiss, modifier = Modifier.testTag("settings.web-search.sheet")) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(Res.string.settings_web_search_title), style = Kira.typography.title, color = colors.onSurface)
                    Text(stringResource(Res.string.settings_web_search_subtitle), style = Kira.typography.caption, color = colors.onSurfaceVariant)
                }
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = close,
                    sizeDp = 34,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val options = listOf(
                    "none" to stringResource(Res.string.settings_web_search_provider_none),
                    "searxng" to stringResource(Res.string.settings_web_search_searxng),
                    "brave" to "Brave Search",
                    "tavily" to "Tavily",
                    "exa" to "Exa",
                )
                options.forEach { (id, label) ->
                    KiraChip(
                        label = label,
                        selected = selectedProvider == id,
                        onClick = { selectedProvider = id },
                        modifier = Modifier.testTag("settings.web-search.provider.$id"),
                    )
                }
            }
            if (isSearxng) {
                KiraTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    placeholder = stringResource(Res.string.settings_web_search_url_placeholder),
                    singleLine = true,
                    inputModifier = Modifier.testTag("settings.web-search.url"),
                )
                Text(
                    text = stringResource(Res.string.settings_web_search_searxng_hint),
                    style = Kira.typography.caption,
                    color = colors.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(Res.string.settings_web_search_exclusive_title),
                            style = Kira.typography.label,
                            color = colors.onSurface,
                        )
                        Text(
                            text = stringResource(Res.string.settings_web_search_exclusive_subtitle),
                            style = Kira.typography.caption,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    KiraSwitch(
                        checked = exclusiveMode,
                        onCheckedChange = { exclusiveMode = it },
                        modifier = Modifier.testTag("settings.web-search.exclusive"),
                        label = stringResource(Res.string.settings_web_search_exclusive_title),
                    )
                }
            }
            if (selectedProvider != "none") {
                KiraTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    placeholder = stringResource(Res.string.settings_web_search_key_placeholder),
                    singleLine = true,
                    password = true,
                    textDirection = TextDirection.Ltr,
                    inputModifier = Modifier.testTag("settings.web-search.key"),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val canSave = when (selectedProvider) {
                    "none" -> true
                    "searxng" -> validSearxngUrl
                    else -> apiKey.trim().isNotEmpty() || (keyConfigured && selectedProvider == currentProvider)
                }
                if (hasExistingConfig) {
                    KiraButton(
                        text = stringResource(Res.string.settings_web_search_clear),
                        style = KiraButtonStyle.Secondary,
                        onClick = { onSave(null, "", null, false) },
                        modifier = Modifier.weight(1f).heightIn(min = 42.dp).testTag("settings.web-search.clear"),
                    )
                }
                KiraButton(
                    text = stringResource(Res.string.settings_web_search_save),
                    enabled = canSave,
                    onClick = {
                        val providerOut = selectedProvider.takeUnless { it == "none" }
                        onSave(
                            providerOut,
                            apiKey.trim(),
                            if (providerOut == "searxng") baseUrl.trim() else null,
                            providerOut == "searxng" && exclusiveMode,
                        )
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 42.dp).testTag("settings.web-search.save"),
                )
            }
        }
    }
}

@Composable
private fun BrowserSecretsVaultSheet(
    secrets: List<BrowserSecretItemUi>,
    onSave: (key: String, value: String, domain: String) -> Unit,
    onDelete: (key: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = Kira.colors
    var keyDraft by remember { mutableStateOf("") }
    var domainDraft by remember { mutableStateOf("") }
    var valueDraft by remember { mutableStateOf("") }
    KiraSheet(onDismiss = onDismiss, preferHalfHeight = false, modifier = Modifier.testTag("settings.browser.secrets.sheet")) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(Res.string.browser_secrets_title),
                    style = Kira.typography.title,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = close,
                    sizeDp = 32,
                )
            }
            Text(
                text = stringResource(Res.string.browser_secrets_subtitle),
                style = Kira.typography.caption,
                color = colors.onSurfaceVariant,
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                KiraTextField(
                    value = keyDraft,
                    onValueChange = { keyDraft = it },
                    placeholder = stringResource(Res.string.browser_secrets_key_label),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    inputModifier = Modifier.testTag("settings.browser.secrets.key"),
                )
                KiraTextField(
                    value = domainDraft,
                    onValueChange = { domainDraft = it },
                    placeholder = stringResource(Res.string.browser_secrets_domain_label),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    inputModifier = Modifier.testTag("settings.browser.secrets.domain"),
                )
                KiraTextField(
                    value = valueDraft,
                    onValueChange = { valueDraft = it },
                    placeholder = stringResource(Res.string.browser_secrets_value_label),
                    singleLine = true,
                    password = true,
                    modifier = Modifier.fillMaxWidth(),
                    inputModifier = Modifier.testTag("settings.browser.secrets.value"),
                )
                KiraButton(
                    text = stringResource(Res.string.browser_secrets_add),
                    icon = KiraIconKind.LOCK,
                    enabled = keyDraft.trim().isNotEmpty() && valueDraft.isNotEmpty(),
                    onClick = {
                        onSave(keyDraft.trim(), valueDraft, domainDraft.trim())
                        keyDraft = ""
                        domainDraft = ""
                        valueDraft = ""
                    },
                    modifier = Modifier.fillMaxWidth().testTag("settings.browser.secrets.save"),
                )
            }
            KiraDivider()
            if (secrets.isEmpty()) {
                Text(
                    text = stringResource(Res.string.browser_secrets_empty),
                    style = Kira.typography.body,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    secrets.forEach { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings.browser.secrets.item.${item.key}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = item.key,
                                    style = Kira.typography.label.copy(fontFamily = FontFamily.Monospace),
                                    color = colors.onSurface,
                                )
                                if (item.domain.isNotBlank()) {
                                    Text(
                                        text = item.domain,
                                        style = Kira.typography.caption,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                            KiraCircleIconButton(
                                icon = KiraIconKind.DELETE,
                                contentDescriptionText = item.key,
                                onClick = { onDelete(item.key) },
                                sizeDp = 32,
                                modifier = Modifier.testTag("settings.browser.secrets.delete.${item.key}"),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun settingsContextSizeLabel(key: String): String = when (key.lowercase()) {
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
