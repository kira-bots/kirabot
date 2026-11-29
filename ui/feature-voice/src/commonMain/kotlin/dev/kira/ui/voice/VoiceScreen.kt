package dev.kira.ui.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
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
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.back
import dev.kira.ui.designsystem.resources.check_your_voice_provider_in_settings
import dev.kira.ui.designsystem.resources.connecting
import dev.kira.ui.designsystem.resources.connection_issue
import dev.kira.ui.designsystem.resources.interrupt
import dev.kira.ui.designsystem.resources.listening
import dev.kira.ui.designsystem.resources.listening_live_captions_will_appear_here
import dev.kira.ui.designsystem.resources.live
import dev.kira.ui.designsystem.resources.live_voice
import dev.kira.ui.designsystem.resources.mic_live
import dev.kira.ui.designsystem.resources.microphone_is_muted
import dev.kira.ui.designsystem.resources.microphone_unavailable
import dev.kira.ui.designsystem.resources.mute_microphone
import dev.kira.ui.designsystem.resources.opening_a_secure_voice_channel
import dev.kira.ui.designsystem.resources.preparing_a_response
import dev.kira.ui.designsystem.resources.reconnecting
import dev.kira.ui.designsystem.resources.restoring_your_voice_session
import dev.kira.ui.designsystem.resources.session_ended
import dev.kira.ui.designsystem.resources.set_up_live_voice
import dev.kira.ui.designsystem.resources.speak_naturally_tap_interrupt_or_end
import dev.kira.ui.designsystem.resources.speak_naturally_with_live_captions_and
import dev.kira.ui.designsystem.resources.speaking
import dev.kira.ui.designsystem.resources.tap_interrupt_anytime_to_jump_in
import dev.kira.ui.designsystem.resources.thinking
import dev.kira.ui.designsystem.resources.unmute_microphone
import dev.kira.ui.designsystem.resources.voice_issue_connection
import dev.kira.ui.designsystem.resources.voice_issue_microphone
import dev.kira.ui.designsystem.resources.voice_issue_needs_setup
import dev.kira.ui.designsystem.resources.voice_issue_session_limit
import dev.kira.ui.designsystem.resources.voice_paused
import dev.kira.ui.designsystem.resources.voice_state_connecting
import dev.kira.ui.designsystem.resources.voice_state_error
import dev.kira.ui.designsystem.resources.voice_state_idle
import dev.kira.ui.designsystem.resources.voice_state_listening
import dev.kira.ui.designsystem.resources.voice_state_speaking
import dev.kira.ui.designsystem.resources.voice_state_thinking
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Immutable
data class VoiceScreenState(
    val sessionState: String = "Idle",
    val active: Boolean = false,
    val micActive: Boolean = false,
    val routeLabel: String = "OpenAI Realtime · Gemini Live",
    val captionsText: String = "",
    val costFormatted: String = "$0.00",
    val softCapWarned: Boolean = false,
    val micMuted: Boolean = false,
    val issue: VoiceIssue? = null,
)

enum class VoiceIssue(val message: StringResource) {
    NEEDS_SETUP(Res.string.voice_issue_needs_setup),
    MICROPHONE(Res.string.voice_issue_microphone),
    CONNECTION(Res.string.voice_issue_connection),
    SESSION_LIMIT(Res.string.voice_issue_session_limit),
}

/**
 * State-responsive Live Voice experience (T-R1-UI-08):
 * - Idle: calm, centered focus with Cobalt [KiraVoiceVisualizer], concise introduction, and Start CTA
 *   (no huge empty transcript box!).
 * - Active: compact visualizer + live state/mic/cost pills + expanded scrollable live transcript +
 *   ergonomic Interrupt & End controls.
 */
@Composable
fun VoiceScreen(
    state: VoiceScreenState,
    onStartSession: () -> Unit,
    onEndSession: () -> Unit,
    onBargeIn: () -> Unit,
    onClose: () -> Unit = {},
    onToggleMicrophone: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    val colors = Kira.colors
    val normalizedState = state.sessionState.trim().lowercase()
    val isSpeaking = state.active && normalizedState.contains("speak")
    val connecting = normalizedState.contains("connect")
    val showExpandedTranscript = state.captionsText.isNotBlank() || (state.active && !connecting)

    val (headline, guidance, statusTone) = when {
        state.issue != null -> Triple(
            when (state.issue) {
                VoiceIssue.NEEDS_SETUP -> stringResource(Res.string.set_up_live_voice)
                VoiceIssue.MICROPHONE -> stringResource(Res.string.microphone_unavailable)
                VoiceIssue.CONNECTION -> stringResource(Res.string.connection_issue)
                VoiceIssue.SESSION_LIMIT -> stringResource(Res.string.session_ended)
            },
            stringResource(state.issue.message),
            if (state.issue == VoiceIssue.SESSION_LIMIT) KiraPillTone.NEUTRAL else KiraPillTone.WARNING,
        )
        normalizedState.contains("error") || normalizedState.contains("fail") -> Triple(
            stringResource(Res.string.connection_issue),
            stringResource(Res.string.check_your_voice_provider_in_settings),
            KiraPillTone.DANGER,
        )
        normalizedState.contains("reconnect") -> Triple(
            stringResource(Res.string.reconnecting),
            stringResource(Res.string.restoring_your_voice_session),
            KiraPillTone.WARNING,
        )
        normalizedState.contains("connect") -> Triple(
            stringResource(Res.string.connecting),
            stringResource(Res.string.opening_a_secure_voice_channel),
            KiraPillTone.ACCENT,
        )
        normalizedState.contains("think") -> Triple(
            stringResource(Res.string.thinking),
            stringResource(Res.string.preparing_a_response),
            KiraPillTone.ACCENT,
        )
        normalizedState.contains("speak") -> Triple(
            stringResource(Res.string.speaking),
            stringResource(Res.string.tap_interrupt_anytime_to_jump_in),
            KiraPillTone.ACCENT,
        )
        normalizedState.contains("pause") || normalizedState.contains("mute") -> Triple(
            stringResource(Res.string.voice_paused),
            stringResource(Res.string.microphone_is_muted),
            KiraPillTone.WARNING,
        )
        state.active || normalizedState.contains("listen") -> Triple(
            stringResource(Res.string.listening),
            stringResource(Res.string.speak_naturally_tap_interrupt_or_end),
            KiraPillTone.SUCCESS,
        )
        else -> Triple(
            stringResource(Res.string.live_voice),
            stringResource(Res.string.speak_naturally_with_live_captions_and),
            KiraPillTone.NEUTRAL,
        )
    }

    val localizedStateBadge = when {
        normalizedState.contains("listen") -> stringResource(Res.string.voice_state_listening)
        normalizedState.contains("speak") -> stringResource(Res.string.voice_state_speaking)
        normalizedState.contains("connect") -> stringResource(Res.string.voice_state_connecting)
        normalizedState.contains("think") -> stringResource(Res.string.voice_state_thinking)
        normalizedState.contains("error") -> stringResource(Res.string.voice_state_error)
        else -> stringResource(Res.string.voice_state_idle)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.surface)
            .testTag("voice.root"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Minimal top chrome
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
                    contentDescriptionText = stringResource(Res.string.back),
                    onClick = onClose,
                    sizeDp = 34,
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
                        text = stringResource(Res.string.mic_live),
                        tone = KiraPillTone.DANGER,
                        showDot = true,
                    )
                }
                if (state.active || state.captionsText.isNotBlank()) {
                    KiraStatusPill(
                        text = state.costFormatted,
                        tone = if (state.softCapWarned) KiraPillTone.WARNING else KiraPillTone.NEUTRAL,
                        modifier = Modifier.testTag("voice.cost"),
                    )
                }
            }
        }
        KiraDivider()

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .widthIn(max = 620.dp)
                .padding(horizontal = KiraSpacing.xl, vertical = KiraSpacing.l),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KiraStatusPill(
                    text = localizedStateBadge,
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

            if (showExpandedTranscript) {
                // Active / populated transcript layout
                Spacer(Modifier.height(10.dp))
                KiraVoiceVisualizer(
                    active = state.active,
                    speaking = isSpeaking,
                    size = 80.dp,
                    modifier = Modifier.testTag("voice.orb"),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = headline,
                    style = Kira.typography.title,
                    color = colors.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = guidance,
                    style = Kira.typography.caption,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))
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
                            KiraStatusPill(
                                text = stringResource(Res.string.live),
                                tone = KiraPillTone.ACCENT,
                                showDot = true,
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
                                stringResource(Res.string.listening_live_captions_will_appear_here)
                            },
                            style = Kira.typography.body,
                            color = if (state.captionsText.isBlank()) colors.onSurfaceVariant else colors.onSurface,
                        )
                    }
                }
            } else {
                // Calm, balanced Idle state — no oversized empty transcript panel
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    KiraVoiceVisualizer(
                        active = state.active,
                        speaking = false,
                        size = 112.dp,
                        modifier = Modifier.testTag("voice.orb"),
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = headline,
                        style = Kira.typography.display,
                        color = colors.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = guidance,
                        style = Kira.typography.body,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 320.dp),
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            if (state.active) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KiraCircleIconButton(
                        icon = if (state.micMuted) KiraIconKind.MUTE else KiraIconKind.MIC,
                        contentDescriptionText = if (state.micMuted) {
                            stringResource(Res.string.unmute_microphone)
                        } else {
                            stringResource(Res.string.mute_microphone)
                        },
                        onClick = onToggleMicrophone,
                        enabled = !connecting,
                        sizeDp = 48,
                        modifier = Modifier.testTag("voice.mic"),
                    )
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .kiraClickable(
                                shape = RoundedCornerShape(999.dp),
                                role = Role.Button,
                                contentDescriptionText = stringResource(Res.string.interrupt),
                                enabled = isSpeaking,
                                onClick = onBargeIn,
                            )
                            .background(colors.surfaceElevated)
                            .testTag("voice.bargein")
                            .padding(horizontal = 8.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KiraVectorIcon(kind = KiraIconKind.MUTE, tint = colors.onSurface, size = 16.dp)
                        Text(
                            text = stringResource(Res.string.interrupt),
                            style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .kiraClickable(
                                shape = RoundedCornerShape(999.dp),
                                role = Role.Button,
                                contentDescriptionText = strings.endVoice,
                                onClick = onEndSession,
                            )
                            .background(colors.danger)
                            .testTag("voice.end")
                            .padding(horizontal = 8.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KiraVectorIcon(kind = KiraIconKind.STOP, tint = colors.surface, size = 15.dp)
                        Text(
                            text = strings.endVoice,
                            style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.surface,
                        )
                    }
                }
            } else if (state.issue == VoiceIssue.NEEDS_SETUP) {
                KiraPrimaryPillButton(
                    text = strings.settingsTitle,
                    onClick = onOpenSettings,
                    modifier = Modifier.fillMaxWidth().testTag("voice.setup"),
                )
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
