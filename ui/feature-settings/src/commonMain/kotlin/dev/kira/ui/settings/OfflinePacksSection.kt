package dev.kira.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.offline_packs_cap_embeddings
import dev.kira.ui.designsystem.resources.offline_packs_cap_stt
import dev.kira.ui.designsystem.resources.offline_packs_cap_vad
import dev.kira.ui.designsystem.resources.offline_packs_download
import dev.kira.ui.designsystem.resources.offline_packs_remove
import dev.kira.ui.designsystem.resources.offline_packs_retry
import dev.kira.ui.designsystem.resources.offline_packs_section_subtitle
import dev.kira.ui.designsystem.resources.offline_packs_section_title
import dev.kira.ui.designsystem.resources.offline_packs_size_mb
import dev.kira.ui.designsystem.resources.offline_packs_status_active
import dev.kira.ui.designsystem.resources.offline_packs_status_downloading
import dev.kira.ui.designsystem.resources.offline_packs_status_failed
import dev.kira.ui.designsystem.resources.offline_packs_status_installed
import dev.kira.ui.designsystem.resources.offline_packs_status_not_installed
import dev.kira.ui.designsystem.resources.offline_packs_status_verifying
import dev.kira.ui.designsystem.theme.Kira
import org.jetbrains.compose.resources.stringResource

enum class OfflinePackCapabilityUi { VAD, STT, EMBEDDINGS }

enum class OfflinePackStateUi { NOT_INSTALLED, DOWNLOADING, VERIFYING, INSTALLED, ACTIVE, FAILED }

@Immutable
data class OfflinePackRowUi(
    val id: String,
    val displayName: String,
    val capability: OfflinePackCapabilityUi,
    val approxMegabytes: Int,
    val license: String,
    val state: OfflinePackStateUi = OfflinePackStateUi.NOT_INSTALLED,
    val enabled: Boolean = false,
    val errorDetail: String? = null,
)

/**
 * Settings section for optional on-device offline voice & embedding packs (Silero VAD, Whisper base-int8,
 * EmbeddingGemma-300M 512d Q4). Fully localized in English and Arabic with RTL support.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OfflinePacksSection(
    packs: List<OfflinePackRowUi>,
    onDownload: (packId: String) -> Unit,
    onToggleEnabled: (packId: String, enabled: Boolean) -> Unit,
    onRemove: (packId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (packs.isEmpty()) return
    val colors = Kira.colors

    Column(
        modifier = modifier.fillMaxWidth().testTag("settings.offline-packs.section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(Res.string.offline_packs_section_title),
            style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        KiraCard(containerColor = colors.surfaceVariant) {
            Text(
                text = stringResource(Res.string.offline_packs_section_subtitle),
                style = Kira.typography.caption,
                color = colors.onSurfaceVariant,
            )
            packs.forEachIndexed { index, pack ->
                if (index > 0) KiraDivider()
                OfflinePackRow(
                    pack = pack,
                    onDownload = { onDownload(pack.id) },
                    onToggleEnabled = { enabled -> onToggleEnabled(pack.id, enabled) },
                    onRemove = { onRemove(pack.id) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfflinePackRow(
    pack: OfflinePackRowUi,
    onDownload: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    val colors = Kira.colors
    val capabilityLabel = when (pack.capability) {
        OfflinePackCapabilityUi.VAD -> stringResource(Res.string.offline_packs_cap_vad)
        OfflinePackCapabilityUi.STT -> stringResource(Res.string.offline_packs_cap_stt)
        OfflinePackCapabilityUi.EMBEDDINGS -> stringResource(Res.string.offline_packs_cap_embeddings)
    }
    val sizeLabel = stringResource(Res.string.offline_packs_size_mb, pack.approxMegabytes.coerceAtLeast(1))
    val (pillText, pillTone) = when (pack.state) {
        OfflinePackStateUi.ACTIVE -> stringResource(Res.string.offline_packs_status_active) to KiraPillTone.SUCCESS
        OfflinePackStateUi.INSTALLED -> stringResource(Res.string.offline_packs_status_installed) to KiraPillTone.ACCENT
        OfflinePackStateUi.DOWNLOADING -> stringResource(Res.string.offline_packs_status_downloading) to KiraPillTone.ACCENT
        OfflinePackStateUi.VERIFYING -> stringResource(Res.string.offline_packs_status_verifying) to KiraPillTone.ACCENT
        OfflinePackStateUi.FAILED -> stringResource(Res.string.offline_packs_status_failed) to KiraPillTone.DANGER
        OfflinePackStateUi.NOT_INSTALLED -> stringResource(Res.string.offline_packs_status_not_installed) to KiraPillTone.NEUTRAL
    }

    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("settings.offline-pack.${pack.id}"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = pack.displayName,
                    style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface,
                )
                Text(
                    text = "$capabilityLabel · $sizeLabel · ${pack.license}",
                    style = Kira.typography.caption,
                    color = colors.onSurfaceVariant,
                )
            }
            if (pack.state == OfflinePackStateUi.INSTALLED || pack.state == OfflinePackStateUi.ACTIVE) {
                KiraSwitch(
                    checked = pack.enabled,
                    onCheckedChange = onToggleEnabled,
                    label = pack.displayName,
                    modifier = Modifier.testTag("settings.offline-pack.${pack.id}.toggle"),
                )
            } else {
                KiraStatusPill(text = pillText, tone = pillTone)
            }
        }

        if (!pack.errorDetail.isNullOrBlank()) {
            Text(
                text = pack.errorDetail,
                style = Kira.typography.caption,
                color = colors.danger,
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when (pack.state) {
                OfflinePackStateUi.NOT_INSTALLED -> {
                    KiraButton(
                        text = stringResource(Res.string.offline_packs_download),
                        onClick = onDownload,
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.testTag("settings.offline-pack.${pack.id}.download"),
                    )
                }
                OfflinePackStateUi.FAILED -> {
                    KiraButton(
                        text = stringResource(Res.string.offline_packs_retry),
                        onClick = onDownload,
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.testTag("settings.offline-pack.${pack.id}.retry"),
                    )
                }
                OfflinePackStateUi.INSTALLED, OfflinePackStateUi.ACTIVE -> {
                    KiraStatusPill(text = pillText, tone = pillTone)
                    KiraButton(
                        text = stringResource(Res.string.offline_packs_remove),
                        onClick = onRemove,
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.testTag("settings.offline-pack.${pack.id}.remove"),
                    )
                }
                OfflinePackStateUi.DOWNLOADING, OfflinePackStateUi.VERIFYING -> Unit
            }
        }
    }
}
