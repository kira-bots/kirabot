package dev.kira.domain.backup

import dev.kira.security.crypto.Ed25519
import dev.kira.security.crypto.SymmetricCrypto
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.logging.LogLevel
import dev.kira.core.logging.LogRedactor
import dev.kira.core.logging.LogRingBuffer
import dev.kira.core.logging.RotatingLogFile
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
            val userMsg = srcStore.messages.insertUserMessage(chat.id, "m1", "Book flight to Cairo").message
            srcStore.messages.transition(userMsg.id, "sending", "complete")
            val reply = srcStore.messages.startAssistant(chat.id, userMsg.id, "r1", "a1")
            srcStore.messages.checkpoint(reply.id, 0, "text", "Found 3 direct flights to Cairo.")
            srcStore.messages.checkpoint(reply.id, 1, "citation", "airline-schedule", ref = "https://example.com/flights")
            srcStore.messages.transition(reply.id, "streaming", "complete")

            // Archived chat + sensitive pending memory with provenance + checklist + device-bound setting (Issue #13)
            val archivedChat = srcStore.chats.create(sp.id, "Old Taxes")
            srcStore.chats.archive(archivedChat.id)
            val sensMem = srcStore.memories.create(
                spaceId = sp.id,
                scope = "personal",
                type = "fact",
                subject = "user",
                predicate = "health",
                valueText = "mild asthma",
                displayText = "User has mild asthma",
                language = "en",
                confidence = 0.92,
                sensitivity = "sensitive",
                status = "pending_confirmation",
                origin = "auto",
                sourceMessageId = userMsg.id,
                quoteText = "Book flight to Cairo",
            )
            val note = srcStore.notes.createNote(sp.id, "Checklist", "Passport")
            srcStore.notes.addChecklistItem(sp.id, note.id, "Renew passport")
            srcStore.settings.put("theme.mode", "dark")
            srcStore.settings.put("app_lock.enabled", "true")
            srcStore.settings.put("local.debug.sink.url", "https://logs.example.test/ingest")
            srcStore.settings.put("local.debug.enabled", "true")
            srcStore.settings.put("mcp.trusted.s1", "1")
            srcStore.settings.put("browser.full_autonomy", "1")
            srcStore.mcp.addServer("s1", "Docs", "http", "https://mcp.example.com", "oauth", "mcp/s1")
            srcStore.effects.addStandingRule(sp.id, "mcp_s1_publish", "s1/publish", expiresAt = null)
            srcStore.t3.addMachine("tm1", "Mac", "https://mac.ts.net/mcp", "env-1", "cid-1", "supervised", "t3/tm1")

            val svc = BackupService()
            val archive = assertIs<Outcome.Success<ByteArray>>(
                svc.exportEncrypted(srcStore, "strong-backup-passphrase", SymmetricCrypto.Argon2Profile.INTERACTIVE),
            ).value
            val archiveText = archive.decodeToString()
            assertFalse("Book flight to Cairo" in archiveText)
            assertFalse("payloadSha256" in archiveText, "Unencrypted plaintext hash must not appear in envelope")

            // Wrong passphrase fails
            assertIs<Outcome.Failure>(svc.restoreEncrypted(dstStore, archive, "wrong-passphrase"))
            // Tampered byte fails
            val tampered = archive.copyOf()
            val idx = tampered.indexOf('='.code.toByte()).takeIf { it > 10 } ?: (tampered.size - 5)
            tampered[idx - 1] = if (tampered[idx - 1] == 'A'.code.toByte()) 'B'.code.toByte() else 'A'.code.toByte()
            assertIs<Outcome.Failure>(svc.restoreEncrypted(dstStore, tampered, "strong-backup-passphrase"))

            // Valid restore succeeds, preserves assistant replies, archived chats, sensitive memory + provenance, and QUARANTINES MCP & T3
            val report = assertIs<Outcome.Success<RestoreReport>>(
                svc.restoreEncrypted(dstStore, archive, "strong-backup-passphrase"),
            ).value
            assertEquals(2, report.chatsRestored)
            assertEquals(2, report.messagesRestored)
            assertEquals(1, report.memoriesRestored)
            assertEquals(1, report.notesRestored)
            assertEquals(1, report.mcpServersQuarantined)
            assertEquals(1, report.t3MachinesQuarantined)

            // Assistant message and all parts survived!
            val restoredMsgs = dstStore.messages.list(chat.id)
            assertEquals(2, restoredMsgs.size)
            val restoredAssistant = restoredMsgs.first { it.role == "assistant" }
            assertEquals(2, dstStore.messages.parts(restoredAssistant.id).size)
            assertTrue(dstStore.messages.parts(restoredAssistant.id).any { it.body.contains("3 direct flights") })

            // Archived chat survived!
            assertEquals("archived", dstStore.chats.get(archivedChat.id)?.state)

            // Sensitive pending memory kept sensitivity, status, provenance source, and history!
            val restoredMem = dstStore.memories.get(sensMem.id)!!
            assertEquals("sensitive", restoredMem.sensitivity)
            assertEquals("pending_confirmation", restoredMem.status)
            assertEquals(1, dstStore.memories.sources(sensMem.id).size)
            assertTrue(dstStore.memories.history(sensMem.id).isNotEmpty())

            // Checklist item survived; portable setting restored; device-bound settings NOT copied!
            assertEquals(1, dstStore.notes.listChecklist(note.id).size)
            assertEquals("dark", dstStore.settings.get("theme.mode"))
            assertEquals(null, dstStore.settings.get("app_lock.enabled"))
            assertEquals(null, dstStore.settings.get("local.debug.sink.url"))
            assertEquals(null, dstStore.settings.get("local.debug.enabled"))
            assertEquals(null, dstStore.settings.get("mcp.trusted.s1"))
            assertEquals(null, dstStore.settings.get("browser.full_autonomy"))
            assertTrue(BackupService.isDeviceBoundSetting("local.debug.sink.url"))
            assertTrue(BackupService.isDeviceBoundSetting("mcp.trusted.s1"))
            assertTrue(BackupService.isDeviceBoundSetting("browser.full_autonomy"))

            // A standing approval in the backup is not granted again by restoring it (#104).
            assertTrue(dstStore.spaces.list().all { dstStore.effects.standingRules(it.id, "mcp_s1_publish", now = 0L).isEmpty() })

            // Quarantine enforced
            assertEquals(1L, dstStore.mcp.listServers().single().quarantined)
            assertEquals(0L, dstStore.mcp.listServers().single().enabled)
            assertEquals(1L, dstStore.t3.listMachines().single().quarantined)
            assertEquals("signed_out", dstStore.t3.listMachines().single().status)

            // Restoring the SAME archive a second time is 100% idempotent (zero duplicates!)
            val report2 = assertIs<Outcome.Success<RestoreReport>>(
                svc.restoreEncrypted(dstStore, archive, "strong-backup-passphrase"),
            ).value
            assertEquals(0, report2.chatsRestored)
            assertEquals(0, report2.messagesRestored)
            assertEquals(0, report2.memoriesRestored)
            assertEquals(0, report2.notesRestored)
            assertEquals(0, report2.mcpServersQuarantined)
            assertEquals(0, report2.t3MachinesQuarantined)
            assertEquals(1, dstStore.mcp.listServers().size)
            assertEquals(1, dstStore.t3.listMachines().size)

            // Diagnostics bundle redaction (AT-DIAG-02)
            val ring = LogRingBuffer(releaseMode = true)
            ring.log(LogLevel.INFO, "auth", "Bearer " + listOf("eyJ", "abc.def.ghi").joinToString("") + " user@example.com")
            val diag = assertIs<Outcome.Success<RedactedDiagnosticsBundle>>(
                DiagnosticsService(srcStore, ring, "0.1.0").exportRedactedBundle(),
            ).value
            assertFalse(LogRedactor.containsSensitivePattern(diag.redactedLogs))
            assertTrue("ok" in diag.manifestJson)
            assertEquals(diag.manifestJson.length + diag.redactedLogs.length + diag.recentEgressCsv.length, diag.characters)
            // With no warnings logged the report still has its manifest and egress table, so it is never "0 chars".
            val quiet = assertIs<Outcome.Success<RedactedDiagnosticsBundle>>(
                DiagnosticsService(srcStore, LogRingBuffer(releaseMode = true), "0.1.0").exportRedactedBundle(),
            ).value
            assertEquals("", quiet.redactedLogs)
            assertTrue(quiet.characters > 0)
        } finally {
            srcStore.close(); dstStore.close()
            srcDir.deleteRecursively(); dstDir.deleteRecursively()
        }
    }

    /** #92: an isolated Space that happens to be named Personal is never merged into the shared Personal Space. */
    @Test fun anIsolatedSpaceNamedPersonalKeepsItsOwnIdentityOnRestore() = runTest {
        val srcDir = Files.createTempDirectory("kira-bak-personal-src").toFile()
        val dstDir = Files.createTempDirectory("kira-bak-personal-dst").toFile()
        val srcStore = (KiraStoreOpener(JvmEncryptedDriverFactory(srcDir), StoreKeyProvider(InMemorySecretStore()), "0.1.0").open() as StoreOpenResult.Opened).store
        val dstStore = (KiraStoreOpener(JvmEncryptedDriverFactory(dstDir), StoreKeyProvider(InMemorySecretStore()), "0.1.0").open() as StoreOpenResult.Opened).store
        try {
            val shared = srcStore.spaces.list().single()
            val isolated = srcStore.spaces.create(shared.name, memoryScope = "isolated")
            val sharedChat = srcStore.chats.create(shared.id, "Groceries")
            val isolatedChat = srcStore.chats.create(isolated.id, "Therapy notes")

            val svc = BackupService()
            val archive = assertIs<Outcome.Success<ByteArray>>(
                svc.exportEncrypted(srcStore, "strong-backup-passphrase", SymmetricCrypto.Argon2Profile.INTERACTIVE),
            ).value
            repeat(2) { assertIs<Outcome.Success<RestoreReport>>(svc.restoreEncrypted(dstStore, archive, "strong-backup-passphrase")) }

            val spaces = dstStore.spaces.list()
            assertEquals(2, spaces.size, "one shared and one isolated Space, no duplicates after a second restore")
            val restoredIsolated = spaces.single { it.memory_scope == "isolated" }
            val restoredShared = spaces.single { it.memory_scope != "isolated" }
            assertEquals(restoredIsolated.id, dstStore.chats.get(isolatedChat.id)!!.space_id)
            assertEquals(restoredShared.id, dstStore.chats.get(sharedChat.id)!!.space_id)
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

    @Test fun exportFullDebugLogsStreamsRotatedDiskRingRedactsAndCapsPreview() = runTest {
        val dbDir = Files.createTempDirectory("kira-diag-db").toFile()
        val logDir = Files.createTempDirectory("kira-diag-logs").toFile()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dbDir), StoreKeyProvider(InMemorySecretStore()), "0.2.0").open() as StoreOpenResult.Opened).store
        val diskRing = RotatingLogFile(logDir.absolutePath, maxFileBytes = 1024L)
        try {
            // Write enough JSONL lines to trigger rotation (.1 and .0), including an unredacted secret on disk.
            for (i in 1..40) {
                diskRing.appendLine("""{"ts":${1000 + i},"seq":$i,"lvl":"I","cat":"orch","tag":"Turn","msg":"step-$i x-kira-debug-token: rawtok_$i ${"a".repeat(32)}"}""")
            }
            diskRing.flush()

            var flushed = false
            val service = DiagnosticsService(
                store = store,
                logs = LogRingBuffer(),
                appVersion = "0.2.0",
                streamDiskLogs = { onChunk -> diskRing.readLinesChronologicalSuspending(onChunk = onChunk) },
                flushLogger = { flushed = true },
            )
            val streamed = StringBuilder()
            val summary = assertIs<Outcome.Success<DiagnosticsSummary>>(
                service.exportFullDebugLogs(
                    maxPreviewChars = 512,
                    daemonForensicLines = listOf(
                        """{"v":1,"ts":1700,"src":"daemon","kind":"routine.tick","msg":"noop Authorization: Bearer sk-proj-daemonsecret123456"}""",
                    ),
                ) { chunk ->
                    streamed.append(chunk)
                },
            ).value

            assertTrue(flushed, "exportFullDebugLogs must flush KiraLog before streaming")
            val fullText = streamed.toString()
            assertEquals(fullText.encodeToByteArray().size.toLong(), summary.totalBytes)
            assertTrue(summary.totalLines in 11L..25L, "Expected manifest + daemon + rotated ring lines, got ${summary.totalLines}")
            assertEquals(512, summary.previewText.length, "Preview text must stay capped at maxPreviewChars")
            assertTrue(summary.previewTruncated)
            val lines = fullText.lineSequence().filter { it.isNotBlank() }.toList()
            assertEquals(summary.totalLines.toInt(), lines.size)
            assertTrue(lines.all { it.startsWith("{") && it.endsWith("}") }, "Unified forensic export must be pure JSONL")
            assertTrue(""""kind":"manifest"""" in lines.first())
            assertTrue(lines.any { """"src":"daemon"""" in it && """"kind":"routine.tick"""" in it })
            assertFalse("rawtok_" in fullText)
            assertFalse("daemonsecret123456" in fullText)
            assertFalse(LogRedactor.containsSensitivePattern(fullText))
            // Verify chronological order (.1 before .0) and rotation evicted oldest entries
            val seqs = Regex(""""seq":(\d+)""").findAll(fullText).map { it.groupValues[1].toInt() }.toList()
            assertTrue(seqs.size >= 10, "Expected rotated disk ring lines, got ${seqs.size}")
            assertEquals(seqs.sorted(), seqs)
            assertTrue(seqs.first() > 1, "Expected oldest entries evicted across rotation")
            assertEquals(40, seqs.last())
        } finally {
            diskRing.close()
            store.close()
            dbDir.deleteRecursively()
            logDir.deleteRecursively()
        }
    }
}
