package dev.kira.app

import kotlin.coroutines.resume
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSDataReadingMappedIfSafe
import platform.Foundation.NSMakeRange
import platform.Foundation.NSURL
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.subdataWithRange
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeAudio
import platform.UniformTypeIdentifiers.UTTypeImage
import platform.UniformTypeIdentifiers.UTTypeJSON
import platform.UniformTypeIdentifiers.UTTypePDF
import platform.UniformTypeIdentifiers.UTTypeText
import platform.UniformTypeIdentifiers.UTTypeXML
import platform.darwin.NSObject

/**
 * The iOS attach sheet (AT-CHAT-02): the system document picker, opened as a copy so Kira reads its own sandboxed
 * copy and needs no security-scoped access. At most [PICK_READ_LIMIT] bytes are read, from a memory-mapped file.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosFilePicker(private val host: () -> UIViewController) {
    /** Held while the sheet is open: UIKit keeps only a weak reference to its delegate. */
    private var delegate: NSObject? = null

    suspend fun pick(): FilePickResult {
        val url = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<NSURL?> { continuation ->
                val picker = UIDocumentPickerViewController(
                    forOpeningContentTypes = listOf(UTTypeImage, UTTypePDF, UTTypeText, UTTypeJSON, UTTypeXML, UTTypeAudio),
                    asCopy = true,
                )
                val callback = object : NSObject(), UIDocumentPickerDelegateProtocol {
                    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                        delegate = null
                        if (continuation.isActive) continuation.resume(didPickDocumentsAtURLs.firstOrNull() as? NSURL)
                    }

                    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                        delegate = null
                        if (continuation.isActive) continuation.resume(null)
                    }
                }
                delegate = callback
                picker.delegate = callback
                picker.allowsMultipleSelection = false
                continuation.invokeOnCancellation { picker.dismissViewControllerAnimated(true, null) }
                host().presentViewController(picker, animated = true, completion = null)
            }
        } ?: return FilePickResult.Cancelled
        return withContext(Dispatchers.IO) { read(url) }
    }

    private fun read(url: NSURL): FilePickResult {
        val name = url.lastPathComponent.orEmpty()
        val data = NSData.dataWithContentsOfURL(url, NSDataReadingMappedIfSafe, null) ?: return FilePickResult.Unreadable
        val length = minOf(data.length.toLong(), PICK_READ_LIMIT.toLong()).toInt()
        val bytes = if (length == 0) {
            ByteArray(0)
        } else {
            val slice = data.subdataWithRange(NSMakeRange(0u, length.toULong()))
            slice.bytes!!.reinterpret<ByteVar>().readBytes(length)
        }
        val type = url.pathExtension?.let { UTType.typeWithFilenameExtension(it)?.preferredMIMEType }
            ?: mimeTypeForFileName(name)
        return FilePickResult.Picked(PickedFile(name, type, bytes))
    }
}
