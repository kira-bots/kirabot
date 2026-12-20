package dev.kira.core.logging

import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RotatingLogFileTest {
    @Test fun rotatesAtCapAndReadsChronologically() = runTest {
        val dir = Files.createTempDirectory("kira-rot-log").toFile()
        val ring = RotatingLogFile(dir.absolutePath, maxFileBytes = 1024L)
        try {
            // Write ~4 KB across 60 lines into a 2 x 1024 B ring.
            for (i in 1..60) {
                ring.appendLine("""{"seq":$i,"msg":"entry-${i.toString().padStart(3, '0')}-${"x".repeat(32)}"}""")
            }
            ring.flush()

            val active = File(dir, ROTATING_LOG_ACTIVE_FILE)
            val rotated = File(dir, ROTATING_LOG_ROTATED_FILE)
            assertTrue(active.exists(), "Active log file must exist")
            assertTrue(rotated.exists(), "Rotated log file must exist after crossing cap")
            assertTrue(active.length() <= 1024L, "Active file exceeded cap: ${active.length()}")
            assertTrue(rotated.length() <= 1024L, "Rotated file exceeded cap: ${rotated.length()}")
            assertEquals(active.length() + rotated.length(), ring.currentBytes())
            assertTrue(ring.currentBytes() <= 2048L)

            // Blocking read: lines from .1 then .0 must be strictly increasing in seq.
            val blockingChunks = StringBuilder()
            ring.readLinesChronological { blockingChunks.append(it) }
            val lines = blockingChunks.toString().lines().filter { it.isNotBlank() }
            assertTrue(lines.size >= 15, "Expected recent lines preserved, got ${lines.size}")
            val seqs = lines.map { line ->
                Regex(""""seq":(\d+)""").find(line)!!.groupValues[1].toInt()
            }
            assertEquals(seqs.sorted(), seqs, "Chronological order broken: $seqs")
            assertEquals(60, seqs.last(), "Most recent entry must be present")
            assertTrue(seqs.first() > 1, "Oldest entries beyond 2x cap should have been evicted")

            // Suspending read must match blocking read byte-for-byte.
            val suspendingChunks = StringBuilder()
            ring.readLinesChronologicalSuspending { suspendingChunks.append(it) }
            assertEquals(blockingChunks.toString(), suspendingChunks.toString())

            // Tail maxBytes must land cleanly on valid JSON line boundaries.
            val tailOut = StringBuilder()
            ring.readLinesChronological(maxBytes = 500L) { tailOut.append(it) }
            val tailLines = tailOut.toString().lines().filter { it.isNotBlank() }
            assertTrue(tailLines.isNotEmpty())
            assertTrue(tailLines.all { it.startsWith("{") && it.endsWith("}") }, "Partial line emitted: $tailLines")
            assertTrue(""""seq":60""" in tailLines.last())

            // Clear removes both files and resets byte count to zero.
            ring.clear()
            assertEquals(0L, ring.currentBytes())
            assertFalse(active.exists())
            assertFalse(rotated.exists())
        } finally {
            ring.close()
            dir.deleteRecursively()
        }
    }

    @Test fun crashProofOnInvalidDirectories() = runTest {
        val blocker = Files.createTempFile("kira-not-a-dir", ".tmp").toFile()
        try {
            val bad1 = RotatingLogFile("")
            bad1.appendLine("ignored")
            bad1.flush()
            assertEquals(0L, bad1.currentBytes())
            bad1.readLinesChronological { error("should not emit for blank dir") }
            bad1.readLinesChronologicalSuspending { error("should not emit for blank dir") }
            bad1.clear()
            bad1.close()

            // Directory path points to an existing regular file.
            val bad2 = RotatingLogFile(blocker.absolutePath)
            bad2.appendLine("ignored")
            bad2.flush()
            assertEquals(0L, bad2.currentBytes())
            bad2.readLinesChronological { error("should not emit for file-as-dir") }
            bad2.readLinesChronologicalSuspending { error("should not emit for file-as-dir") }
            bad2.clear()
            bad2.close()
        } finally {
            blocker.delete()
        }
    }

    @Test fun kiraLogEndToEndDiskRingFlushAndExport() = runTest {
        val dir = Files.createTempDirectory("kira-log-e2e").toFile()
        try {
            KiraLog.deepDebugEnabled = true
            KiraLog.configureDiskRing(dir.absolutePath, maxFileBytes = 4096L)
            KiraLog.i(LogCategory.ORCH, "E2E", "started session with bearer_token=secret_e2e_tok")
            KiraLog.trace(LogCategory.CHAT, "E2E", "chunk received", traceId = "tr-7", durationMs = 5L) {
                mapOf("bytes" to "128", "pairingNonce" to "nonce_e2e_secret")
            }
            KiraLog.flush()

            assertTrue(KiraLog.diskLogBytes() > 0L)
            val exported = StringBuilder()
            KiraLog.exportDiskLogsChunked { exported.append(it) }
            val text = exported.toString()
            assertTrue("started session" in text)
            assertTrue("chunk received" in text)
            assertFalse("secret_e2e_tok" in text)
            assertFalse("nonce_e2e_secret" in text)
            assertFalse(LogRedactor.containsSensitivePattern(text), "Disk log leaked secret: $text")

            KiraLog.clearDiskLogs()
            assertEquals(0L, KiraLog.diskLogBytes())
        } finally {
            KiraLog.deepDebugEnabled = false
            KiraLog.detachDiskRing()
            dir.deleteRecursively()
        }
    }
}
