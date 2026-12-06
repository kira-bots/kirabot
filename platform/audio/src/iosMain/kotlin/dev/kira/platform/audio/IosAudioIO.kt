package dev.kira.platform.audio

import dev.kira.core.common.SimpleLock
import dev.kira.domain.voice.AudioIOPort
import dev.kira.domain.voice.AudioRoute
import dev.kira.domain.voice.PcmFrame
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.set
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioPCMFormatInt16
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryOptionAllowBluetooth
import platform.AVFAudio.AVAudioSessionCategoryOptionDefaultToSpeaker
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.AVAudioSessionModeVoiceChat
import platform.AVFAudio.setActive

/**
 * Real iOS full-duplex voice [AudioIOPort] backed by [AVAudioSession] (`VoiceChat` mode for hardware AEC)
 * and [AVAudioEngine] + [AVAudioPlayerNode] with immediate stop on barge-in (T-R1-VOICE-02, Issue #10).
 */
@OptIn(ExperimentalForeignApi::class)
class IosAudioIO : AudioIOPort {
    private val lock = SimpleLock()
    private val _route = MutableStateFlow(AudioRoute.BUILT_IN_SPEAKER)
    override val route: StateFlow<AudioRoute> = _route.asStateFlow()
    private val _micActive = MutableStateFlow(false)
    override val micActive: StateFlow<Boolean> = _micActive.asStateFlow()

    private val engine = AVAudioEngine()
    private val playerNode = AVAudioPlayerNode()
    private var attached = false
    private var tapInstalled = false
    private val playbackTracker = BufferedPlaybackTracker()

    // When neither capture nor playback is left, the engine stops and the audio session is given back (#102).
    private val owners = AudioOwners {
        if (engine.running) engine.stop()
        AVAudioSession.sharedInstance().setActive(false, error = null)
    }

    private fun configureSession() {
        val session = AVAudioSession.sharedInstance()
        session.setCategory(
            AVAudioSessionCategoryPlayAndRecord,
            mode = AVAudioSessionModeVoiceChat,
            options = AVAudioSessionCategoryOptionDefaultToSpeaker or AVAudioSessionCategoryOptionAllowBluetooth,
            error = null,
        )
        session.setActive(true, error = null)
    }

    private fun ensurePlayerAttached(sampleRateHz: Int): AVAudioFormat? {
        val format = AVAudioFormat(
            commonFormat = AVAudioPCMFormatInt16,
            sampleRate = sampleRateHz.toDouble(),
            channels = 1u,
            interleaved = true,
        )
        lock.withLock {
            if (!attached) {
                engine.attachNode(playerNode)
                engine.connect(playerNode, to = engine.mainMixerNode, format = format)
                attached = true
            }
            if (!engine.running) {
                engine.prepare()
                engine.startAndReturnError(null)
            }
        }
        return format
    }

    override fun startCapture(sampleRateHz: Int): Flow<PcmFrame> = callbackFlow {
        configureSession()
        val inputNode = engine.inputNode
        val hwFormat = inputNode.outputFormatForBus(0u)
        val hwRate = hwFormat.sampleRate.toInt().coerceAtLeast(8_000)
        var ts = 0L
        lock.withLock {
            if (tapInstalled) inputNode.removeTapOnBus(0u)
            inputNode.installTapOnBus(0u, bufferSize = 1024u, format = hwFormat) { buffer, _ ->
                val pcm = buffer?.floatChannelData?.get(0) ?: return@installTapOnBus
                val frames = buffer.frameLength.toInt()
                if (frames <= 0) return@installTapOnBus
                val raw16 = ByteArray(frames * 2)
                for (i in 0 until frames) {
                    val s = (pcm[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                    raw16[i * 2] = (s.toInt() and 0xFF).toByte()
                    raw16[i * 2 + 1] = ((s.toInt() ushr 8) and 0xFF).toByte()
                }
                val resampled = PcmResampler.resampleMonoPcm16(raw16, hwRate, sampleRateHz)
                val durMs = (resampled.size.toLong() * 1000L) / (sampleRateHz.toLong() * 2L)
                trySend(PcmFrame(sampleRateHz, 1, resampled, ts))
                ts += durMs
            }
            tapInstalled = true
            owners.captureStarted()
            if (!engine.running) {
                engine.prepare()
                engine.startAndReturnError(null)
            }
        }
        _micActive.value = true
        awaitClose { stopCapture() }
    }

    override suspend fun playPcm(frame: PcmFrame) {
        if (frame.pcm16Le.size < 2) return
        configureSession()
        val format = ensurePlayerAttached(frame.sampleRateHz) ?: return
        val sampleCount = frame.pcm16Le.size / 2
        val buffer = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = sampleCount.toUInt())
        buffer.frameLength = sampleCount.toUInt()
        val dst = buffer.int16ChannelData?.get(0) ?: return
        for (i in 0 until sampleCount) {
            val lo = frame.pcm16Le[i * 2].toInt() and 0xFF
            val hi = frame.pcm16Le[i * 2 + 1].toInt()
            dst[i] = ((hi shl 8) or lo).toShort()
        }
        val durMs = frame.durationMillis
        val scheduled = lock.withLock {
            owners.playbackStarted()
            playbackTracker.onScheduled(durMs)
        }
        if (scheduled.resetNodeClock && playerNode.playing) {
            playerNode.stop()
        }
        if (!playerNode.playing) playerNode.play()
        playerNode.scheduleBuffer(buffer) {
            lock.withLock { playbackTracker.onBufferCompleted(scheduled.generation, durMs) }
        }
    }

    override fun playedPlaybackMillis(): Long = lock.withLock {
        val renderedMs = if (playerNode.playing) {
            val nodeTime = playerNode.lastRenderTime
            val playerTime = if (nodeTime != null) playerNode.playerTimeForNodeTime(nodeTime) else null
            if (playerTime != null && playerTime.sampleRate > 0.0) {
                ((playerTime.sampleTime.coerceAtLeast(0L).toDouble() * 1000.0) / playerTime.sampleRate).toLong()
            } else {
                null
            }
        } else {
            null
        }
        playbackTracker.playedMillis(renderedMs)
    }

    override fun stopPlaybackNow() {
        val shouldStop = lock.withLock {
            playbackTracker.onStopped()
            playerNode.playing
        }
        if (shouldStop) {
            playerNode.stop()
        }
        lock.withLock {
            owners.playbackStopped()
        }
    }

    override fun stopCapture() {
        _micActive.value = false
        lock.withLock {
            if (tapInstalled) {
                engine.inputNode.removeTapOnBus(0u)
                tapInstalled = false
            }
            owners.captureStopped()
        }
    }
}
