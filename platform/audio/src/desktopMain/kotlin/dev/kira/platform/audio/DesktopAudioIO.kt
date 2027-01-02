package dev.kira.platform.audio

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
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine

/**
 * Real JVM desktop [AudioIOPort] backed by `javax.sound.sampled` [TargetDataLine] / [SourceDataLine]
 * with immediate flush/stop on barge-in (T-R1-VOICE-02, Issue #10).
 */
class DesktopAudioIO : AudioIOPort {
    private val lock = SimpleLock()
    private val _route = MutableStateFlow(AudioRoute.SYSTEM_DEFAULT)
    override val route: StateFlow<AudioRoute> = _route.asStateFlow()
    private val _micActive = MutableStateFlow(false)
    override val micActive: StateFlow<Boolean> = _micActive.asStateFlow()

    @Volatile private var capturing = false
    private var captureLoopRunning = false
    private var captureLine: TargetDataLine? = null
    private var playbackLine: SourceDataLine? = null
    private var playbackRateHz: Int = 0
    private var activeWriteCount: Int = 0
    private var playbackGeneration: Long = 0L
    private val pendingCloseLines = mutableListOf<SourceDataLine>()
    private var completedLineMillis: Long = 0L
    private var lineBaselineFrames: Long = 0L
    private var queuedPlaybackMillis: Long = 0L

    // Closes SourceDataLine when both capture and playback are idle to prevent mixer line leaks (#102).
    // Defers native close while any write()/drain() is actively on-stack.
    private val owners = AudioOwners {
        playbackLine?.let { line ->
            runCatching { line.stop() }
            runCatching { line.flush() }
            if (activeWriteCount > 0) {
                pendingCloseLines += line
            } else {
                runCatching { line.close() }
            }
        }
        playbackLine = null
        playbackRateHz = 0
        completedLineMillis = 0L
        lineBaselineFrames = 0L
        queuedPlaybackMillis = 0L
    }

    override fun startCapture(sampleRateHz: Int): Flow<PcmFrame> = flow {
        val candidates = listOf(sampleRateHz, 48_000, 44_100, 16_000).distinct()
        var chosenRate = sampleRateHz
        var line: TargetDataLine? = null
        for (rate in candidates) {
            val format = AudioFormat(rate.toFloat(), 16, 1, true, false)
            val info = DataLine.Info(TargetDataLine::class.java, format)
            if (!AudioSystem.isLineSupported(info)) continue
            val opened = runCatching { (AudioSystem.getLine(info) as TargetDataLine).apply { open(format) } }.getOrNull()
            if (opened != null) {
                chosenRate = rate
                line = opened
                break
            }
        }
        val activeLine = line ?: return@flow
        val claimed = lock.withLock {
            if (captureLoopRunning || captureLine != null) {
                false
            } else {
                captureLine = activeLine
                capturing = true
                captureLoopRunning = true
                owners.captureStarted()
                true
            }
        }
        if (!claimed) {
            runCatching { activeLine.close() }
            return@flow
        }
        _micActive.value = true
        val chunkBytes = ((chosenRate * 2) * 20 / 1000).coerceAtLeast(320)
        val buf = ByteArray(chunkBytes)
        var ts = 0L
        try {
            activeLine.start()
            while (currentCoroutineContext().isActive && capturing) {
                val read = activeLine.read(buf, 0, buf.size)
                if (read > 0) {
                    val raw = buf.copyOf(read)
                    val out = if (chosenRate == sampleRateHz) raw else PcmResampler.resampleMonoPcm16(raw, chosenRate, sampleRateHz)
                    emit(PcmFrame(sampleRateHz, 1, out, ts))
                    ts += (out.size.toLong() * 1000L) / (sampleRateHz.toLong() * 2L)
                } else {
                    break
                }
            }
        } finally {
            capturing = false
            _micActive.value = false
            val lineToClose = lock.withLock {
                captureLoopRunning = false
                val l = captureLine
                captureLine = null
                owners.captureStopped()
                l
            }
            runCatching { lineToClose?.stop() }
            runCatching { lineToClose?.close() }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun playPcm(frame: PcmFrame) = withContext(Dispatchers.IO) {
        if (frame.pcm16Le.isEmpty()) return@withContext
        val (line, gen) = acquirePlaybackLineForWrite(frame.sampleRateHz) ?: return@withContext
        var written = 0
        try {
            if (line.isOpen) {
                if (!line.isRunning) line.start()
                written = runCatching { line.write(frame.pcm16Le, 0, frame.pcm16Le.size) }.getOrDefault(0)
            }
        } finally {
            val toClose = lock.withLock {
                if (written > 0 && frame.sampleRateHz > 0 && frame.channels > 0 && playbackGeneration == gen) {
                    val durMs = (written.toLong() * 1000L) / (frame.sampleRateHz.toLong() * frame.channels.toLong() * 2L)
                    queuedPlaybackMillis += durMs
                }
                activeWriteCount = (activeWriteCount - 1).coerceAtLeast(0)
                if (activeWriteCount == 0 && pendingCloseLines.isNotEmpty()) {
                    pendingCloseLines.toList().also { pendingCloseLines.clear() }
                } else {
                    emptyList()
                }
            }
            toClose.forEach { runCatching { it.close() } }
        }
        Unit
    }

    override suspend fun awaitPlaybackComplete(): Unit {
        withContext(Dispatchers.IO) {
            val line = lock.withLock {
                val l = playbackLine
                if (l != null && l.isOpen) {
                    activeWriteCount++
                    l
                } else {
                    null
                }
            } ?: return@withContext
            try {
                runCatching { line.drain() }
            } finally {
                val toClose = lock.withLock {
                    activeWriteCount = (activeWriteCount - 1).coerceAtLeast(0)
                    if (activeWriteCount == 0) {
                        owners.playbackStopped()
                        if (pendingCloseLines.isNotEmpty()) {
                            pendingCloseLines.toList().also { pendingCloseLines.clear() }
                        } else {
                            emptyList()
                        }
                    } else {
                        emptyList()
                    }
                }
                toClose.forEach { runCatching { it.close() } }
            }
        }
    }

    override fun playedPlaybackMillis(): Long = lock.withLock {
        val currentLineMs = currentLinePlayedMillisLocked()
        (completedLineMillis + currentLineMs).coerceIn(0L, queuedPlaybackMillis)
    }

    override fun stopPlaybackNow() {
        val toClose = lock.withLock {
            playbackGeneration++
            playbackLine?.let { line ->
                runCatching { line.stop() }
                runCatching { line.flush() }
                lineBaselineFrames = runCatching { line.longFramePosition }.getOrDefault(0L)
            }
            completedLineMillis = 0L
            queuedPlaybackMillis = 0L
            owners.playbackStopped()
            if (activeWriteCount == 0 && pendingCloseLines.isNotEmpty()) {
                pendingCloseLines.toList().also { pendingCloseLines.clear() }
            } else {
                emptyList()
            }
        }
        toClose.forEach { runCatching { it.close() } }
    }

    private fun currentLinePlayedMillisLocked(): Long {
        val line = playbackLine ?: return 0L
        val rate = playbackRateHz
        if (rate <= 0 || !line.isOpen) return 0L
        val frames = runCatching { (line.longFramePosition - lineBaselineFrames).coerceAtLeast(0L) }.getOrDefault(0L)
        return (frames * 1000L) / rate.toLong()
    }

    override fun stopCapture() {
        capturing = false
        _micActive.value = false
        var lineToStop: TargetDataLine? = null
        var lineToClose: TargetDataLine? = null
        lock.withLock {
            if (captureLoopRunning) {
                // Stop only so activeLine.read() unblocks cleanly; startCapture's finally closes it.
                lineToStop = captureLine
            } else {
                lineToClose = captureLine
                captureLine = null
                owners.captureStopped()
            }
        }
        runCatching { lineToStop?.stop() }
        runCatching { lineToClose?.stop() }
        runCatching { lineToClose?.close() }
    }

    private fun acquirePlaybackLineForWrite(sampleRateHz: Int): Pair<SourceDataLine, Long>? {
        var replacedLine: SourceDataLine? = null
        val result = lock.withLock {
            val existing = playbackLine
            if (existing != null && playbackRateHz == sampleRateHz && existing.isOpen) {
                owners.playbackStarted()
                activeWriteCount++
                return@withLock existing to playbackGeneration
            }
            if (existing != null) {
                completedLineMillis += currentLinePlayedMillisLocked()
                lineBaselineFrames = 0L
                if (activeWriteCount > 0) {
                    pendingCloseLines += existing
                } else {
                    replacedLine = existing
                }
            }
            val format = AudioFormat(sampleRateHz.toFloat(), 16, 1, true, false)
            val info = DataLine.Info(SourceDataLine::class.java, format)
            if (!AudioSystem.isLineSupported(info)) {
                playbackLine = null
                playbackRateHz = 0
                return@withLock null
            }
            val created = runCatching { (AudioSystem.getLine(info) as SourceDataLine).apply { open(format); start() } }.getOrNull()
            playbackLine = created
            playbackRateHz = if (created != null) sampleRateHz else 0
            if (created != null) {
                owners.playbackStarted()
                activeWriteCount++
                created to playbackGeneration
            } else {
                null
            }
        }
        runCatching { replacedLine?.close() }
        return result
    }
}
