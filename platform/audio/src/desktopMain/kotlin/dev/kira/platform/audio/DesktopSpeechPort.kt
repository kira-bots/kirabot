package dev.kira.platform.audio

import dev.kira.domain.voice.SpeechPort

/** Desktop [SpeechPort] implementation (safe no-op with optional hook for tests). */
class DesktopSpeechPort(
    private val onSpeak: (text: String, languageTag: String) -> Unit = { _, _ -> },
    private val onStop: () -> Unit = {},
) : SpeechPort {
    override suspend fun speak(text: String, languageTag: String) {
        val clean = SpeechTextSanitizer.cleanForSpeech(text)
        if (clean.isNotBlank()) onSpeak(clean, languageTag)
    }

    override fun stop() {
        onStop()
    }
}
