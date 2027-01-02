@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.voice_direct_send_short
import dev.kira.ui.designsystem.resources.voice_discard
import dev.kira.ui.designsystem.resources.voice_failed
import dev.kira.ui.designsystem.resources.voice_failed_network
import dev.kira.ui.designsystem.resources.voice_failed_no_route
import dev.kira.ui.designsystem.resources.voice_failed_no_speech
import dev.kira.ui.designsystem.resources.voice_message_label
import dev.kira.ui.designsystem.resources.voice_play
import dev.kira.ui.designsystem.resources.voice_play_draft
import dev.kira.ui.designsystem.resources.voice_recording
import dev.kira.ui.designsystem.resources.voice_retry
import dev.kira.ui.designsystem.resources.voice_review_body
import dev.kira.ui.designsystem.resources.voice_review_title
import dev.kira.ui.designsystem.resources.voice_send
import dev.kira.ui.designsystem.resources.voice_stop_playback
import dev.kira.ui.designsystem.resources.voice_stop_recording
import dev.kira.ui.designsystem.resources.voice_transcribing
import dev.kira.ui.designsystem.resources.voice_transcript
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

/** Why a voice message has no transcript yet; the recording itself is always kept (AT-VMSG-02). */
enum class VoiceDraftFailure { NO_ROUTE, NO_SPEECH, NETWORK, FAILED }

/** A recorded voice message waiting for review (AT-VMSG-01). */
@Immutable
data class VoiceDraftUi(
    val transcript: String,
    val durationMillis: Long,
    val failure: VoiceDraftFailure? = null,
)

/** The composer's voice message state. At most one of recording, transcribing and a draft is active. */
@Immutable
data class VoiceComposerUi(
    val recording: Boolean = false,
    val elapsedMillis: Long = 0L,
    val transcribing: Boolean = false,
    val draft: VoiceDraftUi? = null,
    /** The message whose recording is playing, if any. */
    val playingMessageId: String? = null,
    /** The assistant message currently being read aloud via OS TTS, if any. */
    val readingMessageId: String? = null,
    /** When true, transcribed voice messages send immediately instead of opening the preview sheet first. */
    val directSend: Boolean = false,
)

/** Voice message actions; [None] hides recording. */
@Stable
interface VoiceMessageActions {
    fun startRecording()
    fun stopRecording()
    fun discard()
    fun retryTranscription()
    fun send(text: String)
    fun play(messageId: String)
    fun stopPlayback()
    fun playDraft() = Unit
    fun toggleReadAloud(messageId: String, text: String) = Unit
    fun setDirectSend(enabled: Boolean) = Unit

    object None : VoiceMessageActions {
        override fun startRecording() = Unit
        override fun stopRecording() = Unit
        override fun discard() = Unit
        override fun retryTranscription() = Unit
        override fun send(text: String) = Unit
        override fun play(messageId: String) = Unit
        override fun stopPlayback() = Unit
    }
}

/** "1:05" for a duration in milliseconds. */
fun formatVoiceDuration(millis: Long): String {
    val seconds = (millis / 1000L).coerceAtLeast(0L)
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

/** Replaces the composer while recording or transcribing: elapsed time, stop, discard. */
@Composable
internal fun VoiceRecordingBar(state: VoiceComposerUi, actions: VoiceMessageActions, modifier: Modifier = Modifier) {
    val colors = Kira.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(colors.surfaceElevated)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag("chat.voice.bar"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (state.recording) {
            androidx.compose.foundation.layout.Box(
                Modifier.size(10.dp).clip(CircleShape).background(colors.danger),
            )
        }
        Text(
            text = if (state.recording) {
                stringResource(Res.string.voice_recording, formatVoiceDuration(state.elapsedMillis))
            } else {
                stringResource(Res.string.voice_transcribing)
            },
            style = Kira.typography.body,
            color = colors.onSurface,
            modifier = Modifier.weight(1f).testTag("chat.voice.status").semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (state.recording) {
            KiraCircleIconButton(
                icon = KiraIconKind.DELETE,
                contentDescriptionText = stringResource(Res.string.voice_discard),
                onClick = actions::discard,
                sizeDp = 34,
                modifier = Modifier.testTag("chat.voice.discard"),
            )
            KiraCircleIconButton(
                icon = KiraIconKind.STOP,
                contentDescriptionText = stringResource(Res.string.voice_stop_recording),
                onClick = actions::stopRecording,
                filledPrimary = true,
                sizeDp = 34,
                modifier = Modifier.testTag("chat.voice.stop"),
            )
        }
    }
}

/** The transcript to check and edit before sending; on failure it explains why and offers a retry. */
@Composable
internal fun VoiceDraftSheet(draft: VoiceDraftUi, actions: VoiceMessageActions, directSend: Boolean = false) {
    var text by remember(draft) { mutableStateOf(draft.transcript) }
    KiraSheet(onDismiss = actions::discard, modifier = Modifier.testTag("chat.voice.review")) { close ->
        Column(
            modifier = Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(Res.string.voice_review_title),
                style = Kira.typography.title,
                color = Kira.colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(Res.string.voice_message_label, formatVoiceDuration(draft.durationMillis)),
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
            )
            val failure = draft.failure
            if (failure != null) {
                Text(
                    text = stringResource(
                        when (failure) {
                            VoiceDraftFailure.NO_ROUTE -> Res.string.voice_failed_no_route
                            VoiceDraftFailure.NO_SPEECH -> Res.string.voice_failed_no_speech
                            VoiceDraftFailure.NETWORK -> Res.string.voice_failed_network
                            VoiceDraftFailure.FAILED -> Res.string.voice_failed
                        },
                    ),
                    style = Kira.typography.body,
                    color = Kira.colors.danger,
                    modifier = Modifier.testTag("chat.voice.failure").semantics { liveRegion = LiveRegionMode.Polite },
                )
            } else {
                Text(
                    text = stringResource(Res.string.voice_review_body),
                    style = Kira.typography.body,
                    color = Kira.colors.onSurfaceVariant,
                )
                    KiraTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = stringResource(Res.string.voice_transcript),
                    modifier = Modifier.fillMaxWidth(),
                    inputModifier = Modifier.testTag("chat.voice.transcript"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val directLabel = stringResource(Res.string.voice_direct_send_short)
                    Text(
                        text = directLabel,
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(end = 10.dp),
                    )
                    KiraSwitch(
                        checked = directSend,
                        onCheckedChange = actions::setDirectSend,
                        modifier = Modifier.testTag("chat.voice.direct-send"),
                        label = directLabel,
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                if (draft.durationMillis > 0L) {
                    KiraButton(
                        text = stringResource(Res.string.voice_play_draft),
                        icon = KiraIconKind.PLAY,
                        onClick = actions::playDraft,
                        style = KiraButtonStyle.Secondary,
                        modifier = Modifier.testTag("chat.voice.review.play"),
                    )
                }
                KiraButton(
                    text = stringResource(Res.string.voice_discard),
                    icon = KiraIconKind.DELETE,
                    onClick = { close() },
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.testTag("chat.voice.review.discard"),
                )
                if (failure != null) {
                    KiraButton(
                        text = stringResource(Res.string.voice_retry),
                        icon = KiraIconKind.REFRESH,
                        onClick = actions::retryTranscription,
                        modifier = Modifier.testTag("chat.voice.retry"),
                    )
                } else {
                    KiraButton(
                        text = stringResource(Res.string.voice_send),
                        icon = KiraIconKind.ARROW_UP,
                        onClick = { actions.send(text.trim()) },
                        enabled = text.isNotBlank(),
                        modifier = Modifier.testTag("chat.voice.send"),
                    )
                }
            }
        }
    }
}

/** Shown on a sent voice message: its length and a play or stop button. */
@Composable
internal fun VoiceMessageChip(
    messageId: String,
    durationMillis: Long,
    playing: Boolean,
    actions: VoiceMessageActions,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.testTag("chat.message.voice"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        KiraCircleIconButton(
            icon = if (playing) KiraIconKind.STOP else KiraIconKind.PLAY,
            contentDescriptionText = stringResource(if (playing) Res.string.voice_stop_playback else Res.string.voice_play),
            onClick = { if (playing) actions.stopPlayback() else actions.play(messageId) },
            sizeDp = 28,
            modifier = Modifier.testTag("chat.message.voice.play"),
        )
        KiraVectorIcon(kind = KiraIconKind.MIC, tint = Kira.colors.onSurfaceVariant, size = 14.dp)
        Text(
            text = stringResource(Res.string.voice_message_label, formatVoiceDuration(durationMillis)),
            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
            color = Kira.colors.onSurfaceVariant,
        )
    }
}
