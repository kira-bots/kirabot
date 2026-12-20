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
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVAuthorizationStatusDenied
import platform.AVFoundation.AVAuthorizationStatusNotDetermined
import platform.AVFoundation.AVAuthorizationStatusRestricted
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.requestAccessForMediaType
import platform.Foundation.NSData
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.dataWithBytes
import platform.Foundation.fileHandleForReadingFromURL
import platform.Foundation.writeToURL
import platform.Foundation.NSURL
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerConfigurationAssetRepresentationModeCurrent
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIAdaptivePresentationControllerDelegateProtocol
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIImage
import platform.UIKit.UIImagePickerController
import platform.UIKit.UIImagePickerControllerDelegateProtocol
import platform.UIKit.UIImagePickerControllerOriginalImage
import platform.UIKit.UIImagePickerControllerSourceType
import platform.UIKit.UINavigationControllerDelegateProtocol
import platform.UIKit.UIPresentationController
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController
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
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/** Opens this app's page in the iOS Settings app (used when camera permission was previously denied). */
internal fun openIosAppSettings() {
    val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return
    UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any?>(), null)
}

/**
 * The iOS attach sheet (AT-CHAT-02): native camera (`UIImagePickerController`), privacy-preserving
 * photo picker (`PHPickerViewController`), and system document picker (`UIDocumentPickerViewController`).
 * At most [PICK_READ_LIMIT] bytes are read per file through a bounded file handle.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosFilePicker(private val host: () -> UIViewController) {
    /** Held while the sheet is open: UIKit keeps only a weak reference to its delegate. */
    private var delegate: NSObject? = null

    /**
     * Resolves the topmost presented [UIViewController] so the picker can present cleanly even when
     * invoked from inside a Compose/UIKit modal sheet (e.g. `BackupSheet` -> "Save backup to a file").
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

    /** Captures a photo with the native iOS camera, verifying availability and video permission first. */
    suspend fun pickCamera(): FilePickResult {
        val available = withContext(Dispatchers.Main) {
            UIImagePickerController.isSourceTypeAvailable(
                UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera,
            )
        }
        if (!available) return FilePickResult.Unavailable

        val granted = when (AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)) {
            AVAuthorizationStatusAuthorized -> true
            AVAuthorizationStatusDenied, AVAuthorizationStatusRestricted -> false
            AVAuthorizationStatusNotDetermined -> suspendCancellableCoroutine { cont ->
                AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { ok ->
                    if (cont.isActive) cont.resume(ok)
                }
            }
            else -> false
        }
        if (!granted) return FilePickResult.PermissionDenied

        val capturedImage = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<UIImage?> { continuation ->
                val presenter = topMostPresenter()
                if (presenter.presentedViewController != null) {
                    if (continuation.isActive) continuation.resume(null)
                    return@suspendCancellableCoroutine
                }
                val picker = UIImagePickerController().apply {
                    sourceType = UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera
                }
                val callback = object : NSObject(),
                    UIImagePickerControllerDelegateProtocol,
                    UINavigationControllerDelegateProtocol,
                    UIAdaptivePresentationControllerDelegateProtocol {
                    override fun imagePickerController(
                        picker: UIImagePickerController,
                        didFinishPickingMediaWithInfo: Map<Any?, *>,
                    ) {
                        val image = didFinishPickingMediaWithInfo[UIImagePickerControllerOriginalImage] as? UIImage
                        delegate = null
                        picker.dismissViewControllerAnimated(true) {
                            if (continuation.isActive) continuation.resume(image)
                        }
                    }

                    override fun imagePickerControllerDidCancel(picker: UIImagePickerController) {
                        delegate = null
                        picker.dismissViewControllerAnimated(true) {
                            if (continuation.isActive) continuation.resume(null)
                        }
                    }

                    override fun presentationControllerDidDismiss(presentationController: UIPresentationController) {
                        delegate = null
                        if (continuation.isActive) continuation.resume(null)
                    }
                }
                delegate = callback
                picker.delegate = callback
                picker.presentationController?.delegate = callback
                continuation.invokeOnCancellation {
                    dispatch_async(dispatch_get_main_queue()) {
                        delegate = null
                        picker.dismissViewControllerAnimated(true, null)
                    }
                }
                presenter.presentViewController(picker, animated = true, completion = null)
            }
        } ?: return FilePickResult.Cancelled

        return withContext(Dispatchers.IO) {
            val normalized = normalizeUiImageToJpeg(capturedImage) ?: return@withContext FilePickResult.Unreadable
            FilePickResult.Picked(PickedFile("photo.jpg", normalized.second, normalized.first, preNormalized = true))
        }
    }

    /** Picks up to [maxSelection] images via `PHPickerViewController` without requiring full Photos library access. */
    suspend fun pickPhotos(maxSelection: Int = 5): FilePickResult {
        val results = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<List<PHPickerResult>> { continuation ->
                val presenter = topMostPresenter()
                if (presenter.presentedViewController != null) {
                    if (continuation.isActive) continuation.resume(emptyList())
                    return@suspendCancellableCoroutine
                }
                val config = PHPickerConfiguration().apply {
                    filter = PHPickerFilter.imagesFilter
                    selectionLimit = maxSelection.coerceIn(1, MAX_PENDING_ATTACHMENTS).toLong()
                    preferredAssetRepresentationMode = PHPickerConfigurationAssetRepresentationModeCurrent
                }
                val picker = PHPickerViewController(configuration = config)
                val callback = object : NSObject(),
                    PHPickerViewControllerDelegateProtocol,
                    UIAdaptivePresentationControllerDelegateProtocol {
                    override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
                        val picked = didFinishPicking.filterIsInstance<PHPickerResult>()
                        delegate = null
                        picker.dismissViewControllerAnimated(true) {
                            if (continuation.isActive) continuation.resume(picked)
                        }
                    }

                    override fun presentationControllerDidDismiss(presentationController: UIPresentationController) {
                        delegate = null
                        if (continuation.isActive) continuation.resume(emptyList())
                    }
                }
                delegate = callback
                picker.delegate = callback
                picker.presentationController?.delegate = callback
                continuation.invokeOnCancellation {
                    dispatch_async(dispatch_get_main_queue()) {
                        delegate = null
                        picker.dismissViewControllerAnimated(true, null)
                    }
                }
                presenter.presentViewController(picker, animated = true, completion = null)
            }
        }
        if (results.isEmpty()) return FilePickResult.Cancelled
        val files = withContext(Dispatchers.IO) {
            results.mapIndexedNotNull { idx, item -> loadPhotoResult(item, idx) }
        }
        return when {
            files.isEmpty() -> FilePickResult.Unreadable
            files.size == 1 -> FilePickResult.Picked(files.single())
            else -> FilePickResult.PickedMany(files)
        }
    }

    private suspend fun loadPhotoResult(result: PHPickerResult, index: Int): PickedFile? =
        suspendCancellableCoroutine { cont ->
            val provider = result.itemProvider
            val typeId = UTTypeImage.identifier
            if (!provider.hasItemConformingToTypeIdentifier(typeId)) {
                if (cont.isActive) cont.resume(null)
                return@suspendCancellableCoroutine
            }
            provider.loadFileRepresentationForTypeIdentifier(typeId) { url, _ ->
                // Apple removes the temporary file as soon as this callback returns, so read synchronously here.
                val picked = if (url != null) {
                    (read(url, PICK_READ_LIMIT) as? FilePickResult.Picked)?.file?.let { f ->
                        if (f.name.isBlank()) PickedFile("photo-${index + 1}.jpg", f.mimeType, f.bytes) else f
                    }
                } else {
                    null
                }
                if (cont.isActive) cont.resume(picked)
            }
        }

    suspend fun pick(): FilePickResult =
        pick(listOf(UTTypeImage, UTTypePDF, UTTypeText, UTTypeJSON, UTTypeXML, UTTypeAudio), PICK_READ_LIMIT, allowMultiple = true)

    /** Any file, for restoring a backup made on this or another device. */
    suspend fun pickBackup(): FilePickResult = pick(listOf(UTTypeData), MAX_BACKUP_FILE_BYTES + 1, allowMultiple = false)

    private suspend fun pick(types: List<UTType>, readLimit: Int, allowMultiple: Boolean): FilePickResult {
        val urls = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<List<NSURL>> { continuation ->
                val presenter = topMostPresenter()
                if (presenter.presentedViewController != null) {
                    if (continuation.isActive) continuation.resume(emptyList())
                    return@suspendCancellableCoroutine
                }
                val picker = UIDocumentPickerViewController(forOpeningContentTypes = types, asCopy = true)
                val callback = object : NSObject(), UIDocumentPickerDelegateProtocol, UIAdaptivePresentationControllerDelegateProtocol {
                    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                        delegate = null
                        val picked = didPickDocumentsAtURLs.filterIsInstance<NSURL>()
                        if (continuation.isActive) continuation.resume(picked)
                    }

                    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                        delegate = null
                        if (continuation.isActive) continuation.resume(emptyList())
                    }

                    override fun presentationControllerDidDismiss(presentationController: UIPresentationController) {
                        delegate = null
                        if (continuation.isActive) continuation.resume(emptyList())
                    }
                }
                delegate = callback
                picker.delegate = callback
                picker.presentationController?.delegate = callback
                picker.allowsMultipleSelection = allowMultiple
                continuation.invokeOnCancellation {
                    dispatch_async(dispatch_get_main_queue()) {
                        delegate = null
                        picker.dismissViewControllerAnimated(true, null)
                    }
                }
                presenter.presentViewController(picker, animated = true, completion = null)
            }
        }
        if (urls.isEmpty()) return FilePickResult.Cancelled
        return withContext(Dispatchers.IO) {
            if (urls.size == 1) {
                read(urls.single(), readLimit)
            } else {
                val files = urls.take(MAX_PENDING_ATTACHMENTS).mapNotNull { (read(it, readLimit) as? FilePickResult.Picked)?.file }
                if (files.isEmpty()) FilePickResult.Unreadable else FilePickResult.PickedMany(files)
            }
        }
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
                        dispatch_async(dispatch_get_main_queue()) {
                            delegate = null
                            picker.dismissViewControllerAnimated(true, null)
                        }
                    }
                    presenter.presentViewController(picker, animated = true, completion = null)
                }
            }
        } finally {
            NSFileManager.defaultManager.removeItemAtURL(url, null)
        }
    }

    /** Presents the native iOS Share Sheet (`UIActivityViewController`) for 1-tap diagnostics/log sharing. */
    suspend fun share(suggestedName: String, bytes: ByteArray): FileSaveResult {
        val safeName = suggestedName.substringAfterLast('/').ifBlank { "kira-debug-logs.jsonl" }
        val url = NSURL.fileURLWithPath(NSTemporaryDirectory().trimEnd('/') + "/" + safeName)
        if (!withContext(Dispatchers.IO) { writeTemporary(url, bytes) }) return FileSaveResult.FAILED
        try {
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { continuation ->
                    val presenter = topMostPresenter()
                    if (presenter.presentedViewController != null) {
                        if (continuation.isActive) continuation.resume(FileSaveResult.FAILED)
                        return@suspendCancellableCoroutine
                    }
                    val sheet = UIActivityViewController(activityItems = listOf(url), applicationActivities = null)
                    sheet.popoverPresentationController?.apply {
                        sourceView = presenter.view
                        sourceRect = presenter.view.bounds
                    }
                    sheet.completionWithItemsHandler = { _, completed, _, _ ->
                        if (continuation.isActive) {
                            continuation.resume(if (completed) FileSaveResult.SAVED else FileSaveResult.CANCELLED)
                        }
                    }
                    continuation.invokeOnCancellation {
                        dispatch_async(dispatch_get_main_queue()) {
                            sheet.dismissViewControllerAnimated(true, null)
                        }
                    }
                    presenter.presentViewController(sheet, animated = true, completion = null)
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
