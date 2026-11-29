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
import dev.kira.ui.designsystem.components.KiraDialog
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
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

/** Clean workflow-oriented Coding Workspaces & Active Threads monitor (T-R1-UI-07). */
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
    val isAr = LocalKiraLanguage.current == KiraLanguage.AR
    var machineToRemove by remember { mutableStateOf<String?>(null) }
    Box(
        modifier = modifier.fillMaxSize().testTag("machines.root"),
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
                        title = strings.machinesTitle,
                        subtitle = if (state.machines.isEmpty()) {
                            if (isAr) "أجهزة البرمجة البعيدة ومهام الوكلاء النشطة" else "Remote coding computers and active agent threads"
                        } else {
                            if (isAr) "${state.machines.size} متصلة · ${state.threads.size} مهام" else "${state.machines.size} connected · ${state.threads.size} threads"
                        },
                        modifier = Modifier.weight(1f),
                    )
                    KiraPrimaryPillButton(
                        text = strings.addMachine,
                        icon = KiraIconKind.PLUS,
                        onClick = onAddMachine,
                        modifier = Modifier.testTag("machines.add"),
                    )
                }
            }

            if (state.machines.isEmpty()) {
                item {
                    KiraEmptyState(
                        title = if (isAr) "لا توجد مساحات عمل مرتبطة بعد" else "No workspaces paired yet",
                        subtitle = if (isAr) {
                            "اربط جهاز Mac أو Linux يعمل عليه T3 Code لمتابعة المهام والموافقة على التغييرات."
                        } else {
                            "Connect a Mac or Linux workstation running T3 Code to follow coding threads and approve actions from Kira."
                        },
                        icon = KiraIconKind.MACHINES,
                    )
                }
            } else {
                itemsIndexed(state.machines, key = { _, m -> m.id }) { idx, m ->
                    val statusTone = when (m.status) {
                        "connected" -> KiraPillTone.SUCCESS
                        "identity_mismatch", "incompatible" -> KiraPillTone.DANGER
                        else -> KiraPillTone.WARNING
                    }
                    val modeTone = if (m.modeLimit == "full_access") KiraPillTone.DANGER else KiraPillTone.NEUTRAL
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("machines.item.${m.id}")
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = m.label,
                                style = Kira.typography.body.copy(fontWeight = FontWeight.SemiBold),
                                color = Kira.colors.onSurface,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                KiraStatusPill(m.status, tone = statusTone, showDot = true)
                                KiraStatusPill(m.modeLimit, tone = modeTone)
                            }
                        }
                        Text(
                            text = m.endpointUrl,
                            style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                            color = Kira.colors.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KiraButton(if (isAr) "تحديث" else "Refresh", onClick = { onRefreshMachine(m.id) }, style = KiraButtonStyle.Secondary)
                            KiraButton(
                                text = strings.removeMachine,
                                onClick = { machineToRemove = m.id },
                                style = KiraButtonStyle.Destructive,
                                modifier = Modifier.testTag("machines.remove.${m.id}"),
                            )
                        }
                        if (idx < state.machines.lastIndex) {
                            Spacer(Modifier.height(4.dp))
                            KiraDivider()
                        }
                    }
                }
            }

            if (state.threads.isNotEmpty()) {
                item {
                    KiraSectionHeader(
                        title = if (isAr) "المهام النشطة" else "Active threads",
                        subtitle = if (isAr) "اضغط ما الذي تغيّر للحصول على ملخّص موثّق" else "Tap What changed for a cited summary of recent work",
                    )
                }
                itemsIndexed(state.threads, key = { _, t -> "${t.machineId}:${t.threadId}" }) { idx, t ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("machines.thread.${t.threadId}")
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = t.title.ifBlank { t.threadId },
                                style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                                color = Kira.colors.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            KiraStatusPill(t.status, tone = KiraPillTone.ACCENT, showDot = true)
                        }
                        t.citedDeltaBullets.forEach { bullet ->
                            Text("• $bullet", style = Kira.typography.caption, color = Kira.colors.onSurfaceVariant)
                        }
                        KiraButton(
                            text = strings.whatChanged,
                            onClick = { onSummarizeThread(t.machineId, t.threadId) },
                            style = KiraButtonStyle.Secondary,
                        )
                        if (idx < state.threads.lastIndex) {
                            Spacer(Modifier.height(4.dp))
                            KiraDivider()
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
        }
    }
    machineToRemove?.let { machineId ->
        KiraDialog(
            title = strings.removeMachineTitle,
            text = strings.removeMachineMessage,
            confirmText = strings.removeMachine,
            dismissText = strings.cancel,
            destructive = true,
            onDismiss = { machineToRemove = null },
            onConfirm = {
                machineToRemove = null
                onRemoveMachine(machineId)
            },
        )
    }
}
