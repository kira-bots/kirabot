package dev.kira.testing.fixtures

import dev.kira.domain.voice.AudioIOPort
import dev.kira.domain.voice.AudioRoute
import dev.kira.domain.voice.PcmFrame
import dev.kira.platform.audio.PcmResampler
import dev.kira.platform.audio.WavCodec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

/**
 * Test-only WAV-backed [AudioIOPort] for CI and `uiTest` fixtures (lives strictly in `:testing:fixtures`,
 * never in release `platform/audio` — Issue #10).
 */
class FileAudioSource(
    private val wavBytes: ByteArray,
    private val chunkMillis: Int = 20,
) : AudioIOPort {
    private val _route = MutableStateFlow(AudioRoute.SYSTEM_DEFAULT)
    override val route: StateFlow<AudioRoute> = _route.asStateFlow()

    private val _micActive = MutableStateFlow(false)
    override val micActive: StateFlow<Boolean> = _micActive.asStateFlow()

    val playedFrames = mutableListOf<PcmFrame>()
    var stopPlaybackCalls: Int = 0
        private set

    override fun startCapture(sampleRateHz: Int): Flow<PcmFrame> = flow {
        val decoded = WavCodec.decodePcm16(wavBytes) ?: return@flow
        val pcm = PcmResampler.resampleMonoPcm16(decoded.pcm16Le, decoded.sampleRateHz, sampleRateHz)
        val bytesPerChunk = ((sampleRateHz * 2) * chunkMillis / 1000).coerceAtLeast(2)
        _micActive.value = true
        try {
            var offset = 0
            var ts = 0L
            while (offset < pcm.size) {
                val end = minOf(offset + bytesPerChunk, pcm.size)
                emit(PcmFrame(sampleRateHz, 1, pcm.copyOfRange(offset, end), ts))
                offset = end
                ts += chunkMillis
            }
        } finally {
            _micActive.value = false
        }
    }

    override suspend fun playPcm(frame: PcmFrame) {
        playedFrames += frame
    }

    override fun stopPlaybackNow() {
        stopPlaybackCalls++
    }

    override fun stopCapture() {
        _micActive.value = false
    }
}
