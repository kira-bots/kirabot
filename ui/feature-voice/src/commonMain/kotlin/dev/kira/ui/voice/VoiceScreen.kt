package dev.kira.ui.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing

@Immutable
data class VoiceScreenState(
    val sessionState: String = "Idle",
    val active: Boolean = false,
    val micActive: Boolean = false,
    val routeLabel: String = "OpenAI Realtime / Gemini Live",
    val captionsText: String = "",
    val costFormatted: String = "$0.00",
    val softCapWarned: Boolean = false,
)

/** Live voice screen with orb, mic indicator, live captions (on by default), and cost meter (T-R1-UI-08, AT-LIVE-04/05). */
@Composable
fun VoiceScreen(
    state: VoiceScreenState,
    onStartSession: () -> Unit,
    onEndSession: () -> Unit,
    onBargeIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    Column(
        modifier = modifier.fillMaxSize().padding(KiraSpacing.l).testTag("voice.root"),
        verticalArrangement = Arrangement.spacedBy(KiraSpacing.l),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        KiraSectionHeader(strings.voiceTitle, subtitle = state.routeLabel)
        Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
            KiraStatusPill(state.sessionState, tone = if (state.active) KiraPillTone.ACCENT else KiraPillTone.NEUTRAL)
            if (state.micActive) KiraStatusPill("Mic live", tone = KiraPillTone.DANGER)
            KiraStatusPill(
                "Cost: ${state.costFormatted}",
                tone = if (state.softCapWarned) KiraPillTone.WARNING else KiraPillTone.NEUTRAL,
                modifier = Modifier.testTag("voice.cost"),
            )
        }

        // Static / reduced-motion-safe voice orb
        Box(
            modifier = Modifier
                .size(120.dp)
                .clip(CircleShape)
                .background(if (state.active) Kira.colors.primary else Kira.colors.surfaceVariant)
                .testTag("voice.orb"),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (state.active) state.sessionState else "Ready",
                style = Kira.typography.label,
                color = if (state.active) Kira.colors.onPrimary else Kira.colors.onSurface,
            )
        }

        KiraCard(modifier = Modifier.fillMaxWidth().weight(1f).testTag("voice.captions")) {
            Text(strings.captionsLabel, style = Kira.typography.label, color = Kira.colors.onSurfaceVariant)
            Text(
                state.captionsText.ifBlank { "Live captions appear here as you speak." },
                style = Kira.typography.body,
                color = Kira.colors.onSurface,
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
            if (!state.active) {
                KiraButton(strings.startVoice, onClick = onStartSession, modifier = Modifier.testTag("voice.start"))
            } else {
                KiraButton("Interrupt", onClick = onBargeIn, style = KiraButtonStyle.Secondary, modifier = Modifier.testTag("voice.bargein"))
                KiraButton(strings.endVoice, onClick = onEndSession, style = KiraButtonStyle.Destructive, modifier = Modifier.testTag("voice.end"))
            }
        }
    }
}
