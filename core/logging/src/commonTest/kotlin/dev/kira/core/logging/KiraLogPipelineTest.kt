package dev.kira.core.logging

import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KiraLogPipelineTest {
    @AfterTest
    fun tearDown() {
        KiraLog.deepDebugEnabled = false
        KiraLog.setSinkListener(null)
    }

    @Test fun jsonlFormatterEscapesCapsKvAndEnforces4KiBLineCap() {
        val bigKv = (1..25).associate { idx -> "k$idx" to ("v$idx-" + "x".repeat(400)) }
        val line = JsonlLogFormatter.formatLine(
            ts = 1760000000000L,
            seq = 7L,
            level = LogLevel.DEBUG,
            category = LogCategory.ORCH,
            tag = "Orch\"Tag\\1",
            message = "line1\nline2\t\"quoted\" \u0001 " + "a".repeat(3_500),
            traceId = "trace-99",
            durationMs = 14L,
            kv = bigKv,
            error = null,
        )
        assertFalse('\n' in line, "JSONL line must never contain raw newlines")
        assertFalse('\r' in line, "JSONL line must never contain raw CR")
        assertTrue(line.startsWith("{\"ts\":1760000000000,\"seq\":7,\"lvl\":\"D\",\"cat\":\"orch\","))
        assertTrue(line.endsWith(",\"err\":null}"))
        assertTrue(line.encodeToByteArray().size <= JsonlLogFormatter.MAX_LINE_BYTES)
        assertTrue("""Orch\"Tag\\1""" in line)
        assertTrue("""line1\nline2\t\"quoted\" \u0001""" in line)

        // Verify max 16 kv pairs cap when total line fits within 4 KiB.
        val kvPairCapLine = JsonlLogFormatter.formatLine(
            ts = 100L,
            seq = 8L,
            level = LogLevel.INFO,
            category = LogCategory.NET,
            tag = "Net",
            message = "ok",
            kv = (1..20).associate { i -> "k$i" to "v$i" },
        )
        assertTrue("\"k16\":\"v16\"" in kvPairCapLine)
        assertFalse("\"k17\":" in kvPairCapLine)
        assertTrue(kvPairCapLine.encodeToByteArray().size <= JsonlLogFormatter.MAX_LINE_BYTES)

        // Verify 256-char kv value cap when total line fits within 4 KiB.
        val kvValCapLine = JsonlLogFormatter.formatLine(
            ts = 100L,
            seq = 9L,
            level = LogLevel.INFO,
            category = LogCategory.NET,
            tag = "Net",
            message = "ok",
            kv = mapOf("big" to "a".repeat(300)),
        )
        assertTrue("a".repeat(256) in kvValCapLine)
        assertFalse("a".repeat(257) in kvValCapLine)
        assertTrue(kvValCapLine.encodeToByteArray().size <= JsonlLogFormatter.MAX_LINE_BYTES)

        // Verify 16 x 300-char kv pairs (> 4 KiB) still enforces strict 4 KiB line cap.
        val kvOverflowLine = JsonlLogFormatter.formatLine(
            ts = 100L,
            seq = 10L,
            level = LogLevel.INFO,
            category = LogCategory.NET,
            tag = "Net",
            message = "ok",
            kv = (1..20).associate { i -> "k$i" to "a".repeat(300) },
        )
        assertTrue(kvOverflowLine.encodeToByteArray().size <= JsonlLogFormatter.MAX_LINE_BYTES)
        assertTrue(kvOverflowLine.startsWith("{") && kvOverflowLine.endsWith("}"))

        // Multi-byte UTF-8 stress test (emoji = 4 UTF-8 bytes per 2 UTF-16 chars).
        val emojiLine = JsonlLogFormatter.formatLine(
            ts = 101L,
            seq = 9L,
            level = LogLevel.WARN,
            category = LogCategory.CHAT,
            tag = "Chat",
            message = "🚀".repeat(2_000),
        )
        assertTrue(emojiLine.encodeToByteArray().size <= JsonlLogFormatter.MAX_LINE_BYTES)
        assertTrue(emojiLine.startsWith("{") && emojiLine.endsWith("}"))
    }

    @Test fun traceDoesNotEvaluateKvWhenDeepDebugDisabled() = runTest {
        val ring = LogRingBuffer(maxBytes = 64 * 1024)
        val received = mutableListOf<Pair<String, Boolean>>()
        KiraLog.attach(ring)
        KiraLog.setSinkListener { line, isErr -> received += line to isErr }
        KiraLog.deepDebugEnabled = false

        var kvEvaluations = 0
        KiraLog.trace(LogCategory.ORCH, "HotPath", "span", traceId = "t1", durationMs = 3L) {
            kvEvaluations++
            mapOf("step" to "plan")
        }
        KiraLog.d("HotPath", "debug gated off")
        KiraLog.i("HotPath", "info still flows")
        KiraLog.flush()

        assertEquals(0, kvEvaluations, "kv lambda must NOT run when deepDebugEnabled is false")
        assertTrue(received.none { "debug gated off" in it.first })
        assertTrue(received.none { "\"msg\":\"span\"" in it.first })
        assertTrue(received.any { "\"msg\":\"info still flows\"" in it.first && !it.second })
    }

    @Test fun traceRedactsSecretsAndFlushDrainsCleanly() = runTest {
        val ring = LogRingBuffer(maxBytes = 64 * 1024)
        val received = mutableListOf<Pair<String, Boolean>>()
        KiraLog.attach(ring)
        KiraLog.setSinkListener { line, isErr -> received += line to isErr }
        KiraLog.deepDebugEnabled = true

        KiraLog.trace(
            category = LogCategory.NET,
            tag = "DebugSink",
            message = "connecting kira://pair?nonce=secretNonce42",
            traceId = "tid-1",
            durationMs = 19L,
        ) {
            mapOf(
                "x-kira-debug-token" to "raw_secret_token_99",
                "secret_value" to "raw_secret_val_99",
                "host" to "logs.example.test",
            )
        }
        KiraLog.e("Orch", "boom with x-kira-signature: deadbeef12345678", IllegalStateException("ssh_password=hunter2"))
        KiraLog.flush()

        val traceLine = received.firstOrNull { "\"cat\":\"net\"" in it.first }
        assertTrue(traceLine != null, "Expected trace line to be delivered")
        assertFalse(traceLine.second)
        assertFalse("secretNonce42" in traceLine.first)
        assertFalse("raw_secret_token_99" in traceLine.first)
        assertFalse("raw_secret_val_99" in traceLine.first)
        assertFalse(LogRedactor.containsSensitivePattern(traceLine.first), "Trace line leaked secret: ${traceLine.first}")
        assertTrue("\"durMs\":19" in traceLine.first)
        assertTrue("\"tid\":\"tid-1\"" in traceLine.first)

        val errLine = received.firstOrNull { "\"lvl\":\"E\"" in it.first && "\"tag\":\"Orch\"" in it.first }
        assertTrue(errLine != null, "Expected error line to be delivered")
        assertTrue(errLine.second, "Error line must set isError = true")
        assertFalse("deadbeef12345678" in errLine.first)
        assertFalse("hunter2" in errLine.first)
        assertFalse(LogRedactor.containsSensitivePattern(errLine.first), "Error line leaked secret: ${errLine.first}")
    }

    @Test fun throwingSinkListenerDoesNotCrashPipeline() = runTest {
        val ring = LogRingBuffer(maxBytes = 64 * 1024)
        KiraLog.attach(ring)
        KiraLog.setSinkListener { _, _ -> error("simulated sink failure") }

        KiraLog.w("Resilience", "first warning")
        KiraLog.i("Resilience", "second info")
        KiraLog.flush()

        val text = ring.exportText()
        assertTrue("first warning" in text)
        assertTrue("second info" in text)
    }
}
