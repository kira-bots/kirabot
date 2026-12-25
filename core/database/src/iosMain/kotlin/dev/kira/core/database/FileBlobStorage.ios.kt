package dev.kira.core.database

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile

/** Atomic disk-backed encrypted blob storage for iOS using `NSData.writeToFile(atomically = true)` (Issue #7). */
@OptIn(ExperimentalForeignApi::class)
class FileBlobStorage(
    private val rootPath: String = defaultRootPath(),
) : BlobStorage {
    private val fm = NSFileManager.defaultManager

    override fun writeAtomic(relativePath: String, bytes: ByteArray) {
        val full = resolveSafe(relativePath)
        val dir = full.substringBeforeLast('/')
        fm.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
        val data = if (bytes.isEmpty()) {
            NSData()
        } else {
            bytes.usePinned { pinned ->
                NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
            }
        }
        check(data.writeToFile(full, atomically = true)) { "Could not write blob" }
    }

    override fun read(relativePath: String): ByteArray? {
        val full = resolveSafe(relativePath)
        val data = NSData.dataWithContentsOfFile(full) ?: return null
        val len = data.length.toInt()
        if (len == 0) return ByteArray(0)
        return data.bytes?.readBytes(len)
    }

    override fun exists(relativePath: String): Boolean = fm.fileExistsAtPath(resolveSafe(relativePath))

    override fun delete(relativePath: String): Boolean {
        val full = resolveSafe(relativePath)
        if (!fm.fileExistsAtPath(full)) return false
        return fm.removeItemAtPath(full, error = null)
    }

    private fun resolveSafe(relativePath: String): String {
        val segments = relativePath.split('/').filter { it.isNotEmpty() }
        require(segments.isNotEmpty()) { "blob path must not be empty" }
        require(segments.none { it == "." || it == ".." || it.contains('\u0000') }) {
            "blob path escapes root directory"
        }
        val cleanRoot = rootPath.trimEnd('/')
        return "$cleanRoot/${segments.joinToString("/")}"
    }

    companion object {
        fun defaultRootPath(): String {
            val base = (NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true)
                .firstOrNull() as? String) ?: "/tmp"
            return "$base/Kira/blobs"
        }
    }
}
