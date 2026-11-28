package dev.kira.ui.memory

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
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraApprovalCard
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
data class MemoryItemUi(
    val id: String,
    val type: String,
    val scope: String,
    val displayText: String,
    val status: String,
    val sensitive: Boolean,
)

@Immutable
data class PendingApprovalUi(
    val effectId: String,
    val kind: String,
    val target: String,
    val ceoJson: String,
    val tainted: Boolean,
    val expired: Boolean = false,
)

@Immutable
data class MemoryScreenState(
    val activeMemories: List<MemoryItemUi> = emptyList(),
    val pendingConfirmations: List<MemoryItemUi> = emptyList(),
    val pendingApprovals: List<PendingApprovalUi> = emptyList(),
)

/** Memory management, sensitive confirmation cards, and EffectBroker approval sheet (T-R1-UI-06). */
@Composable
fun MemoryScreen(
    state: MemoryScreenState,
    onConfirmMemory: (String) -> Unit,
    onForgetMemory: (String) -> Unit,
    onApproveEffect: (String) -> Unit,
    onApproveEffectAlways: (String) -> Unit,
    onDenyEffect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    Box(
        modifier = modifier.fillMaxSize().background(Kira.colors.surface).testTag("memory.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().widthIn(max = 820.dp).padding(KiraSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(KiraSpacing.m),
        ) {
            if (state.pendingApprovals.isNotEmpty()) {
                item {
                    KiraSectionHeader(
                        "Pending approvals",
                        subtitle = "Consequential external writes require your explicit sign-off",
                        icon = KiraIconKind.SHIELD,
                    )
                }
                items(state.pendingApprovals, key = { "appr:${it.effectId}" }) { appr ->
                    KiraApprovalCard(
                        effectId = appr.effectId,
                        kind = appr.kind,
                        target = appr.target,
                        ceoJson = appr.ceoJson,
                        tainted = appr.tainted,
                        expired = appr.expired,
                        onApprove = { onApproveEffect(appr.effectId) },
                        onDeny = { onDenyEffect(appr.effectId) },
                        onApproveAlways = if (appr.tainted) null else ({ onApproveEffectAlways(appr.effectId) }),
                    )
                }
            }

            if (state.pendingConfirmations.isNotEmpty()) {
                item { KiraSectionHeader(strings.memoryPendingTitle, subtitle = "Review extracted facts before saving") }
                items(state.pendingConfirmations, key = { "pend:${it.id}" }) { mem ->
                    KiraCard(modifier = Modifier.testTag("memory.pending.${mem.id}")) {
                        Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                            KiraStatusPill(mem.type, tone = KiraPillTone.WARNING, showDot = true)
                            if (mem.sensitive) KiraStatusPill("Sensitive", tone = KiraPillTone.DANGER)
                        }
                        Text(mem.displayText, style = Kira.typography.body, color = Kira.colors.onSurface)
                        Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                            KiraButton(strings.confirm, onClick = { onConfirmMemory(mem.id) }, modifier = Modifier.testTag("memory.confirm.${mem.id}"))
                            KiraButton(strings.forget, onClick = { onForgetMemory(mem.id) }, style = KiraButtonStyle.Destructive)
                        }
                    }
                }
            }

            item {
                KiraSectionHeader(
                    strings.memoryTitle,
                    subtitle = "Bitemporal hybrid FTS5 + int8 vector memory with content-free forget",
                    icon = KiraIconKind.MEMORY,
                )
            }
            if (state.activeMemories.isEmpty()) {
                item {
                    KiraEmptyState(
                        title = "Your memory vault is empty",
                        subtitle = "Preferences, verified facts, and commitments extracted from your conversations appear here — isolated per space and editable anytime.",
                        icon = KiraIconKind.MEMORY,
                    )
                }
            } else {
                items(state.activeMemories, key = { it.id }) { mem ->
                    KiraCard(modifier = Modifier.testTag("memory.item.${mem.id}")) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                                KiraStatusPill(mem.type, tone = KiraPillTone.ACCENT)
                                KiraStatusPill(mem.scope)
                            }
                            KiraButton(strings.forget, onClick = { onForgetMemory(mem.id) }, style = KiraButtonStyle.Secondary, modifier = Modifier.testTag("memory.forget.${mem.id}"))
                        }
                        Text(mem.displayText, style = Kira.typography.body, color = Kira.colors.onSurface)
                    }
                }
            }
        }
    }
}
