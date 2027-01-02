@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.settings_autonomy_granular_heading
import dev.kira.ui.designsystem.resources.settings_autonomy_master_override_hint
import dev.kira.ui.designsystem.resources.settings_autonomy_master_subtitle
import dev.kira.ui.designsystem.resources.settings_autonomy_master_title
import dev.kira.ui.designsystem.resources.settings_autonomy_mode_ask
import dev.kira.ui.designsystem.resources.settings_autonomy_mode_full
import dev.kira.ui.designsystem.resources.settings_autonomy_mode_readonly
import dev.kira.ui.designsystem.resources.settings_autonomy_policy_browser
import dev.kira.ui.designsystem.resources.settings_autonomy_policy_exec
import dev.kira.ui.designsystem.resources.settings_autonomy_policy_routine_agent
import dev.kira.ui.designsystem.resources.settings_autonomy_policy_script_patch
import dev.kira.ui.designsystem.resources.settings_autonomy_policy_script_run
import dev.kira.ui.designsystem.resources.settings_autonomy_policy_webhook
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
import dev.kira.ui.designsystem.resources.settings_execution_revoke_keys
import dev.kira.ui.designsystem.resources.settings_execution_revoke_subtitle
import dev.kira.ui.designsystem.resources.settings_execution_security_section
import dev.kira.ui.designsystem.resources.settings_execution_sync_ephemeral
import dev.kira.ui.designsystem.resources.settings_execution_sync_keep
import dev.kira.ui.designsystem.resources.settings_execution_sync_now
import dev.kira.ui.designsystem.resources.settings_execution_sync_policy_subtitle
import dev.kira.ui.designsystem.resources.settings_execution_sync_policy_title
import dev.kira.ui.designsystem.resources.settings_execution_threshold_label_fmt
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.executionSyncSettingsSection(
    state: SettingsScreenState,
    onSelectTurnExecutionMode: (String) -> Unit,
    onSelectPrimaryExecutionDaemon: (String?) -> Unit,
    onSelectOfflineFallbackPolicy: (String) -> Unit,
    onSelectChatSyncPolicy: (String) -> Unit,
    onSelectBackgroundTurnNotifyPolicy: (String) -> Unit,
    onSelectBackgroundTurnNotifyThresholdSecs: (Int) -> Unit,
    onSyncDaemonChatsNow: () -> Unit,
    onRequestRevokeExecutionKeys: () -> Unit,
    onToggleFullAutonomyMaster: (Boolean) -> Unit = {},
    onSelectGranularAutonomyPolicy: (policyKey: String, mode: String) -> Unit = { _, _ -> },
) {
    item(key = "execution-autonomy-master-card", contentType = "settings-card") {
        val colors = Kira.colors
        val threeWayModes = listOf(
            "full" to stringResource(Res.string.settings_autonomy_mode_full),
            "ask" to stringResource(Res.string.settings_autonomy_mode_ask),
            "readonly" to stringResource(Res.string.settings_autonomy_mode_readonly),
        )
        val twoWayModes = listOf(
            "full" to stringResource(Res.string.settings_autonomy_mode_full),
            "ask" to stringResource(Res.string.settings_autonomy_mode_ask),
        )
        KiraCard {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SettingsToggleRow(
                    title = stringResource(Res.string.settings_autonomy_master_title),
                    subtitle = stringResource(Res.string.settings_autonomy_master_subtitle),
                    checked = state.fullAutonomyMaster,
                    onCheckedChange = onToggleFullAutonomyMaster,
                    testTag = "settings.autonomy.full-master",
                )
                KiraDivider()
                Text(
                    text = stringResource(Res.string.settings_autonomy_granular_heading),
                    style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurfaceVariant,
                )
                if (state.fullAutonomyMaster) {
                    Text(
                        text = stringResource(Res.string.settings_autonomy_master_override_hint),
                        style = Kira.typography.caption,
                        color = colors.primary,
                        modifier = Modifier.testTag("settings.autonomy.master-override-hint"),
                    )
                }
                val granularRows = listOf(
                    Triple("exec", stringResource(Res.string.settings_autonomy_policy_exec), if (state.fullAutonomyMaster) "full" else state.execPolicy),
                    Triple("scriptRun", stringResource(Res.string.settings_autonomy_policy_script_run), if (state.fullAutonomyMaster) "full" else state.scriptRunPolicy),
                    Triple("scriptPatch", stringResource(Res.string.settings_autonomy_policy_script_patch), if (state.fullAutonomyMaster) "full" else state.scriptPatchPolicy),
                    Triple("browser", stringResource(Res.string.settings_autonomy_policy_browser), if (state.fullAutonomyMaster || state.browserFullAutonomy) "full" else "ask"),
                    Triple("webhook", stringResource(Res.string.settings_autonomy_policy_webhook), if (state.fullAutonomyMaster) "full" else state.webhookPolicy),
                    Triple("routineAgent", stringResource(Res.string.settings_autonomy_policy_routine_agent), if (state.fullAutonomyMaster) "full" else state.routineAgentPolicy),
                )
                val granularEnabled = !state.fullAutonomyMaster
                granularRows.forEach { (key, label, currentMode) ->
                    // Browser autonomy is backed by a boolean (Full / Ask) — keep its options honest.
                    val modes = if (key == "browser") twoWayModes else threeWayModes
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = label,
                            style = Kira.typography.caption,
                            color = colors.onSurface.copy(alpha = if (granularEnabled) 1f else 0.60f),
                        )
                        val idx = modes.indexOfFirst { it.first.equals(currentMode, ignoreCase = true) }.coerceAtLeast(0)
                        KiraSegmentedControl(
                            options = modes.map { it.second },
                            selectedIndex = idx,
                            onSelect = { sel -> onSelectGranularAutonomyPolicy(key, modes[sel].first) },
                            enabled = granularEnabled,
                            modifier = Modifier.fillMaxWidth().testTag("settings.autonomy.$key"),
                        )
                    }
                }
            }
        }
    }

    item(key = "execution-mode-card", contentType = "settings-card") {
        val colors = Kira.colors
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
        KiraCard {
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

    item(key = "execution-workspace-card", contentType = "settings-card") {
        val colors = Kira.colors
        KiraCard {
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

    item(key = "execution-sync-notify-card", contentType = "settings-card") {
        val colors = Kira.colors
        KiraCard {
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

    item(key = "execution-actions-card", contentType = "settings-card") {
        val colors = Kira.colors
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsSectionLabel(stringResource(Res.string.settings_execution_security_section))
            KiraCard {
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
                            onClick = onRequestRevokeExecutionKeys,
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
