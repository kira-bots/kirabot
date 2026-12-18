@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.mcp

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraDialog
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraSectionActionHeader
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.components.LocalKiraOverlayInsets
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.mcp_disconnect_named
import dev.kira.ui.designsystem.resources.active
import dev.kira.ui.designsystem.resources.approve_update
import dev.kira.ui.designsystem.resources.changed
import dev.kira.ui.designsystem.resources.disconnect
import dev.kira.ui.designsystem.resources.external_tools_with_per_action_approval
import dev.kira.ui.designsystem.resources.mcp_approve_reconnect
import dev.kira.ui.designsystem.resources.mcp_connected_count
import dev.kira.ui.designsystem.resources.mcp_empty_remote
import dev.kira.ui.designsystem.resources.mcp_empty_remote_local
import dev.kira.ui.designsystem.resources.mcp_policy_allow
import dev.kira.ui.designsystem.resources.mcp_policy_ask
import dev.kira.ui.designsystem.resources.mcp_policy_deny
import dev.kira.ui.designsystem.resources.mcp_reenable
import dev.kira.ui.designsystem.resources.mcp_refresh_tools
import dev.kira.ui.designsystem.resources.mcp_trusted_badge
import dev.kira.ui.designsystem.resources.mcp_trusted_hint
import dev.kira.ui.designsystem.resources.mcp_trusted_label
import dev.kira.ui.designsystem.resources.no_external_tools_connected
import dev.kira.ui.designsystem.resources.off
import dev.kira.ui.designsystem.resources.paused
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing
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
)

@Immutable
data class McpScreenState(
    val servers: List<McpServerUi> = emptyList(),
    val stdioSupported: Boolean = false,
)

/** Clean connected external tools manager with per-tool Allow / Ask / Deny controls (T-R1-UI-09). */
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
) {
    val strings = LocalKiraStrings.current
    var serverToDisconnect by remember { mutableStateOf<String?>(null) }
    val overlay = LocalKiraOverlayInsets.current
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
                top = overlay.calculateTopPadding() + KiraSpacing.s,
                bottom = overlay.calculateBottomPadding() + KiraSpacing.l,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                KiraSectionActionHeader(
                    title = strings.mcpTitle,
                    subtitle = if (state.servers.isEmpty()) {
                        stringResource(Res.string.external_tools_with_per_action_approval)
                    } else {
                        stringResource(Res.string.mcp_connected_count, state.servers.size)
                    },
                ) {
                    KiraPrimaryPillButton(
                        text = strings.addMcpServer,
                        icon = KiraIconKind.PLUS,
                        onClick = onAddServer,
                        modifier = Modifier.testTag("mcp.add"),
                    )
                }
            }

            if (state.servers.isEmpty()) {
                item {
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
                itemsIndexed(state.servers, key = { _, srv -> srv.id }) { idx, srv ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("mcp.server.${srv.id}")
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = srv.label,
                                style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                                color = Kira.colors.onSurface,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                KiraStatusPill(srv.transport)
                                when {
                                    srv.quarantined -> KiraStatusPill(stringResource(Res.string.paused), tone = KiraPillTone.DANGER, showDot = true)
                                    srv.enabled -> KiraStatusPill(stringResource(Res.string.active), tone = KiraPillTone.SUCCESS, showDot = true)
                                    else -> KiraStatusPill(stringResource(Res.string.off), tone = KiraPillTone.WARNING)
                                }
                                if (srv.trusted && !srv.quarantined) {
                                    KiraStatusPill(stringResource(Res.string.mcp_trusted_badge), tone = KiraPillTone.ACCENT)
                                }
                            }
                        }
                        Text(
                            text = srv.endpoint,
                            style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                            color = Kira.colors.onSurfaceVariant,
                        )
                        if (onSetServerTrusted != null) {
                            KiraCard(containerColor = Kira.colors.surfaceVariant) {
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
                                        enabled = !srv.quarantined,
                                        label = stringResource(Res.string.mcp_trusted_label),
                                        modifier = Modifier.testTag("mcp.trusted.${srv.id}"),
                                    )
                                }
                            }
                        }
                        if (srv.tools.isNotEmpty()) {
                            KiraCard(containerColor = Kira.colors.surfaceVariant) {
                                srv.tools.forEachIndexed { tIdx, t ->
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        FlowRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                text = t.name,
                                                style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                                color = Kira.colors.onSurface,
                                            )
                                            if (t.digestChanged) {
                                                KiraStatusPill(stringResource(Res.string.changed), tone = KiraPillTone.DANGER, showDot = true)
                                            }
                                        }
                                        if (t.description.isNotBlank()) {
                                            Text(
                                                text = t.description,
                                                style = Kira.typography.caption,
                                                color = Kira.colors.onSurfaceVariant,
                                            )
                                        }
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            listOf("allow", "ask", "deny").forEach { pol ->
                                                val polLabel = when (pol) {
                                                    "allow" -> stringResource(Res.string.mcp_policy_allow)
                                                    "ask" -> stringResource(Res.string.mcp_policy_ask)
                                                    else -> stringResource(Res.string.mcp_policy_deny)
                                                }
                                                KiraChip(
                                                    label = polLabel,
                                                    selected = t.policy == pol,
                                                    onClick = { onSetPolicy(srv.id, t.name, pol) },
                                                )
                                            }
                                            if (t.digestChanged) {
                                                KiraButton(
                                                    text = stringResource(Res.string.approve_update),
                                                    onClick = { onApproveDigest(srv.id, t.name) },
                                                    style = KiraButtonStyle.Secondary,
                                                )
                                            }
                                        }
                                    }
                                    if (tIdx < srv.tools.lastIndex) {
                                        KiraDivider()
                                    }
                                }
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (srv.quarantined && onUnquarantineServer != null) {
                                KiraButton(
                                    text = stringResource(Res.string.mcp_approve_reconnect),
                                    onClick = { onUnquarantineServer(srv.id) },
                                    style = KiraButtonStyle.Primary,
                                    modifier = Modifier.testTag("mcp.unquarantine.${srv.id}"),
                                )
                            } else if (!srv.enabled && onReEnableServer != null) {
                                KiraButton(
                                    text = stringResource(Res.string.mcp_reenable),
                                    onClick = { onReEnableServer(srv.id) },
                                    style = KiraButtonStyle.Primary,
                                    modifier = Modifier.testTag("mcp.reenable.${srv.id}"),
                                )
                            }
                            KiraButton(
                                text = stringResource(Res.string.mcp_refresh_tools),
                                icon = KiraIconKind.REFRESH,
                                onClick = { onRefreshTools(srv.id) },
                                enabled = !srv.quarantined,
                                style = KiraButtonStyle.Secondary,
                                modifier = Modifier.testTag("mcp.refresh.${srv.id}"),
                            )
                            KiraCircleIconButton(
                                icon = KiraIconKind.DELETE,
                                contentDescriptionText = stringResource(Res.string.mcp_disconnect_named, srv.label),
                                onClick = { serverToDisconnect = srv.id },
                                modifier = Modifier.testTag("mcp.disconnect.${srv.id}"),
                            )
                        }
                        if (idx < state.servers.lastIndex) {
                            Spacer(Modifier.height(4.dp))
                            KiraDivider()
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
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
        )
    }
}
