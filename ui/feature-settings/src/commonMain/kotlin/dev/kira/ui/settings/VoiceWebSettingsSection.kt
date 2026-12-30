package dev.kira.ui.settings

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.browser_secrets_saved_count
import dev.kira.ui.designsystem.resources.browser_secrets_subtitle
import dev.kira.ui.designsystem.resources.browser_secrets_title
import dev.kira.ui.designsystem.resources.settings_browser_full_autonomy_subtitle
import dev.kira.ui.designsystem.resources.settings_browser_full_autonomy_title
import dev.kira.ui.designsystem.resources.settings_live_voice_model
import dev.kira.ui.designsystem.resources.settings_no_models_available
import dev.kira.ui.designsystem.resources.settings_transcription_model
import dev.kira.ui.designsystem.resources.settings_web_search_default
import dev.kira.ui.designsystem.resources.settings_web_search_provider_plus_open_web
import dev.kira.ui.designsystem.resources.settings_web_search_title
import dev.kira.ui.designsystem.resources.voice_direct_send_subtitle
import dev.kira.ui.designsystem.resources.voice_direct_send_title
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.voiceWebSettingsSection(
    state: SettingsScreenState,
    onOpenSheet: (String) -> Unit,
    onToggleVoiceDirectSend: (Boolean) -> Unit,
    hasWebSearchConfig: Boolean,
    onToggleBrowserFullAutonomy: ((Boolean) -> Unit)?,
    hasBrowserSecrets: Boolean,
    onDownloadOfflinePack: (String) -> Unit,
    onToggleOfflinePack: (String, Boolean) -> Unit,
    onRemoveOfflinePack: (String) -> Unit,
) {
    item(key = "voice-web-card", contentType = "settings-card") {
        val colors = Kira.colors
        KiraCard {
            SettingsGroupRow(
                title = stringResource(Res.string.settings_live_voice_model),
                subtitle = state.liveVoiceModel ?: stringResource(Res.string.settings_no_models_available),
                icon = KiraIconKind.VOICE,
                badgeTint = colors.accent,
                onClick = { onOpenSheet("live_voice") },
                modifier = Modifier.testTag("settings.live-voice-model"),
            )
            KiraDivider()
            SettingsGroupRow(
                title = stringResource(Res.string.settings_transcription_model),
                subtitle = state.transcriptionModel ?: stringResource(Res.string.settings_no_models_available),
                icon = KiraIconKind.MIC,
                badgeTint = colors.primary,
                onClick = { onOpenSheet("transcription") },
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
            if (hasWebSearchConfig) {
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
                SettingsGroupRow(
                    title = stringResource(Res.string.settings_web_search_title),
                    subtitle = webSub,
                    icon = KiraIconKind.GLOBE,
                    badgeTint = colors.success,
                    onClick = { onOpenSheet("web_search") },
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
            if (hasBrowserSecrets) {
                KiraDivider()
                SettingsGroupRow(
                    title = stringResource(Res.string.browser_secrets_title),
                    subtitle = if (state.browserSecrets.isEmpty()) {
                        stringResource(Res.string.browser_secrets_subtitle)
                    } else {
                        stringResource(Res.string.browser_secrets_saved_count, state.browserSecrets.size)
                    },
                    icon = KiraIconKind.LOCK,
                    badgeTint = colors.warning,
                    onClick = { onOpenSheet("browser_secrets") },
                    modifier = Modifier.testTag("settings.browser.secrets"),
                )
            }
        }
    }
    if (state.offlinePacks.isNotEmpty()) {
        item(key = "offline-packs", contentType = "offline-packs") {
            OfflinePacksSection(
                packs = state.offlinePacks,
                onDownload = onDownloadOfflinePack,
                onToggleEnabled = onToggleOfflinePack,
                onRemove = onRemoveOfflinePack,
            )
        }
    }
}
