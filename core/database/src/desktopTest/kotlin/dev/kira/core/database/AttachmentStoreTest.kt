package dev.kira.core.database

import dev.kira.core.common.KiraClock
import dev.kira.core.model.Outcome
import dev.kira.core.testing.InMemoryBlobStorage
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AttachmentStoreTest {
    @Test fun contentAddressesEncryptsStripsExifAndGarbageCollects() = runTest {
        val dir = Files.createTempDirectory("kira-att-test").toFile()
        val key = StoreKey(Random.nextBytes(StoreKey.SIZE))
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val space = store.spaces.list().first()
            val blobs = InMemoryBlobStorage()
            val attachments = AttachmentStore(store, key, blobs, maxBytes = 1024 * 1024)

            // Synthetic JPEG with APP1 EXIF GPS segment + SOS scan payload
            val exifPayload = "Exif\u0000\u0000GPS_LAT_30.0444".encodeToByteArray()
            val app1Len = exifPayload.size + 2
            val jpegWithExif = byteArrayOf(
                0xFF.toByte(), 0xD8.toByte(), // SOI
                0xFF.toByte(), 0xE1.toByte(), // APP1 (EXIF)
                ((app1Len ushr 8) and 0xFF).toByte(), (app1Len and 0xFF).toByte(),
            ) + exifPayload + byteArrayOf(
                0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02, 0x11, 0x22, 0x33, // SOS + image data
                0xFF.toByte(), 0xD9.toByte(), // EOI
            )

            val saved1 = assertIs<Outcome.Success<dev.kira.core.database.db.Attachment>>(
                attachments.put(space.id, "image/jpeg", jpegWithExif),
            ).value
            // Deduplication returns same sha256 without writing duplicate blob
            val saved2 = assertIs<Outcome.Success<dev.kira.core.database.db.Attachment>>(
                attachments.put(space.id, "image/jpeg", jpegWithExif),
            ).value
            assertEquals(saved1.sha256, saved2.sha256)
            assertEquals(1, blobs.size())

            // On-disk blob is ciphertext (does not contain plaintext markers)
            val cipherBytes = blobs.read(saved1.enc_path)!!
            assertFalse(cipherBytes.decodeToString().contains("GPS_LAT"))

            // Decrypted bytes have EXIF stripped and scan data preserved
            val decrypted = assertIs<Outcome.Success<ByteArray>>(attachments.getBytes(saved1.sha256)).value
            assertFalse(decrypted.decodeToString().contains("GPS_LAT"))
            assertEquals(0xFF.toByte(), decrypted[0])
            assertEquals(0xD8.toByte(), decrypted[1])

            // Corrupt blob is detected
            val tampered = cipherBytes.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
            blobs.writeAtomic(saved1.enc_path, tampered)
            assertIs<Outcome.Failure>(attachments.getBytes(saved1.sha256))
            blobs.writeAtomic(saved1.enc_path, cipherBytes)

            // Reference attachment from a message -> GC must keep it
            val chat = store.chats.create(space.id, "Photos")
            val msg = store.messages.insertUserMessage(chat.id, "att-msg-1", "see photo").message
            store.messages.attachPart(msg.id, "attachment", "photo.jpg", ref = saved1.sha256)
            assertEquals(0, attachments.runGc())
            assertTrue(attachments.getMetadata(saved1.sha256) != null)

            // Delete chat -> attachment becomes unreferenced -> GC deletes metadata + blob after grace period
            store.chats.trash(chat.id)
            store.chats.purgeTrashed(Long.MAX_VALUE)
            assertEquals(1, attachments.runGc(minAgeMillis = 0L))
            assertNull(attachments.getMetadata(saved1.sha256))
            assertEquals(0, blobs.size())
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun gcGracePeriodProtectsFreshUploadsAndSpacesStayIsolated() = runTest {
        val dir = Files.createTempDirectory("kira-att-grace").toFile()
        val key = StoreKey(Random.nextBytes(StoreKey.SIZE))
        var now = 1_760_000_000_000L
        val clock = KiraClock { now }
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test", clock = { now })
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceA = store.spaces.list().first()
            val spaceB = store.spaces.create("Work", memoryScope = "isolated")
            val blobs = InMemoryBlobStorage()
            val attachments = AttachmentStore(store, key, blobs, clock = clock)

            val payload = "shared-document-bytes".encodeToByteArray()
            val attA = assertIs<Outcome.Success<dev.kira.core.database.db.Attachment>>(
                attachments.put(spaceA.id, "text/plain", payload),
            ).value
            val attB = assertIs<Outcome.Success<dev.kira.core.database.db.Attachment>>(
                attachments.put(spaceB.id, "text/plain", payload),
            ).value
            assertEquals(attA.sha256, attB.sha256)
            assertEquals(1, blobs.size())
            // Both spaces see their own attachment row (Issue #28 cross-space isolation)
            assertEquals(1, attachments.listInSpace(spaceA.id).size)
            assertEquals(1, attachments.listInSpace(spaceB.id).size)

            // Fresh unreferenced uploads are protected by default 10-minute GC grace period
            assertEquals(0, attachments.runGc())
            assertTrue(attachments.getMetadata(attA.sha256, spaceA.id) != null)

            // Attach only in Space B, advance past grace period -> Space A orphan is GC'd, Space B & blob survive!
            val chatB = store.chats.create(spaceB.id, "Work Chat")
            val msgB = store.messages.insertUserMessage(chatB.id, "m-b", "see doc").message
            store.messages.attachPart(msgB.id, "attachment", "doc.txt", ref = attB.sha256)

            now += AttachmentStore.DEFAULT_GC_GRACE_MILLIS + 1_000L
            assertEquals(1, attachments.runGc())
            assertNull(attachments.getMetadata(attA.sha256, spaceA.id))
            assertTrue(attachments.getMetadata(attB.sha256, spaceB.id) != null)
            assertEquals(1, blobs.size())
            assertContentEquals(payload, assertIs<Outcome.Success<ByteArray>>(attachments.getBytes(attB.sha256, spaceB.id)).value)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun aHoldSettingKeepsAnUnsentAttachmentUntilItIsReleased() = runTest {
        // An unsent voice draft names its recording in an attachment.hold.* setting, so the recording survives an
        // app kill however long the draft waits for review (AT-VMSG-02, #61).
        val dir = Files.createTempDirectory("kira-att-hold").toFile()
        val key = StoreKey(Random.nextBytes(StoreKey.SIZE))
        var now = 1_760_000_000_000L
        val clock = KiraClock { now }
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test", clock = { now })
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val space = store.spaces.list().first()
            val attachments = AttachmentStore(store, key, InMemoryBlobStorage(), clock = clock)
            val held = assertIs<Outcome.Success<dev.kira.core.database.db.Attachment>>(
                attachments.put(space.id, "audio/wav", "held-recording".encodeToByteArray(), stripExif = false),
            ).value
            val loose = assertIs<Outcome.Success<dev.kira.core.database.db.Attachment>>(
                attachments.put(space.id, "audio/wav", "loose-recording".encodeToByteArray(), stripExif = false),
            ).value
            store.settings.put(AttachmentStore.HOLD_SETTING_PREFIX + "voice_draft", """{"sha256":"${held.sha256}"}""")
            // A setting outside the prefix holds nothing.
            store.settings.put("ui.note", loose.sha256)

            now += AttachmentStore.DEFAULT_GC_GRACE_MILLIS * 100
            assertEquals(1, attachments.runGc())
            assertNull(attachments.getMetadata(loose.sha256, space.id))
            assertTrue(attachments.getMetadata(held.sha256, space.id) != null)

            store.settings.delete(AttachmentStore.HOLD_SETTING_PREFIX + "voice_draft")
            assertEquals(1, attachments.runGc())
            assertNull(attachments.getMetadata(held.sha256, space.id))
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun stripsMetadataFromJpegMpfPngWebpAndHeic() {
        // 1. JPEG with primary APP1 + trailing MPF embedded JPEG with its own APP1 GPS
        val gps1 = "Exif\u0000\u0000GPS_PRIMARY_30.0".encodeToByteArray()
        val gps2 = "Exif\u0000\u0000GPS_MPF_EMBEDDED_31.2".encodeToByteArray()
        fun app1(p: ByteArray) = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (((p.size + 2) ushr 8) and 0xFF).toByte(), ((p.size + 2) and 0xFF).toByte()) + p
        val jpegMpf = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app1(gps1) +
            byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02, 0x11, 0x22, 0xFF.toByte(), 0xD9.toByte()) +
            byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app1(gps2) +
            byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02, 0x33, 0x44, 0xFF.toByte(), 0xD9.toByte())
        val strippedJpeg = ImageExifStripper.stripMetadata("image/jpeg", jpegMpf)
        assertFalse(strippedJpeg.decodeToString().contains("GPS_PRIMARY"))
        assertFalse(strippedJpeg.decodeToString().contains("GPS_MPF_EMBEDDED"))

        // 2. PNG with eXIf chunk
        fun pngChunk(type: String, data: ByteArray): ByteArray {
            val len = byteArrayOf(((data.size ushr 24) and 0xFF).toByte(), ((data.size ushr 16) and 0xFF).toByte(), ((data.size ushr 8) and 0xFF).toByte(), (data.size and 0xFF).toByte())
            return len + type.encodeToByteArray() + data + byteArrayOf(0, 0, 0, 0)
        }
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
            pngChunk("IHDR", ByteArray(13)) +
            pngChunk("eXIf", "GPS_PNG_SECRET".encodeToByteArray()) +
            pngChunk("IDAT", byteArrayOf(1, 2, 3)) +
            pngChunk("IEND", ByteArray(0))
        val strippedPng = ImageExifStripper.stripMetadata("image/png", png)
        assertFalse(strippedPng.decodeToString().contains("GPS_PNG_SECRET"))
        assertTrue(strippedPng.decodeToString().contains("IHDR"))
        assertTrue(strippedPng.decodeToString().contains("IDAT"))

        // 3. WebP with EXIF chunk
        val vp8Data = byteArrayOf(1, 2, 3, 4)
        val exifData = "GPS_WEBP_SECRET!".encodeToByteArray()
        fun le32(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte(), ((v ushr 16) and 0xFF).toByte(), ((v ushr 24) and 0xFF).toByte())
        val webpBody = "VP8 ".encodeToByteArray() + le32(vp8Data.size) + vp8Data +
            "EXIF".encodeToByteArray() + le32(exifData.size) + exifData
        val webp = "RIFF".encodeToByteArray() + le32(4 + webpBody.size) + "WEBP".encodeToByteArray() + webpBody
        val strippedWebp = ImageExifStripper.stripMetadata("image/webp", webp)
        assertFalse(strippedWebp.decodeToString().contains("GPS_WEBP_SECRET"))
        assertTrue(strippedWebp.decodeToString().startsWith("RIFF"))

        // 4. HEIC / ISOBMFF with Exif box
        val heicExifPayload = "Exif\u0000\u0000GPS_HEIC_SECRET".encodeToByteArray()
        val ftyp = byteArrayOf(0, 0, 0, 16) + "ftypheic".encodeToByteArray() + byteArrayOf(0, 0, 0, 0)
        val exifBoxLen = 8 + heicExifPayload.size
        val exifBox = byteArrayOf(0, 0, 0, exifBoxLen.toByte()) + "Exif".encodeToByteArray() + heicExifPayload
        val heic = ftyp + exifBox
        val strippedHeic = ImageExifStripper.stripMetadata("image/heic", heic)
        assertFalse(strippedHeic.decodeToString().contains("GPS_HEIC_SECRET"))
        assertEquals(heic.size, strippedHeic.size)
    }

    @Test fun enforcesSizeLimit() = runTest {
        val dir = Files.createTempDirectory("kira-att-limit").toFile()
        val key = StoreKey(Random.nextBytes(StoreKey.SIZE))
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val attachments = AttachmentStore(store, key, InMemoryBlobStorage(), maxBytes = 10)
            val tooBig = attachments.put(store.spaces.list().first().id, "text/plain", ByteArray(11))
            assertIs<Outcome.Failure>(tooBig)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun fileBlobStorageRejectsBlankRootAndTraversalPaths() {
        val dir = Files.createTempDirectory("kira-blob-safe").toFile()
        try {
            val blobs = FileBlobStorage(dir)
            assertTrue(runCatching { blobs.delete("") }.isFailure)
            assertTrue(runCatching { blobs.delete(".") }.isFailure)
            assertTrue(runCatching { blobs.delete("../escape") }.isFailure)
            blobs.writeAtomic("blobs/ab/test.enc", "ok".encodeToByteArray())
            assertTrue(blobs.exists("blobs/ab/test.enc"))
            assertTrue(blobs.delete("blobs/ab/test.enc"))
            assertTrue(dir.isDirectory, "root directory must remain intact")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun putUsesExistsCheckInsteadOfReadingWholeExistingBlobOnDedup() = runTest {
        val dir = Files.createTempDirectory("kira-att-exists").toFile()
        val key = StoreKey(Random.nextBytes(StoreKey.SIZE))
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceA = store.spaces.list().first()
            val spaceB = store.spaces.create("Second", memoryScope = "isolated")
            val delegate = InMemoryBlobStorage()
            var readCalls = 0
            val countingBlobs = object : BlobStorage {
                override fun writeAtomic(relativePath: String, bytes: ByteArray) = delegate.writeAtomic(relativePath, bytes)
                override fun read(relativePath: String): ByteArray? {
                    readCalls++
                    return delegate.read(relativePath)
                }
                override fun exists(relativePath: String): Boolean = delegate.exists(relativePath)
                override fun delete(relativePath: String): Boolean = delegate.delete(relativePath)
            }
            val attachments = AttachmentStore(store, key, countingBlobs)
            val data = "large-dedup-blob-payload".encodeToByteArray()

            assertIs<Outcome.Success<dev.kira.core.database.db.Attachment>>(attachments.put(spaceA.id, "text/plain", data))
            assertIs<Outcome.Success<dev.kira.core.database.db.Attachment>>(attachments.put(spaceB.id, "text/plain", data))
            assertEquals(0, readCalls, "put() must use blobs.exists(), never blobs.read()")
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}
