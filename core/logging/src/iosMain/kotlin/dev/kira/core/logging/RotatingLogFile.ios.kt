package dev.kira.core.logging

import dev.kira.core.common.SimpleLock
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.posix.EINTR
import platform.posix.O_APPEND
import platform.posix.O_CREAT
import platform.posix.O_RDONLY
import platform.posix.O_WRONLY
import platform.posix.SEEK_SET
import platform.posix.chmod
import platform.posix.close
import platform.posix.errno
import platform.posix.lseek
import platform.posix.open
import platform.posix.read
import platform.posix.rename
import platform.posix.stat
import platform.posix.unlink
import platform.posix.write

@OptIn(ExperimentalForeignApi::class)
actual class RotatingLogFile actual constructor(
    private val directory: String,
    maxFileBytes: Long,
) {
    private val capBytes: Long = maxFileBytes.coerceAtLeast(1L)
    private val lock = SimpleLock()
    private val cleanDir: String? = directory.trim().trimEnd('/').takeIf { it.isNotEmpty() }
    private val activePath: String? = cleanDir?.let { "$it/$ROTATING_LOG_ACTIVE_FILE" }
    private val rotatedPath: String? = cleanDir?.let { "$it/$ROTATING_LOG_ROTATED_FILE" }

    private var fd: Int = -1
    private var activeBytes: Long = 0L
    private var dirReady: Boolean = false
    private val writeBuf = ByteArray(WRITE_BUFFER_BYTES)
    private var writeBufLen: Int = 0

    actual fun appendLine(line: String) {
        runCatching {
            val clean = if ('\n' in line || '\r' in line) {
                line.replace('\n', ' ').replace('\r', ' ')
            } else {
                line
            }
            val payload = (clean + "\n").encodeToByteArray()
            lock.withLock {
                var currentFd = ensureOpenLocked()
                if (currentFd < 0) return@withLock
                if (activeBytes >= capBytes || (activeBytes > 0L && activeBytes + payload.size > capBytes)) {
                    rotateLocked()
                    currentFd = ensureOpenLocked()
                    if (currentFd < 0) return@withLock
                }
                if (payload.size >= writeBuf.size) {
                    flushBufferLocked()
                    if (!writeAll(currentFd, payload, payload.size)) return@withLock
                } else {
                    if (writeBufLen + payload.size > writeBuf.size) {
                        flushBufferLocked()
                    }
                    payload.copyInto(writeBuf, destinationOffset = writeBufLen)
                    writeBufLen += payload.size
                }
                activeBytes += payload.size.toLong()
            }
        }
    }

    actual fun flush() {
        runCatching {
            lock.withLock {
                flushBufferLocked()
            }
        }
    }

    actual fun readLinesChronological(
        maxBytes: Long,
        onChunk: (String) -> Unit,
    ) {
        if (maxBytes <= 0L) return
        val rotated = rotatedPath ?: return
        val active = activePath ?: return
        runCatching {
            val plan = lock.withLock {
                flushBufferLocked()
                buildReadPlanLocked(rotated, active, maxBytes)
            }
            for ((path, startOffset) in plan) {
                readFileBlocking(path, startOffset, onChunk)
            }
        }
    }

    actual suspend fun readLinesChronologicalSuspending(
        maxBytes: Long,
        onChunk: suspend (String) -> Unit,
    ) {
        if (maxBytes <= 0L) return
        val rotated = rotatedPath ?: return
        val active = activePath ?: return
        val plan = runCatching {
            lock.withLock {
                flushBufferLocked()
                buildReadPlanLocked(rotated, active, maxBytes)
            }
        }.getOrElse { return }

        for ((path, startOffset) in plan) {
            readFileSuspending(path, startOffset, onChunk)
        }
    }

    actual fun currentBytes(): Long = runCatching {
        lock.withLock {
            flushBufferLocked()
            val r = rotatedPath?.let(::fileSizeBytes) ?: 0L
            val a = activePath?.let(::fileSizeBytes) ?: 0L
            r + a
        }
    }.getOrDefault(0L)

    actual fun clear() {
        runCatching {
            lock.withLock {
                closeFdLocked()
                activePath?.let { unlink(it) }
                rotatedPath?.let { unlink(it) }
                activeBytes = 0L
            }
        }
    }

    actual fun close() {
        runCatching {
            lock.withLock {
                closeFdLocked()
            }
        }
    }

    private fun ensureOpenLocked(): Int {
        val dir = cleanDir ?: return -1
        val active = activePath ?: return -1
        if (!dirReady) {
            val fm = NSFileManager.defaultManager
            val created = fm.createDirectoryAtPath(
                path = dir,
                withIntermediateDirectories = true,
                attributes = null,
                error = null,
            )
            if (!created && !fm.fileExistsAtPath(dir)) return -1
            // Exclude log ring directory from iCloud / iTunes backups.
            runCatching {
                val url = NSURL.fileURLWithPath(dir, isDirectory = true)
                url.setResourceValue(NSNumber(bool = true), forKey = NSURLIsExcludedFromBackupKey, error = null)
            }
            activeBytes = fileSizeBytes(active)
            dirReady = true
        }
        if (fd >= 0) return fd

        val opened = open(active, O_WRONLY or O_CREAT or O_APPEND, MODE_0600_INT)
        if (opened < 0) return -1
        runCatching { chmod(active, MODE_0600_USHORT) }
        fd = opened
        activeBytes = fileSizeBytes(active)
        return opened
    }

    private fun rotateLocked() {
        val active = activePath ?: return
        val rotated = rotatedPath ?: return
        closeFdLocked()
        if (rename(active, rotated) != 0) {
            unlink(rotated)
            if (rename(active, rotated) != 0) {
                unlink(active)
            }
        } else {
            runCatching { chmod(rotated, MODE_0600_USHORT) }
        }
        activeBytes = 0L
    }

    private fun flushBufferLocked() {
        if (writeBufLen <= 0 || fd < 0) return
        writeAll(fd, writeBuf, writeBufLen)
        writeBufLen = 0
    }

    private fun closeFdLocked() {
        flushBufferLocked()
        writeBufLen = 0
        if (fd >= 0) {
            val toClose = fd
            fd = -1
            close(toClose)
        }
    }

    private fun buildReadPlanLocked(rotated: String, active: String, maxBytes: Long): List<Pair<String, Long>> {
        val rLen = fileSizeBytes(rotated)
        val aLen = fileSizeBytes(active)
        val total = rLen + aLen
        if (total <= 0L) return emptyList()
        var skip = (total - maxBytes).coerceAtLeast(0L)
        val plan = ArrayList<Pair<String, Long>>(2)
        if (rLen > 0L) {
            if (skip < rLen) {
                plan += rotated to skip
                skip = 0L
            } else {
                skip -= rLen
            }
        }
        if (aLen > 0L && skip < aLen) {
            plan += active to skip
        }
        return plan
    }

    private fun readFileBlocking(path: String, initialOffset: Long, onChunk: (String) -> Unit) {
        var offset = initialOffset
        var skipPartialLine = initialOffset > 0L
        var pending = ByteArray(0)
        while (true) {
            val block = lock.withLock { readBlockLocked(path, offset, READ_CHUNK_BYTES) } ?: break
            offset += block.size.toLong()
            var start = 0
            if (skipPartialLine) {
                val nl = indexOfByte(block, 0, block.size, NEWLINE_BYTE)
                if (nl < 0) continue
                start = nl + 1
                skipPartialLine = false
                if (start >= block.size) continue
            }
            val (chunk, nextPending) = extractCompleteLines(block, start, block.size, pending)
            pending = nextPending
            if (chunk != null) onChunk(chunk)
        }
        if (pending.isNotEmpty()) {
            val tail = pending.decodeToString()
            if (tail.isNotEmpty()) onChunk(tail)
        }
    }

    private suspend fun readFileSuspending(path: String, initialOffset: Long, onChunk: suspend (String) -> Unit) {
        var offset = initialOffset
        var skipPartialLine = initialOffset > 0L
        var pending = ByteArray(0)
        while (true) {
            val block = runCatching {
                lock.withLock { readBlockLocked(path, offset, READ_CHUNK_BYTES) }
            }.getOrElse { t ->
                if (t is CancellationException) throw t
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
            val (chunk, nextPending) = extractCompleteLines(block, start, block.size, pending)
            pending = nextPending
            if (chunk != null) onChunk(chunk)
        }
        if (pending.isNotEmpty()) {
            val tail = pending.decodeToString()
            if (tail.isNotEmpty()) onChunk(tail)
        }
    }

    private fun readBlockLocked(path: String, offset: Long, maxLen: Int): ByteArray? {
        val len = fileSizeBytes(path)
        if (offset >= len) return null
        val toRead = minOf(maxLen.toLong(), len - offset).toInt()
        if (toRead <= 0) return null
        val readFd = open(path, O_RDONLY)
        if (readFd < 0) return null
        try {
            if (offset > 0L && lseek(readFd, offset, SEEK_SET) < 0L) return null
            val buf = ByteArray(toRead)
            val n = buf.usePinned { pinned ->
                var result: Long
                do {
                    result = read(readFd, pinned.addressOf(0), toRead.toULong())
                } while (result < 0L && errno == EINTR)
                result
            }
            return when {
                n <= 0L -> null
                n.toInt() == toRead -> buf
                else -> buf.copyOf(n.toInt())
            }
        } finally {
            close(readFd)
        }
    }

    private fun fileSizeBytes(path: String): Long = memScoped {
        val st = alloc<stat>()
        if (stat(path, st.ptr) == 0) st.st_size.coerceAtLeast(0L) else 0L
    }

    private fun writeAll(targetFd: Int, data: ByteArray, length: Int): Boolean {
        if (length <= 0) return true
        return data.usePinned { pinned ->
            var written = 0
            while (written < length) {
                val n = write(targetFd, pinned.addressOf(written), (length - written).toULong())
                if (n < 0L) {
                    if (errno == EINTR) continue
                    return@usePinned false
                }
                if (n == 0L) return@usePinned false
                written += n.toInt()
            }
            true
        }
    }

    private fun extractCompleteLines(
        block: ByteArray,
        start: Int,
        end: Int,
        pending: ByteArray,
    ): Pair<String?, ByteArray> {
        val lastNl = lastIndexOfByte(block, start, end, NEWLINE_BYTE)
        if (lastNl < 0) {
            val combined = appendBytes(pending, block, start, end - start)
            if (combined.size >= READ_CHUNK_BYTES) {
                return combined.decodeToString().takeIf { it.isNotEmpty() } to ByteArray(0)
            }
            return null to combined
        }
        val completeLen = (lastNl - start) + 1
        val chunkText = if (pending.isEmpty()) {
            block.decodeToString(start, start + completeLen)
        } else {
            appendBytes(pending, block, start, completeLen).decodeToString()
        }
        val remStart = lastNl + 1
        val nextPending = if (remStart < end) {
            block.copyOfRange(remStart, end)
        } else {
            ByteArray(0)
        }
        return chunkText.takeIf { it.isNotEmpty() } to nextPending
    }

    private fun appendBytes(prefix: ByteArray, src: ByteArray, srcOffset: Int, len: Int): ByteArray {
        val out = ByteArray(prefix.size + len)
        if (prefix.isNotEmpty()) prefix.copyInto(out)
        src.copyInto(out, destinationOffset = prefix.size, startIndex = srcOffset, endIndex = srcOffset + len)
        return out
    }

    private companion object {
        private const val MODE_0600_INT = 0x180
        private val MODE_0600_USHORT: UShort = 0x180u
        private const val WRITE_BUFFER_BYTES = 8 * 1024
        private const val READ_CHUNK_BYTES = 64 * 1024
        private const val NEWLINE_BYTE: Byte = '\n'.code.toByte()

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
