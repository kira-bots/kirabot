@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.kira.ui.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.approval_always_allow
import dev.kira.ui.designsystem.resources.approval_approve_once
import dev.kira.ui.designsystem.resources.approval_approving
import dev.kira.ui.designsystem.resources.approval_autonomy
import dev.kira.ui.designsystem.resources.approval_deny
import dev.kira.ui.designsystem.resources.approval_denying
import dev.kira.ui.designsystem.resources.approval_expired
import dev.kira.ui.designsystem.resources.approval_hide_details
import dev.kira.ui.designsystem.resources.approval_required
import dev.kira.ui.designsystem.resources.approval_resuming
import dev.kira.ui.designsystem.resources.approval_session
import dev.kira.ui.designsystem.resources.approval_untrusted
import dev.kira.ui.designsystem.resources.approval_view_details
import dev.kira.ui.designsystem.resources.approval_workspace
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraRadius
import dev.kira.ui.kit.theme.KiraSpacing
import org.jetbrains.compose.resources.stringResource

private val CEO_ARG_KV_REGEX = Regex(""""([a-zA-Z0-9_]{1,24})"\s*:\s*("([^"\\]{1,80})"|(-?\d+(?:\.\d+)?|true|false))""")
private val CEO_META_KEYS = setOf("kind", "tool", "target", "space_id", "run_id", "taint", "created_at", "expires_at")
private val RawPayloadShape = RoundedCornerShape(KiraRadius.s)
private val DetailsToggleShape = RoundedCornerShape(6.dp)

private fun extractCeoPreviewPairs(ceoJson: String): List<Pair<String, String>> =
    CEO_ARG_KV_REGEX.findAll(ceoJson)
        .mapNotNull { m ->
            val key = m.groupValues[1]
            if (key in CEO_META_KEYS) return@mapNotNull null
            val rawVal = m.groupValues[3].ifEmpty { m.groupValues[4] }.trim()
            if (rawVal.isEmpty()) null else key to rawVal
        }
        .distinctBy { it.first }
        .take(4)
        .toList()

/**
 * EffectBroker approval card with semantic border, structured arg preview, plain-language warning,
 * and explicit consent buttons.
 */
@Composable
fun KiraApprovalCard(
    effectId: String,
    kind: String,
    target: String,
    ceoJson: String,
    tainted: Boolean,
    expired: Boolean,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onApproveAlways: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    isSubmitting: Boolean = false,
    submittingLabel: String? = null,
    errorMessage: String? = null,
    workspaceLabel: String? = null,
    onApproveSession: (() -> Unit)? = null,
    onEnableFullAutonomy: (() -> Unit)? = null,
) {
    val approving = stringResource(Res.string.approval_approving)
    val denying = stringResource(Res.string.approval_denying)
    val resuming = stringResource(Res.string.approval_resuming)
    // Read the mutable lock inside the click handler too, before recomposition disables siblings.
    var localLabel by remember(effectId, errorMessage, isSubmitting) { mutableStateOf<String?>(null) }
    val busy = isSubmitting || localLabel != null
    fun submit(label: String, action: () -> Unit) {
        if (isSubmitting || localLabel != null) return
        localLabel = label
        action()
    }
    var showRaw by remember(effectId) { mutableStateOf(false) }
    val previewPairs = remember(ceoJson) { extractCeoPreviewPairs(ceoJson) }
    KiraCard(
        modifier = modifier.testTag("approval.$effectId"),
        containerColor = KiraLayers.card,
        borderColor = if (tainted) Kira.colors.danger.copy(alpha = 0.40f) else Kira.colors.warning.copy(alpha = 0.35f),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(kind, style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold), color = Kira.colors.onSurface)
            if (tainted) {
                KiraStatusPill(stringResource(Res.string.approval_untrusted), tone = KiraPillTone.DANGER, showDot = true)
            } else if (expired) {
                KiraStatusPill(stringResource(Res.string.approval_expired), tone = KiraPillTone.WARNING, showDot = true)
            } else {
                KiraStatusPill(stringResource(Res.string.approval_required), tone = KiraPillTone.WARNING, showDot = true)
            }
        }
        Text(target, style = Kira.typography.body, color = Kira.colors.onSurfaceVariant)
        if (previewPairs.isNotEmpty() && !showRaw) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                previewPairs.forEach { (k, v) ->
                    KiraStatusPill("$k: $v", tone = KiraPillTone.NEUTRAL)
                }
            }
        }
        if (showRaw) {
            Text(
                text = ceoJson,
                style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                color = Kira.colors.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RawPayloadShape)
                    .background(Kira.colors.surface)
                    .padding(10.dp),
            )
        }
        if (busy) {
            Row(
                Modifier.testTag("approval.$effectId.progress"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KiraProgress(Modifier.size(16.dp), color = Kira.colors.onSurface)
                Text(submittingLabel ?: localLabel ?: approving, style = Kira.typography.label, color = Kira.colors.onSurface)
            }
        } else if (errorMessage != null) {
            KiraErrorBanner(message = errorMessage)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            KiraButton(
                text = stringResource(Res.string.approval_approve_once),
                onClick = { submit(approving, onApprove) },
                enabled = !expired && !busy,
                modifier = Modifier.testTag("approval.$effectId.approve"),
            )
            if (!tainted && onApproveAlways != null) {
                KiraButton(
                    text = stringResource(Res.string.approval_always_allow),
                    onClick = { submit(resuming, onApproveAlways) },
                    enabled = !expired && !busy,
                    style = KiraButtonStyle.Secondary,
                )
            }
            KiraButton(
                text = stringResource(Res.string.approval_deny),
                onClick = { submit(denying, onDeny) },
                enabled = !busy,
                style = KiraButtonStyle.Destructive,
                modifier = Modifier.testTag("approval.$effectId.deny"),
            )
            if (!tainted && onApproveSession != null) {
                KiraButton(
                    text = stringResource(Res.string.approval_session),
                    onClick = { submit(resuming, onApproveSession) },
                    enabled = !expired && !busy,
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("approval.$effectId.session"),
                )
            }
            if (!tainted && onEnableFullAutonomy != null) {
                val workspace = workspaceLabel?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.approval_workspace)
                KiraButton(
                    text = stringResource(Res.string.approval_autonomy, workspace),
                    onClick = { submit(resuming, onEnableFullAutonomy) },
                    enabled = !expired && !busy,
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("approval.$effectId.autonomy"),
                )
            }
        }
        Text(
            text = if (showRaw) stringResource(Res.string.approval_hide_details) else stringResource(Res.string.approval_view_details),
            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
            color = Kira.colors.primary,
            modifier = Modifier
                .kiraClickable(shape = DetailsToggleShape, role = Role.Button, onClick = { showRaw = !showRaw })
                .padding(horizontal = 4.dp, vertical = 6.dp),
        )
    }
}
