@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.mcp

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraDialog
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPlainIconButton
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.LocalKiraOverlayInsets
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.mcp_disconnect_named
import dev.kira.ui.designsystem.resources.active
import dev.kira.ui.designsystem.resources.approve_update
import dev.kira.ui.designsystem.resources.changed
import dev.kira.ui.designsystem.resources.external_tools_with_per_action_approval
import dev.kira.ui.designsystem.resources.mcp_approve_reconnect
import dev.kira.ui.designsystem.resources.mcp_connected_count
import dev.kira.ui.designsystem.resources.mcp_empty_remote
import dev.kira.ui.designsystem.resources.mcp_empty_remote_local
import dev.kira.ui.designsystem.resources.mcp_enabled_label
import dev.kira.ui.designsystem.resources.mcp_enabled_subtitle
import dev.kira.ui.designsystem.resources.mcp_paused_error_prefix
import dev.kira.ui.designsystem.resources.mcp_policy_allow
import dev.kira.ui.designsystem.resources.mcp_policy_ask
import dev.kira.ui.designsystem.resources.mcp_policy_deny
import dev.kira.ui.designsystem.resources.mcp_reconnect
import dev.kira.ui.designsystem.resources.mcp_reenable
import dev.kira.ui.designsystem.resources.mcp_refresh_tools
import dev.kira.ui.designsystem.resources.mcp_resync_to_daemon
import dev.kira.ui.designsystem.resources.mcp_search_tools_placeholder
import dev.kira.ui.designsystem.resources.mcp_sync_confirm
import dev.kira.ui.designsystem.resources.mcp_sync_stdio_message
import dev.kira.ui.designsystem.resources.mcp_sync_stdio_title
import dev.kira.ui.designsystem.resources.mcp_sync_to_daemon
import dev.kira.ui.designsystem.resources.mcp_synced_badge
import dev.kira.ui.designsystem.resources.mcp_tools_section_fmt
import dev.kira.ui.designsystem.resources.mcp_trusted_badge
import dev.kira.ui.designsystem.resources.mcp_trusted_hint
import dev.kira.ui.designsystem.resources.mcp_trusted_label
import dev.kira.ui.designsystem.resources.no_external_tools_connected
import dev.kira.ui.designsystem.resources.off
import dev.kira.ui.designsystem.resources.paused
import dev.kira.ui.designsystem.resources.saved_scripts_auto_run
import dev.kira.ui.designsystem.resources.saved_scripts_delete
import dev.kira.ui.designsystem.resources.saved_scripts_run
import dev.kira.ui.designsystem.resources.saved_scripts_runs_fmt
import dev.kira.ui.designsystem.resources.saved_scripts_subtitle
import dev.kira.ui.designsystem.resources.saved_scripts_title
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraRadius
import dev.kira.ui.kit.theme.KiraSpacing
import org.jetbrains.compose.resources.stringResource

@Immutable
data class McpToolUi(
    val serverId: String,
    val name: String,
    val description: String,
    val policy: String, // "allow" | "ask" | "deny"
    val digestChanged: Boolean,
)

@Immutable
data class McpServerUi(
    val id: String,
    val label: String,
    val transport: String,
    val endpoint: String,
    val enabled: Boolean,
    val quarantined: Boolean,
    val tools: List<McpToolUi> = emptyList(),
    val trusted: Boolean = false,
    val lastError: String? = null,
    val consecutiveFailures: Int = 0,
    val busy: Boolean = false,
    val syncedToDaemon: Boolean = false,
)

@Immutable
data class SavedScriptUi(
    val id: String,
    val name: String,
    val description: String,
    val target: String,
    val autoRunTrusted: Boolean,
    val runCount: Int = 0,
    val lastStatus: String? = null,
    val lastError: String? = null,
    val busy: Boolean = false,
)

@Immutable
data class McpScreenState(
    val servers: List<McpServerUi> = emptyList(),
    val stdioSupported: Boolean = false,
    val savedScripts: List<SavedScriptUi> = emptyList(),
    val lastScriptMessage: String? = null,
    val syncDaemonLabel: String? = null,
    val syncStatusMessage: String? = null,
)

private val McpBadgeShape = RoundedCornerShape(12.dp)

/** Clean connected external tools & saved scripts manager with per-tool Allow / Ask / Deny controls (T-R1-UI-09). */
@Composable
fun McpServersScreen(
    state: McpScreenState,
    onAddServer: () -> Unit,
    onSetPolicy: (serverId: String, toolName: String, policy: String) -> Unit,
    onApproveDigest: (serverId: String, toolName: String) -> Unit,
    onRemoveServer: (String) -> Unit,
    modifier: Modifier = Modifier,
    onRefreshTools: (String) -> Unit = {},
    onReEnableServer: ((String) -> Unit)? = null,
    onUnquarantineServer: ((String) -> Unit)? = null,
    onSetServerTrusted: ((String, Boolean) -> Unit)? = null,
    onDisable: (String) -> Unit = {},
    onSyncToDaemon: ((String) -> Unit)? = null,
    onRunSavedScript: ((String) -> Unit)? = null,
    onSetSavedScriptTrusted: ((String, Boolean) -> Unit)? = null,
    onDeleteSavedScript: ((String) -> Unit)? = null,
) {
    val strings = LocalKiraStrings.current
    var serverToDisconnect by remember { mutableStateOf<String?>(null) }
    var stdioServerToSync by remember { mutableStateOf<McpServerUi?>(null) }
    // Hoist per-server expand & search state above LazyColumn so expanded MCP tool lists render as
    // top-level LazyColumn items (zero synchronous 50-card frame stall; Forensic Audit P4).
    var expandedOverrides by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var toolSearchByServer by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val policyLabels = listOf(
        stringResource(Res.string.mcp_policy_allow),
        stringResource(Res.string.mcp_policy_ask),
        stringResource(Res.string.mcp_policy_deny),
    )
    val policyValues = remember { listOf("allow", "ask", "deny") }
    val overlay = LocalKiraOverlayInsets.current
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Box(
        modifier = modifier.fillMaxSize().testTag("mcp.root"),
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
                bottom = maxOf(overlay.calculateBottomPadding(), navBottom) + 80.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "mcp-header", contentType = "mcp-header") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (state.servers.isEmpty()) {
                            stringResource(Res.string.external_tools_with_per_action_approval)
                        } else {
                            stringResource(Res.string.mcp_connected_count, state.servers.size)
                        },
                        style = Kira.typography.body,
                        color = Kira.colors.onSurfaceVariant,
                    )
                    KiraPrimaryPillButton(
                        text = strings.addMcpServer,
                        icon = KiraIconKind.PLUS,
                        onClick = onAddServer,
                        modifier = Modifier.testTag("mcp.add"),
                    )
                }
            }

            state.syncStatusMessage?.takeIf { it.isNotBlank() }?.let { syncMsg ->
                item(key = "mcp-sync-status", contentType = "mcp-sync-status") {
                    KiraCard(
                        modifier = Modifier.fillMaxWidth().testTag("mcp.sync.status"),
                        containerColor = Kira.colors.primary.copy(alpha = if (Kira.colors.isDark) 0.14f else 0.08f),
                        borderColor = Kira.colors.primary.copy(alpha = 0.28f),
                    ) {
                        Text(
                            text = syncMsg,
                            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                            color = Kira.colors.onSurface,
                        )
                    }
                }
            }

            if (state.servers.isEmpty()) {
                item(key = "mcp-empty", contentType = "empty-state") {
                    KiraEmptyState(
                        title = stringResource(Res.string.no_external_tools_connected),
                        subtitle = if (state.stdioSupported) {
                            stringResource(Res.string.mcp_empty_remote_local)
                        } else {
                            stringResource(Res.string.mcp_empty_remote)
                        },
                        icon = KiraIconKind.MCP,
                    )
                }
            } else {
                state.servers.forEach { srv ->
                    val toolsExpanded = expandedOverrides[srv.id] ?: (srv.tools.size <= 4)
                    val toolSearch = toolSearchByServer[srv.id].orEmpty()
                    val changedCount = srv.tools.count { it.digestChanged }
                    val visibleTools = if (!toolsExpanded) {
                        emptyList()
                    } else {
                        val q = toolSearch.trim().lowercase()
                        if (q.isEmpty()) srv.tools
                        else srv.tools.filter { it.name.lowercase().contains(q) || it.description.lowercase().contains(q) }
                    }
                    item(key = "srv:${srv.id}", contentType = "mcp-server") {
                        KiraCard(
                            modifier = Modifier.fillMaxWidth().testTag("mcp.server.${srv.id}"),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = srv.label,
                                    style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                                    color = Kira.colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                when {
                                    srv.quarantined -> KiraStatusPill(stringResource(Res.string.paused), tone = KiraPillTone.DANGER, showDot = true)
                                    srv.enabled -> KiraStatusPill(stringResource(Res.string.active), tone = KiraPillTone.SUCCESS, showDot = true)
                                    else -> KiraStatusPill(stringResource(Res.string.off), tone = KiraPillTone.WARNING)
                                }
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                KiraStatusPill(
                                    text = srv.transport.trim().uppercase(),
                                    tone = KiraPillTone.ACCENT,
                                    modifier = Modifier.border(
                                        width = 1.dp,
                                        color = Kira.colors.primary.copy(alpha = if (Kira.colors.isDark) 0.28f else 0.20f),
                                        shape = McpBadgeShape,
                                    ),
                                )
                                if (srv.trusted && !srv.quarantined) {
                                    KiraStatusPill(stringResource(Res.string.mcp_trusted_badge), tone = KiraPillTone.ACCENT)
                                }
                                if (srv.syncedToDaemon && !state.syncDaemonLabel.isNullOrBlank()) {
                                    KiraStatusPill(
                                        text = "${stringResource(Res.string.mcp_synced_badge)} · ${state.syncDaemonLabel}",
                                        tone = KiraPillTone.SUCCESS,
                                    )
                                }
                            }
                            Text(
                                text = srv.endpoint,
                                style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                color = Kira.colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (!srv.enabled || !srv.lastError.isNullOrBlank()) {
                                val hasError = !srv.lastError.isNullOrBlank()
                                val toneColor = if (srv.quarantined || hasError) Kira.colors.danger else Kira.colors.warning
                                val bannerMessage = when {
                                    hasError -> "${stringResource(Res.string.mcp_paused_error_prefix)} ${srv.lastError}"
                                    srv.quarantined -> stringResource(Res.string.paused)
                                    else -> stringResource(Res.string.off)
                                }
                                KiraCard(
                                    modifier = Modifier.testTag("mcp.error.${srv.id}"),
                                    containerColor = toneColor.copy(alpha = if (Kira.colors.isDark) 0.14f else 0.08f),
                                    borderColor = toneColor.copy(alpha = 0.28f),
                                ) {
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                        itemVerticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = bannerMessage,
                                            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                            color = toneColor,
                                        )
                                        if (!srv.quarantined && onReEnableServer != null) {
                                            KiraButton(
                                                text = if (hasError || srv.consecutiveFailures > 0) {
                                                    stringResource(Res.string.mcp_reconnect)
                                                } else {
                                                    stringResource(Res.string.mcp_reenable)
                                                },
                                                icon = KiraIconKind.REFRESH,
                                                onClick = { onReEnableServer(srv.id) },
                                                busy = srv.busy,
                                                style = KiraButtonStyle.Primary,
                                                modifier = Modifier.testTag("mcp.reenable.${srv.id}"),
                                            )
                                        }
                                    }
                                }
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (srv.quarantined && onUnquarantineServer != null) {
                                    KiraButton(
                                        text = stringResource(Res.string.mcp_approve_reconnect),
                                        onClick = { onUnquarantineServer(srv.id) },
                                        busy = srv.busy,
                                        style = KiraButtonStyle.Primary,
                                        modifier = Modifier.testTag("mcp.unquarantine.${srv.id}"),
                                    )
                                }
                                KiraButton(
                                    text = stringResource(Res.string.mcp_refresh_tools),
                                    icon = KiraIconKind.REFRESH,
                                    onClick = { onRefreshTools(srv.id) },
                                    enabled = !srv.quarantined,
                                    busy = srv.busy,
                                    style = KiraButtonStyle.Secondary,
                                    modifier = Modifier.testTag("mcp.refresh.${srv.id}"),
                                )
                                val syncTargetLabel = state.syncDaemonLabel?.takeIf { it.isNotBlank() }
                                if (syncTargetLabel != null && onSyncToDaemon != null) {
                                    KiraButton(
                                        text = stringResource(
                                            if (srv.syncedToDaemon) Res.string.mcp_resync_to_daemon else Res.string.mcp_sync_to_daemon,
                                            syncTargetLabel,
                                        ),
                                        icon = KiraIconKind.TERMINAL,
                                        onClick = {
                                            if (srv.transport.equals("stdio", ignoreCase = true)) {
                                                stdioServerToSync = srv
                                            } else {
                                                onSyncToDaemon(srv.id)
                                            }
                                        },
                                        enabled = !srv.quarantined && srv.enabled,
                                        busy = srv.busy,
                                        style = KiraButtonStyle.Secondary,
                                        modifier = Modifier.testTag("mcp.sync.${srv.id}"),
                                    )
                                }
                                KiraPlainIconButton(
                                    contentDescription = stringResource(Res.string.mcp_disconnect_named, srv.label),
                                    onClick = { serverToDisconnect = srv.id },
                                    enabled = !srv.busy,
                                    modifier = Modifier
                                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                                        .testTag("mcp.remove.${srv.id}"),
                                ) {
                                    KiraVectorIcon(
                                        kind = KiraIconKind.DELETE,
                                        tint = Kira.colors.danger.copy(alpha = 0.85f),
                                        size = 18.dp,
                                    )
                                }
                            }
                            KiraDivider()
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = stringResource(Res.string.mcp_enabled_label),
                                        style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                        color = Kira.colors.onSurface,
                                    )
                                    Text(
                                        text = stringResource(Res.string.mcp_enabled_subtitle),
                                        style = Kira.typography.caption,
                                        color = Kira.colors.onSurfaceVariant,
                                    )
                                }
                                KiraSwitch(
                                    checked = srv.enabled,
                                    onCheckedChange = { enabled ->
                                        if (enabled) onReEnableServer?.invoke(srv.id) else onDisable(srv.id)
                                    },
                                    enabled = !srv.quarantined && !srv.busy,
                                    label = stringResource(Res.string.mcp_enabled_label),
                                    modifier = Modifier.testTag("mcp.enabled.${srv.id}"),
                                )
                            }
                            if (onSetServerTrusted != null) {
                                KiraDivider()
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = stringResource(Res.string.mcp_trusted_label),
                                            style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                            color = Kira.colors.onSurface,
                                        )
                                        Text(
                                            text = stringResource(Res.string.mcp_trusted_hint),
                                            style = Kira.typography.caption,
                                            color = Kira.colors.onSurfaceVariant,
                                        )
                                    }
                                    KiraSwitch(
                                        checked = srv.trusted,
                                        onCheckedChange = { onSetServerTrusted(srv.id, it) },
                                        enabled = !srv.quarantined && !srv.busy,
                                        label = stringResource(Res.string.mcp_trusted_label),
                                        modifier = Modifier.testTag("mcp.trusted.${srv.id}"),
                                    )
                                }
                            }
                            if (srv.tools.isNotEmpty()) {
                                KiraDivider()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 42.dp)
                                        .kiraClickable(
                                            shape = RoundedCornerShape(KiraRadius.m),
                                            role = Role.Button,
                                            onClick = { expandedOverrides = expandedOverrides + (srv.id to !toolsExpanded) },
                                        )
                                        .padding(horizontal = 2.dp, vertical = 4.dp)
                                        .testTag("mcp.tools.toggle.${srv.id}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(Res.string.mcp_tools_section_fmt, srv.tools.size),
                                        style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                        color = Kira.colors.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (!toolsExpanded && changedCount > 0) {
                                        KiraStatusPill(
                                            text = stringResource(Res.string.changed),
                                            tone = KiraPillTone.DANGER,
                                            showDot = true,
                                        )
                                    }
                                    KiraVectorIcon(
                                        kind = if (toolsExpanded) KiraIconKind.CHEVRON_UP else KiraIconKind.CHEVRON_DOWN,
                                        tint = Kira.colors.onSurfaceVariant,
                                        size = 16.dp,
                                    )
                                }
                                if (toolsExpanded && srv.tools.size > 5) {
                                    KiraTextField(
                                        value = toolSearch,
                                        onValueChange = { q -> toolSearchByServer = toolSearchByServer + (srv.id to q) },
                                        placeholder = stringResource(Res.string.mcp_search_tools_placeholder, srv.tools.size),
                                        leadingIcon = KiraIconKind.SEARCH,
                                        singleLine = true,
                                        inputModifier = Modifier.testTag("mcp.tools.search.${srv.id}"),
                                    )
                                }
                            }
                        }
                    }
                    if (toolsExpanded && visibleTools.isNotEmpty()) {
                        items(visibleTools, key = { t -> "tool:${srv.id}:${t.name}" }, contentType = { "mcp-tool" }) { t ->
                            KiraCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("mcp.tool.${srv.id}.${t.name}"),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = t.name,
                                        style = Kira.typography.label.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = Kira.colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (t.digestChanged) {
                                        KiraStatusPill(stringResource(Res.string.changed), tone = KiraPillTone.DANGER, showDot = true)
                                    }
                                }
                                if (t.description.isNotBlank()) {
                                    Text(
                                        text = t.description,
                                        style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                                        color = Kira.colors.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                KiraSegmentedControl(
                                    options = policyLabels,
                                    selectedIndex = policyValues.indexOf(t.policy).coerceAtLeast(0),
                                    onSelect = { polIdx -> onSetPolicy(srv.id, t.name, policyValues[polIdx]) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                if (t.digestChanged) {
                                    KiraButton(
                                        text = stringResource(Res.string.approve_update),
                                        onClick = { onApproveDigest(srv.id, t.name) },
                                        style = KiraButtonStyle.Secondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (state.savedScripts.isNotEmpty()) {
                item(key = "scripts-header", contentType = "section-header") {
                    KiraDivider()
                    Spacer(Modifier.height(6.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(Res.string.saved_scripts_title),
                            style = Kira.typography.title,
                            color = Kira.colors.onSurface,
                            modifier = Modifier.testTag("scripts.section.title"),
                        )
                        Text(
                            text = stringResource(Res.string.saved_scripts_subtitle),
                            style = Kira.typography.caption,
                            color = Kira.colors.onSurfaceVariant,
                        )
                    }
                }
                state.lastScriptMessage?.takeIf { it.isNotBlank() }?.let { msg ->
                    item(key = "scripts-last-output", contentType = "script-output") {
                        KiraCard {
                            Text(
                                text = msg,
                                style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                color = Kira.colors.onSurface,
                                modifier = Modifier.testTag("scripts.last.output"),
                            )
                        }
                    }
                }
                itemsIndexed(state.savedScripts, key = { _, s -> "script_${s.id}" }, contentType = { _, _ -> "script-card" }) { _, script ->
                    KiraCard(
                        modifier = Modifier.fillMaxWidth().testTag("scripts.item.${script.id}"),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = script.name,
                                    style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                                    color = Kira.colors.onSurface,
                                )
                                KiraStatusPill(
                                    text = script.target,
                                    tone = when (script.target) {
                                        "daemon" -> KiraPillTone.ACCENT
                                        "browser" -> KiraPillTone.WARNING
                                        else -> KiraPillTone.SUCCESS
                                    },
                                )
                                KiraStatusPill(
                                    text = stringResource(Res.string.saved_scripts_runs_fmt, script.runCount),
                                )
                                if (script.lastStatus == "failed") {
                                    KiraStatusPill(stringResource(Res.string.paused), tone = KiraPillTone.DANGER, showDot = true)
                                }
                            }
                            if (script.description.isNotBlank()) {
                                Text(
                                    text = script.description,
                                    style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                                    color = Kira.colors.onSurfaceVariant,
                                )
                            }
                            if (!script.lastError.isNullOrBlank()) {
                                Text(
                                    text = script.lastError,
                                    style = Kira.typography.caption,
                                    color = Kira.colors.danger,
                                )
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (onRunSavedScript != null) {
                                    KiraButton(
                                        text = stringResource(Res.string.saved_scripts_run),
                                        icon = KiraIconKind.REFRESH,
                                        onClick = { onRunSavedScript(script.id) },
                                        busy = script.busy,
                                        style = KiraButtonStyle.Secondary,
                                        modifier = Modifier.testTag("scripts.run.${script.id}"),
                                    )
                                }
                                if (onSetSavedScriptTrusted != null) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = stringResource(Res.string.saved_scripts_auto_run),
                                            style = Kira.typography.caption,
                                            color = Kira.colors.onSurfaceVariant,
                                        )
                                        KiraSwitch(
                                            checked = script.autoRunTrusted,
                                            onCheckedChange = { onSetSavedScriptTrusted(script.id, it) },
                                            enabled = !script.busy,
                                            label = stringResource(Res.string.saved_scripts_auto_run),
                                            modifier = Modifier.testTag("scripts.trusted.${script.id}"),
                                        )
                                    }
                                }
                                if (onDeleteSavedScript != null) {
                                    KiraPlainIconButton(
                                        contentDescription = stringResource(Res.string.saved_scripts_delete),
                                        onClick = { onDeleteSavedScript(script.id) },
                                        enabled = !script.busy,
                                        modifier = Modifier
                                            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                                            .testTag("scripts.delete.${script.id}"),
                                    ) {
                                        KiraVectorIcon(
                                            kind = KiraIconKind.DELETE,
                                            tint = Kira.colors.danger.copy(alpha = 0.85f),
                                            size = 18.dp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "mcp-bottom-spacer", contentType = "spacer") { Spacer(Modifier.height(8.dp)) }
        }
    }
    serverToDisconnect?.let { serverId ->
        KiraDialog(
            title = strings.disconnectServerTitle,
            text = strings.disconnectServerMessage,
            confirmText = strings.disconnect,
            dismissText = strings.cancel,
            destructive = true,
            onDismiss = { serverToDisconnect = null },
            onConfirm = {
                serverToDisconnect = null
                onRemoveServer(serverId)
            },
            modifier = Modifier.testTag("mcp.remove.dialog"),
        )
    }
    stdioServerToSync?.let { srv ->
        val daemonName = state.syncDaemonLabel.orEmpty()
        KiraDialog(
            title = stringResource(Res.string.mcp_sync_stdio_title, daemonName),
            text = stringResource(Res.string.mcp_sync_stdio_message, daemonName),
            confirmText = stringResource(Res.string.mcp_sync_confirm),
            dismissText = strings.cancel,
            onDismiss = { stdioServerToSync = null },
            onConfirm = {
                stdioServerToSync = null
                onSyncToDaemon?.invoke(srv.id)
            },
            modifier = Modifier.testTag("mcp.sync.stdio.dialog"),
        )
    }
}
