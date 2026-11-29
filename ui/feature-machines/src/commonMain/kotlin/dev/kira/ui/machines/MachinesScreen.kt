package dev.kira.ui.machines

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
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraAuraOrb
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraHeroPillButton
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

/** Glassmorphic T3 Code machines & threads monitor with high-contrast CTA and cited delta cards (T-R1-UI-07). */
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
        modifier = modifier.fillMaxSize().testTag("machines.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 820.dp)
                .padding(horizontal = KiraSpacing.l, vertical = KiraSpacing.m),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    KiraSectionHeader(
                        strings.machinesTitle,
                        subtitle = "Remote coding workspaces over MCP Streamable HTTP & OAuth 2.1",
                        icon = KiraIconKind.MACHINES,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KiraStatusPill(
                                text = "${state.machines.size} paired",
                                tone = if (state.machines.isNotEmpty()) KiraPillTone.SUCCESS else KiraPillTone.NEUTRAL,
                                showDot = state.machines.isNotEmpty(),
                            )
                            if (state.threads.isNotEmpty()) {
                                KiraStatusPill(
                                    text = "${state.threads.size} threads",
                                    tone = KiraPillTone.ACCENT,
                                )
                            }
                        }
                        KiraHeroPillButton(
                            text = strings.addMachine,
                            icon = KiraIconKind.PLUS,
                            onClick = onAddMachine,
                            modifier = Modifier.testTag("machines.add"),
                        )
                    }
                }
            }
            if (state.machines.isEmpty()) {
                item {
                    KiraCard {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            KiraAuraOrb(size = 56.dp, active = false)
                            Text(
                                text = "No T3 machines paired",
                                style = Kira.typography.title.copy(fontWeight = FontWeight.Bold),
                                color = Kira.colors.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = "Pair a Mac or Linux workstation running T3 Code over Tailscale HTTPS, Cloudflare Tunnel, or LAN to inspect threads and approve actions.",
                                style = Kira.typography.body,
                                color = Kira.colors.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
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
                            Text(t.title.ifBlank { t.threadId }, style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.onSurface)
                            KiraStatusPill(t.status, tone = KiraPillTone.ACCENT, showDot = true)
                        }
                        t.citedDeltaBullets.forEach { bullet ->
                            Text("• $bullet", style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
                        }
                        KiraButton(strings.whatChanged, onClick = { onSummarizeThread(t.machineId, t.threadId) }, style = KiraButtonStyle.Secondary)
                    }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}
