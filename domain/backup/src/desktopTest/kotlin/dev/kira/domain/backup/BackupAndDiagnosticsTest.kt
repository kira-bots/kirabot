package dev.kira.domain.backup

import dev.kira.core.crypto.Ed25519
import dev.kira.core.crypto.SymmetricCrypto
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.logging.LogLevel
import dev.kira.core.logging.LogRedactor
import dev.kira.core.logging.LogRingBuffer
import dev.kira.core.model.Outcome
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Encrypted backup/restore with tamper rejection & quarantine, redacted diagnostics bundle, and Ed25519 release manifest (T-R1-DATA-04, CORE-06, CI-04). */
@OptIn(ExperimentalEncodingApi::class)
class BackupAndDiagnosticsTest {
    @Test fun backupEncryptsDetectsTamperAndQuarantinesRestoredMcpAndT3() = runTest {
        val srcDir = Files.createTempDirectory("kira-bak-src").toFile()
        val dstDir = Files.createTempDirectory("kira-bak-dst").toFile()
        val srcStore = (KiraStoreOpener(JvmEncryptedDriverFactory(srcDir), StoreKeyProvider(InMemorySecretStore()), "0.1.0").open() as StoreOpenResult.Opened).store
        val dstStore = (KiraStoreOpener(JvmEncryptedDriverFactory(dstDir), StoreKeyProvider(InMemorySecretStore()), "0.1.0").open() as StoreOpenResult.Opened).store
        try {
            val sp = srcStore.spaces.list().first()
            val chat = srcStore.chats.create(sp.id, "Trip Plan")
            srcStore.messages.insertUserMessage(chat.id, "m1", "Book flight to Cairo")
            srcStore.notes.createNote(sp.id, "Checklist", "Passport")
            srcStore.mcp.addServer("s1", "Docs", "http", "https://mcp.example.com", "oauth", "mcp/s1")
            srcStore.t3.addMachine("tm1", "Mac", "https://mac.ts.net/mcp", "env-1", "cid-1", "supervised", "t3/tm1")

            val svc = BackupService()
            val archive = assertIs<Outcome.Success<ByteArray>>(
                svc.exportEncrypted(srcStore, "strong-backup-passphrase", SymmetricCrypto.Argon2Profile.INTERACTIVE),
            ).value
            assertFalse("Book flight to Cairo" in archive.decodeToString())

            // Wrong passphrase fails
            assertIs<Outcome.Failure>(svc.restoreEncrypted(dstStore, archive, "wrong-passphrase"))
            // Tampered byte fails
            val tampered = archive.decodeToString().replace("argon2id13", "argon2id13").toByteArray()
            val idx = tampered.indexOf('='.code.toByte()).takeIf { it > 10 } ?: (tampered.size - 5)
            tampered[idx - 1] = if (tampered[idx - 1] == 'A'.code.toByte()) 'B'.code.toByte() else 'A'.code.toByte()
            assertIs<Outcome.Failure>(svc.restoreEncrypted(dstStore, tampered, "strong-backup-passphrase"))

            // Valid restore succeeds and QUARANTINES MCP & T3
            val report = assertIs<Outcome.Success<RestoreReport>>(
                svc.restoreEncrypted(dstStore, archive, "strong-backup-passphrase"),
            ).value
            assertEquals(1, report.chatsRestored)
            assertEquals(1, report.notesRestored)
            assertEquals(1, report.mcpServersQuarantined)
            assertEquals(1, report.t3MachinesQuarantined)
            assertEquals(1L, dstStore.mcp.listServers().single().quarantined)
            assertEquals(0L, dstStore.mcp.listServers().single().enabled)
            assertEquals(1L, dstStore.t3.listMachines().single().quarantined)
            assertEquals("signed_out", dstStore.t3.listMachines().single().status)

            // Diagnostics bundle redaction (AT-DIAG-02)
            val ring = LogRingBuffer(releaseMode = true)
            ring.log(LogLevel.INFO, "auth", "Bearer " + listOf("eyJ", "abc.def.ghi").joinToString("") + " user@example.com")
            val diag = assertIs<Outcome.Success<RedactedDiagnosticsBundle>>(
                DiagnosticsService(srcStore, ring, "0.1.0").exportRedactedBundle(),
            ).value
            assertFalse(LogRedactor.containsSensitivePattern(diag.redactedLogs))
            assertTrue("ok" in diag.manifestJson)
        } finally {
            srcStore.close(); dstStore.close()
            srcDir.deleteRecursively(); dstDir.deleteRecursively()
        }
    }

    @Test fun releaseManifestVerifierChecksEd25519AndRejectsTamper() = runTest {
        val kp = Ed25519.generateKeyPair()
        val manifestBytes = """{"version":"1.0.0","buildNumber":1,"publishedAt":"2026-11-28","minSupportedSchema":1,"artifacts":{"macos":"abc"},"downloadUrl":"https://github.com/kira-bots/kirabot/releases"}""".encodeToByteArray()
        val sig = Ed25519.sign(manifestBytes, kp.secretKey)
        val ok = assertIs<Outcome.Success<ReleaseManifest>>(
            ReleaseManifestVerifier.verify(manifestBytes, Base64.encode(sig), Base64.encode(kp.publicKey)),
        ).value
        assertEquals("1.0.0", ok.version)

        val tampered = manifestBytes.decodeToString().replace("1.0.0", "1.0.1").encodeToByteArray()
        assertIs<Outcome.Failure>(
            ReleaseManifestVerifier.verify(tampered, Base64.encode(sig), Base64.encode(kp.publicKey)),
        )
    }
}
