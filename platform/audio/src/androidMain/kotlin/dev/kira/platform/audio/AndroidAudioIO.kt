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
    private var activeRecorder: AudioRecord? = null
    private var activeAec: AcousticEchoCanceler? = null
    private var activeTrack: AudioTrack? = null
    private var activeTrackRateHz: Int = 0
    private var completedTrackMillis: Long = 0L
    private var trackBaselineFrames: Long = 0L
    private var queuedPlaybackMillis: Long = 0L
    private var focusRequest: Any? = null
    private var focusHeld = false

    // Releases AudioTrack, restores AudioManager.MODE_NORMAL, and abandons audio focus once both
    // capture and playback have stopped (#102).
    private val owners = AudioOwners {
        runCatching { activeTrack?.release() }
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
        lock.withLock {
            acquireAudioFocusLocked()
            activeRecorder = recorder
            activeAec = aec
            capturing = true
            owners.captureStarted()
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
                } else if (read < 0) {
                    break
                }
            }
        } finally {
            stopCapture()
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun playPcm(frame: PcmFrame) = withContext(Dispatchers.IO) {
        if (frame.pcm16Le.isEmpty()) return@withContext
        val track = ensureTrack(frame.sampleRateHz)
        refreshRoute()
        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
            runCatching { track.play() }
        }
        val written = runCatching { track.write(frame.pcm16Le, 0, frame.pcm16Le.size) }.getOrDefault(0)
        if (written > 0 && frame.sampleRateHz > 0 && frame.channels > 0) {
            val durMs = (written.toLong() * 1000L) / (frame.sampleRateHz.toLong() * frame.channels.toLong() * 2L)
            lock.withLock { queuedPlaybackMillis += durMs }
        }
        Unit
    }

    override fun playedPlaybackMillis(): Long = lock.withLock {
        val currentTrackMs = currentTrackPlayedMillisLocked()
        (completedTrackMillis + currentTrackMs).coerceIn(0L, queuedPlaybackMillis)
    }

    override fun stopPlaybackNow() {
        lock.withLock {
            activeTrack?.let { track ->
                runCatching { track.pause() }
                runCatching { track.flush() }
                runCatching { track.stop() }
                trackBaselineFrames = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
            }
            completedTrackMillis = 0L
            queuedPlaybackMillis = 0L
            owners.playbackStopped()
        }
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
        lock.withLock {
            runCatching { activeAec?.release() }
            activeAec = null
            runCatching { activeRecorder?.stop() }
            runCatching { activeRecorder?.release() }
            activeRecorder = null
            owners.captureStopped()
        }
    }

    private fun ensureTrack(sampleRateHz: Int): AudioTrack = lock.withLock {
        acquireAudioFocusLocked()
        owners.playbackStarted()
        val existing = activeTrack
        if (existing != null && activeTrackRateHz == sampleRateHz && existing.state == AudioTrack.STATE_INITIALIZED) {
            return@withLock existing
        }
        if (existing != null) {
            completedTrackMillis += currentTrackPlayedMillisLocked()
            trackBaselineFrames = 0L
        }
        runCatching { existing?.release() }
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
        activeTrack = created
        activeTrackRateHz = sampleRateHz
        created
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
