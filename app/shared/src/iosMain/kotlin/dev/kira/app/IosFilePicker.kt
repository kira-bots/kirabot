package dev.kira.app

import kotlin.coroutines.resume
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.dataWithBytes
import platform.Foundation.fileHandleForReadingFromURL
import platform.Foundation.writeToURL
import platform.Foundation.NSURL
import platform.UIKit.UIAdaptivePresentationControllerDelegateProtocol
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIPresentationController
import platform.UIKit.UIViewController
import platform.UIKit.presentationController
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeAudio
import platform.UniformTypeIdentifiers.UTTypeData
import platform.UniformTypeIdentifiers.UTTypeImage
import platform.UniformTypeIdentifiers.UTTypeJSON
import platform.UniformTypeIdentifiers.UTTypePDF
import platform.UniformTypeIdentifiers.UTTypeText
import platform.UniformTypeIdentifiers.UTTypeXML
import platform.darwin.NSObject

/**
 * The iOS attach sheet (AT-CHAT-02): the system document picker, opened as a copy so Kira reads its own sandboxed
 * copy and needs no security-scoped access. At most [PICK_READ_LIMIT] bytes are read, through a bounded file handle.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosFilePicker(private val host: () -> UIViewController) {
    /** Held while the sheet is open: UIKit keeps only a weak reference to its delegate. */
    private var delegate: NSObject? = null

    /**
     * Resolves the topmost presented [UIViewController] so the document picker can present cleanly even when
     * invoked from inside a Compose/UIKit modal sheet (e.g. `BackupSheet` -> "Save backup to a file").
     * Presenting directly on the root host while a sheet is already presented is silently dropped by UIKit,
     * which left the suspending coroutine hanging forever.
     */
    private fun topMostPresenter(): UIViewController {
        var current = host()
        var depth = 0
        while (depth < 16) {
            val next = current.presentedViewController ?: break
            if (next.isBeingDismissed()) break
            current = next
            depth++
        }
        return current
    }

    suspend fun pick(): FilePickResult =
        pick(listOf(UTTypeImage, UTTypePDF, UTTypeText, UTTypeJSON, UTTypeXML, UTTypeAudio), PICK_READ_LIMIT)

    /** Any file, for restoring a backup made on this or another device. */
    suspend fun pickBackup(): FilePickResult = pick(listOf(UTTypeData), MAX_BACKUP_FILE_BYTES + 1)

    private suspend fun pick(types: List<UTType>, readLimit: Int): FilePickResult {
        val url = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<NSURL?> { continuation ->
                val presenter = topMostPresenter()
                if (presenter.presentedViewController != null) {
                    if (continuation.isActive) continuation.resume(null)
                    return@suspendCancellableCoroutine
                }
                val picker = UIDocumentPickerViewController(forOpeningContentTypes = types, asCopy = true)
                val callback = object : NSObject(), UIDocumentPickerDelegateProtocol, UIAdaptivePresentationControllerDelegateProtocol {
                    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                        delegate = null
                        if (continuation.isActive) continuation.resume(didPickDocumentsAtURLs.firstOrNull() as? NSURL)
                    }

                    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                        delegate = null
                        if (continuation.isActive) continuation.resume(null)
                    }

                    override fun presentationControllerDidDismiss(presentationController: UIPresentationController) {
                        delegate = null
                        if (continuation.isActive) continuation.resume(null)
                    }
                }
                delegate = callback
                picker.delegate = callback
                picker.presentationController?.delegate = callback
                picker.allowsMultipleSelection = false
                continuation.invokeOnCancellation {
                    delegate = null
                    picker.dismissViewControllerAnimated(true, null)
                }
                presenter.presentViewController(picker, animated = true, completion = null)
            }
        } ?: return FilePickResult.Cancelled
        return withContext(Dispatchers.IO) { read(url, readLimit) }
    }

    /**
     * Saves a chat export or backup with the document picker's export mode: the bytes go to a temporary file, the
     * user picks where its copy goes, and the temporary file is removed either way.
     */
    suspend fun save(suggestedName: String, bytes: ByteArray): FileSaveResult {
        val safeName = suggestedName.substringAfterLast('/').ifBlank { "kira-export.bin" }
        val url = NSURL.fileURLWithPath(NSTemporaryDirectory().trimEnd('/') + "/" + safeName)
        if (!withContext(Dispatchers.IO) { writeTemporary(url, bytes) }) return FileSaveResult.FAILED
        try {
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<FileSaveResult> { continuation ->
                    val presenter = topMostPresenter()
                    if (presenter.presentedViewController != null) {
                        if (continuation.isActive) continuation.resume(FileSaveResult.FAILED)
                        return@suspendCancellableCoroutine
                    }
                    val picker = UIDocumentPickerViewController(forExportingURLs = listOf(url), asCopy = true)
                    val callback = object : NSObject(), UIDocumentPickerDelegateProtocol, UIAdaptivePresentationControllerDelegateProtocol {
                        override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                            delegate = null
                            if (continuation.isActive) continuation.resume(FileSaveResult.SAVED)
                        }

                        override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                            delegate = null
                            if (continuation.isActive) continuation.resume(FileSaveResult.CANCELLED)
                        }

                        override fun presentationControllerDidDismiss(presentationController: UIPresentationController) {
                            delegate = null
                            if (continuation.isActive) continuation.resume(FileSaveResult.CANCELLED)
                        }
                    }
                    delegate = callback
                    picker.delegate = callback
                    picker.presentationController?.delegate = callback
                    continuation.invokeOnCancellation {
                        delegate = null
                        picker.dismissViewControllerAnimated(true, null)
                    }
                    presenter.presentViewController(picker, animated = true, completion = null)
                }
            }
        } finally {
            NSFileManager.defaultManager.removeItemAtURL(url, null)
        }
    }

    private fun writeTemporary(url: NSURL, bytes: ByteArray): Boolean {
        val data = if (bytes.isEmpty()) NSData() else bytes.usePinned { NSData.dataWithBytes(it.addressOf(0), bytes.size.toULong()) }
        return data.writeToURL(url, atomically = true)
    }

    /**
     * Reads at most [readLimit] bytes through a file handle (Issue #117). Asking Foundation for the whole file first,
     * even memory-mapped, could read or map a file far larger than Kira accepts before the limit was applied. Callers
     * pass their limit plus one byte, so a file over it is still recognised as too large.
     */
    private fun read(url: NSURL, readLimit: Int): FilePickResult {
        val name = url.lastPathComponent.orEmpty()
        val handle = NSFileHandle.fileHandleForReadingFromURL(url, null) ?: return FilePickResult.Unreadable
        val data = try {
            handle.readDataUpToLength(readLimit.toULong(), null)
        } finally {
            handle.closeAndReturnError(null)
        } ?: return FilePickResult.Unreadable
        val length = minOf(data.length.toLong(), readLimit.toLong()).toInt()
        val bytes = if (length == 0) ByteArray(0) else data.bytes!!.reinterpret<ByteVar>().readBytes(length)
        val type = url.pathExtension?.let { UTType.typeWithFilenameExtension(it)?.preferredMIMEType }
            ?: mimeTypeForFileName(name)
        return FilePickResult.Picked(PickedFile(name, type, bytes))
    }
}
