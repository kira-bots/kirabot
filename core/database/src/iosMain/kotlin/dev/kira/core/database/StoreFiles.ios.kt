package dev.kira.core.database

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile

@OptIn(ExperimentalForeignApi::class)
internal actual object StoreFiles {
    private val fm: NSFileManager get() = NSFileManager.defaultManager

    actual fun exists(path: String): Boolean = fm.fileExistsAtPath(path)

    actual fun copy(from: String, to: String) {
        if (fm.fileExistsAtPath(to)) fm.removeItemAtPath(to, null)
        check(fm.copyItemAtPath(from, to, null)) { "could not copy store file" }
    }

    actual fun delete(path: String) {
        if (fm.fileExistsAtPath(path)) fm.removeItemAtPath(path, null)
    }

    actual fun list(directory: String): List<String> =
        fm.contentsOfDirectoryAtPath(directory, null)?.map { it as String }.orEmpty()

    actual fun writeText(path: String, text: String) {
        val bytes = text.encodeToByteArray()
        val data = if (bytes.isEmpty()) {
            NSData()
        } else {
            bytes.usePinned { pinned -> NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong()) }
        }
        check(data.writeToFile(path, atomically = true)) { "could not write store file" }
    }

    actual fun readText(path: String): String? {
        val data = NSData.dataWithContentsOfFile(path) ?: return null
        val len = data.length.toInt()
        if (len == 0) return ""
        return data.bytes?.readBytes(len)?.decodeToString()
    }
}
