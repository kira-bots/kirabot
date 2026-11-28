package dev.kira.ui.mcp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing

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
)

@Immutable
data class McpScreenState(
    val servers: List<McpServerUi> = emptyList(),
    val stdioSupported: Boolean = false,
)

/** MCP servers, per-tool Allow/Ask/Deny policy editor, and SHA-256 digest-change review (T-R1-UI-09). */
@Composable
fun McpServersScreen(
    state: McpScreenState,
    onAddServer: () -> Unit,
    onSetPolicy: (serverId: String, toolName: String, policy: String) -> Unit,
    onApproveDigest: (serverId: String, toolName: String) -> Unit,
    onRemoveServer: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    Box(
        modifier = modifier.fillMaxSize().background(Kira.colors.surface).testTag("mcp.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().widthIn(max = 820.dp).padding(KiraSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(KiraSpacing.m),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KiraSectionHeader(
                        strings.mcpTitle,
                        subtitle = if (state.stdioSupported) "Streamable HTTP & desktop stdio · SHA-256 pinned" else "Streamable HTTP (OAuth 2.1 / Header) · SHA-256 pinned",
                        icon = KiraIconKind.MCP,
                        modifier = Modifier.weight(1f),
                    )
                    KiraButton(strings.addMcpServer, onClick = onAddServer, modifier = Modifier.testTag("mcp.add"))
                }
            }
            if (state.servers.isEmpty()) {
                item {
                    KiraEmptyState(
                        title = "No MCP servers connected",
                        subtitle = "Connect external MCP tool servers with per-tool Allow / Ask / Deny policies, taint isolation, and SHA-256 schema drift protection.",
                        actionLabel = strings.addMcpServer,
                        onAction = onAddServer,
                        icon = KiraIconKind.MCP,
                    )
                }
            } else {
                items(state.servers, key = { it.id }) { srv ->
                    KiraCard(modifier = Modifier.testTag("mcp.server.${srv.id}")) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(srv.label, style = Kira.typography.title, color = Kira.colors.onSurface)
                            Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.xs)) {
                                KiraStatusPill(srv.transport)
                                when {
                                    srv.quarantined -> KiraStatusPill("Quarantined", tone = KiraPillTone.DANGER, showDot = true)
                                    srv.enabled -> KiraStatusPill("Enabled", tone = KiraPillTone.SUCCESS, showDot = true)
                                    else -> KiraStatusPill("Disabled", tone = KiraPillTone.WARNING)
                                }
                            }
                        }
                        Text(
                            srv.endpoint,
                            style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                            color = Kira.colors.onSurfaceVariant,
                        )
                        srv.tools.forEach { t ->
                            KiraCard(containerColor = Kira.colors.surface) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(t.name, style = Kira.typography.label, color = Kira.colors.onSurface)
                                    if (t.digestChanged) KiraStatusPill("Definition changed", tone = KiraPillTone.DANGER, showDot = true)
                                }
                                Text(t.description, style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
                                Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                                    listOf("allow", "ask", "deny").forEach { pol ->
                                        KiraChip(pol, selected = t.policy == pol, onClick = { onSetPolicy(srv.id, t.name, pol) })
                                    }
                                    if (t.digestChanged) {
                                        KiraButton("Re-pin", onClick = { onApproveDigest(srv.id, t.name) }, style = KiraButtonStyle.Secondary)
                                    }
                                }
                            }
                        }
                        KiraButton("Remove server", onClick = { onRemoveServer(srv.id) }, style = KiraButtonStyle.Destructive)
                    }
                }
            }
        }
    }
}
