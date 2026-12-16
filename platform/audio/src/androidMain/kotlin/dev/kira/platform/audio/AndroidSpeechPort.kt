package dev.kira.platform.audio

import android.content.Context
import android.speech.tts.TextToSpeech
import dev.kira.core.common.SimpleLock
import dev.kira.domain.voice.SpeechPort
import java.util.Locale
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** OS native Android [SpeechPort] backed by [TextToSpeech] for message Read-Aloud. */
class AndroidSpeechPort(private val context: Context) : SpeechPort {
    private val appContext = context.applicationContext
    private val lock = SimpleLock()
    private var engine: TextToSpeech? = null
    private var ready = false

    override suspend fun speak(text: String, languageTag: String) {
        val clean = SpeechTextSanitizer.cleanForSpeech(text)
        if (clean.isBlank()) return
        val tts = ensureEngine() ?: return
        runCatching {
            tts.language = Locale.forLanguageTag(languageTag.ifBlank { "en" })
            tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "kira-read-aloud")
        }
    }

    override fun stop() {
        lock.withLock {
            runCatching { engine?.stop() }
        }
    }

    private suspend fun ensureEngine(): TextToSpeech? {
        val existing = lock.withLock { if (ready) engine else null }
        if (existing != null) return existing
        return suspendCancellableCoroutine { cont ->
            var created: TextToSpeech? = null
            created = TextToSpeech(appContext) { status ->
                val ok = status == TextToSpeech.SUCCESS
                lock.withLock {
                    if (ok) {
                        engine = created
                        ready = true
                    } else {
                        runCatching { created?.shutdown() }
                        created = null
                    }
                }
                if (cont.isActive) cont.resume(if (ok) created else null)
            }
        }
    }
}
