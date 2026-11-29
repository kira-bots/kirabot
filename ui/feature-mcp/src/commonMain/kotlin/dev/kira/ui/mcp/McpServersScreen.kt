package dev.kira.ui.mcp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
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

/** Clean connected external tools manager with per-tool Allow / Ask / Deny controls (T-R1-UI-09). */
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
        modifier = modifier.fillMaxSize().testTag("mcp.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .padding(horizontal = KiraSpacing.l, vertical = KiraSpacing.s),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KiraSectionHeader(
                        title = strings.mcpTitle,
                        subtitle = if (state.servers.isEmpty()) {
                            "External tools with per-action approval controls"
                        } else {
                            "${state.servers.size} connected · Allow, Ask, or Deny per tool"
                        },
                        modifier = Modifier.weight(1f),
                    )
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
                        title = "No external tools connected",
                        subtitle = if (state.stdioSupported) {
                            "Add remote or local MCP tool servers. Every tool runs with your chosen permission rule and change verification."
                        } else {
                            "Add remote MCP tool servers. Every tool runs with your chosen permission rule and change verification."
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = srv.label,
                                style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                                color = Kira.colors.onSurface,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                KiraStatusPill(srv.transport)
                                when {
                                    srv.quarantined -> KiraStatusPill("Paused", tone = KiraPillTone.DANGER, showDot = true)
                                    srv.enabled -> KiraStatusPill("Active", tone = KiraPillTone.SUCCESS, showDot = true)
                                    else -> KiraStatusPill("Off", tone = KiraPillTone.WARNING)
                                }
                            }
                        }
                        Text(
                            text = srv.endpoint,
                            style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                            color = Kira.colors.onSurfaceVariant,
                        )
                        if (srv.tools.isNotEmpty()) {
                            KiraCard(containerColor = Kira.colors.surfaceVariant) {
                                srv.tools.forEachIndexed { tIdx, t ->
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = t.name,
                                                style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                                                color = Kira.colors.onSurface,
                                            )
                                            if (t.digestChanged) {
                                                KiraStatusPill("Changed", tone = KiraPillTone.DANGER, showDot = true)
                                            }
                                        }
                                        if (t.description.isNotBlank()) {
                                            Text(
                                                text = t.description,
                                                style = Kira.typography.caption,
                                                color = Kira.colors.onSurfaceVariant,
                                            )
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            listOf("allow", "ask", "deny").forEach { pol ->
                                                KiraChip(
                                                    label = pol.replaceFirstChar { it.uppercase() },
                                                    selected = t.policy == pol,
                                                    onClick = { onSetPolicy(srv.id, t.name, pol) },
                                                )
                                            }
                                            if (t.digestChanged) {
                                                KiraButton(
                                                    text = "Approve update",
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
                        KiraButton(
                            text = "Disconnect",
                            onClick = { onRemoveServer(srv.id) },
                            style = KiraButtonStyle.Destructive,
                        )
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
}
