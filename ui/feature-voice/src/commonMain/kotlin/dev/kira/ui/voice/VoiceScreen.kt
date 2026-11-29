package dev.kira.ui.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.KiraVoiceVisualizer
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

/**
 * Focused, practical Live Voice experience (T-R1-UI-08):
 * - Restrained warm-amber [KiraVoiceVisualizer] (calm resting ring when Idle; luminous pulse only when active).
 * - Honest state feedback (Idle, Connecting, Listening, Thinking, Speaking, Paused, Reconnecting, Error).
 * - Generous, readable scrollable live transcript pane.
 * - Ergonomic Start / Interrupt / End controls.
 */
@Composable
fun VoiceScreen(
    state: VoiceScreenState,
    onStartSession: () -> Unit,
    onEndSession: () -> Unit,
    onBargeIn: () -> Unit,
    onClose: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    val colors = Kira.colors
    val normalizedState = state.sessionState.trim().lowercase()
    val isSpeaking = state.active && normalizedState.contains("speak")

    val (headline, guidance, statusTone) = when {
        normalizedState.contains("error") || normalizedState.contains("fail") -> Triple(
            "Connection issue",
            "Check your voice provider in Settings and try again.",
            KiraPillTone.DANGER,
        )
        normalizedState.contains("reconnect") -> Triple(
            "Reconnecting…",
            "Restoring your voice session.",
            KiraPillTone.WARNING,
        )
        normalizedState.contains("connect") -> Triple(
            "Connecting…",
            "Opening a secure voice channel.",
            KiraPillTone.ACCENT,
        )
        normalizedState.contains("think") -> Triple(
            "Thinking…",
            "Preparing a response.",
            KiraPillTone.ACCENT,
        )
        normalizedState.contains("speak") -> Triple(
            "Speaking",
            "Tap Interrupt anytime to jump in.",
            KiraPillTone.ACCENT,
        )
        normalizedState.contains("pause") || normalizedState.contains("mute") -> Triple(
            "Paused",
            "Microphone is muted.",
            KiraPillTone.WARNING,
        )
        state.active || normalizedState.contains("listen") -> Triple(
            "Listening",
            "Speak naturally. Tap Interrupt or End anytime.",
            KiraPillTone.SUCCESS,
        )
        else -> Triple(
            "Voice session idle",
            "Tap Start voice to begin a live conversation.",
            KiraPillTone.NEUTRAL,
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.surface)
            .testTag("voice.root"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Minimal top chrome: Back + Title + Session cost
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KiraCircleIconButton(
                    icon = KiraIconKind.BACK,
                    contentDescriptionText = "Back",
                    onClick = onClose,
                    sizeDp = 32,
                    modifier = Modifier.testTag("voice.close"),
                )
                Text(
                    text = strings.voiceTitle,
                    style = Kira.typography.title,
                    color = colors.onSurface,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.micActive) {
                    KiraStatusPill(
                        text = "Mic live",
                        tone = KiraPillTone.DANGER,
                        showDot = true,
                    )
                }
                KiraStatusPill(
                    text = state.costFormatted,
                    tone = if (state.softCapWarned) KiraPillTone.WARNING else KiraPillTone.NEUTRAL,
                    modifier = Modifier.testTag("voice.cost"),
                )
            }
        }
        KiraDivider()

        // Main focused column: Visualizer + Honest State + Generous Transcript + Ergonomic Controls
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .widthIn(max = 620.dp)
                .padding(horizontal = KiraSpacing.xl, vertical = KiraSpacing.m),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Subtle route metadata line
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KiraStatusPill(
                    text = state.sessionState.ifBlank { "Idle" },
                    tone = statusTone,
                    showDot = state.active,
                )
                Text(
                    text = state.routeLabel,
                    style = Kira.typography.caption,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(14.dp))

            KiraVoiceVisualizer(
                active = state.active,
                speaking = isSpeaking,
                size = 104.dp,
                modifier = Modifier.testTag("voice.orb"),
            )

            Spacer(Modifier.height(10.dp))

            Text(
                text = headline,
                style = Kira.typography.display,
                color = colors.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = guidance,
                style = Kira.typography.caption,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 320.dp),
            )

            Spacer(Modifier.height(18.dp))

            // Generous readable scrollable live transcript pane
            KiraCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("voice.captions"),
                containerColor = colors.surfaceVariant,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = strings.captionsLabel,
                        style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurfaceVariant,
                    )
                    if (state.active) {
                        Text(
                            text = "Live",
                            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                            color = colors.primary,
                        )
                    }
                }
                KiraDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = state.captionsText.ifBlank {
                            "Live transcript appears here once a voice session starts. External actions still ask for your approval."
                        },
                        style = Kira.typography.body,
                        color = if (state.captionsText.isBlank()) colors.onSurfaceVariant else colors.onSurface,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // Ergonomic primary controls
            if (state.active) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(999.dp))
                            .background(colors.surfaceElevated)
                            .clickable(onClick = onBargeIn)
                            .semantics { role = Role.Button; contentDescription = "Interrupt" }
                            .testTag("voice.bargein")
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KiraVectorIcon(kind = KiraIconKind.MUTE, tint = colors.onSurface, size = 16.dp)
                        Text(
                            text = "Interrupt",
                            style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(999.dp))
                            .background(colors.danger)
                            .clickable(onClick = onEndSession)
                            .semantics { role = Role.Button; contentDescription = strings.endVoice }
                            .testTag("voice.end")
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KiraVectorIcon(kind = KiraIconKind.STOP, tint = colors.onPrimary, size = 15.dp)
                        Text(
                            text = strings.endVoice,
                            style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onPrimary,
                        )
                    }
                }
            } else {
                KiraPrimaryPillButton(
                    text = strings.startVoice,
                    icon = KiraIconKind.MIC,
                    onClick = onStartSession,
                    modifier = Modifier.fillMaxWidth().testTag("voice.start"),
                )
            }
        }
    }
}
