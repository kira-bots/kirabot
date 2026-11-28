package dev.kira.core.database

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager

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
}
