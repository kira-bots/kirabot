@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.machines

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDialog
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPlainIconButton
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraProgress
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.LocalKiraOverlayInsets
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.resources.automations_entry_open
import dev.kira.ui.designsystem.resources.automations_entry_summary_fmt
import dev.kira.ui.designsystem.resources.automations_title
import dev.kira.ui.designsystem.resources.daemon_reconnecting
import dev.kira.ui.designsystem.resources.daemon_relay_advanced_toggle
import dev.kira.ui.designsystem.resources.daemon_relay_builtin_active
import dev.kira.ui.designsystem.resources.daemon_update_connection
import dev.kira.ui.designsystem.resources.daemon_update_connection_subtitle
import dev.kira.ui.designsystem.resources.daemon_update_connection_title
import dev.kira.ui.designsystem.resources.daemon_update_relay_label
import dev.kira.ui.designsystem.resources.daemon_update_relay_placeholder
import dev.kira.ui.designsystem.resources.daemon_update_save_reconnect
import dev.kira.ui.designsystem.resources.daemon_ssh_password
import dev.kira.ui.designsystem.resources.daemon_ssh_username
import dev.kira.ui.designsystem.resources.daemon_badge_direct
import dev.kira.ui.designsystem.resources.daemon_badge_relay
import dev.kira.ui.designsystem.resources.machines_daemon_autonomy_off
import dev.kira.ui.designsystem.resources.machines_daemon_autonomy_on
import dev.kira.ui.designsystem.resources.daemon_badge_ssh_tunnel
import dev.kira.ui.designsystem.resources.daemon_reconnect
import dev.kira.ui.designsystem.resources.daemon_remove_message
import dev.kira.ui.designsystem.resources.daemon_remove_title
import dev.kira.ui.designsystem.resources.daemon_servers_heading
import dev.kira.ui.designsystem.resources.daemon_setup_title
import dev.kira.ui.designsystem.resources.daemon_status_offline
import dev.kira.ui.designsystem.resources.daemon_status_online
import dev.kira.ui.designsystem.resources.daemon_check_update
import dev.kira.ui.designsystem.resources.daemon_up_to_date
import dev.kira.ui.designsystem.resources.daemon_update_manual_hint
import dev.kira.ui.designsystem.resources.daemon_update_to_fmt
import dev.kira.ui.designsystem.resources.daemon_updated_fmt
import dev.kira.ui.designsystem.resources.daemon_updating
import dev.kira.ui.designsystem.resources.dismiss
import dev.kira.ui.designsystem.resources.workspaces_connect_action
import dev.kira.ui.designsystem.resources.workspaces_connect_daemon_desc
import dev.kira.ui.designsystem.resources.workspaces_connect_subtitle
import dev.kira.ui.designsystem.resources.workspaces_connect_t3_desc
import dev.kira.ui.designsystem.resources.workspaces_connect_title
import dev.kira.ui.designsystem.resources.machine_mode_readonly
import dev.kira.ui.designsystem.resources.machine_mode_supervised
import dev.kira.ui.designsystem.resources.machine_remove_named
import dev.kira.ui.designsystem.resources.machine_unquarantine
import dev.kira.ui.designsystem.resources.t3_status_connected
import dev.kira.ui.designsystem.resources.t3_status_signed_out
import dev.kira.ui.designsystem.resources.t3_status_unreachable
import dev.kira.ui.designsystem.resources.t3_status_incompatible
import dev.kira.ui.designsystem.resources.t3_status_identity_mismatch
import dev.kira.ui.designsystem.resources.machines_mode_read_only
import dev.kira.ui.designsystem.resources.machines_mode_supervised
import dev.kira.ui.designsystem.resources.machines_mode_full
import dev.kira.ui.designsystem.resources.done
import dev.kira.ui.designsystem.resources.thread_item_heading
import dev.kira.ui.designsystem.resources.thread_loading
import dev.kira.ui.designsystem.resources.thread_citation_missing
import dev.kira.ui.designsystem.resources.thread_raw_unavailable
import dev.kira.ui.designsystem.resources.thread_no_raw
import dev.kira.ui.designsystem.resources.thread_read_raw
import dev.kira.ui.designsystem.resources.thread_state_cancelled
import dev.kira.ui.designsystem.resources.thread_state_completed
import dev.kira.ui.designsystem.resources.thread_state_failed
import dev.kira.ui.designsystem.resources.thread_state_idle
import dev.kira.ui.designsystem.resources.thread_state_interrupted
import dev.kira.ui.designsystem.resources.thread_state_preparing
import dev.kira.ui.designsystem.resources.thread_state_queued
import dev.kira.ui.designsystem.resources.thread_state_rolled_back
import dev.kira.ui.designsystem.resources.thread_state_running
import dev.kira.ui.designsystem.resources.thread_state_starting
import dev.kira.ui.designsystem.resources.thread_state_unknown
import dev.kira.ui.designsystem.resources.thread_state_unknown_with_token
import dev.kira.ui.designsystem.resources.thread_state_waiting
import dev.kira.ui.designsystem.resources.active_threads
import dev.kira.ui.designsystem.resources.connect_a_mac_or_linux_workstation
import dev.kira.ui.designsystem.resources.machines_connected_count
import dev.kira.ui.designsystem.resources.no_workspaces_paired_yet
import dev.kira.ui.designsystem.resources.refresh
import dev.kira.ui.designsystem.resources.remote_coding_computers_and_active_agent
import dev.kira.ui.designsystem.resources.remove
import dev.kira.ui.designsystem.resources.tap_what_changed_for_a_cited
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraSpacing
import org.jetbrains.compose.resources.stringResource

@Immutable
data class DaemonServerUi(
    val id: String,
    val label: String,
    val endpointUrl: String,
    val status: String,
    val version: String = "",
    val osArch: String = "",
    val viaSshTunnel: Boolean = false,
    /** `"direct"`, `"relay"`, `"ssh_tunnel"`, or `"offline"`. */
    val transportMode: String = "",
    /** Latest official GitHub release version when newer than [version] (e.g. `"0.2.2"`). */
    val availableUpdateVersion: String? = null,
    val updating: Boolean = false,
    val reconnecting: Boolean = false,
    /** Concise last transport/auth failure reason when offline or failing. */
    val lastError: String? = null,
    /** Saved Kira Link Relay URL for this daemon, if configured. */
    val relayUrl: String = "",
    /** Status token (`"up_to_date"`, `"updated:<ver>"`, `"manual_upgrade"`, or error detail). */
    val updateStatus: String? = null,
    /** Whether Full Autonomous Mode is active for this workspace daemon (Section 1.2). */
    val fullAutonomy: Boolean = false,
)

@Immutable
data class MachineUi(
    val id: String,
    val label: String,
    val endpointUrl: String,
    val status: String,
    val modeLimit: String,
    val threadCount: Int,
    val quarantined: Boolean = false,
)

@Immutable
data class T3ThreadUi(
    val machineId: String,
    val threadId: String,
    val title: String,
    val status: String,
    val citedDeltaBullets: List<String> = emptyList(),
)

@Immutable
data class T3RawItemUi(val position: Long, val role: String, val text: String)

private data class RawSelection(val machineId: String, val threadId: String, val position: Long? = null)

private val citation = Regex("""^\s*[-•]?\s*\[pos:(\d+)\]""")
private val wirePreviewPrefix = Regex("""^\[pos:\d+\]\s*(?:\([^)]+\):?\s*)?""")

@Immutable
data class MachinesScreenState(
    val machines: List<MachineUi> = emptyList(),
    val threads: List<T3ThreadUi> = emptyList(),
    val daemons: List<DaemonServerUi> = emptyList(),
    val activeAutomationCount: Int = 0,
    val savedScriptCount: Int = 0,
)

/** Clean workflow-oriented Coding Workspaces & Active Threads monitor (T-R1-UI-07). */
@Composable
fun MachinesScreen(
    state: MachinesScreenState,
    onAddMachine: () -> Unit,
    onRefreshMachine: (String) -> Unit,
    onSummarizeThread: (machineId: String, threadId: String) -> Unit,
    onRemoveMachine: (String) -> Unit,
    modifier: Modifier = Modifier,
    readThreadItems: suspend (machineId: String, threadId: String) -> List<T3RawItemUi> = { _, _ -> emptyList() },
    onUnquarantineMachine: ((String) -> Unit)? = null,
    onSetModeLimit: ((machineId: String, modeLimit: String) -> Unit)? = null,
    onAddDaemon: (() -> Unit)? = null,
    onRefreshDaemon: ((String) -> Unit)? = null,
    onRemoveDaemon: ((String) -> Unit)? = null,
    onCheckDaemonUpdate: ((String) -> Unit)? = null,
    onUpdateDaemon: ((String) -> Unit)? = null,
    onUpdateDaemonConnection: ((daemonId: String, sshUsername: String?, sshPassword: String?, relayUrl: String?) -> Unit)? = null,
    onToggleDaemonFullAutonomy: ((daemonId: String, enabled: Boolean) -> Unit)? = null,
    onOpenAutomations: (() -> Unit)? = null,
) {
    val strings = LocalKiraStrings.current
    var reading by remember { mutableStateOf<RawSelection?>(null) }
    var machineToRemove by remember { mutableStateOf<String?>(null) }
    var daemonToRemove by remember { mutableStateOf<String?>(null) }
    var daemonToEditConnection by remember { mutableStateOf<DaemonServerUi?>(null) }
    var showConnectChooser by remember { mutableStateOf(false) }
    var pendingConnectAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val chooserScope = rememberCoroutineScope()
    val overlay = LocalKiraOverlayInsets.current
    val totalPairedCount = state.machines.size + state.daemons.size
    val onlineCount = state.machines.count { it.status == "connected" } +
        state.daemons.count { it.status == "online" || it.status == "connected" }
    Box(
        modifier = modifier.fillMaxSize().testTag("machines.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(
                start = KiraSpacing.l,
                end = KiraSpacing.l,
                top = overlay.calculateTopPadding() + KiraSpacing.xs,
                bottom = overlay.calculateBottomPadding() + KiraSpacing.xl + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "machines-header", contentType = "machines-header") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (totalPairedCount == 0) {
                            stringResource(Res.string.remote_coding_computers_and_active_agent)
                        } else {
                            stringResource(Res.string.machines_connected_count, onlineCount, state.threads.size)
                        },
                        style = Kira.typography.body,
                        color = Kira.colors.onSurfaceVariant,
                    )
                    KiraPrimaryPillButton(
                        text = if (onAddDaemon != null) {
                            stringResource(Res.string.workspaces_connect_action)
                        } else {
                            strings.addMachine
                        },
                        icon = KiraIconKind.PLUS,
                        onClick = {
                            if (onAddDaemon != null) showConnectChooser = true else onAddMachine()
                        },
                        modifier = Modifier.testTag("machines.add"),
                    )
                }
            }

            if (onOpenAutomations != null) {
                item(key = "automations-hub-entry", contentType = "automations-entry") {
                    KiraCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .kiraClickable(role = Role.Button, onClick = onOpenAutomations)
                            .testTag("machines.automations-hub"),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            KiraVectorIcon(
                                kind = KiraIconKind.TERMINAL,
                                tint = Kira.colors.primary,
                                size = 20.dp,
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(Res.string.automations_title),
                                    style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                    color = Kira.colors.onSurface,
                                )
                                Text(
                                    text = stringResource(
                                        Res.string.automations_entry_summary_fmt,
                                        state.activeAutomationCount,
                                        state.savedScriptCount,
                                    ),
                                    style = Kira.typography.caption,
                                    color = Kira.colors.onSurfaceVariant,
                                )
                            }
                            KiraStatusPill(
                                text = stringResource(Res.string.automations_entry_open),
                                tone = if (state.activeAutomationCount > 0) KiraPillTone.SUCCESS else KiraPillTone.ACCENT,
                                showDot = state.activeAutomationCount > 0,
                            )
                        }
                    }
                }
            }

            if (state.daemons.isNotEmpty()) {
                item(key = "daemons-header", contentType = "section-header") {
                    KiraSectionHeader(title = stringResource(Res.string.daemon_servers_heading))
                }
                itemsIndexed(state.daemons, key = { _, d -> "daemon:${d.id}" }, contentType = { _, _ -> "daemon-card" }) { _, d ->
                    val isOnline = d.status == "online" || d.status == "connected"
                    val statusTone = if (isOnline) KiraPillTone.SUCCESS else KiraPillTone.WARNING
                    val statusLabel = if (isOnline) {
                        stringResource(Res.string.daemon_status_online)
                    } else {
                        stringResource(Res.string.daemon_status_offline)
                    }
                    val transportBadge: Pair<String, KiraPillTone>? = when {
                        d.transportMode == "relay" -> stringResource(Res.string.daemon_badge_relay) to KiraPillTone.ACCENT
                        d.transportMode == "relay_offline" || d.relayUrl.isNotBlank() ->
                            stringResource(Res.string.daemon_badge_relay) to (if (isOnline) KiraPillTone.ACCENT else KiraPillTone.NEUTRAL)
                        d.transportMode == "ssh_tunnel" || d.viaSshTunnel ->
                            stringResource(Res.string.daemon_badge_ssh_tunnel) to (if (isOnline) KiraPillTone.ACCENT else KiraPillTone.NEUTRAL)
                        d.transportMode == "direct" && isOnline -> stringResource(Res.string.daemon_badge_direct) to KiraPillTone.NEUTRAL
                        else -> null
                    }
                    KiraCard(
                        modifier = Modifier.fillMaxWidth().testTag("machines.daemon.${d.id}"),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            KiraVectorIcon(kind = KiraIconKind.MACHINES, tint = Kira.colors.primary, size = 21.dp)
                            Text(
                                text = d.label.ifBlank { d.id },
                                style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                                color = Kira.colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            KiraStatusPill(statusLabel, tone = statusTone, showDot = true)
                        }
                        if (transportBadge != null || d.version.isNotBlank() || d.osArch.isNotBlank()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                transportBadge?.let { (label, tone) ->
                                    KiraStatusPill(label, tone = tone, showDot = true)
                                }
                                val sysMeta = listOfNotNull(
                                    d.version.takeIf { it.isNotBlank() }?.let { "v$it" },
                                    d.osArch.takeIf { it.isNotBlank() },
                                ).joinToString(" · ")
                                if (sysMeta.isNotEmpty()) {
                                    Text(
                                        text = sysMeta,
                                        style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                        color = Kira.colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (d.endpointUrl.isNotBlank()) {
                            Text(
                                text = d.endpointUrl,
                                style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                color = Kira.colors.onSurfaceVariant.copy(alpha = 0.85f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (!isOnline && !d.lastError.isNullOrBlank()) {
                            Text(
                                text = d.lastError,
                                style = Kira.typography.caption,
                                color = Kira.colors.warning,
                                modifier = Modifier.testTag("machines.daemon.error.${d.id}"),
                            )
                        }
                        if (d.updating) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.testTag("machines.daemon.updating.${d.id}"),
                            ) {
                                KiraProgress(modifier = Modifier.size(14.dp))
                                Text(
                                    text = stringResource(Res.string.daemon_updating),
                                    style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                    color = Kira.colors.primary,
                                )
                            }
                        } else if (!d.updateStatus.isNullOrBlank()) {
                            val statusText = when {
                                d.updateStatus == "up_to_date" -> stringResource(Res.string.daemon_up_to_date)
                                d.updateStatus == "manual_upgrade" -> stringResource(Res.string.daemon_update_manual_hint)
                                d.updateStatus.startsWith("updated:") -> stringResource(
                                    Res.string.daemon_updated_fmt,
                                    d.updateStatus.removePrefix("updated:"),
                                )
                                else -> d.updateStatus
                            }
                            val statusColor = when {
                                d.updateStatus == "up_to_date" || d.updateStatus.startsWith("updated:") -> Kira.colors.success
                                d.updateStatus == "manual_upgrade" -> Kira.colors.warning
                                else -> Kira.colors.danger
                            }
                            Text(
                                text = statusText,
                                style = Kira.typography.caption,
                                color = statusColor,
                                modifier = Modifier.testTag("machines.daemon.update-status.${d.id}"),
                            )
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (onToggleDaemonFullAutonomy != null) {
                                KiraChip(
                                    label = stringResource(
                                        if (d.fullAutonomy) Res.string.machines_daemon_autonomy_on else Res.string.machines_daemon_autonomy_off,
                                    ),
                                    selected = d.fullAutonomy,
                                    onClick = { onToggleDaemonFullAutonomy(d.id, !d.fullAutonomy) },
                                    modifier = Modifier.testTag("machines.daemon.autonomy.${d.id}"),
                                )
                            }
                            if (isOnline && !d.availableUpdateVersion.isNullOrBlank() && onUpdateDaemon != null) {
                                KiraButton(
                                    text = stringResource(Res.string.daemon_update_to_fmt, d.availableUpdateVersion),
                                    onClick = { onUpdateDaemon(d.id) },
                                    icon = KiraIconKind.DOWNLOAD,
                                    enabled = !d.updating,
                                    style = KiraButtonStyle.Primary,
                                    modifier = Modifier.testTag("machines.daemon.update.${d.id}"),
                                )
                            } else if (isOnline && onCheckDaemonUpdate != null) {
                                KiraButton(
                                    text = stringResource(Res.string.daemon_check_update),
                                    onClick = { onCheckDaemonUpdate(d.id) },
                                    icon = KiraIconKind.DOWNLOAD,
                                    enabled = !d.updating,
                                    style = KiraButtonStyle.Secondary,
                                    modifier = Modifier.testTag("machines.daemon.check-update.${d.id}"),
                                )
                            }
                            if (onRefreshDaemon != null) {
                                KiraButton(
                                    text = stringResource(
                                        when {
                                            d.reconnecting -> Res.string.daemon_reconnecting
                                            isOnline -> Res.string.refresh
                                            else -> Res.string.daemon_reconnect
                                        },
                                    ),
                                    onClick = { onRefreshDaemon(d.id) },
                                    icon = KiraIconKind.REFRESH,
                                    busy = d.reconnecting,
                                    enabled = !d.updating && !d.reconnecting,
                                    style = if (isOnline) KiraButtonStyle.Secondary else KiraButtonStyle.Primary,
                                    modifier = Modifier.testTag("machines.daemon.refresh.${d.id}"),
                                )
                            }
                            if (!isOnline && onUpdateDaemonConnection != null) {
                                KiraButton(
                                    text = stringResource(Res.string.daemon_update_connection),
                                    onClick = { daemonToEditConnection = d },
                                    icon = KiraIconKind.LOCK,
                                    enabled = !d.updating && !d.reconnecting,
                                    style = KiraButtonStyle.Secondary,
                                    modifier = Modifier.testTag("machines.daemon.credentials.${d.id}"),
                                )
                            }
                            if (onRemoveDaemon != null) {
                                KiraPlainIconButton(
                                    contentDescription = stringResource(Res.string.machine_remove_named, d.label),
                                    onClick = { daemonToRemove = d.id },
                                    modifier = Modifier.size(44.dp).testTag("machines.daemon.remove.${d.id}"),
                                ) {
                                    KiraVectorIcon(kind = KiraIconKind.DELETE, tint = Kira.colors.onSurfaceVariant, size = 16.dp)
                                }
                            }
                        }
                    }
                }
            }

            if (state.machines.isEmpty() && state.daemons.isEmpty()) {
                item(key = "machines-empty", contentType = "empty-state") {
                    KiraEmptyState(
                        title = stringResource(Res.string.no_workspaces_paired_yet),
                        subtitle = stringResource(Res.string.connect_a_mac_or_linux_workstation),
                        icon = KiraIconKind.MACHINES,
                    )
                }
            } else if (state.machines.isNotEmpty()) {
                itemsIndexed(state.machines, key = { _, m -> "machine:${m.id}" }, contentType = { _, _ -> "machine-card" }) { _, m ->
                    val statusTone = when (m.status) {
                        "connected" -> KiraPillTone.SUCCESS
                        "identity_mismatch", "incompatible" -> KiraPillTone.DANGER
                        else -> KiraPillTone.WARNING
                    }
                    val modeTone = if (m.modeLimit == "full_access") KiraPillTone.DANGER else KiraPillTone.NEUTRAL
                    KiraCard(modifier = Modifier.testTag("machines.item.${m.id}")) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = m.label,
                                style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                                color = Kira.colors.onSurface,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                KiraStatusPill(machineStatusLabel(m.status), tone = statusTone, showDot = true)
                                KiraStatusPill(machineModeLabel(m.modeLimit), tone = modeTone)
                            }
                        }
                        Text(
                            text = m.endpointUrl,
                            style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                            color = Kira.colors.onSurfaceVariant,
                        )
                        if (onSetModeLimit != null && !m.quarantined) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                KiraChip(
                                    label = stringResource(Res.string.machine_mode_readonly),
                                    selected = m.modeLimit == "read_only",
                                    onClick = { onSetModeLimit(m.id, "read_only") },
                                    modifier = Modifier.testTag("machines.mode.${m.id}.read_only"),
                                )
                                KiraChip(
                                    label = stringResource(Res.string.machine_mode_supervised),
                                    selected = m.modeLimit == "supervised",
                                    onClick = { onSetModeLimit(m.id, "supervised") },
                                    modifier = Modifier.testTag("machines.mode.${m.id}.supervised"),
                                )
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (m.quarantined && onUnquarantineMachine != null) {
                                KiraButton(
                                    text = stringResource(Res.string.machine_unquarantine),
                                    onClick = { onUnquarantineMachine(m.id) },
                                    style = KiraButtonStyle.Primary,
                                    modifier = Modifier.testTag("machines.unquarantine.${m.id}"),
                                )
                            }
                            KiraButton(stringResource(Res.string.refresh), onClick = { onRefreshMachine(m.id) }, icon = KiraIconKind.REFRESH, style = KiraButtonStyle.Secondary)
                            KiraPlainIconButton(
                                contentDescription = stringResource(Res.string.machine_remove_named, m.label),
                                onClick = { machineToRemove = m.id },
                                modifier = Modifier.size(44.dp).testTag("machines.remove.${m.id}"),
                            ) {
                                KiraVectorIcon(kind = KiraIconKind.DELETE, tint = Kira.colors.onSurfaceVariant, size = 16.dp)
                            }
                        }
                    }
                }
            }

            if (state.threads.isNotEmpty()) {
                item(key = "threads-header", contentType = "section-header") {
                    KiraSectionHeader(
                        title = stringResource(Res.string.active_threads),
                        subtitle = stringResource(Res.string.tap_what_changed_for_a_cited),
                    )
                }
                itemsIndexed(state.threads, key = { _, t -> "${t.machineId}:${t.threadId}" }, contentType = { _, _ -> "thread-card" }) { idx, t ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("machines.thread.${t.threadId}")
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = t.title.ifBlank { t.threadId },
                                style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                                color = Kira.colors.onSurface,
                            )
                            KiraStatusPill(
                                threadStatusLabel(t.status),
                                tone = KiraPillTone.ACCENT,
                                showDot = true,
                                modifier = Modifier.width(IntrinsicSize.Max),
                            )
                        }
                        t.citedDeltaBullets.forEach { bullet ->
                            val position = citation.find(bullet)?.groupValues?.get(1)?.toLongOrNull()
                            val trimmed = bullet.trimStart('-', '•', ' ')
                            val displayText = trimmed.replaceFirst(wirePreviewPrefix, "").trim().ifBlank { trimmed }
                            val readRaw = stringResource(Res.string.thread_read_raw)
                            Text(
                                text = displayText,
                                style = Kira.typography.body.copy(textDirection = TextDirection.Content),
                                color = Kira.colors.onSurface,
                                modifier = if (position == null) Modifier else Modifier.fillMaxWidth()
                                    .testTag("machines.citation.${t.threadId}.$position")
                                    .clickable(onClickLabel = readRaw, role = Role.Button) {
                                        reading = RawSelection(t.machineId, t.threadId, position)
                                    }.heightIn(min = 48.dp).padding(vertical = 8.dp),
                            )
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            KiraButton(
                                text = strings.whatChanged,
                                onClick = { onSummarizeThread(t.machineId, t.threadId) },
                                style = KiraButtonStyle.Secondary,
                            )
                            KiraButton(
                                text = stringResource(Res.string.thread_read_raw),
                                onClick = { reading = RawSelection(t.machineId, t.threadId) },
                                style = KiraButtonStyle.Secondary,
                                modifier = Modifier.testTag("machines.thread.raw.${t.threadId}"),
                            )
                        }
                        if (idx < state.threads.lastIndex) {
                            Spacer(Modifier.height(4.dp))
                            KiraDivider()
                        }
                    }
                }
            }

            item(key = "machines-bottom-spacer", contentType = "spacer") { Spacer(Modifier.height(8.dp)) }
        }
    }
    if (showConnectChooser && onAddDaemon != null) {
        KiraSheet(
            onDismiss = {
                showConnectChooser = false
                val action = pendingConnectAction
                pendingConnectAction = null
                if (action != null) {
                    // Wait for UIKit's UISheetPresentationController dismissal animation to finish before presenting the next sheet.
                    chooserScope.launch {
                        delay(260)
                        action()
                    }
                }
            },
            modifier = Modifier.testTag("machines.connect.sheet"),
        ) { close ->
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(Res.string.workspaces_connect_title),
                            style = Kira.typography.title,
                            color = Kira.colors.onSurface,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = stringResource(Res.string.workspaces_connect_subtitle),
                            style = Kira.typography.caption,
                            color = Kira.colors.onSurfaceVariant,
                        )
                    }
                    KiraCircleIconButton(
                        icon = KiraIconKind.CLOSE,
                        contentDescriptionText = stringResource(Res.string.dismiss),
                        onClick = close,
                        sizeDp = 32,
                    )
                }
                KiraCard(
                    onClick = {
                        pendingConnectAction = onAddDaemon
                        close()
                    },
                    modifier = Modifier.testTag("machines.add_daemon"),
                ) {
                    Text(
                        text = stringResource(Res.string.daemon_setup_title),
                        style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                        color = Kira.colors.onSurface,
                    )
                    Text(
                        text = stringResource(Res.string.workspaces_connect_daemon_desc),
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
                }
                KiraCard(
                    onClick = {
                        pendingConnectAction = onAddMachine
                        close()
                    },
                    modifier = Modifier.testTag("machines.add_t3"),
                ) {
                    Text(
                        text = strings.addMachine,
                        style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                        color = Kira.colors.onSurface,
                    )
                    Text(
                        text = stringResource(Res.string.workspaces_connect_t3_desc),
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
    reading?.let { selected ->
        val thread = state.threads.firstOrNull { it.machineId == selected.machineId && it.threadId == selected.threadId }
        if (thread == null) {
            LaunchedEffect(selected) { reading = null }
        } else {
            RawThreadSheet(selected, thread.title.ifBlank { thread.threadId }, readThreadItems, onDismiss = { reading = null })
        }
    }
    daemonToEditConnection?.let { target ->
        if (onUpdateDaemonConnection != null) {
            UpdateDaemonConnectionSheet(
                daemon = target,
                onSaveAndReconnect = { user, pass, relay ->
                    daemonToEditConnection = null
                    onUpdateDaemonConnection(target.id, user, pass, relay)
                },
                onDismiss = { daemonToEditConnection = null },
            )
        }
    }
    daemonToRemove?.let { daemonId ->
        KiraDialog(
            title = stringResource(Res.string.daemon_remove_title),
            text = stringResource(Res.string.daemon_remove_message),
            confirmText = strings.remove,
            dismissText = strings.cancel,
            destructive = true,
            onDismiss = { daemonToRemove = null },
            onConfirm = {
                daemonToRemove = null
                onRemoveDaemon?.invoke(daemonId)
            },
            modifier = Modifier.testTag("machines.daemon.remove.dialog"),
        )
    }
    machineToRemove?.let { machineId ->
        KiraDialog(
            title = strings.removeMachineTitle,
            text = strings.removeMachineMessage,
            confirmText = strings.remove,
            dismissText = strings.cancel,
            destructive = true,
            onDismiss = { machineToRemove = null },
            onConfirm = {
                machineToRemove = null
                onRemoveMachine(machineId)
            },
            modifier = Modifier.testTag("machines.remove.dialog"),
        )
    }
}

@Composable
private fun UpdateDaemonConnectionSheet(
    daemon: DaemonServerUi,
    onSaveAndReconnect: (sshUsername: String?, sshPassword: String?, relayUrl: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var sshUsername by remember(daemon.id) { mutableStateOf("") }
    var sshPassword by remember(daemon.id) { mutableStateOf("") }
    var relayUrl by remember(daemon.id) { mutableStateOf(daemon.relayUrl) }
    var showAdvancedRelay by remember(daemon.id) { mutableStateOf(daemon.relayUrl.isNotBlank()) }
    val canSubmit = sshUsername.isNotBlank() || sshPassword.isNotBlank() || relayUrl.isNotBlank()
    KiraSheet(onDismiss = onDismiss, modifier = Modifier.testTag("machines.daemon.credentials.sheet")) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(Res.string.daemon_update_connection_title),
                        style = Kira.typography.title,
                        color = Kira.colors.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = daemon.label.ifBlank { daemon.id },
                        style = Kira.typography.caption,
                        color = Kira.colors.primary,
                    )
                }
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.dismiss),
                    onClick = close,
                    sizeDp = 32,
                )
            }
            Text(
                text = stringResource(Res.string.daemon_update_connection_subtitle),
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
            )
            if (!daemon.lastError.isNullOrBlank()) {
                Text(
                    text = daemon.lastError,
                    style = Kira.typography.caption,
                    color = Kira.colors.warning,
                )
            }
            KiraTextField(
                value = sshUsername,
                onValueChange = { sshUsername = it },
                placeholder = stringResource(Res.string.daemon_ssh_username),
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Next,
                ),
                inputModifier = Modifier.testTag("machines.daemon.credentials.username"),
            )
            KiraTextField(
                value = sshPassword,
                onValueChange = { sshPassword = it },
                placeholder = stringResource(Res.string.daemon_ssh_password),
                singleLine = true,
                password = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Next,
                ),
                inputModifier = Modifier.testTag("machines.daemon.credentials.password"),
            )
            Text(
                text = stringResource(Res.string.daemon_relay_builtin_active),
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .kiraClickable(onClick = { showAdvancedRelay = !showAdvancedRelay })
                    .padding(vertical = 4.dp)
                    .testTag("machines.daemon.credentials.advanced.toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(Res.string.daemon_relay_advanced_toggle),
                    style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                    color = Kira.colors.onSurfaceVariant,
                )
                KiraVectorIcon(
                    kind = if (showAdvancedRelay) KiraIconKind.CHEVRON_DOWN else KiraIconKind.CHEVRON_RIGHT,
                    tint = Kira.colors.onSurfaceVariant,
                    size = 16.dp,
                )
            }
            if (showAdvancedRelay) {
                Text(
                    text = stringResource(Res.string.daemon_update_relay_label),
                    style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                    color = Kira.colors.onSurfaceVariant,
                )
                KiraTextField(
                    value = relayUrl,
                    onValueChange = { relayUrl = it },
                    placeholder = stringResource(Res.string.daemon_update_relay_placeholder),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                    inputModifier = Modifier.testTag("machines.daemon.credentials.relay"),
                )
            }
            KiraButton(
                text = stringResource(Res.string.daemon_update_save_reconnect),
                icon = KiraIconKind.REFRESH,
                enabled = canSubmit,
                onClick = {
                    onSaveAndReconnect(
                        sshUsername.trim().takeIf { it.isNotEmpty() },
                        sshPassword.takeIf { it.isNotEmpty() },
                        relayUrl.trim().takeIf { it.isNotEmpty() },
                    )
                },
                modifier = Modifier.fillMaxWidth().testTag("machines.daemon.credentials.save"),
            )
        }
    }
}

@Composable
private fun RawThreadSheet(
    selection: RawSelection,
    title: String,
    load: suspend (String, String) -> List<T3RawItemUi>,
    onDismiss: () -> Unit,
) {
    var rawItems by remember(selection) { mutableStateOf<List<T3RawItemUi>?>(null) }
    var failed by remember(selection) { mutableStateOf(false) }
    LaunchedEffect(selection) {
        try {
            rawItems = load(selection.machineId, selection.threadId)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        }
    }
    KiraSheet(onDismiss, modifier = Modifier.testTag("machines.raw.sheet"), preferHalfHeight = false) { close ->
        val loaded = rawItems
        val index = loaded?.indexOfFirst { it.position == selection.position } ?: -1
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            state = key(loaded != null) { rememberLazyListState(if (index >= 0) index + 1 else 0) },
        ) {
            item(key = "raw-header", contentType = "raw-header") {
                KiraSectionHeader(stringResource(Res.string.thread_read_raw), subtitle = title)
            }
            when {
                failed -> item(key = "raw-error", contentType = "raw-status") { Text(stringResource(Res.string.thread_raw_unavailable), color = Kira.colors.danger) }
                loaded == null -> item(key = "raw-loading", contentType = "raw-status") { KiraStatusPill(stringResource(Res.string.thread_loading), KiraPillTone.ACCENT, showDot = true) }
                loaded.isEmpty() -> item(key = "raw-empty", contentType = "raw-status") { Text(stringResource(Res.string.thread_no_raw), color = Kira.colors.onSurfaceVariant) }
                else -> {
                    if (selection.position != null && index < 0) item(key = "raw-citation-missing", contentType = "raw-status") {
                        Text(stringResource(Res.string.thread_citation_missing), color = Kira.colors.onSurfaceVariant)
                    }
                    items(loaded, key = { it.position }, contentType = { "raw-item" }) { item ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("machines.raw.${item.position}")) {
                            Text(
                                stringResource(Res.string.thread_item_heading, item.position.toString(), item.role),
                                style = Kira.typography.caption,
                                color = Kira.colors.primary,
                            )
                            Text(item.text, style = Kira.typography.body.copy(textDirection = TextDirection.Content), color = Kira.colors.onSurface)
                            KiraDivider()
                        }
                    }
                }
            }
        }
        KiraButton(stringResource(Res.string.done), onClick = close, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).testTag("machines.raw.close"))
    }
}

@Composable
private fun machineStatusLabel(status: String): String = when (status) {
    "connected" -> stringResource(Res.string.t3_status_connected)
    "signed_out" -> stringResource(Res.string.t3_status_signed_out)
    "unreachable" -> stringResource(Res.string.t3_status_unreachable)
    "incompatible" -> stringResource(Res.string.t3_status_incompatible)
    "identity_mismatch" -> stringResource(Res.string.t3_status_identity_mismatch)
    else -> status
}

@Composable
private fun machineModeLabel(mode: String): String = when (mode) {
    "read_only" -> stringResource(Res.string.machines_mode_read_only)
    "supervised" -> stringResource(Res.string.machines_mode_supervised)
    "full_access" -> stringResource(Res.string.machines_mode_full)
    else -> mode
}

/** T3's thread shell reports `idle` or a run status (OrchestrationV2ShellThreadStatus). */
@Composable
private fun threadStatusLabel(status: String): String = when (status) {
    "idle" -> stringResource(Res.string.thread_state_idle)
    "preparing" -> stringResource(Res.string.thread_state_preparing)
    "queued" -> stringResource(Res.string.thread_state_queued)
    "starting" -> stringResource(Res.string.thread_state_starting)
    "running" -> stringResource(Res.string.thread_state_running)
    "waiting" -> stringResource(Res.string.thread_state_waiting)
    "completed" -> stringResource(Res.string.thread_state_completed)
    "interrupted" -> stringResource(Res.string.thread_state_interrupted)
    "failed" -> stringResource(Res.string.thread_state_failed)
    "cancelled" -> stringResource(Res.string.thread_state_cancelled)
    "rolled_back" -> stringResource(Res.string.thread_state_rolled_back)
    else -> if (status.isBlank()) {
        stringResource(Res.string.thread_state_unknown)
    } else {
        // Isolate the protocol token from the surrounding label in either layout direction.
        stringResource(Res.string.thread_state_unknown_with_token, "\u2068$status\u2069")
    }
}
