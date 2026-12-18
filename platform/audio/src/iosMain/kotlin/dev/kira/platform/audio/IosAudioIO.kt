package dev.kira.platform.audio

import dev.kira.core.common.SimpleLock
import dev.kira.core.logging.KiraLog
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
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryOptionAllowBluetooth
import platform.AVFAudio.AVAudioSessionCategoryOptionDefaultToSpeaker
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionModeDefault
import platform.AVFAudio.AVAudioSessionModeVoiceChat
import platform.AVFAudio.AVAudioSessionPortBluetoothA2DP
import platform.AVFAudio.AVAudioSessionPortBluetoothHFP
import platform.AVFAudio.AVAudioSessionPortBluetoothLE
import platform.AVFAudio.AVAudioSessionPortBuiltInReceiver
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.AVAudioSessionPortHeadphones
import platform.AVFAudio.AVAudioSessionPortHeadsetMic
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.currentRoute
import platform.AVFAudio.setActive
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.darwin.NSObjectProtocol

/**
 * Real iOS full-duplex voice [AudioIOPort] backed by [AVAudioSession] (`VoiceChat` mode for hardware AEC)
 * and [AVAudioEngine] + [AVAudioPlayerNode] with immediate stop on barge-in, sample-rate reconnection,
 * interruption/route-change observers, and idle hardware teardown (T-R1-VOICE-02, Issues #10 & #102).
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
    private var attachedSampleRateHz = 0
    private var tapInstalled = false
    private val playbackTracker = BufferedPlaybackTracker()
    private var interruptionObserver: NSObjectProtocol? = null
    private var routeObserver: NSObjectProtocol? = null

    // When neither capture nor playback is left, the engine stops and the audio session is given back (#102).
    private val owners = AudioOwners {
        if (playerNode.playing) playerNode.stop()
        if (engine.running) engine.stop()
        removeSessionObserversLocked()
        AVAudioSession.sharedInstance().setActive(false, error = null)
    }

    private fun configureSession(): Boolean {
        val session = AVAudioSession.sharedInstance()
        val okCategory = session.setCategory(
            AVAudioSessionCategoryPlayAndRecord,
            mode = AVAudioSessionModeVoiceChat,
            options = AVAudioSessionCategoryOptionDefaultToSpeaker or AVAudioSessionCategoryOptionAllowBluetooth,
            error = null,
        ) || session.setCategory(
            AVAudioSessionCategoryPlayAndRecord,
            mode = AVAudioSessionModeDefault,
            options = AVAudioSessionCategoryOptionDefaultToSpeaker,
            error = null,
        )
        val okActive = okCategory && session.setActive(true, error = null)
        if (!okActive) {
            KiraLog.w("IosAudioIO", "configureSession failed okCategory=$okCategory okActive=$okActive")
        }
        if (okActive) {
            lock.withLock { installSessionObserversLocked() }
            refreshRoute()
        }
        return okActive
    }

    private fun installSessionObserversLocked() {
        if (interruptionObserver != null) return
        val center = NSNotificationCenter.defaultCenter
        interruptionObserver = center.addObserverForName(
            AVAudioSessionInterruptionNotification,
            null,
            NSOperationQueue.mainQueue,
        ) { note ->
            val type = (note?.userInfo?.get(AVAudioSessionInterruptionTypeKey) as? NSNumber)?.unsignedLongValue
            if (type == AVAudioSessionInterruptionTypeBegan) {
                stopPlaybackNow()
            }
        }
        routeObserver = center.addObserverForName(
            AVAudioSessionRouteChangeNotification,
            null,
            NSOperationQueue.mainQueue,
        ) { _ ->
            refreshRoute()
        }
    }

    private fun removeSessionObserversLocked() {
        val center = NSNotificationCenter.defaultCenter
        interruptionObserver?.let { center.removeObserver(it) }
        routeObserver?.let { center.removeObserver(it) }
        interruptionObserver = null
        routeObserver = null
    }

    private fun refreshRoute() {
        val outputs = AVAudioSession.sharedInstance().currentRoute.outputs
        val detected = outputs.firstNotNullOfOrNull { item ->
            val desc = item as? AVAudioSessionPortDescription ?: return@firstNotNullOfOrNull null
            when (desc.portType) {
                AVAudioSessionPortBluetoothHFP,
                AVAudioSessionPortBluetoothA2DP,
                AVAudioSessionPortBluetoothLE -> AudioRoute.BLUETOOTH
                AVAudioSessionPortHeadphones,
                AVAudioSessionPortHeadsetMic -> AudioRoute.WIRED_HEADSET
                AVAudioSessionPortBuiltInReceiver -> AudioRoute.EARPIECE
                else -> AudioRoute.BUILT_IN_SPEAKER
            }
        } ?: AudioRoute.BUILT_IN_SPEAKER
        _route.value = detected
    }

    private fun attachAndConnectPlayerLocked(sampleRateHz: Int): AVAudioFormat? {
        if (sampleRateHz <= 0) return null
        // Standard Float32 non-interleaved format avoids AVAudioEngine NSException when connecting to mainMixerNode on iOS.
        val format = AVAudioFormat(
            standardFormatWithSampleRate = sampleRateHz.toDouble(),
            channels = 1u,
        )
        val needsGraphChange = !attached || playerNode.engine == null || attachedSampleRateHz != sampleRateHz
        if (needsGraphChange) {
            val wasRunning = engine.running
            if (playerNode.playing) playerNode.stop()
            if (wasRunning) {
                KiraLog.i("IosAudioIO", "stopping engine to reconfigure playerNode graph sampleRateHz=$sampleRateHz")
                engine.stop()
            }
            if (!attached || playerNode.engine == null) {
                engine.attachNode(playerNode)
                attached = true
            } else {
                engine.disconnectNodeOutput(playerNode)
            }
            engine.connect(playerNode, to = engine.mainMixerNode, format = format)
            attachedSampleRateHz = sampleRateHz
        }
        return format
    }

    private fun startEngineIfNeededLocked(reason: String): Boolean {
        if (engine.running) return true
        engine.prepare()
        val ok = engine.startAndReturnError(null)
        if (!ok) {
            KiraLog.e("IosAudioIO", "engine.start failed reason=$reason")
        }
        return ok
    }

    override fun startCapture(sampleRateHz: Int): Flow<PcmFrame> = callbackFlow {
        if (!configureSession()) {
            close()
            return@callbackFlow
        }
        var inputNode = engine.inputNode
        var hwFormat = inputNode.outputFormatForBus(0u)
        if (hwFormat.sampleRate <= 0.0 || hwFormat.channelCount == 0u) {
            lock.withLock {
                if (engine.running) engine.stop()
                engine.reset()
                attached = false
                attachedSampleRateHz = 0
                tapInstalled = false
            }
            if (!configureSession()) {
                close()
                return@callbackFlow
            }
            inputNode = engine.inputNode
            hwFormat = inputNode.outputFormatForBus(0u)
        }
        if (hwFormat.sampleRate <= 0.0 || hwFormat.channelCount == 0u) {
            KiraLog.w("IosAudioIO", "startCapture invalid hwFormat sr=${hwFormat.sampleRate} ch=${hwFormat.channelCount} after reset")
            close()
            return@callbackFlow
        }
        KiraLog.i("IosAudioIO", "startCapture hwFormat sr=${hwFormat.sampleRate} ch=${hwFormat.channelCount} targetSr=$sampleRateHz")
        val fallbackHwRate = hwFormat.sampleRate.toInt().coerceAtLeast(8_000)
        var ts = 0L
        val started = lock.withLock {
            if (tapInstalled) {
                inputNode.removeTapOnBus(0u)
                tapInstalled = false
            }
            // Passing format = null uses the input bus's live hardware format without format-mismatch NSException.
            inputNode.installTapOnBus(0u, bufferSize = 1024u, format = null) { buffer, _ ->
                val pcm = buffer?.floatChannelData?.get(0) ?: return@installTapOnBus
                val frames = buffer.frameLength.toInt()
                if (frames <= 0) return@installTapOnBus
                val hwRate = buffer.format.sampleRate.toInt().takeIf { it > 0 } ?: fallbackHwRate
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
            // Pre-attach playerNode at 24 kHz (Gemini Live / OpenAI Realtime output rate) BEFORE starting engine
            // so the full-duplex output render graph is active when the first assistant audio chunk arrives.
            if (!attached || playerNode.engine == null) {
                attachAndConnectPlayerLocked(24_000)
            }
            owners.captureStarted()
            startEngineIfNeededLocked("startCapture")
        }
        if (!started) {
            KiraLog.e("IosAudioIO", "startCapture engine.start failed")
            stopCapture()
            close()
            return@callbackFlow
        }
        _micActive.value = true
        awaitClose { stopCapture() }
    }

    override suspend fun playPcm(frame: PcmFrame) {
        if (frame.pcm16Le.size < 2) return
        if (!configureSession()) return
        val sampleCount = frame.pcm16Le.size / 2
        val durMs = frame.durationMillis
        lock.withLock {
            val format = attachAndConnectPlayerLocked(frame.sampleRateHz) ?: return@withLock
            if (!startEngineIfNeededLocked("playPcm")) return@withLock
            if (playerNode.engine == null || !engine.running) {
                KiraLog.w("IosAudioIO", "skipping playPcm: playerNode detached or engine stopped")
                return@withLock
            }
            val buffer = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = sampleCount.toUInt())
            buffer.frameLength = sampleCount.toUInt()
            val dst = buffer.floatChannelData?.get(0) ?: return@withLock
            for (i in 0 until sampleCount) {
                val lo = frame.pcm16Le[i * 2].toInt() and 0xFF
                val hi = frame.pcm16Le[i * 2 + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort()
                dst[i] = (sample.toFloat() / 32768f).coerceIn(-1f, 1f)
            }
            owners.playbackStarted()
            val scheduled = playbackTracker.onScheduled(durMs)
            if (scheduled.resetNodeClock && playerNode.playing) {
                playerNode.stop()
            }
            playerNode.scheduleBuffer(buffer) {
                lock.withLock {
                    playbackTracker.onBufferCompleted(scheduled.generation, durMs)
                    if (playbackTracker.isIdle) {
                        owners.playbackStopped()
                    }
                }
            }
            if (!playerNode.playing && engine.running && playerNode.engine != null) {
                playerNode.play()
            }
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
