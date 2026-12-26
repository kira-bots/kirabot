package dev.kira.domain.backup

import dev.kira.core.common.KiraClock
import dev.kira.core.logging.KiraLog
import dev.kira.core.logging.LogRedactor
import dev.kira.core.logging.RotatingLogFile
import dev.kira.core.model.Outcome
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressLogEntry
import dev.kira.security.net.EgressLogSink
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.core.testing.InMemorySecretStore
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DebugLogSinkUploaderTest {
    private class FakeClock(var now: Long = 1_760_000_000_000L) : KiraClock {
        override fun nowMillis(): Long = now
    }

    private data class CapturedPost(
        val url: String,
        val method: HttpMethod,
        val contentType: String?,
        val authorization: String?,
        val deviceId: String?,
        val appVersion: String?,
        val platform: String?,
        val sessionId: String?,
        val body: String,
        val bodyBytes: Int,
    )

    private fun TestScope.testBroker(
        allowUrl: String? = "https://logs.example.test/ingest",
        handler: (CapturedPost) -> HttpStatusCode,
    ): Pair<EgressBroker, MutableList<CapturedPost>> {
        val captured = mutableListOf<CapturedPost>()
        val testDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler)
        val engine = MockEngine.create {
            dispatcher = testDispatcher
            addHandler { req ->
                val bytes = (req.body as? OutgoingContent.ByteArrayContent)?.bytes() ?: ByteArray(0)
                val post = CapturedPost(
                    url = req.url.toString(),
                    method = req.method,
                    contentType = req.body.contentType?.toString() ?: req.headers[HttpHeaders.ContentType],
                    authorization = req.headers[HttpHeaders.Authorization],
                    deviceId = req.headers["X-Kira-Device-Id"],
                    appVersion = req.headers["X-Kira-App-Version"],
                    platform = req.headers["X-Kira-Platform"],
                    sessionId = req.headers["X-Kira-Session-Id"],
                    body = bytes.decodeToString(),
                    bodyBytes = bytes.size,
                )
                captured += post
                val status = handler(post)
                respond("", status = status, headers = headersOf(HttpHeaders.ContentType, ContentType.Text.Plain.toString()))
            }
        }
        val destinations = if (allowUrl != null) {
            listOf(
                AllowedDestination(
                    origin = Origin.parse(allowUrl)!!,
                    purposes = setOf(EgressPurpose.DEBUG_SINK),
                    label = "Debug Sink",
                ),
            )
        } else {
            emptyList()
        }
        val policy = DestinationPolicy(destinations)
        val egressLog = EgressLogSink { _: EgressLogEntry -> }
        return EgressBroker(policy, egressLog, engines = { engine }) to captured
    }

    @Test fun sendsHeadersNdjsonBearerTokenAndDropsSensitiveLinesFailClosed() = runTest {
        val clock = FakeClock()
        val secrets = InMemorySecretStore()
        secrets.put(DebugLogSinkUploader.TOKEN_SECRET_REF, "sink-bearer-token-123".encodeToByteArray())
        val (broker, posts) = testBroker { HttpStatusCode.Accepted }

        val uploader = DebugLogSinkUploader(
            broker = broker,
            secretStore = secrets,
            scope = backgroundScope,
            initialConfig = DebugSinkConfig(
                enabled = true,
                url = "https://logs.example.test/ingest",
                deviceId = "dev-42",
                appVersion = "1.2.3",
                platform = "ios",
            ),
            clock = clock,
            sessionId = "sess-001",
            flushLogger = {},
        )
        try {
            uploader.enqueue("""{"ts":1,"seq":1,"lvl":"I","cat":"orch","tag":"Turn","msg":"ok"}""", isError = false)
            // Unredacted secret must be dropped fail-closed and NEVER transmitted.
            uploader.enqueue("""{"ts":2,"seq":2,"lvl":"I","cat":"net","tag":"Auth","msg":"x-kira-debug-token: raw_leak_999"}""", isError = false)
            uploader.enqueue("""{"ts":3,"seq":3,"lvl":"I","cat":"chat","tag":"Chat","msg":"done"}""", isError = false)

            val sent = assertIs<Outcome.Success<Int>>(uploader.flushNow()).value
            assertEquals(2, sent)
            assertEquals(1, posts.size)

            val req = posts.single()
            assertEquals(HttpMethod.Post, req.method)
            assertEquals("https://logs.example.test/ingest", req.url)
            assertEquals("application/x-ndjson", req.contentType)
            assertEquals("Bearer sink-bearer-token-123", req.authorization)
            assertEquals("dev-42", req.deviceId)
            assertEquals("1.2.3", req.appVersion)
            assertEquals("ios", req.platform)
            assertEquals("sess-001", req.sessionId)
            assertFalse("raw_leak_999" in req.body)
            assertFalse(LogRedactor.containsSensitivePattern(req.body))
            assertEquals(2, req.body.lines().filter { it.isNotBlank() }.size)

            val st = uploader.status.value
            assertTrue(st.enabled)
            assertEquals("logs.example.test", st.endpointHost)
            assertEquals(2L, st.sentLines)
            assertEquals(1L, st.droppedLines)
            assertEquals(0, st.queuedLines)
            assertEquals(clock.now, st.lastFlushAtMs)
            assertNull(st.lastError)
            assertFalse(st.uploading)
        } finally {
            uploader.close()
            broker.close()
        }
    }

    @Test fun flushesImmediatelyOnErrorPeriodicallyAt2sAndEnforcesBoundedQueue() = runTest {
        val clock = FakeClock()
        val secrets = InMemorySecretStore()
        val (broker, posts) = testBroker { HttpStatusCode.OK }

        val uploader = DebugLogSinkUploader(
            broker = broker,
            secretStore = secrets,
            scope = backgroundScope,
            initialConfig = DebugSinkConfig(
                enabled = true,
                url = "https://logs.example.test/ingest",
                deviceId = "dev-1",
                appVersion = "1.0.0",
                platform = "desktop",
            ),
            clock = clock,
            sessionId = "sess-002",
            flushLogger = {},
        )
        try {
            // Non-error line waits up to 2s before periodic flush.
            uploader.enqueue("""{"seq":1,"lvl":"I","msg":"hello"}""", isError = false)
            runCurrent()
            assertEquals(0, posts.size)

            advanceTimeBy(1_500L)
            runCurrent()
            assertEquals(0, posts.size)

            advanceTimeBy(600L)
            runCurrent()
            assertEquals(1, posts.size)
            assertEquals(1L, uploader.status.value.sentLines)

            // ERROR line triggers immediate flush without waiting 2s.
            uploader.enqueue("""{"seq":2,"lvl":"E","msg":"crash avoided"}""", isError = true)
            runCurrent()
            assertEquals(2, posts.size)
            assertEquals(2L, uploader.status.value.sentLines)

            // Enqueue 600 lines synchronously before worker runs -> bounded at 500, drops 100 oldest.
            for (i in 1..600) {
                uploader.enqueue("""{"seq":$i,"lvl":"D","msg":"burst-$i"}""", isError = false)
            }
            assertTrue(uploader.status.value.droppedLines >= 100L, "Expected oldest lines dropped over 500 cap")
            assertTrue(uploader.status.value.queuedLines <= DebugLogSinkUploader.MAX_QUEUE_LINES)
            runCurrent()
            assertEquals(0, uploader.status.value.queuedLines)
            assertTrue(uploader.status.value.sentLines >= 502L)
        } finally {
            uploader.close()
            broker.close()
        }
    }

    @Test fun exponentialBackoffUpdatesLastErrorWithoutCallingKiraLog() = runTest {
        val clock = FakeClock()
        val secrets = InMemorySecretStore()
        var fail = true
        val (broker, posts) = testBroker {
            if (fail) HttpStatusCode.InternalServerError else HttpStatusCode.OK
        }

        var kiraLogCalls = 0
        KiraLog.setSinkListener { _, _ -> kiraLogCalls++ }

        val uploader = DebugLogSinkUploader(
            broker = broker,
            secretStore = secrets,
            scope = backgroundScope,
            initialConfig = DebugSinkConfig(
                enabled = true,
                url = "https://logs.example.test/ingest",
                deviceId = "dev-1",
                appVersion = "1.0.0",
                platform = "android",
            ),
            clock = clock,
            sessionId = "sess-003",
            flushLogger = {},
        )
        try {
            uploader.enqueue("""{"seq":1,"lvl":"E","msg":"err1"}""", isError = true)
            runCurrent()
            assertEquals(1, posts.size)
            assertNotNull(uploader.status.value.lastError)
            assertTrue("500" in uploader.status.value.lastError!!)
            assertEquals(1, uploader.status.value.queuedLines, "Failed retryable batch stays queued")

            // During 2s backoff, no retry yet.
            clock.now += 1_000L
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(1, posts.size)

            // After 2s backoff expires, retry #2 fires (and fails -> 4s backoff).
            clock.now += 1_100L
            advanceTimeBy(1_100L)
            runCurrent()
            assertEquals(2, posts.size)

            // During 4s backoff, no retry yet.
            clock.now += 3_000L
            advanceTimeBy(3_000L)
            runCurrent()
            assertEquals(2, posts.size)

            // Server recovers after 4s backoff -> upload succeeds and clears lastError.
            fail = false
            clock.now += 1_500L
            advanceTimeBy(1_500L)
            runCurrent()
            assertEquals(3, posts.size)
            assertNull(uploader.status.value.lastError)
            assertEquals(1L, uploader.status.value.sentLines)
            assertEquals(0, uploader.status.value.queuedLines)

            KiraLog.flush()
            assertEquals(0, kiraLogCalls, "DebugLogSinkUploader must NEVER call KiraLog on its own errors")
        } finally {
            KiraLog.setSinkListener(null)
            uploader.close()
            broker.close()
        }
    }

    @Test fun uploadFullRingStreamsRotatedFilesInMax256KbChunksAndRespectsEgressPolicy() = runTest {
        val dir = Files.createTempDirectory("kira-sink-ring").toFile()
        val ring = RotatingLogFile(dir.absolutePath, maxFileBytes = 200 * 1024L)
        val secrets = InMemorySecretStore()
        val (broker, posts) = testBroker { HttpStatusCode.OK }

        try {
            // Populate ~320 KB across .1 and .0 (crossing rotation) + 1 unredacted line.
            for (i in 1..400) {
                ring.appendLine("""{"seq":$i,"lvl":"I","cat":"orch","msg":"payload-${"z".repeat(780)}"}""")
            }
            ring.appendLine("""{"seq":999,"lvl":"W","msg":"leak secretKeyHex=0123456789abcdef"}""")
            ring.flush()

            val uploader = DebugLogSinkUploader(
                broker = broker,
                secretStore = secrets,
                scope = backgroundScope,
                initialConfig = DebugSinkConfig(
                    enabled = true,
                    url = "https://logs.example.test/ingest",
                    deviceId = "dev-ring",
                    appVersion = "1.0.0",
                    platform = "desktop",
                ),
                sessionId = "sess-ring",
                streamDiskRing = { onChunk -> ring.readLinesChronologicalSuspending(onChunk = onChunk) },
                flushLogger = {},
            )
            try {
                val sent = assertIs<Outcome.Success<Long>>(uploader.uploadFullRingNow()).value
                assertTrue(sent > 300L, "Expected rotated ring lines uploaded, got $sent")
                assertTrue(posts.size >= 2, "Expected multi-chunk upload (>256KB), got ${posts.size} posts")
                assertTrue(posts.all { it.bodyBytes <= DebugLogSinkUploader.FULL_RING_CHUNK_BYTES })
                assertTrue(posts.none { "0123456789abcdef" in it.body })
                assertEquals(1L, uploader.status.value.droppedLines)
            } finally {
                uploader.close()
            }

            // Disallowed origin fails closed via EgressBroker without throwing.
            val (deniedBroker, deniedPosts) = testBroker(allowUrl = null) { HttpStatusCode.OK }
            val deniedUploader = DebugLogSinkUploader(
                broker = deniedBroker,
                secretStore = secrets,
                scope = backgroundScope,
                initialConfig = DebugSinkConfig(
                    enabled = true,
                    url = "https://unlisted.example.test/ingest",
                    deviceId = "dev-ring",
                    appVersion = "1.0.0",
                    platform = "desktop",
                ),
                flushLogger = {},
            )
            try {
                deniedUploader.enqueue("""{"seq":1,"msg":"blocked"}""", isError = false)
                assertIs<Outcome.Failure>(deniedUploader.flushNow())
                assertEquals(0, deniedPosts.size)
                assertNotNull(deniedUploader.status.value.lastError)
            } finally {
                deniedUploader.close()
                deniedBroker.close()
            }
        } finally {
            ring.close()
            broker.close()
            dir.deleteRecursively()
        }
    }
}
