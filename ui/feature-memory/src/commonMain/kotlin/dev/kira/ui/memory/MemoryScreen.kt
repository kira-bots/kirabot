package dev.kira.ui.memory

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraApprovalCard
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraDialog
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraEmptyState
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.LocalKiraLanguage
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

/** Clean personal Memory & Approvals hub with full English/Arabic localization (T-R1-UI-06). */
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
    val isAr = LocalKiraLanguage.current == KiraLanguage.AR
    var categoryFilter by rememberSaveable { mutableStateOf("all") }
    var memoryToForget by remember { mutableStateOf<String?>(null) }

    val filteredMemories = state.activeMemories.filter { mem ->
        when (categoryFilter) {
            "preference" -> mem.type.contains("pref", ignoreCase = true)
            "fact" -> mem.type.contains("fact", ignoreCase = true) || mem.type.contains("profile", ignoreCase = true)
            "commitment" -> mem.type.contains("commit", ignoreCase = true) || mem.type.contains("task", ignoreCase = true)
            else -> true
        }
    }

    Box(
        modifier = modifier.fillMaxSize().testTag("memory.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .padding(horizontal = KiraSpacing.l, vertical = KiraSpacing.m),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    KiraSectionHeader(
                        title = strings.memoryTitle,
                        subtitle = if (isAr) {
                            "ما يتذكره كيرا عنك — محفوظ محلياً ويمكن حذفه بأي وقت"
                        } else {
                            "What Kira remembers for you — stored locally and removable anytime"
                        },
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            KiraChip(
                                label = if (isAr) "الكل (${state.activeMemories.size})" else "All (${state.activeMemories.size})",
                                selected = categoryFilter == "all",
                                onClick = { categoryFilter = "all" },
                            )
                        }
                        item {
                            KiraChip(
                                label = if (isAr) "التفضيلات" else "Preferences",
                                selected = categoryFilter == "preference",
                                onClick = { categoryFilter = "preference" },
                            )
                        }
                        item {
                            KiraChip(
                                label = if (isAr) "الحقائق" else "Facts",
                                selected = categoryFilter == "fact",
                                onClick = { categoryFilter = "fact" },
                            )
                        }
                        item {
                            KiraChip(
                                label = if (isAr) "الالتزامات" else "Commitments",
                                selected = categoryFilter == "commitment",
                                onClick = { categoryFilter = "commitment" },
                            )
                        }
                    }
                }
            }

            if (state.pendingApprovals.isNotEmpty()) {
                item {
                    KiraSectionHeader(
                        title = if (isAr) "موافقات بانتظارك" else "Pending approvals",
                        subtitle = if (isAr) "إجراءات خارجية تتطلب موافقتك الصريحة" else "External actions waiting for your explicit sign-off",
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
                item {
                    KiraSectionHeader(
                        title = strings.memoryPendingTitle,
                        subtitle = if (isAr) "راجع التفاصيل قبل حفظها في الذاكرة" else "Confirm details Kira noticed before saving them",
                    )
                }
                items(state.pendingConfirmations, key = { "pend:${it.id}" }) { mem ->
                    KiraCard(
                        modifier = Modifier.testTag("memory.pending.${mem.id}"),
                        borderColor = Kira.colors.warning.copy(alpha = 0.35f),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KiraStatusPill(mem.type, tone = KiraPillTone.WARNING, showDot = true)
                            if (mem.sensitive) KiraStatusPill(if (isAr) "حسّاس" else "Sensitive", tone = KiraPillTone.DANGER)
                        }
                        Text(mem.displayText, style = Kira.typography.body, color = Kira.colors.onSurface)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KiraButton(
                                text = strings.confirm,
                                onClick = { onConfirmMemory(mem.id) },
                                modifier = Modifier.testTag("memory.confirm.${mem.id}"),
                            )
                            KiraButton(
                                text = strings.forget,
                                onClick = { memoryToForget = mem.id },
                                style = KiraButtonStyle.Destructive,
                                modifier = Modifier.testTag("memory.forget.pending.${mem.id}"),
                            )
                        }
                    }
                }
            }

            if (filteredMemories.isEmpty()) {
                item {
                    KiraEmptyState(
                        title = if (state.activeMemories.isEmpty()) {
                            if (isAr) "لا توجد ذكريات محفوظة بعد" else "Nothing saved yet"
                        } else {
                            if (isAr) "لا توجد عناصر في هذا التصنيف" else "No matches in this category"
                        },
                        subtitle = if (state.activeMemories.isEmpty()) {
                            if (isAr) {
                                "ستظهر هنا التفضيلات والحقائق والالتزامات المستخلصة من محادثاتك."
                            } else {
                                "Preferences, facts, and commitments from your conversations will appear here."
                            }
                        } else {
                            if (isAr) "اختر الكل لعرض جميع الذكريات المحفوظة." else "Switch back to All to see everything Kira remembers."
                        },
                        icon = KiraIconKind.MEMORY,
                    )
                }
            } else {
                itemsIndexed(filteredMemories, key = { _, mem -> mem.id }) { idx, mem ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("memory.item.${mem.id}")
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                KiraStatusPill(mem.type, tone = KiraPillTone.ACCENT)
                                KiraStatusPill(mem.scope, tone = KiraPillTone.NEUTRAL)
                            }
                            KiraButton(
                                text = strings.forget,
                                onClick = { memoryToForget = mem.id },
                                style = KiraButtonStyle.Secondary,
                                modifier = Modifier.testTag("memory.forget.${mem.id}"),
                            )
                        }
                        Text(
                            text = mem.displayText,
                            style = Kira.typography.body,
                            color = Kira.colors.onSurface,
                        )
                        if (idx < filteredMemories.lastIndex) {
                            Spacer(Modifier.height(4.dp))
                            KiraDivider()
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(8.dp)) }
        }
    }
    memoryToForget?.let { memoryId ->
        KiraDialog(
            title = strings.forgetMemoryTitle,
            text = strings.forgetMemoryMessage,
            confirmText = strings.forget,
            dismissText = strings.cancel,
            destructive = true,
            onDismiss = { memoryToForget = null },
            onConfirm = {
                memoryToForget = null
                onForgetMemory(memoryId)
            },
        )
    }
}
