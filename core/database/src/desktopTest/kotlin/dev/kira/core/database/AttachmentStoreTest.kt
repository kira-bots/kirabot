package dev.kira.core.database

import dev.kira.core.model.Outcome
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

            // Delete chat -> attachment becomes unreferenced -> GC deletes metadata + blob
            store.chats.trash(chat.id)
            store.chats.purgeTrashed(Long.MAX_VALUE)
            assertEquals(1, attachments.runGc())
            assertNull(attachments.getMetadata(saved1.sha256))
            assertEquals(0, blobs.size())
        } finally {
            store.close()
            dir.deleteRecursively()
        }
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
}
