package dev.kira.platform.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import dev.kira.core.common.SimpleLock
import dev.kira.domain.voice.AudioIOPort
import dev.kira.domain.voice.AudioRoute
import dev.kira.domain.voice.PcmFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Real Android full-duplex voice [AudioIOPort] backed by [AudioRecord] (`VOICE_COMMUNICATION` +
 * [AcousticEchoCanceler]) and [AudioTrack] with immediate barge-in flush/stop and full audio-session
 * + audio-focus teardown when idle (T-R1-VOICE-02, Issues #10 & #102).
 */
class AndroidAudioIO(private val context: Context) : AudioIOPort {
    private val appContext = context.applicationContext
    private val lock = SimpleLock()
    private val _route = MutableStateFlow(AudioRoute.BUILT_IN_SPEAKER)
    override val route: StateFlow<AudioRoute> = _route.asStateFlow()
    private val _micActive = MutableStateFlow(false)
    override val micActive: StateFlow<Boolean> = _micActive.asStateFlow()

    @Volatile private var capturing = false
    private var captureLoopRunning = false
    private var activeRecorder: AudioRecord? = null
    private var activeAec: AcousticEchoCanceler? = null
    private var activeTrack: AudioTrack? = null
    private var activeTrackRateHz: Int = 0
    private var activeWriteCount: Int = 0
    private var playbackGeneration: Long = 0L
    private val pendingReleaseTracks = mutableListOf<AudioTrack>()
    private var completedTrackMillis: Long = 0L
    private var trackBaselineFrames: Long = 0L
    private var queuedPlaybackMillis: Long = 0L
    private var focusRequest: Any? = null
    private var focusHeld = false

    // Releases AudioTrack, restores AudioManager.MODE_NORMAL, and abandons audio focus once both
    // capture and playback have stopped (#102). Defers native release while any write() is on-stack.
    private val owners = AudioOwners {
        activeTrack?.let { track ->
            if (activeWriteCount > 0) {
                pendingReleaseTracks += track
            } else {
                runCatching { track.release() }
            }
        }
        activeTrack = null
        activeTrackRateHz = 0
        completedTrackMillis = 0L
        trackBaselineFrames = 0L
        queuedPlaybackMillis = 0L
        releaseAudioFocusLocked()
    }

    override fun startCapture(sampleRateHz: Int): Flow<PcmFrame> = flow {
        if (appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return@flow
        }
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(sampleRateHz * 2 / 25)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2,
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return@flow
        }
        val aec = if (AcousticEchoCanceler.isAvailable()) {
            runCatching { AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true } }.getOrNull()
        } else {
            null
        }
        val acquired = lock.withLock {
            if (captureLoopRunning || activeRecorder != null) {
                false
            } else {
                acquireAudioFocusLocked()
                activeRecorder = recorder
                activeAec = aec
                capturing = true
                captureLoopRunning = true
                owners.captureStarted()
                true
            }
        }
        if (!acquired) {
            runCatching { aec?.release() }
            runCatching { recorder.release() }
            return@flow
        }
        refreshRoute()
        _micActive.value = true
        val chunkBytes = ((sampleRateHz * 2) * 20 / 1000).coerceAtLeast(320)
        val buffer = ByteArray(chunkBytes)
        var ts = 0L
        try {
            recorder.startRecording()
            while (currentCoroutineContext().isActive && capturing) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read > 0) {
                    emit(PcmFrame(sampleRateHz, 1, buffer.copyOf(read), ts))
                    ts += (read.toLong() * 1000L) / (sampleRateHz.toLong() * 2L)
                } else {
                    break
                }
            }
        } finally {
            capturing = false
            _micActive.value = false
            val (recToRelease, aecToRelease) = lock.withLock {
                captureLoopRunning = false
                val r = activeRecorder
                val a = activeAec
                activeRecorder = null
                activeAec = null
                owners.captureStopped()
                r to a
            }
            runCatching { aecToRelease?.release() }
            runCatching { recToRelease?.stop() }
            runCatching { recToRelease?.release() }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun playPcm(frame: PcmFrame) = withContext(Dispatchers.IO) {
        if (frame.pcm16Le.isEmpty()) return@withContext
        val (track, gen) = acquireTrackForWrite(frame.sampleRateHz) ?: return@withContext
        refreshRoute()
        var written = 0
        try {
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    runCatching { track.play() }
                }
                written = runCatching { track.write(frame.pcm16Le, 0, frame.pcm16Le.size) }.getOrDefault(0)
            }
        } finally {
            val toRelease = lock.withLock {
                if (written > 0 && frame.sampleRateHz > 0 && frame.channels > 0 && playbackGeneration == gen) {
                    val durMs = (written.toLong() * 1000L) / (frame.sampleRateHz.toLong() * frame.channels.toLong() * 2L)
                    queuedPlaybackMillis += durMs
                }
                activeWriteCount = (activeWriteCount - 1).coerceAtLeast(0)
                if (activeWriteCount == 0 && pendingReleaseTracks.isNotEmpty()) {
                    pendingReleaseTracks.toList().also { pendingReleaseTracks.clear() }
                } else {
                    emptyList()
                }
            }
            toRelease.forEach { runCatching { it.release() } }
        }
        Unit
    }

    override suspend fun awaitPlaybackComplete() = withContext(Dispatchers.IO) {
        var stalledTicks = 0
        var lastPlayed = -1L
        while (currentCoroutineContext().isActive) {
            val (played, queued, hasTrack) = lock.withLock {
                Triple(
                    (completedTrackMillis + currentTrackPlayedMillisLocked()).coerceAtLeast(0L),
                    queuedPlaybackMillis,
                    activeTrack != null,
                )
            }
            if (!hasTrack || queued <= 0L || played >= queued) break
            if (played == lastPlayed) {
                stalledTicks++
                if (stalledTicks >= 15) break
            } else {
                stalledTicks = 0
                lastPlayed = played
            }
            delay(40L)
        }
        val toRelease = lock.withLock {
            if (activeWriteCount == 0) {
                owners.playbackStopped()
                if (pendingReleaseTracks.isNotEmpty()) {
                    pendingReleaseTracks.toList().also { pendingReleaseTracks.clear() }
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }
        }
        toRelease.forEach { runCatching { it.release() } }
    }

    override fun playedPlaybackMillis(): Long = lock.withLock {
        val currentTrackMs = currentTrackPlayedMillisLocked()
        (completedTrackMillis + currentTrackMs).coerceIn(0L, queuedPlaybackMillis)
    }

    override fun stopPlaybackNow() {
        val toRelease = lock.withLock {
            playbackGeneration++
            activeTrack?.let { track ->
                runCatching { track.pause() }
                runCatching { track.flush() }
                runCatching { track.stop() }
                trackBaselineFrames = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
            }
            completedTrackMillis = 0L
            queuedPlaybackMillis = 0L
            owners.playbackStopped()
            if (activeWriteCount == 0 && pendingReleaseTracks.isNotEmpty()) {
                pendingReleaseTracks.toList().also { pendingReleaseTracks.clear() }
            } else {
                emptyList()
            }
        }
        toRelease.forEach { runCatching { it.release() } }
    }

    private fun currentTrackPlayedMillisLocked(): Long {
        val track = activeTrack ?: return 0L
        val rate = activeTrackRateHz
        if (rate <= 0 || track.state != AudioTrack.STATE_INITIALIZED) return 0L
        val headFrames = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
        if (headFrames < trackBaselineFrames) trackBaselineFrames = 0L
        return ((headFrames - trackBaselineFrames).coerceAtLeast(0L) * 1000L) / rate.toLong()
    }

    override fun stopCapture() {
        capturing = false
        _micActive.value = false
        var recToStop: AudioRecord? = null
        var recToRelease: AudioRecord? = null
        var aecToRelease: AcousticEchoCanceler? = null
        lock.withLock {
            if (captureLoopRunning) {
                // Only signal stop() so in-flight recorder.read() unblocks cleanly; startCapture's finally releases it.
                recToStop = activeRecorder
            } else {
                aecToRelease = activeAec
                recToRelease = activeRecorder
                activeAec = null
                activeRecorder = null
                owners.captureStopped()
            }
        }
        runCatching { recToStop?.stop() }
        runCatching { aecToRelease?.release() }
        runCatching { recToRelease?.stop() }
        runCatching { recToRelease?.release() }
    }

    private fun acquireTrackForWrite(sampleRateHz: Int): Pair<AudioTrack, Long>? {
        var replacedTrack: AudioTrack? = null
        val result = lock.withLock {
            acquireAudioFocusLocked()
            owners.playbackStarted()
            val existing = activeTrack
            if (existing != null && activeTrackRateHz == sampleRateHz && existing.state == AudioTrack.STATE_INITIALIZED) {
                activeWriteCount++
                return@withLock existing to playbackGeneration
            }
            if (existing != null) {
                completedTrackMillis += currentTrackPlayedMillisLocked()
                trackBaselineFrames = 0L
                if (activeWriteCount > 0) {
                    pendingReleaseTracks += existing
                } else {
                    replacedTrack = existing
                }
            }
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRateHz,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(sampleRateHz * 2 / 25)
            val created = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRateHz)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (created.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { created.release() }
                activeTrack = null
                activeTrackRateHz = 0
                owners.playbackStopped()
                return@withLock null
            }
            activeTrack = created
            activeTrackRateHz = sampleRateHz
            activeWriteCount++
            created to playbackGeneration
        }
        runCatching { replacedTrack?.release() }
        return result
    }

    private fun acquireAudioFocusLocked() {
        if (focusHeld) return
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    .build()
                audioManager.requestAudioFocus(req)
                focusRequest = req
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(null, AudioManager.STREAM_VOICE_CALL, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            }
            focusHeld = true
        }
    }

    private fun releaseAudioFocusLocked() {
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                (focusRequest as? AudioFocusRequest)?.let { audioManager.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(null)
            }
            focusRequest = null
            focusHeld = false
            audioManager.mode = AudioManager.MODE_NORMAL
        }
    }

    private fun refreshRoute() {
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val detected = runCatching {
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            when {
                devices.any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
                } -> AudioRoute.BLUETOOTH
                devices.any {
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                } -> AudioRoute.WIRED_HEADSET
                else -> AudioRoute.BUILT_IN_SPEAKER
            }
        }.getOrDefault(AudioRoute.BUILT_IN_SPEAKER)
        _route.value = detected
    }
}
