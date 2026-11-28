package dev.kira.ui.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSectionHeader
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing

@Immutable
data class VoiceScreenState(
    val sessionState: String = "Idle",
    val active: Boolean = false,
    val micActive: Boolean = false,
    val routeLabel: String = "OpenAI Realtime · Gemini Live",
    val captionsText: String = "",
    val costFormatted: String = "$0.00",
    val softCapWarned: Boolean = false,
)

/** Flagship Live Voice screen with multi-ring radial gradient orb, live captions, and cost meter (T-R1-UI-08). */
@Composable
fun VoiceScreen(
    state: VoiceScreenState,
    onStartSession: () -> Unit,
    onEndSession: () -> Unit,
    onBargeIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    Box(
        modifier = modifier.fillMaxSize().background(Kira.colors.surface).testTag("voice.root"),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .padding(KiraSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(KiraSpacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            KiraSectionHeader(strings.voiceTitle, subtitle = state.routeLabel, icon = KiraIconKind.VOICE)
            Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.s)) {
                KiraStatusPill(
                    text = state.sessionState,
                    tone = if (state.active) KiraPillTone.ACCENT else KiraPillTone.NEUTRAL,
                    showDot = state.active,
                )
                if (state.micActive) KiraStatusPill("Mic live", tone = KiraPillTone.DANGER, showDot = true)
                KiraStatusPill(
                    text = "Session ${state.costFormatted}",
                    tone = if (state.softCapWarned) KiraPillTone.WARNING else KiraPillTone.NEUTRAL,
                    modifier = Modifier.testTag("voice.cost"),
                )
            }

            // Concentric luminous voice orb (reduced-motion safe)
            Box(
                modifier = Modifier.size(180.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(176.dp)
                        .clip(CircleShape)
                        .background(
                            (if (state.active) Kira.colors.accent else Kira.colors.primary).copy(alpha = if (state.active) 0.14f else 0.06f),
                        )
                        .border(
                            1.dp,
                            (if (state.active) Kira.colors.accent else Kira.colors.outline).copy(alpha = 0.25f),
                            CircleShape,
                        ),
                )
                Box(
                    modifier = Modifier
                        .size(134.dp)
                        .clip(CircleShape)
                        .background(
                            if (state.active) {
                                Brush.radialGradient(listOf(Kira.colors.accent, Kira.colors.primary))
                            } else {
                                Brush.radialGradient(listOf(Kira.colors.surfaceElevated, Kira.colors.surfaceVariant))
                            },
                        )
                        .border(1.dp, Kira.colors.primary.copy(alpha = if (state.active) 0.6f else 0.25f), CircleShape)
                        .testTag("voice.orb"),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        KiraVectorIcon(
                            kind = if (state.active) KiraIconKind.VOICE else KiraIconKind.MIC,
                            tint = if (state.active) Kira.colors.onPrimary else Kira.colors.primary,
                            size = 30.dp,
                        )
                        Text(
                            text = if (state.active) state.sessionState else "Ready",
                            style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                            color = if (state.active) Kira.colors.onPrimary else Kira.colors.onSurfaceVariant,
                        )
                    }
                }
            }

            KiraCard(
                modifier = Modifier.fillMaxWidth().weight(1f).testTag("voice.captions"),
                containerColor = Kira.colors.surfaceVariant,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    KiraVectorIcon(kind = KiraIconKind.CHAT, tint = Kira.colors.accent, size = 15.dp)
                    Text(strings.captionsLabel, style = Kira.typography.label, color = Kira.colors.onSurfaceVariant)
                }
                Text(
                    state.captionsText.ifBlank { "Live captions appear here as you speak. Tool actions still require explicit approval." },
                    style = Kira.typography.body,
                    color = Kira.colors.onSurface,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(KiraSpacing.m)) {
                if (!state.active) {
                    KiraButton(strings.startVoice, onClick = onStartSession, modifier = Modifier.testTag("voice.start"))
                } else {
                    KiraButton("Interrupt", onClick = onBargeIn, style = KiraButtonStyle.Secondary, modifier = Modifier.testTag("voice.bargein"))
                    KiraButton(strings.endVoice, onClick = onEndSession, style = KiraButtonStyle.Destructive, modifier = Modifier.testTag("voice.end"))
                }
            }
        }
    }
}
