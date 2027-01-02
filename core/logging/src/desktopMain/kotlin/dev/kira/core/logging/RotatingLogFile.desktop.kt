package dev.kira.core.logging

import dev.kira.core.common.SimpleLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

actual class RotatingLogFile actual constructor(
    private val directory: String,
    maxFileBytes: Long,
) {
    private data class ReadSegment(
        val file: File,
        val raf: RandomAccessFile?,
        val startOffset: Long,
        val endOffset: Long,
        val expectedEpoch: Long,
    )

    private val capBytes: Long = maxFileBytes.coerceAtLeast(1L)
    private val lock = SimpleLock()
    private val dirFile: File? = directory.takeIf { it.isNotBlank() }?.let(::File)
    private val activeFile: File? = dirFile?.let { File(it, ROTATING_LOG_ACTIVE_FILE) }
    private val rotatedFile: File? = dirFile?.let { File(it, ROTATING_LOG_ROTATED_FILE) }

    private var out: BufferedOutputStream? = null
    private var activeBytes: Long = 0L
    private var dirReady: Boolean = false
    private var closed: Boolean = false
    private var rotationEpoch: Long = 0L

    actual fun appendLine(line: String) {
        runCatching {
            val clean = if ('\n' in line || '\r' in line) {
                line.replace('\n', ' ').replace('\r', ' ')
            } else {
                line
            }
            val payload = (clean + "\n").encodeToByteArray()
            lock.withLock {
                if (closed) return@withLock
                var stream = ensureOpenLocked() ?: return@withLock
                if (activeBytes >= capBytes || (activeBytes > 0L && activeBytes + payload.size > capBytes)) {
                    rotateLocked()
                    stream = ensureOpenLocked() ?: return@withLock
                }
                stream.write(payload)
                activeBytes += payload.size.toLong()
            }
        }
    }

    actual fun flush() {
        runCatching {
            lock.withLock {
                if (closed) return@withLock
                out?.flush()
            }
        }
    }

    actual fun readLinesChronological(
        maxBytes: Long,
        onChunk: (String) -> Unit,
    ) {
        if (maxBytes <= 0L) return
        val rotated = rotatedFile ?: return
        val active = activeFile ?: return
        val segments = runCatching {
            lock.withLock {
                runCatching { out?.flush() }
                openReadPlanLocked(rotated, active, maxBytes)
            }
        }.getOrElse { return }
        try {
            for (seg in segments) {
                readSegmentBlocking(seg, onChunk)
            }
        } finally {
            closeSegments(segments)
        }
    }

    actual suspend fun readLinesChronologicalSuspending(
        maxBytes: Long,
        onChunk: suspend (String) -> Unit,
    ) {
        if (maxBytes <= 0L) return
        val rotated = rotatedFile ?: return
        val active = activeFile ?: return
        withContext(Dispatchers.IO) {
            val segments = try {
                lock.withLock {
                    runCatching { out?.flush() }
                    openReadPlanLocked(rotated, active, maxBytes)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@withContext
            }
            try {
                for (seg in segments) {
                    currentCoroutineContext().ensureActive()
                    readSegmentSuspending(seg, onChunk)
                }
            } finally {
                closeSegments(segments)
            }
        }
    }

    actual fun currentBytes(): Long = runCatching {
        lock.withLock {
            runCatching { out?.flush() }
            val r = rotatedFile?.takeIf { it.exists() }?.length() ?: 0L
            val a = activeFile?.takeIf { it.exists() }?.length() ?: 0L
            r + a
        }
    }.getOrDefault(0L)

    actual fun clear() {
        runCatching {
            lock.withLock {
                if (closed) return@withLock
                closeStreamLocked()
                rotationEpoch++
                runCatching { activeFile?.delete() }
                runCatching { rotatedFile?.delete() }
                activeBytes = 0L
            }
        }
    }

    actual fun close() {
        runCatching {
            lock.withLock {
                closed = true
                closeStreamLocked()
            }
        }
    }

    private fun ensureOpenLocked(): BufferedOutputStream? {
        if (closed) return null
        val dir = dirFile ?: return null
        val active = activeFile ?: return null
        if (!dirReady) {
            if (dir.exists()) {
                if (!dir.isDirectory) return null
            } else if (!dir.mkdirs() && !dir.isDirectory) {
                return null
            }
            setPosixPermsBestEffort(dir, "rwx------")
            activeBytes = if (active.exists() && active.isFile) active.length() else 0L
            dirReady = true
        }
        val existing = out
        if (existing != null) return existing

        val fos = FileOutputStream(active, true)
        setPosixPermsBestEffort(active, "rw-------")
        activeBytes = if (active.exists() && active.isFile) active.length() else activeBytes
        val buffered = BufferedOutputStream(fos, WRITE_BUFFER_BYTES)
        out = buffered
        return buffered
    }

    private fun rotateLocked() {
        val active = activeFile ?: return
        val rotated = rotatedFile ?: return
        closeStreamLocked()
        rotationEpoch++
        if (active.exists()) {
            val moved = runCatching {
                Files.move(
                    active.toPath(),
                    rotated.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                true
            }.getOrElse {
                runCatching {
                    Files.move(
                        active.toPath(),
                        rotated.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                    true
                }.getOrElse {
                    runCatching {
                        if (rotated.exists()) rotated.delete()
                        active.renameTo(rotated)
                    }.getOrDefault(false)
                }
            }
            if (!moved) {
                runCatching { active.delete() }
            } else {
                setPosixPermsBestEffort(rotated, "rw-------")
            }
        }
        activeBytes = 0L
    }

    private fun closeStreamLocked() {
        val stream = out ?: return
        out = null
        runCatching { stream.flush() }
        runCatching { stream.close() }
    }

    private fun openReadPlanLocked(rotated: File, active: File, maxBytes: Long): List<ReadSegment> {
        val rLen = if (rotated.exists() && rotated.isFile) rotated.length() else 0L
        val aLen = if (active.exists() && active.isFile) active.length() else 0L
        val total = rLen + aLen
        if (total <= 0L) return emptyList()
        var skip = (total - maxBytes).coerceAtLeast(0L)
        val epoch = rotationEpoch
        val segments = ArrayList<ReadSegment>(2)
        try {
            if (rLen > 0L) {
                if (skip < rLen) {
                    val raf = if (IS_WINDOWS) null else RandomAccessFile(rotated, "r")
                    segments += ReadSegment(rotated, raf, skip, rLen, epoch)
                    skip = 0L
                } else {
                    skip -= rLen
                }
            }
            if (aLen > 0L && skip < aLen) {
                val raf = if (IS_WINDOWS) null else RandomAccessFile(active, "r")
                segments += ReadSegment(active, raf, skip, aLen, epoch)
            }
        } catch (t: Throwable) {
            closeSegments(segments)
            throw t
        }
        return segments
    }

    private fun closeSegments(segments: List<ReadSegment>) {
        for (seg in segments) {
            runCatching { seg.raf?.close() }
        }
    }

    private fun readSegmentBlocking(seg: ReadSegment, onChunk: (String) -> Unit) {
        var offset = seg.startOffset
        var skipPartialLine = seg.startOffset > 0L
        val pending = ByteArrayOutputStream()
        while (offset < seg.endOffset) {
            val block = runCatching { readBlock(seg, offset, READ_CHUNK_BYTES) }.getOrNull() ?: break
            offset += block.size.toLong()
            var start = 0
            if (skipPartialLine) {
                val nl = indexOfByte(block, 0, block.size, NEWLINE_BYTE)
                if (nl < 0) continue
                start = nl + 1
                skipPartialLine = false
                if (start >= block.size) continue
            }
            emitCompleteLines(block, start, block.size, pending, onChunk)
        }
        if (pending.size() > 0) {
            val tail = pending.toByteArray().decodeToString()
            if (tail.isNotEmpty()) onChunk(tail)
        }
    }

    private suspend fun readSegmentSuspending(seg: ReadSegment, onChunk: suspend (String) -> Unit) {
        var offset = seg.startOffset
        var skipPartialLine = seg.startOffset > 0L
        val pending = ByteArrayOutputStream()
        while (offset < seg.endOffset) {
            currentCoroutineContext().ensureActive()
            val block = try {
                readBlock(seg, offset, READ_CHUNK_BYTES)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                break
            } ?: break
            offset += block.size.toLong()
            var start = 0
            if (skipPartialLine) {
                val nl = indexOfByte(block, 0, block.size, NEWLINE_BYTE)
                if (nl < 0) continue
                start = nl + 1
                skipPartialLine = false
                if (start >= block.size) continue
            }
            val chunk = extractCompleteLines(block, start, block.size, pending)
            if (chunk != null) {
                onChunk(chunk)
            }
        }
        if (pending.size() > 0) {
            val tail = pending.toByteArray().decodeToString()
            if (tail.isNotEmpty()) onChunk(tail)
        }
    }

    private fun readBlock(seg: ReadSegment, offset: Long, maxLen: Int): ByteArray? {
        if (offset >= seg.endOffset) return null
        val raf = seg.raf
        if (raf != null) {
            return readFromRaf(raf, offset, seg.endOffset, maxLen)
        }
        return lock.withLock {
            if (rotationEpoch != seg.expectedEpoch) return@withLock null
            if (!seg.file.exists() || !seg.file.isFile) return@withLock null
            val bound = minOf(seg.endOffset, seg.file.length())
            if (offset >= bound) return@withLock null
            RandomAccessFile(seg.file, "r").use { handle ->
                readFromRaf(handle, offset, bound, maxLen)
            }
        }
    }

    private fun readFromRaf(raf: RandomAccessFile, offset: Long, endOffset: Long, maxLen: Int): ByteArray? {
        val toRead = minOf(maxLen.toLong(), endOffset - offset).toInt()
        if (toRead <= 0) return null
        raf.seek(offset)
        val buf = ByteArray(toRead)
        val read = raf.read(buf)
        return when {
            read <= 0 -> null
            read == toRead -> buf
            else -> buf.copyOf(read)
        }
    }

    private fun emitCompleteLines(
        block: ByteArray,
        start: Int,
        end: Int,
        pending: ByteArrayOutputStream,
        onChunk: (String) -> Unit,
    ) {
        val chunk = extractCompleteLines(block, start, end, pending)
        if (chunk != null) onChunk(chunk)
    }

    private fun extractCompleteLines(
        block: ByteArray,
        start: Int,
        end: Int,
        pending: ByteArrayOutputStream,
    ): String? {
        val lastNl = lastIndexOfByte(block, start, end, NEWLINE_BYTE)
        if (lastNl < 0) {
            pending.write(block, start, end - start)
            if (pending.size() >= READ_CHUNK_BYTES) {
                val flushed = pending.toByteArray().decodeToString()
                pending.reset()
                return flushed.takeIf { it.isNotEmpty() }
            }
            return null
        }
        val completeLen = (lastNl - start) + 1
        val chunkText = if (pending.size() == 0) {
            block.decodeToString(start, start + completeLen)
        } else {
            pending.write(block, start, completeLen)
            val combined = pending.toByteArray().decodeToString()
            pending.reset()
            combined
        }
        val remStart = lastNl + 1
        if (remStart < end) {
            pending.write(block, remStart, end - remStart)
        }
        return chunkText.takeIf { it.isNotEmpty() }
    }

    private fun setPosixPermsBestEffort(file: File, perms: String) {
        runCatching {
            Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString(perms))
        }
    }

    private companion object {
        private const val WRITE_BUFFER_BYTES = 8 * 1024
        private const val READ_CHUNK_BYTES = 64 * 1024
        private const val NEWLINE_BYTE: Byte = '\n'.code.toByte()
        private val IS_WINDOWS: Boolean =
            System.getProperty("os.name").orEmpty().contains("win", ignoreCase = true)

        private fun indexOfByte(data: ByteArray, from: Int, to: Int, target: Byte): Int {
            for (i in from until to) {
                if (data[i] == target) return i
            }
            return -1
        }

        private fun lastIndexOfByte(data: ByteArray, from: Int, to: Int, target: Byte): Int {
            for (i in (to - 1) downTo from) {
                if (data[i] == target) return i
            }
            return -1
        }
    }
}
