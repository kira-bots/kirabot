package dev.kira.core.database

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock
import dev.kira.security.crypto.Sha256
import dev.kira.security.crypto.Sha256.toHex
import dev.kira.security.crypto.SymmetricCrypto
import dev.kira.core.database.db.Attachment
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Minimal platform-neutral encrypted blob storage interface with atomic write semantics (T-R1-CORE-02). */
interface BlobStorage {
    fun writeAtomic(relativePath: String, bytes: ByteArray)
    fun read(relativePath: String): ByteArray?
    fun exists(relativePath: String): Boolean
    fun delete(relativePath: String): Boolean
}

/** Lightweight primitive growable byte buffer avoiding boxed `List<Byte>` 8x memory overhead (Issue #28). */
private class PrimitiveByteBuffer(initialCapacity: Int) {
    private var buf = ByteArray(initialCapacity.coerceAtLeast(64))
    var size: Int = 0
        private set

    fun writeByte(b: Byte) {
        ensureCapacity(size + 1)
        buf[size++] = b
    }

    fun writeRange(src: ByteArray, start: Int, endExclusive: Int) {
        val len = endExclusive - start
        if (len <= 0) return
        ensureCapacity(size + len)
        src.copyInto(buf, destinationOffset = size, startIndex = start, endIndex = endExclusive)
        size += len
    }

    fun writeIntBE(v: Int) {
        ensureCapacity(size + 4)
        buf[size++] = ((v ushr 24) and 0xFF).toByte()
        buf[size++] = ((v ushr 16) and 0xFF).toByte()
        buf[size++] = ((v ushr 8) and 0xFF).toByte()
        buf[size++] = (v and 0xFF).toByte()
    }

    fun writeIntLE(v: Int) {
        ensureCapacity(size + 4)
        buf[size++] = (v and 0xFF).toByte()
        buf[size++] = ((v ushr 8) and 0xFF).toByte()
        buf[size++] = ((v ushr 16) and 0xFF).toByte()
        buf[size++] = ((v ushr 24) and 0xFF).toByte()
    }

    fun toByteArray(): ByteArray = buf.copyOf(size)

    private fun ensureCapacity(needed: Int) {
        if (needed <= buf.size) return
        var cap = buf.size
        while (cap < needed) cap = cap * 2
        buf = buf.copyOf(cap)
    }
}

/**
 * Pure-Kotlin primitive-buffer image metadata stripper covering JPEG (including trailing MPF embedded
 * streams), PNG (`eXIf`/`tEXt`/`iTXt`/`zTXt`), WebP (`EXIF`/`XMP `), and HEIC/HEIF/AVIF ISOBMFF
 * (`Exif`/`XMP `) without 8x boxed-byte allocations (T-R1-CORE-02, Issue #28).
 */
object ImageExifStripper {
    private val PNG_SIG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val PNG_DROP_CHUNKS = setOf("eXIf", "tEXt", "iTXt", "zTXt")
    private val EXIF_HEADER = "Exif\u0000\u0000".encodeToByteArray()
    private val XMP_URI = "http://ns.adobe.com/xap/".encodeToByteArray()
    private val MPF_HEADER = "MPF\u0000".encodeToByteArray()

    /** Backwards-compatible entry point; strips metadata across JPEG, PNG, WebP, and HEIC/HEIF/AVIF. */
    fun stripIfJpeg(mimeType: String, bytes: ByteArray): ByteArray = stripMetadata(mimeType, bytes)

    fun stripMetadata(mimeType: String, bytes: ByteArray): ByteArray = when (mimeType.lowercase()) {
        "image/jpeg", "image/jpg" -> stripJpeg(bytes)
        "image/png" -> stripPng(bytes)
        "image/webp" -> stripWebp(bytes)
        "image/heic", "image/heif", "image/avif" -> stripIsoBmff(bytes)
        else -> when {
            isJpeg(bytes) -> stripJpeg(bytes)
            isPng(bytes) -> stripPng(bytes)
            isWebp(bytes) -> stripWebp(bytes)
            else -> bytes
        }
    }

    /**
     * Reads the EXIF orientation tag (1..8) from a JPEG APP1 segment prior to stripping so UI/codec layers
     * can preserve visual rotation when displaying or re-encoding (Issue #28). Returns 1 if absent.
     */
    fun readJpegOrientation(bytes: ByteArray): Int {
        if (!isJpeg(bytes)) return 1
        var i = 2
        while (i + 3 < bytes.size) {
            if (bytes[i] != 0xFF.toByte()) break
            val marker = bytes[i + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7) {
                i += 2; continue
            }
            val segLen = u16BE(bytes, i + 2)
            if (segLen < 2 || i + 2 + segLen > bytes.size) break
            if (marker == 0xE1 && segLen >= 16) {
                val tiffStart = i + 4 + 6 // skip "Exif\0\0"
                if (matchesAt(bytes, i + 4, EXIF_HEADER) && tiffStart + 8 <= i + 2 + segLen) {
                    val littleEndian = bytes[tiffStart] == 'I'.code.toByte() && bytes[tiffStart + 1] == 'I'.code.toByte()
                    val ifdOffset = readU32(bytes, tiffStart + 4, littleEndian)
                    val ifdPos = tiffStart + ifdOffset
                    if (ifdPos >= tiffStart && ifdPos + 2 <= i + 2 + segLen) {
                        val entries = readU16(bytes, ifdPos, littleEndian)
                        var entryPos = ifdPos + 2
                        repeat(entries) {
                            if (entryPos + 12 <= i + 2 + segLen) {
                                val tag = readU16(bytes, entryPos, littleEndian)
                                if (tag == 0x0112) {
                                    val orient = readU16(bytes, entryPos + 8, littleEndian)
                                    if (orient in 1..8) return orient
                                }
                                entryPos += 12
                            }
                        }
                    }
                }
            }
            i += 2 + segLen
        }
        return 1
    }

    private fun stripJpeg(bytes: ByteArray): ByteArray {
        if (!isJpeg(bytes)) return bytes
        val out = PrimitiveByteBuffer(bytes.size)
        var pos = 0
        // Handle primary JPEG stream and any trailing MPF embedded JPEG streams (Issue #28)
        while (pos < bytes.size) {
            if (pos + 1 < bytes.size && bytes[pos] == 0xFF.toByte() && bytes[pos + 1] == 0xD8.toByte()) {
                pos = stripSingleJpegStream(bytes, pos, out)
            } else {
                // Drop trailing non-JPEG metadata padding after primary EOI (MPF trailers)
                break
            }
        }
        return out.toByteArray()
    }

    private fun stripSingleJpegStream(bytes: ByteArray, start: Int, out: PrimitiveByteBuffer): Int {
        out.writeRange(bytes, start, start + 2) // SOI
        var i = start + 2
        while (i + 1 < bytes.size) {
            if (bytes[i] != 0xFF.toByte()) {
                out.writeRange(bytes, i, bytes.size)
                return bytes.size
            }
            val marker = bytes[i + 1].toInt() and 0xFF
            if (marker == 0xD9) { // EOI
                out.writeRange(bytes, i, i + 2)
                return i + 2
            }
            if (marker == 0xDA) { // Start of Scan: copy entropy-coded scan up to EOI (0xFF 0xD9)
                val eoi = findJpegEoi(bytes, i)
                if (eoi < 0) {
                    out.writeRange(bytes, i, bytes.size)
                    return bytes.size
                }
                out.writeRange(bytes, i, eoi + 2)
                return eoi + 2
            }
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7) {
                out.writeRange(bytes, i, i + 2)
                i += 2
                continue
            }
            if (i + 3 >= bytes.size) {
                out.writeRange(bytes, i, bytes.size)
                return bytes.size
            }
            val segLen = u16BE(bytes, i + 2)
            val next = i + 2 + segLen
            if (segLen < 2 || next > bytes.size) {
                out.writeRange(bytes, i, bytes.size)
                return bytes.size
            }
            val isMpfApp2 = marker == 0xE2 && matchesAt(bytes, i + 4, MPF_HEADER)
            // Drop APP1 (EXIF/GPS/XMP), APP13 (IPTC), and APP2 MPF directory
            if (marker != 0xE1 && marker != 0xED && !isMpfApp2) {
                out.writeRange(bytes, i, next)
            }
            i = next
        }
        return bytes.size
    }

    private fun findJpegEoi(bytes: ByteArray, sosStart: Int): Int {
        if (sosStart + 3 >= bytes.size) return -1
        val sosLen = u16BE(bytes, sosStart + 2)
        var i = sosStart + 2 + sosLen
        if (sosLen < 2 || i >= bytes.size) i = sosStart + 2
        while (i + 1 < bytes.size) {
            if (bytes[i] == 0xFF.toByte()) {
                val m = bytes[i + 1].toInt() and 0xFF
                if (m == 0xD9) return i
                if (m == 0x00) { // byte-stuffed 0xFF inside entropy scan
                    i += 2
                    continue
                }
            }
            i++
        }
        return -1
    }

    private fun stripPng(bytes: ByteArray): ByteArray {
        if (!isPng(bytes)) return bytes
        val out = PrimitiveByteBuffer(bytes.size)
        out.writeRange(bytes, 0, 8)
        var i = 8
        while (i + 12 <= bytes.size) {
            val length = u32BE(bytes, i)
            if (length < 0 || i + 12L + length > bytes.size) {
                out.writeRange(bytes, i, bytes.size)
                break
            }
            val type = bytes.decodeToString(i + 4, i + 8)
            val end = i + 12 + length
            if (type !in PNG_DROP_CHUNKS) {
                out.writeRange(bytes, i, end)
            }
            i = end
        }
        return out.toByteArray()
    }

    private fun stripWebp(bytes: ByteArray): ByteArray {
        if (!isWebp(bytes)) return bytes
        val body = PrimitiveByteBuffer(bytes.size)
        var i = 12
        while (i + 8 <= bytes.size) {
            val fourCc = bytes.decodeToString(i, i + 4)
            val chunkSize = u32LE(bytes, i + 4)
            if (chunkSize < 0) {
                body.writeRange(bytes, i, bytes.size)
                break
            }
            val paddedSize = chunkSize + (chunkSize and 1)
            val end = i + 8 + paddedSize
            if (end > bytes.size) {
                body.writeRange(bytes, i, bytes.size)
                break
            }
            if (fourCc != "EXIF" && fourCc != "XMP ") {
                if (fourCc == "VP8X" && chunkSize >= 1) {
                    // Clear EXIF (bit 3 = 0x08) and XMP (bit 2 = 0x04) flags in VP8X header
                    body.writeRange(bytes, i, i + 8)
                    val clearedFlags = (bytes[i + 8].toInt() and 0xFF and 0xF3).toByte()
                    body.writeByte(clearedFlags)
                    body.writeRange(bytes, i + 9, end)
                } else {
                    body.writeRange(bytes, i, end)
                }
            }
            i = end
        }
        val bodyBytes = body.toByteArray()
        val out = PrimitiveByteBuffer(12 + bodyBytes.size)
        out.writeRange("RIFF".encodeToByteArray(), 0, 4)
        out.writeIntLE(4 + bodyBytes.size)
        out.writeRange("WEBP".encodeToByteArray(), 0, 4)
        out.writeRange(bodyBytes, 0, bodyBytes.size)
        return out.toByteArray()
    }

    /**
     * Scrubs EXIF and XMP metadata inside HEIC/HEIF/AVIF ISOBMFF containers in-place on a copied
     * `ByteArray` so `iloc`/`stco` item byte offsets remain valid while zero GPS/EXIF/XMP bytes survive.
     */
    private fun stripIsoBmff(bytes: ByteArray): ByteArray {
        if (bytes.size < 12) return bytes
        val out = bytes.copyOf()
        // 1. Scrub any explicit ISOBMFF Exif / XMP / uuid(XMP) boxes in-place
        scrubIsoBoxes(out, 0, out.size)
        // 2. Scrub any embedded `Exif\0\0` or XMP packet payloads inside `mdat`/`meta` items
        scrubPatternRun(out, EXIF_HEADER, maxRun = 65_536)
        scrubPatternRun(out, XMP_URI, maxRun = 65_536)
        return out
    }

    private fun scrubIsoBoxes(buf: ByteArray, start: Int, end: Int) {
        var pos = start
        while (pos + 8 <= end) {
            val size = u32BE(buf, pos)
            val boxEnd = when {
                size == 0 -> end
                size < 8 || pos + size > end -> return
                else -> pos + size
            }
            val type = buf.decodeToString(pos + 4, pos + 8)
            when (type) {
                "Exif", "XMP ", "uuid" -> {
                    for (j in (pos + 8) until boxEnd) buf[j] = 0
                }
                "meta" -> {
                    // FullBox: 4 bytes version+flags after 8-byte header
                    if (pos + 12 < boxEnd) scrubIsoBoxes(buf, pos + 12, boxEnd)
                }
                "iprp", "ipco", "moov", "udta" -> scrubIsoBoxes(buf, pos + 8, boxEnd)
            }
            pos = boxEnd
        }
    }

    private fun scrubPatternRun(buf: ByteArray, marker: ByteArray, maxRun: Int) {
        var i = 0
        while (i + marker.size <= buf.size) {
            if (matchesAt(buf, i, marker)) {
                val limit = minOf(buf.size, i + maxRun)
                // Zero until next JPEG/ISOBMFF boundary or end of box/run
                var j = i
                while (j < limit) {
                    if (j > i + marker.size && j + 3 < buf.size &&
                        buf[j] == 0x00.toByte() && buf[j + 1] == 0x00.toByte() &&
                        buf[j + 2] == 0x00.toByte() && buf[j + 3] in 8..64
                    ) {
                        break
                    }
                    buf[j] = 0
                    j++
                }
                i = j
            } else {
                i++
            }
        }
    }

    private fun isJpeg(b: ByteArray) = b.size >= 4 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()
    private fun isPng(b: ByteArray) = b.size >= 8 && matchesAt(b, 0, PNG_SIG)
    private fun isWebp(b: ByteArray) = b.size >= 12 &&
        b.decodeToString(0, 4) == "RIFF" && b.decodeToString(8, 12) == "WEBP"

    private fun matchesAt(haystack: ByteArray, offset: Int, needle: ByteArray): Boolean {
        if (offset < 0 || offset + needle.size > haystack.size) return false
        for (k in needle.indices) {
            if (haystack[offset + k] != needle[k]) return false
        }
        return true
    }

    private fun u16BE(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun u32BE(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)

    private fun u32LE(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun readU16(b: ByteArray, off: Int, le: Boolean): Int =
        if (le) (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) else u16BE(b, off)

    private fun readU32(b: ByteArray, off: Int, le: Boolean): Int =
        if (le) u32LE(b, off) else u32BE(b, off)
}

/**
 * Content-addressed encrypted attachment store (T-R1-CORE-02, AT-CHAT-06/08, Issue #28).
 *
 * - Strips image EXIF/GPS/XMP metadata across JPEG (+ MPF), PNG, WebP, and HEIC/HEIF/AVIF using primitive buffers.
 * - Keys metadata rows by `(space_id, sha256)` so spaces stay isolated while identical blobs deduplicate on disk.
 * - Derives a unique per-blob 32-byte key via keyed BLAKE2b(`masterKey`, `"attachment:<sha256>"`).
 * - Encrypts with XChaCha20-Poly1305-IETF using `sha256` as associated data and writes atomically.
 * - Verifies SHA-256 integrity on read to detect storage corruption.
 * - Garbage-collects unreferenced rows only after a configurable grace period ([DEFAULT_GC_GRACE_MILLIS])
 *   so fresh uploads are never deleted mid-send, deleting the underlying blob only when zero spaces reference it.
 */
class AttachmentStore(
    private val store: KiraStore,
    private val masterKey: StoreKey,
    private val blobs: BlobStorage,
    val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val clock: KiraClock = KiraClock.System,
    private val defaultGcGraceMillis: Long = DEFAULT_GC_GRACE_MILLIS,
) {
    private val blobLock = SimpleLock()

    suspend fun put(
        spaceId: String,
        mimeType: String,
        rawBytes: ByteArray,
        stripExif: Boolean = true,
        width: Int? = null,
        height: Int? = null,
        pages: Int? = null,
        extractedText: String? = null,
    ): Outcome<Attachment> {
        if (rawBytes.size.toLong() > maxBytes) {
            return Outcome.Failure(KiraError.InvalidRequest("attachment exceeds limit of $maxBytes bytes"))
        }
        val cleanBytes = if (stripExif) ImageExifStripper.stripMetadata(mimeType, rawBytes) else rawBytes
        val sha256 = Sha256.digest(cleanBytes).toHex()
        val relPath = "blobs/${sha256.take(2)}/$sha256.enc"
        val existingInSpace = store.db.messageQueries.getAttachmentInSpace(spaceId, sha256).executeAsOneOrNull()
        if (existingInSpace != null && blobLock.withLock { blobs.exists(relPath) }) {
            return Outcome.Success(existingInSpace)
        }

        var sealed: ByteArray? = null
        while (true) {
            val needsEncrypt = blobLock.withLock { !blobs.exists(relPath) }
            if (needsEncrypt && sealed == null) {
                val masterBytes = masterKey.bytes()
                var blobKey: ByteArray? = null
                try {
                    blobKey = SymmetricCrypto.deriveSubkey(masterBytes, "attachment:$sha256".encodeToByteArray())
                    sealed = SymmetricCrypto.encrypt(cleanBytes, blobKey, associatedData = sha256.encodeToByteArray())
                } finally {
                    masterBytes.fill(0)
                    blobKey?.fill(0)
                }
            }
            val row = blobLock.withLock {
                if (!blobs.exists(relPath)) {
                    val cipher = sealed ?: return@withLock null
                    blobs.writeAtomic(relPath, cipher)
                }
                store.write {
                    db.messageQueries.insertAttachment(
                        sha256 = sha256,
                        space_id = spaceId,
                        mime = mimeType,
                        bytes = cleanBytes.size.toLong(),
                        enc_path = relPath,
                        width = width?.toLong(),
                        height = height?.toLong(),
                        pages = pages?.toLong(),
                        now = clock.nowMillis(),
                        lineage_id = identity.lineageId,
                        epoch = identity.epoch,
                    )
                    if (extractedText != null) {
                        db.messageQueries.setAttachmentExtractedText(
                            extracted_text_ref = extractedText,
                            pages = pages?.toLong(),
                            now = clock.nowMillis(),
                            space_id = spaceId,
                            sha256 = sha256,
                        )
                    }
                    event(spaceId, "attachment", sha256, "create", buildJsonObject {
                        put("mime", mimeType)
                        put("bytes", cleanBytes.size)
                    })
                    db.messageQueries.getAttachmentInSpace(spaceId, sha256).executeAsOne()
                }
            }
            if (row != null) return Outcome.Success(row)
        }
    }

    suspend fun getBytes(sha256: String, spaceId: String? = null): Outcome<ByteArray> {
        val row = if (spaceId != null) {
            store.db.messageQueries.getAttachmentInSpace(spaceId, sha256).executeAsOneOrNull()
        } else {
            store.db.messageQueries.getAttachment(sha256).executeAsOneOrNull()
        } ?: return Outcome.Failure(KiraError.InvalidRequest("unknown attachment $sha256"))
        val sealed = blobs.read(row.enc_path)
            ?: return Outcome.Failure(KiraError.Storage("missing encrypted blob ${row.enc_path}"))
        val masterBytes = masterKey.bytes()
        var blobKey: ByteArray? = null
        val plain = try {
            blobKey = SymmetricCrypto.deriveSubkey(masterBytes, "attachment:$sha256".encodeToByteArray())
            SymmetricCrypto.decrypt(sealed, blobKey, associatedData = sha256.encodeToByteArray())
        } finally {
            masterBytes.fill(0)
            blobKey?.fill(0)
        } ?: return Outcome.Failure(KiraError.Storage("corrupt or tampered attachment blob $sha256"))
        val actualHash = Sha256.digest(plain).toHex()
        if (actualHash != sha256) {
            return Outcome.Failure(KiraError.Storage("attachment hash mismatch for $sha256"))
        }
        return Outcome.Success(plain)
    }

    fun getMetadata(sha256: String, spaceId: String? = null): Attachment? = if (spaceId != null) {
        store.db.messageQueries.getAttachmentInSpace(spaceId, sha256).executeAsOneOrNull()
    } else {
        store.db.messageQueries.getAttachment(sha256).executeAsOneOrNull()
    }

    fun listInSpace(spaceId: String): List<Attachment> =
        store.db.messageQueries.listAttachmentsInSpace(spaceId).executeAsList()

    /** Enqueues an idempotent garbage-collection job for unreferenced blobs. */
    fun scheduleGc(): Boolean = store.write {
        enqueue(GC_JOB_KIND, "$GC_JOB_KIND:$now", "{}")
    }

    /**
     * Deletes unreferenced attachment rows older than [minAgeMillis] (default 10 minutes grace period so
     * fresh uploads cannot be collected before their `message_part` is attached; Issue #28). Deletes the
     * encrypted blob on disk only when zero spaces still hold a row for that `sha256`.
     */
    fun runGc(minAgeMillis: Long = defaultGcGraceMillis): Int {
        val cutoff = clock.nowMillis() - minAgeMillis.coerceAtLeast(0L)
        val orphans = store.db.messageQueries.unreferencedAttachmentsBefore(cutoff).executeAsList()
        if (orphans.isEmpty()) return 0
        var deleted = 0
        for (att in orphans) {
            val removed = blobLock.withLock {
                val remaining = store.write {
                    val stillUnreferenced = db.messageQueries.unreferencedAttachmentsBefore(cutoff)
                        .executeAsList()
                        .any { it.space_id == att.space_id && it.sha256 == att.sha256 }
                    if (!stillUnreferenced) return@write -1L
                    db.messageQueries.deleteAttachmentInSpace(att.space_id, att.sha256)
                    event(att.space_id, "attachment", att.sha256, "gc")
                    db.messageQueries.countAttachmentRows(att.sha256).executeAsOne()
                }
                if (remaining < 0L) {
                    false
                } else {
                    if (remaining == 0L) {
                        blobs.delete(att.enc_path)
                    }
                    true
                }
            }
            if (removed) deleted++
        }
        return deleted
    }

    fun gcHandler(): Pair<String, OutboxHandler> = GC_JOB_KIND to outboxHandler { runGc() }

    companion object {
        const val GC_JOB_KIND: String = "attachment.gc"
        /**
         * App settings whose key starts with this hold the attachments their value names (by SHA-256): garbage
         * collection keeps them while no message refers to them yet, e.g. an unsent voice draft (AT-VMSG-02).
         */
        const val HOLD_SETTING_PREFIX: String = "attachment.hold."
        const val DEFAULT_MAX_BYTES: Long = 50L * 1024 * 1024
        const val DEFAULT_GC_GRACE_MILLIS: Long = 10L * 60L * 1000L
    }
}
