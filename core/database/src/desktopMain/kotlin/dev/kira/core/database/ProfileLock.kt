package dev.kira.core.database

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException

/**
 * One desktop process per data directory (#126). A second process that opened the same store would run startup
 * recovery and mark the first one's streaming replies, running runs and dispatching effects as interrupted. The lock
 * is an OS file lock, so it is released when the holding process exits, however it exits.
 */
class ProfileLock private constructor(private val channel: FileChannel, private val lock: FileLock) : AutoCloseable {
    override fun close() {
        runCatching { lock.release() }
        runCatching { channel.close() }
    }

    companion object {
        const val FILE_NAME: String = "kira.lock"

        /** Takes the lock for [directory], or returns null when another process (or this one) already holds it. */
        fun tryAcquire(directory: File): ProfileLock? {
            directory.mkdirs()
            val channel = RandomAccessFile(File(directory, FILE_NAME), "rw").channel
            val lock = try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            }
            if (lock == null) {
                channel.close()
                return null
            }
            return ProfileLock(channel, lock)
        }
    }
}
