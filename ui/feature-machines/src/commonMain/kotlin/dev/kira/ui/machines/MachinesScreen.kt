package dev.kira.ui.machines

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
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing

@Immutable
data class MachineUi(
    val id: String,
    val label: String,
    val endpointUrl: String,
    val status: String,
    val modeLimit: String,
    val threadCount: Int,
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
data class MachinesScreenState(
    val machines: List<MachineUi> = emptyList(),
    val threads: List<T3ThreadUi> = emptyList(),
)

/** T3 Code machines, status pills, Full-access danger badge, and "What changed" cited delta cards (T-R1-UI-07). */
@Composable
fun MachinesScreen(
    state: MachinesScreenState,
    onAddMachine: () -> Unit,
    onRefreshMachine: (String) -> Unit,
    onSummarizeThread: (machineId: String, threadId: String) -> Unit,
    onRemoveMachine: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    Box(
        modifier = modifier.fillMaxSize().background(Kira.colors.surface).testTag("machines.root"),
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
                        strings.machinesTitle,
                        subtitle = "Remote coding workspaces via MCP Streamable HTTP & OAuth 2.1",
                        icon = KiraIconKind.MACHINES,
                        modifier = Modifier.weight(1f),
                    )
                    KiraButton(strings.addMachine, onClick = onAddMachine, modifier = Modifier.testTag("machines.add"))
                }
            }
            if (state.machines.isEmpty()) {
                item {
                    KiraEmptyState(
                        title = "No T3 machines paired",
                        subtitle = "Pair a Mac or Linux workstation running T3 Code over Tailscale HTTPS, Cloudflare Tunnel, or LAN to monitor threads and review deltas.",
                        actionLabel = strings.addMachine,
                        onAction = onAddMachine,
                        icon = KiraIconKind.TERMINAL,
                    )
                }
            } else {
                items(state.machines, key = { it.id }) { m ->
                    val statusTone = when (m.status) {
                        "connected" -> KiraPillTone.SUCCESS
                        "identity_mismatch", "incompatible" -> KiraPillTone.DANGER
                        else -> KiraPillTone.WARNING
                    }
                    val modeTone = if (m.modeLimit == "full_access") KiraPillTone.DANGER else KiraPillTone.NEUTRAL
                    KiraCard(modifier = Modifier.testTag("machines.item.${m.id}")) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(m.label, style = Kira.typography.title, color = Kira.colors.onSurface)
                            Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.xs)) {
                                KiraStatusPill(m.status, tone = statusTone, showDot = true)
                                KiraStatusPill(m.modeLimit, tone = modeTone)
                            }
                        }
                        Text(
                            m.endpointUrl,
                            style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                            color = Kira.colors.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                            KiraButton("Refresh", onClick = { onRefreshMachine(m.id) }, style = KiraButtonStyle.Secondary)
                            KiraButton("Remove", onClick = { onRemoveMachine(m.id) }, style = KiraButtonStyle.Destructive)
                        }
                    }
                }
            }
            if (state.threads.isNotEmpty()) {
                item { KiraSectionHeader("Recent threads", subtitle = "Cited event-cursor delta summaries") }
                items(state.threads, key = { "${it.machineId}:${it.threadId}" }) { t ->
                    KiraCard(modifier = Modifier.testTag("machines.thread.${t.threadId}")) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(t.title.ifBlank { t.threadId }, style = Kira.typography.label, color = Kira.colors.onSurface)
                            KiraStatusPill(t.status, tone = KiraPillTone.ACCENT, showDot = true)
                        }
                        t.citedDeltaBullets.forEach { bullet ->
                            Text("• $bullet", style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
                        }
                        KiraButton(strings.whatChanged, onClick = { onSummarizeThread(t.machineId, t.threadId) }, style = KiraButtonStyle.Secondary)
                    }
                }
            }
        }
    }
}
