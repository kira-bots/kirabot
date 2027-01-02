package dev.kira.ui.chat

import dev.kira.browser.ui.decodeJpegToImageBitmap

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraProgress
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.UiCacheLock
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.kit.files.FileSaveOutcome
import dev.kira.ui.kit.files.FileSaver
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.chat_attach_destination
import dev.kira.ui.designsystem.resources.chat_attachment_adding
import dev.kira.ui.designsystem.resources.chat_attachment_remove
import dev.kira.ui.designsystem.resources.chat_image_generated_by_fmt
import dev.kira.ui.designsystem.resources.chat_image_save
import dev.kira.ui.designsystem.resources.chat_image_saved
import dev.kira.ui.designsystem.resources.chat_image_viewer_title
import dev.kira.ui.designsystem.resources.close
import dev.kira.ui.designsystem.resources.space_create
import dev.kira.ui.designsystem.resources.space_isolated
import dev.kira.ui.designsystem.resources.space_isolated_hint
import dev.kira.ui.designsystem.resources.space_name
import dev.kira.ui.designsystem.resources.space_name_taken
import dev.kira.ui.designsystem.resources.space_new
import dev.kira.ui.designsystem.resources.space_new_body
import dev.kira.ui.kit.theme.Kira
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/** A file the user picked for the next message (either actively loading/normalizing or stored encrypted). */
@Immutable
data class PendingAttachmentUi(
    val id: String,
    val name: String,
    val mimeType: String,
    val previewBytes: ByteArray? = null,
    val sizeBytes: Long = 0L,
    val isLoading: Boolean = false,
) {
    val isImage: Boolean get() = mimeType.startsWith("image/", ignoreCase = true)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PendingAttachmentUi) return false
        return id == other.id &&
            name == other.name &&
            mimeType == other.mimeType &&
            sizeBytes == other.sizeBytes &&
            isLoading == other.isLoading &&
            (previewBytes?.size == other.previewBytes?.size)
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + isLoading.hashCode()
        result = 31 * result + (previewBytes?.size ?: 0)
        return result
    }
}

/** A persisted or optimistic media/file attachment displayed inside a chat message bubble. */
@Immutable
data class MessageAttachmentUi(
    val sha256: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long = 0L,
    val inlinePreviewBytes: ByteArray? = null,
    val generatedByModel: String? = null,
) {
    val isImage: Boolean
        get() = mimeType.startsWith("image/", ignoreCase = true) ||
            name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MessageAttachmentUi) return false
        return sha256 == other.sha256 &&
            name == other.name &&
            mimeType == other.mimeType &&
            sizeBytes == other.sizeBytes &&
            generatedByModel == other.generatedByModel &&
            (inlinePreviewBytes?.size == other.inlinePreviewBytes?.size)
    }

    override fun hashCode(): Int {
        var result = sha256.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + (generatedByModel?.hashCode() ?: 0)
        result = 31 * result + (inlinePreviewBytes?.size ?: 0)
        return result
    }
}

private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif")

/** Thread-safe bounded in-memory LRU cache of decoded attachment ImageBitmaps with a 32 MB byte budget. */
internal object AttachmentBitmapCache {
    private const val MAX_ENTRIES = 48
    private const val MAX_BYTES = 32L * 1024L * 1024L
    private val lock = UiCacheLock()
    private val map = LinkedHashMap<String, ImageBitmap>()
    private var totalBytes = 0L

    private fun estimatedBytes(bitmap: ImageBitmap): Long =
        bitmap.width.toLong().coerceAtLeast(1L) * bitmap.height.toLong().coerceAtLeast(1L) * 4L

    fun get(key: String): ImageBitmap? = lock.withLock {
        val existing = map.remove(key) ?: return@withLock null
        map[key] = existing
        existing
    }

    fun put(key: String, bitmap: ImageBitmap) = lock.withLock {
        map.remove(key)?.let { prev -> totalBytes = (totalBytes - estimatedBytes(prev)).coerceAtLeast(0L) }
        val size = estimatedBytes(bitmap)
        while ((map.size >= MAX_ENTRIES || totalBytes + size > MAX_BYTES) && map.isNotEmpty()) {
            val oldestKey = map.keys.first()
            val removed = map.remove(oldestKey) ?: break
            totalBytes = (totalBytes - estimatedBytes(removed)).coerceAtLeast(0L)
        }
        map[key] = bitmap
        totalBytes += size
    }

    fun clear() = lock.withLock {
        map.clear()
        totalBytes = 0L
    }
}

private fun fileBadgeLabel(name: String, mimeType: String): String {
    val ext = name.substringAfterLast('.', "").uppercase().take(4)
    if (ext.isNotBlank() && ext.length <= 4 && ext.all { it.isLetterOrDigit() }) return ext
    val sub = mimeType.substringAfter('/', "").substringBefore('+').uppercase().take(4)
    return sub.ifBlank { "FILE" }
}

private fun formatFileSizeCompact(bytes: Long): String = when {
    bytes <= 0L -> ""
    bytes < 1024L -> "${bytes} B"
    bytes < 1024L * 1024L -> "${(bytes + 512L) / 1024L} KB"
    else -> {
        val tenths = (bytes * 10L) / (1024L * 1024L)
        "${tenths / 10}.${tenths % 10} MB"
    }
}

/**
 * The files waiting to be sent:
 * - Images render as crisp 68x68dp rounded visual thumbnails with overlaid top-end `×` (zero UUID filenames).
 * - Loading items render an immediate 68x68dp progress card so uploads never feel laggy.
 * - Documents render as compact file-type chips (`PDF`/`JSON`/etc. + filename + size).
 */
@Composable
internal fun PendingAttachmentsRow(
    attachments: List<PendingAttachmentUi>,
    busy: Boolean,
    destination: String,
    onRemove: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (attachments.isEmpty() && !busy) return
    val colors = Kira.colors
    Column(modifier = modifier.fillMaxWidth().testTag("chat.attachments"), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            attachments.forEachIndexed { index, file ->
                if (file.isLoading) {
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.surfaceVariant)
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(14.dp))
                            .testTag("chat.attachment.$index"),
                        contentAlignment = Alignment.Center,
                    ) {
                        KiraProgress(modifier = Modifier.size(20.dp))
                    }
                } else if (file.isImage) {
                    var bitmap by remember(file.id, file.previewBytes?.size) {
                        mutableStateOf(AttachmentBitmapCache.get(file.id))
                    }
                    LaunchedEffect(file.id, file.previewBytes?.size) {
                        if (bitmap == null) {
                            val bytes = file.previewBytes
                            if (bytes != null && bytes.isNotEmpty()) {
                                val decoded = withContext(Dispatchers.Default) { decodeJpegToImageBitmap(bytes) }
                                if (decoded != null) {
                                    AttachmentBitmapCache.put(file.id, decoded)
                                    bitmap = decoded
                                }
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.surfaceVariant)
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(14.dp))
                            .testTag("chat.attachment.$index"),
                    ) {
                        val decodedBitmap = bitmap
                        if (decodedBitmap != null) {
                            Image(
                                bitmap = decodedBitmap,
                                contentDescription = file.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                KiraVectorIcon(kind = KiraIconKind.ATTACH, tint = colors.onSurfaceVariant, size = 20.dp)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(4.dp)
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.68f))
                                .kiraClickable(
                                    shape = CircleShape,
                                    role = Role.Button,
                                    contentDescriptionText = stringResource(Res.string.chat_attachment_remove, file.name),
                                    onClick = { onRemove(file.id) },
                                )
                                .testTag("chat.attachment.$index.remove"),
                            contentAlignment = Alignment.Center,
                        ) {
                            KiraVectorIcon(kind = KiraIconKind.CLOSE, tint = Color.White, size = 12.dp)
                        }
                    }
                } else {
                    val badge = fileBadgeLabel(file.name, file.mimeType)
                    val sizeLabel = formatFileSizeCompact(file.sizeBytes)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.surfaceVariant)
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(14.dp))
                            .padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                            .testTag("chat.attachment.$index"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(colors.primary.copy(alpha = 0.14f))
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = badge,
                                style = Kira.typography.caption.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                ),
                                color = colors.primary,
                            )
                        }
                        Column(modifier = Modifier.widthIn(max = 152.dp)) {
                            Text(
                                text = file.name,
                                style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (sizeLabel.isNotEmpty()) {
                                Text(
                                    text = sizeLabel,
                                    style = Kira.typography.caption.copy(fontSize = 10.sp),
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                        KiraCircleIconButton(
                            icon = KiraIconKind.CLOSE,
                            contentDescriptionText = stringResource(Res.string.chat_attachment_remove, file.name),
                            onClick = { onRemove(file.id) },
                            sizeDp = 24,
                            compact = true,
                            modifier = Modifier.testTag("chat.attachment.$index.remove"),
                        )
                    }
                }
            }
            if (busy && attachments.none { it.isLoading }) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.surfaceVariant)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("chat.attachment.adding")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    KiraProgress(modifier = Modifier.size(14.dp))
                    Text(
                        text = stringResource(Res.string.chat_attachment_adding),
                        style = Kira.typography.caption,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
        if (attachments.any { !it.isLoading } && destination.isNotBlank()) {
            Text(
                text = stringResource(Res.string.chat_attach_destination, destination),
                style = Kira.typography.caption,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp).testTag("chat.attachment.destination"),
            )
        }
    }
}

/**
 * Renders persisted or generated image & document attachments inside a chat message bubble:
 * - Images render as crisp rounded photo cards / 2-up grids with tap-to-fullscreen lightbox (no UUID text).
 * - Documents render as compact file-type chips (`PDF`/`JSON`/etc. + filename + size).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MessageAttachmentsGallery(
    attachments: List<MessageAttachmentUi>,
    isUser: Boolean,
    loadBytes: (suspend (sha256: String) -> ByteArray?)?,
    onOpenImage: (MessageAttachmentUi, ByteArray) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (attachments.isEmpty()) return
    val colors = Kira.colors
    val images = attachments.filter { it.isImage }
    val docs = attachments.filter { !it.isImage }
    Column(
        modifier = modifier,
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (images.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp, if (isUser) Alignment.End else Alignment.Start),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val multi = images.size > 1
                val latestLoadBytes by rememberUpdatedState(loadBytes)
                val hasLoader = loadBytes != null
                images.forEach { img ->
                    var rawBytes by remember(img.sha256) { mutableStateOf(img.inlinePreviewBytes) }
                    var bitmap by remember(img.sha256) { mutableStateOf(AttachmentBitmapCache.get(img.sha256)) }
                    var decodeFailed by remember(img.sha256) { mutableStateOf(false) }
                    LaunchedEffect(img.sha256, img.inlinePreviewBytes, hasLoader) {
                        val cached = AttachmentBitmapCache.get(img.sha256)
                        if (cached != null) {
                            bitmap = cached
                            decodeFailed = false
                        }
                        if (rawBytes == null && img.inlinePreviewBytes != null) {
                            rawBytes = img.inlinePreviewBytes
                        }
                        val loader = latestLoadBytes
                        if (rawBytes == null && loader != null && img.sha256.isNotBlank()) {
                            rawBytes = loader(img.sha256)
                        }
                        if (bitmap == null) {
                            val bytes = rawBytes
                            if (bytes != null && bytes.isNotEmpty()) {
                                val decoded = withContext(Dispatchers.Default) { decodeJpegToImageBitmap(bytes) }
                                if (decoded != null) {
                                    AttachmentBitmapCache.put(img.sha256, decoded)
                                    bitmap = decoded
                                    decodeFailed = false
                                } else {
                                    decodeFailed = true
                                }
                            } else if (loader != null || img.inlinePreviewBytes != null) {
                                decodeFailed = true
                            }
                        }
                    }
                    val shape = RoundedCornerShape(16.dp)
                    val cardMod = if (multi) {
                        Modifier.size(136.dp)
                    } else {
                        Modifier.widthIn(min = 160.dp, max = 260.dp).heightIn(min = 120.dp, max = 260.dp)
                    }
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
                    ) {
                        Box(
                            modifier = cardMod
                                .clip(shape)
                                .background(colors.surfaceVariant)
                                .border(1.dp, colors.borderSubtle, shape)
                                .then(
                                    if (rawBytes != null) {
                                        Modifier.kiraClickable(
                                            shape = shape,
                                            role = Role.Button,
                                            contentDescriptionText = stringResource(Res.string.chat_image_viewer_title),
                                            onClick = { rawBytes?.let { onOpenImage(img, it) } },
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .testTag("chat.msg.image.${img.sha256.take(8)}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            val bm = bitmap
                            if (bm != null) {
                                val ratio = (bm.width.toFloat() / bm.height.coerceAtLeast(1).toFloat()).coerceIn(0.65f, 1.85f)
                                Image(
                                    bitmap = bm,
                                    contentDescription = img.name,
                                    contentScale = if (multi) ContentScale.Crop else ContentScale.Fit,
                                    modifier = if (multi) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(ratio),
                                )
                            } else if (decodeFailed) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = fileBadgeLabel(img.name, img.mimeType),
                                        style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                                        color = colors.primary,
                                    )
                                    Text(
                                        text = img.name,
                                        style = Kira.typography.caption,
                                        color = colors.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            } else {
                                KiraProgress(modifier = Modifier.size(20.dp))
                            }
                        }
                        if (!isUser && !img.generatedByModel.isNullOrBlank()) {
                            Text(
                                text = stringResource(Res.string.chat_image_generated_by_fmt, img.generatedByModel),
                                style = Kira.typography.caption.copy(fontSize = 11.sp),
                                color = colors.onSurfaceVariant.copy(alpha = 0.78f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(horizontal = 4.dp)
                                    .testTag("chat.msg.image.model.${img.sha256.take(8)}"),
                            )
                        }
                    }
                }
            }
        }
        if (docs.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp, if (isUser) Alignment.End else Alignment.Start),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                docs.forEach { doc ->
                    val badge = fileBadgeLabel(doc.name, doc.mimeType)
                    val sizeLabel = formatFileSizeCompact(doc.sizeBytes)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.surfaceVariant)
                            .border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.primary.copy(alpha = 0.14f))
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = badge,
                                style = Kira.typography.caption.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                ),
                                color = colors.primary,
                            )
                        }
                        Column(modifier = Modifier.widthIn(max = 180.dp)) {
                            Text(
                                text = doc.name,
                                style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (sizeLabel.isNotEmpty()) {
                                Text(
                                    text = sizeLabel,
                                    style = Kira.typography.caption.copy(fontSize = 10.sp),
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Lightbox preview sheet for full-resolution viewing & saving of uploaded or AI-generated images. */
@Composable
internal fun FullscreenImageViewerSheet(
    attachment: MessageAttachmentUi,
    bytes: ByteArray,
    fileSaver: FileSaver?,
    onDismiss: () -> Unit,
) {
    val colors = Kira.colors
    val scope = rememberCoroutineScope()
    var savedStatus by remember { mutableStateOf(false) }
    var bitmap by remember(attachment.sha256, bytes.size) {
        mutableStateOf(AttachmentBitmapCache.get(attachment.sha256))
    }
    LaunchedEffect(attachment.sha256, bytes.size) {
        if (bitmap == null && bytes.isNotEmpty()) {
            val decoded = withContext(Dispatchers.Default) { decodeJpegToImageBitmap(bytes) }
            if (decoded != null) {
                AttachmentBitmapCache.put(attachment.sha256, decoded)
                bitmap = decoded
            }
        }
    }
    KiraSheet(onDismiss = onDismiss, preferHalfHeight = false, modifier = Modifier.testTag("chat.image.viewer")) { close ->
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(Res.string.chat_image_viewer_title),
                        style = Kira.typography.title,
                        color = colors.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (!attachment.generatedByModel.isNullOrBlank()) {
                        Text(
                            text = stringResource(Res.string.chat_image_generated_by_fmt, attachment.generatedByModel),
                            style = Kira.typography.caption,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.testTag("chat.image.viewer.model"),
                        )
                    }
                }
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = close,
                    sizeDp = 32,
                    modifier = Modifier.testTag("chat.image.viewer.close"),
                )
            }
            val currentBitmap = bitmap
            if (currentBitmap != null) {
                val ratio = (currentBitmap.width.toFloat() / currentBitmap.height.coerceAtLeast(1).toFloat()).coerceIn(0.5f, 2.0f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = currentBitmap,
                        contentDescription = attachment.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().aspectRatio(ratio),
                    )
                }
            }
            if (fileSaver != null) {
                KiraButton(
                    text = stringResource(if (savedStatus) Res.string.chat_image_saved else Res.string.chat_image_save),
                    icon = if (savedStatus) KiraIconKind.CHECK else KiraIconKind.DOWNLOAD,
                    onClick = {
                        scope.launch {
                            val res = fileSaver.save(
                                suggestedName = attachment.name.ifBlank { "kira-image.png" },
                                mimeType = attachment.mimeType.ifBlank { "image/png" },
                                bytes = bytes,
                            )
                            if (res == FileSaveOutcome.SAVED) savedStatus = true
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("chat.image.viewer.save"),
                )
            }
        }
    }
}

/**
 * Creates a space (C-05). A separate (isolated) space neither reads the shared memories nor adds to them (#35).
 * Names are compared without case, so two spaces never look the same in the switcher.
 */
@Composable
internal fun NewSpaceSheet(
    existingNames: List<String>,
    onCreate: (name: String, isolated: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var isolated by remember { mutableStateOf(false) }
    val trimmed = name.trim()
    val taken = existingNames.any { it.equals(trimmed, ignoreCase = true) }
    KiraSheet(onDismiss = onDismiss, modifier = Modifier.testTag("space.new.sheet")) { close ->
        Column(
            modifier = Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(Res.string.space_new),
                    style = Kira.typography.title,
                    color = Kira.colors.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = LocalKiraStrings.current.cancel,
                    onClick = close,
                    sizeDp = 32,
                )
            }
            Text(
                text = stringResource(Res.string.space_new_body),
                style = Kira.typography.body,
                color = Kira.colors.onSurfaceVariant,
            )
            KiraTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = stringResource(Res.string.space_name),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                inputModifier = Modifier.testTag("space.new.name"),
            )
            if (taken) {
                Text(
                    text = stringResource(Res.string.space_name_taken),
                    style = Kira.typography.caption,
                    color = Kira.colors.danger,
                    modifier = Modifier.testTag("space.new.taken").semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(Res.string.space_isolated),
                        style = Kira.typography.body.copy(fontWeight = FontWeight.Medium),
                        color = Kira.colors.onSurface,
                    )
                    Text(
                        text = stringResource(Res.string.space_isolated_hint),
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
                }
                KiraSwitch(
                    checked = isolated,
                    onCheckedChange = { isolated = it },
                    modifier = Modifier.testTag("space.new.isolated"),
                    label = stringResource(Res.string.space_isolated),
                )
            }
            KiraButton(
                text = stringResource(Res.string.space_create),
                icon = KiraIconKind.PLUS,
                onClick = {
                    onCreate(trimmed, isolated)
                    close()
                },
                enabled = trimmed.isNotEmpty() && !taken,
                modifier = Modifier.fillMaxWidth().testTag("space.new.create"),
            )
            KiraButton(
                text = LocalKiraStrings.current.cancel,
                onClick = close,
                style = KiraButtonStyle.Secondary,
                modifier = Modifier.fillMaxWidth().testTag("space.new.cancel"),
            )
        }
    }
}
