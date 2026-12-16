package dev.kira.platform.audio

import dev.kira.domain.voice.SpeechPort
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.AVSpeechBoundary
import platform.AVFAudio.AVSpeechSynthesisVoice
import platform.AVFAudio.AVSpeechSynthesizer
import platform.AVFAudio.AVSpeechUtterance

/** OS native iOS [SpeechPort] backed by [AVSpeechSynthesizer] for message Read-Aloud. */
@OptIn(ExperimentalForeignApi::class)
class IosSpeechPort : SpeechPort {
    private val synthesizer = AVSpeechSynthesizer()

    override suspend fun speak(text: String, languageTag: String) {
        val clean = SpeechTextSanitizer.cleanForSpeech(text)
        if (clean.isBlank()) return
        if (synthesizer.speaking) {
            synthesizer.stopSpeakingAtBoundary(AVSpeechBoundary.AVSpeechBoundaryImmediate)
        }
        val utterance = AVSpeechUtterance.speechUtteranceWithString(clean).apply {
            voice = AVSpeechSynthesisVoice.voiceWithLanguage(languageTag.ifBlank { "en-US" })
        }
        synthesizer.speakUtterance(utterance)
    }

    override fun stop() {
        if (synthesizer.speaking) {
            synthesizer.stopSpeakingAtBoundary(AVSpeechBoundary.AVSpeechBoundaryImmediate)
        }
    }
}
