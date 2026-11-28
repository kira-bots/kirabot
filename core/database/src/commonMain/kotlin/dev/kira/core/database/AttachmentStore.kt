package dev.kira.core.database

import dev.kira.core.crypto.Sha256
import dev.kira.core.crypto.Sha256.toHex
import dev.kira.core.crypto.SymmetricCrypto
import dev.kira.core.database.db.Attachment
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Minimal platform-neutral encrypted blob storage interface with atomic write semantics (T-R1-CORE-02). */
interface BlobStorage {
    fun writeAtomic(relativePath: String, bytes: ByteArray)
    fun read(relativePath: String): ByteArray?
    fun delete(relativePath: String): Boolean
}

/** In-memory [BlobStorage] for tests and ephemeral workspaces. */
class InMemoryBlobStorage : BlobStorage {
    private val map = mutableMapOf<String, ByteArray>()
    override fun writeAtomic(relativePath: String, bytes: ByteArray) {
        map[relativePath] = bytes.copyOf()
    }
    override fun read(relativePath: String): ByteArray? = map[relativePath]?.copyOf()
    override fun delete(relativePath: String): Boolean = map.remove(relativePath) != null
    fun size(): Int = map.size
}

/**
 * Pure-Kotlin JPEG EXIF/APP1 metadata stripper (T-R1-CORE-02).
 * Strips APP1 (`0xFFE1`, EXIF/XMP/GPS) and APP13 (`0xFFED`, IPTC) segments from JPEG files
 * while preserving SOF, quantization tables, Huffman tables, and entropy-coded scan data untouched.
 */
object ImageExifStripper {
    fun stripIfJpeg(mimeType: String, bytes: ByteArray): ByteArray {
        if (!mimeType.equals("image/jpeg", ignoreCase = true) && !mimeType.equals("image/jpg", ignoreCase = true)) {
            return bytes
        }
        if (bytes.size < 4 || bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return bytes
        val out = mutableListOf<Byte>()
        out.add(bytes[0])
        out.add(bytes[1])
        var i = 2
        while (i + 1 < bytes.size) {
            if (bytes[i] != 0xFF.toByte()) {
                for (j in i until bytes.size) out.add(bytes[j])
                break
            }
            val marker = bytes[i + 1].toInt() and 0xFF
            // Start of Scan (0xDA) or End of Image (0xD9): copy remainder verbatim
            if (marker == 0xDA || marker == 0xD9) {
                for (j in i until bytes.size) out.add(bytes[j])
                break
            }
            // Standalone markers without length
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7) {
                out.add(bytes[i]); out.add(bytes[i + 1])
                i += 2
                continue
            }
            if (i + 3 >= bytes.size) {
                for (j in i until bytes.size) out.add(bytes[j])
                break
            }
            val segLen = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
            val next = i + 2 + segLen
            if (segLen < 2 || next > bytes.size) {
                for (j in i until bytes.size) out.add(bytes[j])
                break
            }
            // Drop APP1 (EXIF/GPS/XMP) and APP13 (IPTC)
            if (marker != 0xE1 && marker != 0xED) {
                for (j in i until next) out.add(bytes[j])
            }
            i = next
        }
        return out.toByteArray()
    }
}

/**
 * Content-addressed encrypted attachment store (T-R1-CORE-02, AT-CHAT-06/08).
 *
 * - Strips JPEG EXIF/GPS metadata by default before hashing and encrypting.
 * - Derives a unique per-blob 32-byte key via keyed BLAKE2b(`masterKey`, `"attachment:<sha256>"`).
 * - Encrypts with XChaCha20-Poly1305-IETF using `sha256` as associated data and writes atomically.
 * - Verifies SHA-256 integrity on read to detect storage corruption.
 * - Garbage-collects unreferenced blobs via the `attachment.gc` outbox job.
 */
class AttachmentStore(
    private val store: KiraStore,
    private val masterKey: StoreKey,
    private val blobs: BlobStorage,
    val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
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
        val cleanBytes = if (stripExif) ImageExifStripper.stripIfJpeg(mimeType, rawBytes) else rawBytes
        val sha256 = Sha256.digest(cleanBytes).toHex()
        val existing = store.db.messageQueries.getAttachment(sha256).executeAsOneOrNull()
        if (existing != null) return Outcome.Success(existing)

        val relPath = "blobs/${sha256.take(2)}/$sha256.enc"
        val blobKey = SymmetricCrypto.deriveSubkey(masterKey.bytes(), "attachment:$sha256".encodeToByteArray())
        val sealed = SymmetricCrypto.encrypt(cleanBytes, blobKey, associatedData = sha256.encodeToByteArray())
        blobs.writeAtomic(relPath, sealed)

        val row = store.write {
            db.messageQueries.insertAttachment(
                sha256 = sha256,
                space_id = spaceId,
                mime = mimeType,
                bytes = cleanBytes.size.toLong(),
                enc_path = relPath,
                width = width?.toLong(),
                height = height?.toLong(),
                pages = pages?.toLong(),
                now = now,
                lineage_id = identity.lineageId,
                epoch = identity.epoch,
            )
            if (extractedText != null) {
                db.messageQueries.setAttachmentExtractedText(extractedText, pages?.toLong(), now, sha256)
            }
            event(spaceId, "attachment", sha256, "create", buildJsonObject {
                put("mime", mimeType)
                put("bytes", cleanBytes.size)
            })
            db.messageQueries.getAttachment(sha256).executeAsOne()
        }
        return Outcome.Success(row)
    }

    suspend fun getBytes(sha256: String): Outcome<ByteArray> {
        val row = store.db.messageQueries.getAttachment(sha256).executeAsOneOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown attachment $sha256"))
        val sealed = blobs.read(row.enc_path)
            ?: return Outcome.Failure(KiraError.Storage("missing encrypted blob ${row.enc_path}"))
        val blobKey = SymmetricCrypto.deriveSubkey(masterKey.bytes(), "attachment:$sha256".encodeToByteArray())
        val plain = SymmetricCrypto.decrypt(sealed, blobKey, associatedData = sha256.encodeToByteArray())
            ?: return Outcome.Failure(KiraError.Storage("corrupt or tampered attachment blob $sha256"))
        val actualHash = Sha256.digest(plain).toHex()
        if (actualHash != sha256) {
            return Outcome.Failure(KiraError.Storage("attachment hash mismatch for $sha256"))
        }
        return Outcome.Success(plain)
    }

    fun getMetadata(sha256: String): Attachment? = store.db.messageQueries.getAttachment(sha256).executeAsOneOrNull()

    fun listInSpace(spaceId: String): List<Attachment> =
        store.db.messageQueries.listAttachmentsInSpace(spaceId).executeAsList()

    /** Enqueues an idempotent garbage-collection job for unreferenced blobs. */
    fun scheduleGc(): Boolean = store.write {
        enqueue(GC_JOB_KIND, "$GC_JOB_KIND:$now", "{}")
    }

    /** Deletes attachment rows and encrypted blobs with zero `message_part` references. Returns count removed. */
    fun runGc(): Int {
        val orphans = store.db.messageQueries.unreferencedAttachments().executeAsList()
        var deleted = 0
        for (att in orphans) {
            blobs.delete(att.enc_path)
            store.write {
                db.messageQueries.deleteAttachment(att.sha256)
                event(att.space_id, "attachment", att.sha256, "gc")
            }
            deleted++
        }
        return deleted
    }

    fun gcHandler(): Pair<String, OutboxHandler> = GC_JOB_KIND to outboxHandler { runGc() }

    companion object {
        const val GC_JOB_KIND: String = "attachment.gc"
        const val DEFAULT_MAX_BYTES: Long = 50L * 1024 * 1024
    }
}
