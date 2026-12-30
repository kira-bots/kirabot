@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.browser_secrets_add
import dev.kira.ui.designsystem.resources.browser_secrets_domain_label
import dev.kira.ui.designsystem.resources.browser_secrets_empty
import dev.kira.ui.designsystem.resources.browser_secrets_key_label
import dev.kira.ui.designsystem.resources.browser_secrets_subtitle
import dev.kira.ui.designsystem.resources.browser_secrets_title
import dev.kira.ui.designsystem.resources.browser_secrets_value_label
import dev.kira.ui.designsystem.resources.close
import dev.kira.ui.designsystem.resources.settings_chat_naming_auto_subtitle
import dev.kira.ui.designsystem.resources.settings_chat_naming_auto_title
import dev.kira.ui.designsystem.resources.settings_chat_naming_model
import dev.kira.ui.designsystem.resources.settings_chat_naming_rules_placeholder
import dev.kira.ui.designsystem.resources.settings_chat_naming_rules_save
import dev.kira.ui.designsystem.resources.settings_chat_naming_rules_saved
import dev.kira.ui.designsystem.resources.settings_chat_naming_rules_subtitle
import dev.kira.ui.designsystem.resources.settings_chat_naming_rules_title
import dev.kira.ui.designsystem.resources.settings_chat_naming_sheet_title
import dev.kira.ui.designsystem.resources.settings_debug_sink_dropped_fmt
import dev.kira.ui.designsystem.resources.settings_debug_sink_save
import dev.kira.ui.designsystem.resources.settings_debug_sink_sent_fmt
import dev.kira.ui.designsystem.resources.settings_debug_sink_subtitle
import dev.kira.ui.designsystem.resources.settings_debug_sink_title
import dev.kira.ui.designsystem.resources.settings_debug_sink_token_label
import dev.kira.ui.designsystem.resources.settings_debug_sink_upload_now
import dev.kira.ui.designsystem.resources.settings_debug_sink_url_label
import dev.kira.ui.designsystem.resources.settings_debug_sink_url_placeholder
import dev.kira.ui.designsystem.resources.settings_no_models_available
import dev.kira.ui.designsystem.resources.settings_notif_sound_ringtone
import dev.kira.ui.designsystem.resources.settings_notif_sound_standard
import dev.kira.ui.designsystem.resources.settings_notif_sound_subtitle
import dev.kira.ui.designsystem.resources.settings_notif_sound_title
import dev.kira.ui.designsystem.resources.settings_push_advanced_toggle
import dev.kira.ui.designsystem.resources.settings_push_builtin_active
import dev.kira.ui.designsystem.resources.settings_push_needs_apns
import dev.kira.ui.designsystem.resources.settings_push_needs_relay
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
import dev.kira.ui.designsystem.resources.settings_web_search_clear
import dev.kira.ui.designsystem.resources.settings_web_search_exclusive_subtitle
import dev.kira.ui.designsystem.resources.settings_web_search_exclusive_title
import dev.kira.ui.designsystem.resources.settings_web_search_key_placeholder
import dev.kira.ui.designsystem.resources.settings_web_search_provider_none
import dev.kira.ui.designsystem.resources.settings_web_search_save
import dev.kira.ui.designsystem.resources.settings_web_search_searxng
import dev.kira.ui.designsystem.resources.settings_web_search_searxng_hint
import dev.kira.ui.designsystem.resources.settings_web_search_subtitle
import dev.kira.ui.designsystem.resources.settings_web_search_title
import dev.kira.ui.designsystem.resources.settings_web_search_url_placeholder
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

private val SettingsPickerRowShape = RoundedCornerShape(14.dp)

@Composable
internal fun SettingsModelPickerSheet(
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
                    Text(title, style = Kira.typography.title, color = colors.onSurface, modifier = Modifier.semantics { heading() })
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
                        item(key = "auto", contentType = "model-option") {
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
                    items(options, key = { it.key }, contentType = { "model-option" }) { opt ->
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
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(SettingsPickerRowShape)
            .background(if (selected) colors.accent.copy(alpha = 0.12f) else colors.surfaceVariant)
            .then(if (selected) Modifier.border(1.dp, colors.accent.copy(alpha = 0.72f), SettingsPickerRowShape) else Modifier)
            .kiraClickable(shape = SettingsPickerRowShape, role = Role.RadioButton, selectedState = selected, onClick = onClick)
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
internal fun SettingsChatNamingSheet(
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
            KiraCard {
                SettingsGroupRow(
                    title = stringResource(Res.string.settings_chat_naming_model),
                    subtitle = modelLabel,
                    icon = KiraIconKind.EDIT,
                    badgeTint = colors.warning,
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
internal fun SettingsPushNotificationsSheet(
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
            KiraCard {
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
            KiraCard {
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
            KiraCard {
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
internal fun SettingsDebugSinkSheet(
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
            KiraCard {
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
internal fun SettingsWebSearchSheet(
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
internal fun BrowserSecretsVaultSheet(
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
