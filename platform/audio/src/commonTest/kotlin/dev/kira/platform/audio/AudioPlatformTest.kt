package dev.kira.platform.audio

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AudioPlatformTest {
    @Test fun resamplerAndWavCodecAndFileAudioSourceWork() = runTest {
        // 100 ms of 48 kHz mono PCM16 (4,800 samples = 9,600 bytes)
        val pcm48k = ByteArray(4800 * 2) { i -> if (i % 2 == 0) 0x20 else 0x00 }
        val pcm24k = PcmResampler.resampleMonoPcm16(pcm48k, 48_000, 24_000)
        assertEquals(2400 * 2, pcm24k.size)

        val wav = WavCodec.encodePcm16(pcm48k, sampleRateHz = 48_000, channels = 1)
        val decoded = assertNotNull(WavCodec.decodePcm16(wav))
        assertEquals(48_000, decoded.sampleRateHz)
        assertEquals(pcm48k.size, decoded.pcm16Le.size)

        val source = FileAudioSource(wav, chunkMillis = 20)
        val frames = source.startCapture(sampleRateHz = 24_000).toList()
        assertTrue(frames.size == 5)
        assertEquals(24_000, frames.first().sampleRateHz)
        assertEquals(20L, frames.first().durationMillis)
    }
}
