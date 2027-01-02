@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.voice

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraVoiceVisualizer
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.app_name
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
import dev.kira.ui.designsystem.resources.voice_speaker_you
import dev.kira.ui.designsystem.resources.voice_state_connecting
import dev.kira.ui.designsystem.resources.voice_state_error
import dev.kira.ui.designsystem.resources.voice_state_idle
import dev.kira.ui.designsystem.resources.voice_state_listening
import dev.kira.ui.designsystem.resources.voice_state_speaking
import dev.kira.ui.designsystem.resources.voice_state_thinking
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraSpacing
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
    showTopBar: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val strings = LocalKiraStrings.current
    val colors = Kira.colors
    val normalizedState = state.sessionState.trim().lowercase()
    val isSpeaking = state.active && normalizedState.contains("speak")
    val isReconnecting = normalizedState.contains("reconnect")
    val connecting = !isReconnecting && normalizedState.contains("connect")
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
        state.micMuted || normalizedState.contains("pause") || normalizedState.contains("mute") -> Triple(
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
        state.micMuted || normalizedState.contains("pause") || normalizedState.contains("mute") -> stringResource(Res.string.voice_paused)
        normalizedState.contains("reconnect") -> stringResource(Res.string.reconnecting)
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
            .safeDrawingPadding()
            .testTag("voice.root"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (showTopBar) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KiraCircleIconButton(
                    icon = KiraIconKind.BACK,
                    contentDescriptionText = stringResource(Res.string.back),
                    onClick = onClose,
                    sizeDp = 36,
                    modifier = Modifier.testTag("voice.close"),
                )
                Text(
                    text = strings.voiceTitle,
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = Kira.typography.title,
                    color = colors.onSurface,
                    textAlign = TextAlign.Start,
                )
            }
        }

        BoxWithConstraints(
            modifier = Modifier.weight(1f).widthIn(max = 620.dp).fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight).padding(horizontal = KiraSpacing.l, vertical = KiraSpacing.m),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = if (showExpandedTranscript) Arrangement.Top else Arrangement.Center,
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    KiraStatusPill(localizedStateBadge, tone = statusTone, showDot = state.active)
                    if (state.micActive) {
                        KiraStatusPill(stringResource(Res.string.mic_live), tone = KiraPillTone.DANGER, showDot = true)
                    }
                    if (state.active || state.captionsText.isNotBlank()) {
                        KiraStatusPill(
                            text = state.costFormatted,
                            tone = if (state.softCapWarned) KiraPillTone.WARNING else KiraPillTone.NEUTRAL,
                            modifier = Modifier.testTag("voice.cost"),
                        )
                    }
                }
                Text(
                    state.routeLabel,
                    style = Kira.typography.caption.copy(textDirection = TextDirection.Content),
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                KiraVoiceVisualizer(
                    active = state.active,
                    speaking = isSpeaking,
                    size = if (showExpandedTranscript) 64.dp else 84.dp,
                    modifier = Modifier.testTag("voice.orb"),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    headline,
                    style = Kira.typography.title,
                    color = colors.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(4.dp))
                Text(guidance, style = Kira.typography.body, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                if (showExpandedTranscript) {
                    Spacer(Modifier.height(12.dp))
                    KiraCard(modifier = Modifier.fillMaxWidth().testTag("voice.captions")) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(strings.captionsLabel, style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold), color = colors.onSurface)
                            if (state.active) KiraStatusPill(stringResource(Res.string.live), tone = KiraPillTone.ACCENT, showDot = true)
                        }
                        KiraDivider()
                        if (state.captionsText.isBlank()) {
                            Text(
                                text = stringResource(Res.string.listening_live_captions_will_appear_here),
                                style = Kira.typography.body.copy(textDirection = TextDirection.Content),
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            val youLabel = stringResource(Res.string.voice_speaker_you)
                            val kiraLabel = stringResource(Res.string.app_name)
                            val turns = remember(state.captionsText) { parseVoiceTranscriptTurns(state.captionsText) }
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                turns.forEach { turn ->
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        val speakerText = when (turn.speaker) {
                                            VoiceTranscriptSpeaker.USER -> "$youLabel:"
                                            VoiceTranscriptSpeaker.ASSISTANT -> "$kiraLabel:"
                                            VoiceTranscriptSpeaker.NONE -> null
                                        }
                                        if (speakerText != null) {
                                            Text(
                                                text = speakerText,
                                                style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                                color = if (turn.speaker == VoiceTranscriptSpeaker.ASSISTANT) colors.primary else colors.onSurfaceVariant,
                                                textAlign = TextAlign.Start,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }
                                        if (turn.text.isNotBlank()) {
                                            Text(
                                                text = turn.text,
                                                style = Kira.typography.body.copy(textDirection = TextDirection.Content),
                                                color = colors.onSurface,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Column(
            modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth().padding(horizontal = KiraSpacing.m, vertical = KiraSpacing.s),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (state.active) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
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
                    KiraButton(
                        text = stringResource(Res.string.interrupt),
                        onClick = onBargeIn,
                        enabled = isSpeaking,
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("voice.bargein"),
                    )
                    KiraButton(
                        text = strings.endVoice,
                        onClick = onEndSession,
                        style = KiraButtonStyle.Destructive,
                        icon = KiraIconKind.STOP,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("voice.end"),
                    )
                }
            } else if (state.issue == VoiceIssue.NEEDS_SETUP) {
                KiraPrimaryPillButton(
                    text = strings.settingsTitle,
                    onClick = onOpenSettings,
                    modifier = Modifier.testTag("voice.setup"),
                )
            } else {
                KiraPrimaryPillButton(
                    text = strings.startVoice,
                    icon = KiraIconKind.MIC,
                    onClick = onStartSession,
                    modifier = Modifier.testTag("voice.start"),
                )
            }
        }
    }
}

private enum class VoiceTranscriptSpeaker { USER, ASSISTANT, NONE }

private data class VoiceTranscriptTurn(
    val speaker: VoiceTranscriptSpeaker,
    val text: String,
)

private val VOICE_TURN_PREFIX_REGEX = Regex("""^(You|Kira)\s*:\s*([\s\S]*)$""", RegexOption.IGNORE_CASE)
private val VOICE_PARAGRAPH_SPLIT_REGEX = Regex("""\n{2,}""")

private fun parseVoiceTranscriptTurns(raw: String): List<VoiceTranscriptTurn> =
    raw.split(VOICE_PARAGRAPH_SPLIT_REGEX)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { block ->
            val match = VOICE_TURN_PREFIX_REGEX.matchEntire(block)
            if (match != null) {
                val speaker = if (match.groupValues[1].equals("You", ignoreCase = true)) {
                    VoiceTranscriptSpeaker.USER
                } else {
                    VoiceTranscriptSpeaker.ASSISTANT
                }
                VoiceTranscriptTurn(speaker = speaker, text = match.groupValues[2].trim())
            } else {
                VoiceTranscriptTurn(speaker = VoiceTranscriptSpeaker.NONE, text = block)
            }
        }
