package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.database.StoreSession
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.backup.RestoreReport
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The encrypted backup Settings makes and restores, on the real wired runtime and encrypted store (AT-BACKUP-01). */
class LocalBackupVaultTest {
    private val directory: File = Files.createTempDirectory("kira-backup-vault").toFile()

    @AfterTest fun cleanUp() {
        directory.deleteRecursively()
    }

    @Test fun exportForgetAndRestoreRoundTripWhileAWrongPassphraseChangesNothing() = runTest {
        val app = isolatedKira(testPlatform(directory, InMemorySecretStore()))
        val backupApp = KiraAppController(app.koin, backgroundScope)
        try {
            val rt = assertNotNull(backupApp.start())
            val sid = SpaceId(rt.store.spaces.list().first().id)
            val memory = rt.store.memories.create(
                spaceId = sid.value,
                scope = "space",
                type = "fact",
                subject = "user",
                predicate = "home_city",
                valueText = "Cairo",
                displayText = "Lives in Cairo.",
            )
            val vault = rt.backupVault

            // Nothing to restore yet, and a short passphrase writes no archive.
            assertFalse(vault.hasBackup())
            val none = assertIs<Outcome.Failure>(vault.restore("correct horse battery"))
            assertEquals(LocalBackupVault.NO_BACKUP, none.error.detail)
            assertIs<KiraError.InvalidRequest>(assertIs<Outcome.Failure>(vault.export("short")).error)
            assertFalse(vault.hasBackup())

            // Export writes ciphertext to the app's private blob storage.
            val exported = assertIs<Outcome.Success<LocalBackupVault.Exported>>(vault.export("correct horse battery")).value
            assertTrue(exported.bytes > 0)
            assertEquals(1, exported.memories)
            assertTrue(vault.hasBackup())
            val archive = File(File(directory, "blobs"), LocalBackupVault.PATH).readText()
            assertFalse("Lives in Cairo" in archive, "the archive must not hold plaintext")

            // Forget the memory, then try a wrong passphrase: it fails as Auth and restores nothing.
            assertIs<Outcome.Success<Boolean>>(rt.memoryService.forget(sid, memory.id))
            assertTrue(rt.memoryService.listActive(sid).none { it.id == memory.id })
            assertIs<KiraError.Auth>(assertIs<Outcome.Failure>(vault.restore("wrong passphrase!")).error)
            assertTrue(rt.memoryService.listActive(sid).none { it.id == memory.id })

            // The right passphrase brings the memory back with its original ID.
            val report = assertIs<Outcome.Success<RestoreReport>>(vault.restore("correct horse battery")).value
            assertEquals(1, report.memoriesRestored)
            assertTrue(rt.memoryService.listActive(sid).any { it.id == memory.id && it.displayText == "Lives in Cairo." })

            // Restoring again is idempotent.
            assertEquals(0, assertIs<Outcome.Success<RestoreReport>>(vault.restore("correct horse battery")).value.memoriesRestored)
        } finally {
            backupApp.shutdown()
        }
    }

    /**
     * Issue #132: export succeeded with an archive the file restore then refused as too large. Export and restore now
     * share one limit: an archive over it is never written and leaves the previous one intact, and any archive export
     * wrote restores. Checked with an injected limit just below, at and above a real archive's size.
     */
    @Test fun everyArchiveExportWritesFitsTheRestoreLimitAndATooLargeOneKeepsThePreviousArchive() = runTest {
        val app = isolatedKira(testPlatform(directory, InMemorySecretStore()))
        val backupApp = KiraAppController(app.koin, backgroundScope)
        try {
            val rt = assertNotNull(backupApp.start())
            val sid = SpaceId(rt.store.spaces.list().first().id)
            rt.store.memories.create(spaceId = sid.value, scope = "space", type = "fact", subject = "user", predicate = "home_city", valueText = "Cairo", displayText = "Lives in Cairo.")
            val passphrase = "correct horse battery"
            val previous = assertIs<Outcome.Success<LocalBackupVault.Exported>>(rt.backupVault.export(passphrase)).value
            val previousBytes = assertIs<Outcome.Success<ByteArray>>(rt.backupVault.archive()).value
            fun limited(max: Int) = LocalBackupVault(rt.blobs, rt.backupService, rt.store, maxArchiveBytes = max)

            // More data makes a larger archive. With the limit at the previous archive's size, export refuses it and
            // the previous archive is still there, byte for byte.
            repeat(20) { 
                rt.store.memories.create(
                    spaceId = sid.value, scope = "space", type = "fact", subject = "user", predicate = "note_$it",
                    valueText = "value $it", displayText = "A longer remembered detail number $it.",
                )
             }
            val refused = assertIs<Outcome.Failure>(limited(previous.bytes).export(passphrase))
            assertEquals(LocalBackupVault.TOO_LARGE, refused.error.detail)
            assertTrue(previousBytes.contentEquals(assertIs<Outcome.Success<ByteArray>>(rt.backupVault.archive()).value), "the previous archive is kept")

            // A limit with room exports; the archive it wrote restores at a limit equal to its size and is refused
            // one byte below it, the same check a picked file goes through.
            val exported = limited(MAX_BACKUP_FILE_BYTES).export(passphrase)
            val written = assertIs<Outcome.Success<LocalBackupVault.Exported>>(exported, "export under the app's limit: $exported").value
            val archive = assertIs<Outcome.Success<ByteArray>>(rt.backupVault.archive()).value
            assertEquals(written.bytes, archive.size)
            assertTrue(written.bytes > previous.bytes)
            assertEquals(LocalBackupVault.TOO_LARGE, assertIs<Outcome.Failure>(limited(archive.size - 1).restoreFrom(archive, passphrase)).error.detail)
            assertIs<Outcome.Success<RestoreReport>>(limited(archive.size).restoreFrom(archive, passphrase))
        } finally {
            backupApp.shutdown()
        }
    }
}
