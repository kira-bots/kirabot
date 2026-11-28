package dev.kira.platform.audio

import kotlin.math.roundToInt

/**
 * Pure-Kotlin linear PCM16 little-endian resampler (T-R1-VOICE-02).
 * Converts between device hardware rates (48 kHz / 44.1 kHz) and live-voice model rates (24 kHz / 16 kHz).
 */
object PcmResampler {
    fun resampleMonoPcm16(pcm16Le: ByteArray, fromRateHz: Int, toRateHz: Int): ByteArray {
        require(fromRateHz > 0 && toRateHz > 0) { "sample rates must be positive" }
        if (fromRateHz == toRateHz || pcm16Le.size < 2) return pcm16Le.copyOf()
        val inSamples = pcm16Le.size / 2
        val outSamples = ((inSamples.toLong() * toRateHz) / fromRateHz).toInt().coerceAtLeast(1)
        val out = ByteArray(outSamples * 2)
        val ratio = fromRateHz.toDouble() / toRateHz.toDouble()
        for (i in 0 until outSamples) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, inSamples - 1)
            val idx1 = (idx0 + 1).coerceIn(0, inSamples - 1)
            val frac = srcPos - idx0
            val s0 = readShortLe(pcm16Le, idx0 * 2).toDouble()
            val s1 = readShortLe(pcm16Le, idx1 * 2).toDouble()
            val interp = (s0 + (s1 - s0) * frac).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            writeShortLe(out, i * 2, interp.toShort())
        }
        return out
    }

    private fun readShortLe(b: ByteArray, offset: Int): Short =
        ((b[offset].toInt() and 0xFF) or (b[offset + 1].toInt() shl 8)).toShort()

    private fun writeShortLe(b: ByteArray, offset: Int, v: Short) {
        b[offset] = (v.toInt() and 0xFF).toByte()
        b[offset + 1] = ((v.toInt() ushr 8) and 0xFF).toByte()
    }
}

/** Minimal RIFF/WAVE PCM16 encoder & decoder for voice messages and `uiTest` fixture audio (T-R1-VOICE-02/03). */
object WavCodec {
    data class DecodedWav(val sampleRateHz: Int, val channels: Int, val pcm16Le: ByteArray)

    fun encodePcm16(pcm16Le: ByteArray, sampleRateHz: Int = 16_000, channels: Int = 1): ByteArray {
        val byteRate = sampleRateHz * channels * 2
        val blockAlign = channels * 2
        val dataSize = pcm16Le.size
        val out = ByteArray(44 + dataSize)
        fun putAscii(off: Int, s: String) = s.forEachIndexed { i, c -> out[off + i] = c.code.toByte() }
        fun putIntLe(off: Int, v: Int) {
            out[off] = (v and 0xFF).toByte()
            out[off + 1] = ((v ushr 8) and 0xFF).toByte()
            out[off + 2] = ((v ushr 16) and 0xFF).toByte()
            out[off + 3] = ((v ushr 24) and 0xFF).toByte()
        }
        fun putShortLe(off: Int, v: Int) {
            out[off] = (v and 0xFF).toByte()
            out[off + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        putAscii(0, "RIFF")
        putIntLe(4, 36 + dataSize)
        putAscii(8, "WAVE")
        putAscii(12, "fmt ")
        putIntLe(16, 16)
        putShortLe(20, 1) // PCM
        putShortLe(22, channels)
        putIntLe(24, sampleRateHz)
        putIntLe(28, byteRate)
        putShortLe(32, blockAlign)
        putShortLe(34, 16)
        putAscii(36, "data")
        putIntLe(40, dataSize)
        pcm16Le.copyInto(out, 44)
        return out
    }

    fun decodePcm16(wavBytes: ByteArray): DecodedWav? {
        if (wavBytes.size < 44) return null
        if (wavBytes.copyOfRange(0, 4).decodeToString() != "RIFF") return null
        if (wavBytes.copyOfRange(8, 12).decodeToString() != "WAVE") return null
        val channels = (wavBytes[22].toInt() and 0xFF) or ((wavBytes[23].toInt() and 0xFF) shl 8)
        val sampleRate = (wavBytes[24].toInt() and 0xFF) or
            ((wavBytes[25].toInt() and 0xFF) shl 8) or
            ((wavBytes[26].toInt() and 0xFF) shl 16) or
            ((wavBytes[27].toInt() and 0xFF) shl 24)
        return DecodedWav(sampleRate, channels, wavBytes.copyOfRange(44, wavBytes.size))
    }
}
