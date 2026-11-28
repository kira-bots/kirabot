package dev.kira.platform.keystore

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.SecretStore
import dev.kira.core.secrets.SecretStoreException
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class AndroidKeystoreSecretStoreTest : SecretStoreContract() {
    private val context: Context = ApplicationProvider.getApplicationContext()
    override val store: SecretStore = AndroidKeystoreSecretStore(context)

    private fun fileOf(ref: SecretRef) = File(
        File(context.noBackupFilesDir, "kira-secrets"),
        Base64.encodeToString(ref.value.encodeToByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING),
    )

    @Test fun ciphertextOnDiskHidesThePlaintext() = runTest {
        val ref = SecretRef("bind-test/plain")
        store.put(ref, "kira-fixture-plaintext-marker".encodeToByteArray())
        assertFalse(fileOf(ref).readBytes().decodeToString().contains("kira-fixture"))
        store.delete(ref)
    }

    @Test fun ciphertextIsBoundToItsRef() = runTest {
        val a = SecretRef("bind-test/a")
        val b = SecretRef("bind-test/b")
        store.put(a, "first".encodeToByteArray())
        store.put(b, "second".encodeToByteArray())
        fileOf(b).writeBytes(fileOf(a).readBytes()) // move a's ciphertext under b's name
        val e = assertFailsWith<SecretStoreException> { store.get(b) }
        assertEquals(SecretStoreException.Kind.CORRUPTED, e.kind)
        store.delete(a)
        store.delete(b)
    }

    @Test fun tamperedCiphertextIsRejected() = runTest {
        val ref = SecretRef("bind-test/tamper")
        store.put(ref, ByteArray(64) { 7 })
        val bytes = fileOf(ref).readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        fileOf(ref).writeBytes(bytes)
        assertEquals(SecretStoreException.Kind.CORRUPTED, assertFailsWith<SecretStoreException> { store.get(ref) }.kind)
        store.delete(ref)
    }
}
