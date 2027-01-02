package dev.kira.platform.audio

import dev.kira.core.common.SimpleLock
import dev.kira.core.logging.KiraLog
import dev.kira.domain.voice.AudioIOPort
import dev.kira.domain.voice.AudioRoute
import dev.kira.domain.voice.PcmFrame
import kotlin.math.abs
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.set
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioEngineConfigurationChangeNotification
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
import platform.AVFAudio.AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation
import platform.AVFAudio.currentRoute
import platform.AVFAudio.setActive
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_create

/**
 * Real iOS full-duplex voice [AudioIOPort] backed by [AVAudioSession] (`VoiceChat` mode for hardware AEC)
 * and [AVAudioEngine] + [AVAudioPlayerNode] with immediate stop on barge-in, deadlock-free async completion
 * handling, fixed-rate 24 kHz output graph with PCM resampling, 100 ms mic frame batching, interruption and
 * route-change observers, and idle hardware teardown (T-R1-VOICE-02, Issues #10 & #102).
 */
@OptIn(ExperimentalForeignApi::class)
class IosAudioIO : AudioIOPort {
    private val lock = SimpleLock()
    private val sessionLock = SimpleLock()
    private val playbackMutex = Mutex()
    private val completionQueue = dispatch_queue_create("dev.kira.audio.completion", null)
    private val _route = MutableStateFlow(AudioRoute.BUILT_IN_SPEAKER)
    override val route: StateFlow<AudioRoute> = _route.asStateFlow()
    private val _micActive = MutableStateFlow(false)
    override val micActive: StateFlow<Boolean> = _micActive.asStateFlow()

    private val engine = AVAudioEngine()
    private val playerNode = AVAudioPlayerNode()
    private var attached = false
    private var voiceProcessingActive = false
    private var playerFormat: AVAudioFormat? = null
    private var tapInstalled = false
    private val playbackTracker = BufferedPlaybackTracker()
    private var playbackIdleDeferred: CompletableDeferred<Unit>? = null
    private var interruptionObserver: NSObjectProtocol? = null
    private var routeObserver: NSObjectProtocol? = null
    private var configChangeObserver: NSObjectProtocol? = null

    private val lifecycle: AudioSessionLifecycle = AudioSessionLifecycle(
        stateLock = lock,
        sessionLock = sessionLock,
        onActivate = {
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
            okActive
        },
        onBeforeDeactivateLocked = {
            if (!tapInstalled) {
                removeSessionObserversLocked()
            }
        },
        onDeactivate = {
            // Stop player & engine outside `lock` (still serialized by `sessionLock`) so CoreAudio
            // callbacks cannot deadlock against `lock`, and notify other apps on deactivation (#102).
            val shouldStopPlayer = lock.withLock { playerNode.playing }
            if (shouldStopPlayer) {
                playerNode.stop()
            }
            if (engine.running) {
                engine.stop()
            }
            AVAudioSession.sharedInstance().setActive(
                false,
                withOptions = AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation,
                error = null,
            )
        },
        onScheduleTeardown = { _, runTeardown ->
            // Defer teardown onto completionQueue so hardware stops never run synchronously inside an
            // AVAudioPlayerNode scheduleBuffer completion handler (which deadlocks CoreAudio's internal mutex).
            dispatch_async(completionQueue) {
                var deferredToComplete: CompletableDeferred<Unit>? = null
                runTeardown()
                // After teardown check, complete any orphaned deferred if playback was invalidated.
                lock.withLock {
                    if (lifecycle.isIdleLocked && !tapInstalled && playbackTracker.isIdle) {
                        deferredToComplete = playbackIdleDeferred
                        playbackIdleDeferred = null
                    }
                }
                deferredToComplete?.complete(Unit)
            }
        },
    )

    private fun ensureSessionConfigured(): Boolean {
        val ok = lifecycle.ensureActive(
            onActivatedLocked = { installSessionObserversLocked() },
        )
        if (ok) {
            refreshRoute()
        }
        return ok
    }

    private fun releaseSessionIfIdle() {
        lifecycle.rollbackIfIdle()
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
        configChangeObserver = center.addObserverForName(
            AVAudioEngineConfigurationChangeNotification,
            engine,
            NSOperationQueue.mainQueue,
        ) { _ ->
            // iOS stops AVAudioEngine on hardware/route resets; invalidate cached node state and release
            // any suspended awaitPlaybackComplete() caller without calling playerNode.stop() under lock.
            KiraLog.i("IosAudioIO", "AVAudioEngine configuration changed; invalidating cached graph")
            var deferredToComplete: CompletableDeferred<Unit>? = null
            val shouldStopPlayer = lock.withLock {
                val playing = playerNode.playing
                attached = false
                playerFormat = null
                voiceProcessingActive = false
                playbackTracker.onStopped()
                deferredToComplete = playbackIdleDeferred
                playbackIdleDeferred = null
                lifecycle.markPlaybackStoppedLocked()
                playing
            }
            deferredToComplete?.complete(Unit)
            if (shouldStopPlayer) {
                playerNode.stop()
            }
        }
    }

    private fun removeSessionObserversLocked() {
        val center = NSNotificationCenter.defaultCenter
        interruptionObserver?.let { center.removeObserver(it) }
        routeObserver?.let { center.removeObserver(it) }
        configChangeObserver?.let { center.removeObserver(it) }
        interruptionObserver = null
        routeObserver = null
        configChangeObserver = null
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

    /**
     * Attaches and connects [playerNode] once at a fixed 24 kHz mono Float32 format. Keeping the output
     * graph constant eliminates mid-session engine stop/disconnect/reconnect races across 16 kHz voice
     * messages and 24 kHz live voice streams.
     */
    private fun ensurePlayerAttachedLocked(): AVAudioFormat {
        val existing = playerFormat
        if (attached && playerNode.engine != null && existing != null) return existing
        val format = AVAudioFormat(
            standardFormatWithSampleRate = PLAYER_SAMPLE_RATE_HZ.toDouble(),
            channels = 1u,
        )
        if (engine.running) {
            engine.stop()
        }
        if (playerNode.engine == null) {
            engine.attachNode(playerNode)
        } else {
            engine.disconnectNodeOutput(playerNode)
        }
        engine.connect(playerNode, to = engine.mainMixerNode, format = format)
        attached = true
        playerFormat = format
        return format
    }

    private fun ensureVoiceProcessingLocked() {
        if (voiceProcessingActive || engine.running) return
        val enabled = runCatching {
            engine.inputNode.setVoiceProcessingEnabled(true, error = null)
        }.getOrDefault(false)
        if (enabled) {
            voiceProcessingActive = true
            KiraLog.i("IosAudioIO", "hardware voice processing (AEC) enabled")
        }
    }

    private fun startEngineIfNeededLocked(reason: String): Boolean {
        if (engine.running) return true
        engine.prepare()
        var ok = engine.startAndReturnError(null)
        if (!ok && voiceProcessingActive) {
            KiraLog.w("IosAudioIO", "engine.start failed with voice processing; retrying without VP-IO reason=$reason")
            runCatching { engine.inputNode.setVoiceProcessingEnabled(false, error = null) }
            voiceProcessingActive = false
            engine.prepare()
            ok = engine.startAndReturnError(null)
        }
        if (!ok) {
            KiraLog.e("IosAudioIO", "engine.start failed reason=$reason")
        }
        return ok
    }

    override fun startCapture(sampleRateHz: Int): Flow<PcmFrame> = callbackFlow {
        if (!ensureSessionConfigured()) {
            close()
            return@callbackFlow
        }
        // Enable hardware AEC before attaching nodes/taps so speaker playback doesn't falsely trigger VAD barge-in.
        lock.withLock {
            ensureVoiceProcessingLocked()
            ensurePlayerAttachedLocked()
        }
        var inputNode = engine.inputNode
        var hwFormat = inputNode.outputFormatForBus(0u)
        if (hwFormat.sampleRate <= 0.0 || hwFormat.channelCount == 0u) {
            var deferredToComplete: CompletableDeferred<Unit>? = null
            // Stop and reset AVAudioEngine outside `lock` (serialized by `sessionLock`) so CoreAudio
            // callbacks cannot deadlock against `lock`.
            sessionLock.withLock {
                if (engine.running) engine.stop()
                engine.reset()
                lock.withLock {
                    playbackTracker.onStopped()
                    deferredToComplete = playbackIdleDeferred
                    playbackIdleDeferred = null
                    lifecycle.markPlaybackStoppedLocked()
                    attached = false
                    voiceProcessingActive = false
                    playerFormat = null
                    tapInstalled = false
                    removeSessionObserversLocked()
                    lifecycle.invalidateSessionLocked()
                }
            }
            deferredToComplete?.complete(Unit)
            if (!ensureSessionConfigured()) {
                close()
                return@callbackFlow
            }
            lock.withLock { ensurePlayerAttachedLocked() }
            inputNode = engine.inputNode
            hwFormat = inputNode.outputFormatForBus(0u)
        }
        if (hwFormat.sampleRate <= 0.0 || hwFormat.channelCount == 0u) {
            KiraLog.w("IosAudioIO", "startCapture invalid hwFormat sr=${hwFormat.sampleRate} ch=${hwFormat.channelCount} after reset")
            releaseSessionIfIdle()
            close()
            return@callbackFlow
        }
        KiraLog.i("IosAudioIO", "startCapture hwFormat sr=${hwFormat.sampleRate} ch=${hwFormat.channelCount} targetSr=$sampleRateHz")
        val fallbackHwRate = hwFormat.sampleRate.toInt().coerceAtLeast(8_000)
        // Batch mic samples into ~100 ms frames so WebSocket live voice sends 10 clean frames/sec
        // instead of 50+ tiny hardware tap packets.
        val targetChunkBytes = (sampleRateHz * 2 / 10).coerceAtLeast(320)
        val pending = ByteArray(targetChunkBytes * 4)
        var pendingLen = 0
        var ts = 0L
        var emittedFrames = 0L
        var peakSample = 0

        fun emitChunk(bytes: ByteArray) {
            if (bytes.size < 2) return
            val durMs = (bytes.size.toLong() * 1000L) / (sampleRateHz.toLong() * 2L)
            trySend(PcmFrame(sampleRateHz, 1, bytes, ts))
            ts += durMs
            emittedFrames++
            if (emittedFrames == 1L || emittedFrames % 50L == 0L) {
                KiraLog.d("IosAudioIO", "capture frame#$emittedFrames bytes=${bytes.size} sr=$sampleRateHz peak=$peakSample")
                peakSample = 0
            }
        }

        val started = lock.withLock {
            if (tapInstalled) {
                inputNode.removeTapOnBus(0u)
                tapInstalled = false
            }
            // Passing format = null uses the input bus's live hardware format without format-mismatch NSException.
            inputNode.installTapOnBus(0u, bufferSize = 4096u, format = null) { buffer, _ ->
                val buf = buffer ?: return@installTapOnBus
                val frames = buf.frameLength.toInt()
                if (frames <= 0) return@installTapOnBus
                val floatCh = buf.floatChannelData?.get(0)
                val int16Ch = if (floatCh == null) buf.int16ChannelData?.get(0) else null
                if (floatCh == null && int16Ch == null) return@installTapOnBus
                val hwRate = buf.format.sampleRate.toInt().takeIf { it > 0 } ?: fallbackHwRate
                val raw16 = ByteArray(frames * 2)
                if (floatCh != null) {
                    for (i in 0 until frames) {
                        val s = (floatCh[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                        val a = abs(s.toInt())
                        if (a > peakSample) peakSample = a
                        raw16[i * 2] = (s.toInt() and 0xFF).toByte()
                        raw16[i * 2 + 1] = ((s.toInt() ushr 8) and 0xFF).toByte()
                    }
                } else if (int16Ch != null) {
                    for (i in 0 until frames) {
                        val s = int16Ch[i]
                        val a = abs(s.toInt())
                        if (a > peakSample) peakSample = a
                        raw16[i * 2] = (s.toInt() and 0xFF).toByte()
                        raw16[i * 2 + 1] = ((s.toInt() ushr 8) and 0xFF).toByte()
                    }
                }
                val resampled = PcmResampler.resampleMonoPcm16(raw16, hwRate, sampleRateHz)
                var offset = 0
                while (offset < resampled.size) {
                    val space = pending.size - pendingLen
                    val copy = minOf(space, resampled.size - offset)
                    resampled.copyInto(pending, destinationOffset = pendingLen, startIndex = offset, endIndex = offset + copy)
                    pendingLen += copy
                    offset += copy
                    while (pendingLen >= targetChunkBytes) {
                        val out = pending.copyOfRange(0, targetChunkBytes)
                        pending.copyInto(pending, destinationOffset = 0, startIndex = targetChunkBytes, endIndex = pendingLen)
                        pendingLen -= targetChunkBytes
                        emitChunk(out)
                    }
                }
            }
            tapInstalled = true
            lifecycle.markCaptureStartedLocked()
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

    override suspend fun playPcm(frame: PcmFrame) = withContext(Dispatchers.Default) {
        if (frame.pcm16Le.size < 2) return@withContext
        playbackMutex.withLock {
            if (!ensureSessionConfigured()) return@withLock
            val pcm24k = if (frame.sampleRateHz == PLAYER_SAMPLE_RATE_HZ) {
                frame.pcm16Le
            } else {
                PcmResampler.resampleMonoPcm16(frame.pcm16Le, frame.sampleRateHz, PLAYER_SAMPLE_RATE_HZ)
            }
            val sampleCount = pcm24k.size / 2
            if (sampleCount <= 0) {
                releaseSessionIfIdle()
                return@withLock
            }
            val durMs = frame.durationMillis.coerceAtLeast(1L)

            // Check if player clock needs resetting outside the lock so playerNode.stop() never blocks
            // while holding lock (completion callbacks dispatch asynchronously to completionQueue).
            val needsClockReset = lock.withLock { playbackTracker.isIdle && playerNode.playing }
            if (needsClockReset) {
                playerNode.stop()
            }

            var scheduledBuffer = false
            lock.withLock {
                val format = ensurePlayerAttachedLocked()
                if (!startEngineIfNeededLocked("playPcm")) return@withLock
                if (playerNode.engine == null || !engine.running) {
                    KiraLog.w("IosAudioIO", "skipping playPcm: playerNode detached or engine stopped")
                    return@withLock
                }
                val buffer = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = sampleCount.toUInt())
                buffer.frameLength = sampleCount.toUInt()
                val dst = buffer.floatChannelData?.get(0) ?: return@withLock
                for (i in 0 until sampleCount) {
                    val lo = pcm24k[i * 2].toInt() and 0xFF
                    val hi = pcm24k[i * 2 + 1].toInt()
                    val sample = ((hi shl 8) or lo).toShort()
                    dst[i] = (sample.toFloat() / 32768f).coerceIn(-1f, 1f)
                }
                lifecycle.markPlaybackStartedLocked()
                scheduledBuffer = true
                val scheduled = playbackTracker.onScheduled(durMs)
                if (playbackIdleDeferred == null || playbackIdleDeferred?.isCompleted == true) {
                    playbackIdleDeferred = CompletableDeferred()
                }
                playerNode.scheduleBuffer(buffer) {
                    // Hop immediately off AVFAudio's internal audio thread to prevent CoreAudio deadlocks.
                    dispatch_async(completionQueue) {
                        var finishedDeferred: CompletableDeferred<Unit>? = null
                        lock.withLock {
                            playbackTracker.onBufferCompleted(scheduled.generation, durMs)
                            if (playbackTracker.isIdle) {
                                finishedDeferred = playbackIdleDeferred
                                playbackIdleDeferred = null
                                lifecycle.markPlaybackStoppedLocked()
                            }
                        }
                        finishedDeferred?.complete(Unit)
                    }
                }
                if (!playerNode.playing && attached && playerNode.engine != null) {
                    if (engine.running || startEngineIfNeededLocked("playPcm.resume")) {
                        if (engine.running && playerNode.engine != null) {
                            playerNode.play()
                        }
                    }
                }
            }
            if (!scheduledBuffer) {
                releaseSessionIfIdle()
            }
        }
    }

    override suspend fun awaitPlaybackComplete() {
        val deferred = lock.withLock {
            if (playbackTracker.isIdle) null else playbackIdleDeferred
        } ?: return
        deferred.await()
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
        var deferredToComplete: CompletableDeferred<Unit>? = null
        val shouldStop = lock.withLock {
            playbackTracker.onStopped()
            deferredToComplete = playbackIdleDeferred
            playbackIdleDeferred = null
            playerNode.playing
        }
        deferredToComplete?.complete(Unit)
        if (shouldStop) {
            playerNode.stop()
        }
        lock.withLock {
            lifecycle.markPlaybackStoppedLocked()
        }
    }

    override fun stopCapture() {
        _micActive.value = false
        lock.withLock {
            if (tapInstalled) {
                engine.inputNode.removeTapOnBus(0u)
                tapInstalled = false
            }
            lifecycle.markCaptureStoppedLocked()
        }
    }

    private companion object {
        const val PLAYER_SAMPLE_RATE_HZ = 24_000
    }
}
