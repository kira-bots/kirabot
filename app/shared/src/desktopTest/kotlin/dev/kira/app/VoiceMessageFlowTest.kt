package dev.kira.app

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.kira.app.di.isolatedKira
import dev.kira.core.database.StoreSession
import dev.kira.core.model.PartKind
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.voice.AudioIOPort
import dev.kira.domain.voice.AudioRoute
import dev.kira.domain.voice.PcmFrame
import dev.kira.ui.chat.ChatIssue
import dev.kira.ui.chat.VoiceDraftFailure
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Voice messages end to end through the controller (T-R1-VOICE-03, AT-VMSG-01/02, #61): record, transcribe through the
 * real OpenAI-compatible transcription client and egress broker, review, send, play back. The provider is an
 * in-process HTTP fixture on loopback and the microphone is [ToneAudio]; real microphones and providers are covered
 * by device flows and the live OpenAI suite.
 */
class VoiceMessageFlowTest {
    private val directory = Files.createTempDirectory("kira-voice").toFile().apply { deleteOnExit() }

    /**
     * [frames] 100 ms frames of a 16 kHz tone, then silence until capture stops, or, with [endsByItself], the end of
     * capture as when the platform recorder fails. Records what is played.
     */
    private class ToneAudio(
        private val frames: Int = 20,
        private val endsByItself: Boolean = false,
        private val holdPlaybackComplete: CompletableDeferred<Unit>? = null,
    ) : AudioIOPort {
        override val route = MutableStateFlow(AudioRoute.SYSTEM_DEFAULT)
        override val micActive = MutableStateFlow(false)
        val played = Collections.synchronizedList(mutableListOf<PcmFrame>())
        @Volatile var stops = 0
        @Volatile var playbackStops = 0
        @Volatile var awaitedPlaybackComplete = false

        override fun startCapture(sampleRateHz: Int): Flow<PcmFrame> = flow {
            micActive.value = true
            repeat(frames) { n ->
                emit(PcmFrame(sampleRateHz, 1, ByteArray(sampleRateHz * 2 / 10) { ((it + n) % 120).toByte() }))
            }
            if (endsByItself) {
                micActive.value = false
                return@flow
            }
            awaitCancellation()
        }

        override suspend fun playPcm(frame: PcmFrame) {
            played += frame
        }

        override suspend fun awaitPlaybackComplete() {
            awaitedPlaybackComplete = true
            holdPlaybackComplete?.await()
        }

        override fun stopPlaybackNow() {
            playbackStops++
            holdPlaybackComplete?.complete(Unit)
        }

        override fun stopCapture() {
            micActive.value = false
            stops++
        }
    }

    /** An OpenAI-compatible server with `/audio/transcriptions` and streaming `/chat/completions`. */
    private class Fixture {
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val transcriptionBodies = Collections.synchronizedList(mutableListOf<String>())
        val chatBodies = Collections.synchronizedList(mutableListOf<String>())

        @Volatile var failTranscription = true

        /** While set, a transcription request waits until it is counted down. */
        @Volatile var holdTranscription: CountDownLatch? = null

        init {
            server.createContext("/v1/models") { it.reply(200, """{"object":"list","data":[{"id":"fixture-chat","object":"model"}]}""") }
            server.createContext("/v1/audio/transcriptions") { exchange ->
                transcriptionBodies += String(exchange.requestBody.readBytes(), Charsets.ISO_8859_1)
                holdTranscription?.await(30, TimeUnit.SECONDS)
                if (failTranscription) {
                    exchange.reply(500, """{"error":{"message":"temporarily unavailable","type":"server_error"}}""")
                } else {
                    exchange.reply(200, """{"text":"Remind me to water the plants"}""")
                }
            }
            server.createContext("/v1/chat/completions") { exchange ->
                val body = exchange.requestBody.readBytes().decodeToString()
                chatBodies += body
                val text = if ("response_format" in body) {
                    """{\"retrieveMemory\":false,\"retrieveHistory\":false,\"memoryQueries\":[],\"historyQueries\":[],\"t3Machines\":[],\"mcpServers\":[],\"enableWeb\":false,\"enableCalendar\":false}"""
                } else {
                    "I will remind you."
                }
                exchange.responseHeaders.add("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.use { out ->
                    out.write("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"$text\"}}]}\n\n".encodeToByteArray())
                    out.write("data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n".encodeToByteArray())
                    out.write("data: [DONE]\n\n".encodeToByteArray())
                }
            }
            server.start()
        }

        val baseUrl get() = "http://127.0.0.1:${server.address.port}/v1"

        private fun HttpExchange.reply(status: Int, json: String) {
            val bytes = json.encodeToByteArray()
            responseHeaders.add("Content-Type", "application/json")
            sendResponseHeaders(status, bytes.size.toLong())
            responseBody.use { it.write(bytes) }
        }
    }

    private val fixture = Fixture()

    @AfterTest fun stop() = fixture.server.stop(0)

    /**
     * Real dispatchers, not runTest: the transcription and chat calls do socket I/O on other threads, and virtual time
     * would fire the egress timeouts while they wait.
     */
    private fun flowTest(body: suspend (CoroutineScope) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(60_000) { body(scope) }
        } finally {
            scope.cancel()
        }
    }

    @Test fun recordTranscribeReviewSendAndPlayBack() = flowTest { scope ->
        val audio = ToneAudio()
        val kira = isolatedKira(testPlatform(directory, InMemorySecretStore(), audio = audio))
        val controller = KiraAppController(kira.koin, scope)
        val rt = assertNotNull(controller.start())
        assertTrue(
            controller.configureModel(
                ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "", "fixture-transcribe"),
            ),
        )

        // Record two seconds; the bar shows the elapsed time.
        controller.startVoiceRecording()
        assertTrue(controller.ui.value.chat.voice.recording)
        controller.ui.first { it.chat.voice.elapsedMillis >= 2_000 }
        controller.stopVoiceRecording().join()
        assertTrue(audio.stops >= 1, "the microphone is released when recording stops")

        // The provider fails: the recording is kept and the draft offers a retry (AT-VMSG-02).
        val failed = assertNotNull(controller.ui.value.chat.voice.draft)
        assertEquals(VoiceDraftFailure.FAILED, failed.failure)
        assertEquals(2_000L, failed.durationMillis)
        val upload = fixture.transcriptionBodies.single()
        assertTrue("RIFF" in upload && "fixture-transcribe" in upload, "a WAV went to the transcription model the user named")

        fixture.failTranscription = false
        controller.retryVoiceTranscription().join()
        val draft = assertNotNull(controller.ui.value.chat.voice.draft)
        assertNull(draft.failure)
        assertEquals("Remind me to water the plants", draft.transcript)

        // The user edits the transcript and sends it; the model gets the text, not the audio.
        controller.sendVoiceMessage("Remind me to water the plants tomorrow").join()
        assertNull(controller.ui.value.chat.voice.draft)
        assertTrue(fixture.chatBodies.any { "Remind me to water the plants tomorrow" in it }, "the edited transcript reached the model")
        assertFalse(
            fixture.chatBodies.any { "RIFF" in it || "audio/wav" in it },
            "the recording itself is not sent to the chat model",
        )

        controller.refreshAll()
        val sent = controller.ui.value.chat.messages.single { it.isUser }
        assertEquals("Remind me to water the plants tomorrow", sent.text)
        assertEquals(2_000L, sent.voiceDurationMillis)
        assertTrue(rt.store.messages.parts(sent.id).any { it.kind == PartKind.AUDIO.wire && it.ref != null })

        // Playback decodes the stored recording.
        controller.playVoiceMessage(sent.id).join()
        controller.ui.first { it.chat.voice.playingMessageId == null }
        assertEquals(16_000 * 2 * 2, audio.played.sumOf { it.pcm16Le.size })
    }

    /** #97: a transcription that finishes after the user switched Spaces is dropped, not shown in the new Space. */
    @Test fun aTranscriptionFinishingAfterASpaceSwitchIsDropped() = flowTest { scope ->
        val audio = ToneAudio()
        val kira = isolatedKira(testPlatform(directory, InMemorySecretStore(), audio = audio))
        val controller = KiraAppController(kira.koin, scope)
        val rt = assertNotNull(controller.start())
        assertTrue(
            controller.configureModel(
                ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "", "fixture-transcribe"),
            ),
        )
        rt.store.spaces.create("Clinic", "isolated")
        fixture.failTranscription = false
        val hold = CountDownLatch(1)
        fixture.holdTranscription = hold

        controller.startVoiceRecording()
        controller.ui.first { it.chat.voice.elapsedMillis >= 2_000 }
        val stopped = controller.stopVoiceRecording()
        while (fixture.transcriptionBodies.isEmpty()) delay(20)

        // The user moves to another Space while the recording is being transcribed, then the transcript arrives.
        controller.selectSpace("Clinic")
        hold.countDown()
        stopped.join()

        val voice = controller.ui.value.chat.voice
        assertNull(voice.draft, "the dropped recording's transcript is not shown in the Clinic")
        assertFalse(voice.transcribing)
        assertNull(rt.store.settings.get("attachment.hold.voice_draft"), "the dropped recording is not held again")
    }

    @Test fun anUnsentDraftSurvivesAnAppKillAndIsTranscribedOnTheNextLaunch() = flowTest { scope ->
        // AT-VMSG-02: the recording is stored before transcription and the draft is kept in the encrypted store, so a
        // kill before review loses nothing. The relaunch reopens the same chat and finishes the transcription.
        val secrets = InMemorySecretStore()
        val killed = Files.createTempDirectory("kira-voice-kill").toFile().apply { deleteOnExit() }
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val first = isolatedKira(testPlatform(killed, secrets, audio = ToneAudio()))
        val before = KiraAppController(first.koin, firstScope)
        val firstRuntime = assertNotNull(before.start())
        assertTrue(
            before.configureModel(
                ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "", "fixture-transcribe"),
            ),
        )
        val errands = firstRuntime.store.spaces.create("Errands")
        before.refreshAll()
        before.selectSpace("Errands")
        val chatBefore = assertNotNull(
            before.ui.first { ui -> ui.chat.activeChatId?.let { firstRuntime.store.chats.get(it)?.space_id } == errands.id }
                .chat.activeChatId,
        )

        before.startVoiceRecording()
        before.ui.first { it.chat.voice.elapsedMillis >= 2_000 }
        before.stopVoiceRecording().join()
        assertEquals(VoiceDraftFailure.FAILED, before.ui.value.chat.voice.draft?.failure, "the provider is down")

        // The app is killed with the draft unsent. Its work stops before the store closes: cancel alone does not
        // wait for a store read already running, which then hit the closed store.
        before.shutdown()
        firstScope.cancel()

        fixture.failTranscription = false
        val app = isolatedKira(testPlatform(killed, secrets, audio = ToneAudio()))
        val controller = KiraAppController(app.koin, scope)
        val rt = assertNotNull(controller.start())
        val restored = controller.ui.first { it.chat.voice.draft?.transcript?.isNotEmpty() == true }
        assertEquals("Remind me to water the plants", restored.chat.voice.draft?.transcript)
        assertEquals(2_000L, restored.chat.voice.draft?.durationMillis)
        assertEquals(chatBefore, restored.chat.activeChatId, "the draft reopens in the chat it was recorded in")
        assertEquals(2, fixture.transcriptionBodies.size, "the stored recording was transcribed again, not re-recorded")

        // However long the draft waits, garbage collection keeps its recording.
        rt.attachmentStore.runGc(minAgeMillis = 0L)
        controller.sendVoiceMessage("Remind me to water the plants").join()
        controller.refreshAll()
        val sent = controller.ui.value.chat.messages.single { it.isUser }
        assertEquals(2_000L, sent.voiceDurationMillis)
        val audioPart = rt.store.messages.parts(sent.id).single { it.kind == PartKind.AUDIO.wire }
        assertNotNull(rt.attachmentStore.getMetadata(assertNotNull(audioPart.ref)), "the recording outlived GC")
        assertNull(rt.store.settings.get("attachment.hold.voice_draft"), "sending releases the draft")

        // A further launch has no draft to restore.
        controller.shutdown()
        val again = KiraAppController(isolatedKira(testPlatform(killed, secrets, audio = ToneAudio())).koin, scope)
        assertNotNull(again.start())
        assertNull(again.ui.value.chat.voice.draft)
        assertEquals(2, fixture.transcriptionBodies.size)
    }

    @Test fun discardingStopsTheMicrophoneAndExplainsMissingTranscription() = flowTest { scope ->
        val audio = ToneAudio()
        val kira = isolatedKira(testPlatform(directory, InMemorySecretStore(), audio = audio))
        val controller = KiraAppController(kira.koin, scope)
        assertNotNull(controller.start())

        controller.startVoiceRecording()
        controller.ui.first { it.chat.voice.elapsedMillis >= 1_000 }
        controller.discardVoice()
        assertFalse(controller.ui.value.chat.voice.recording)
        assertFalse(audio.micActive.value)
        assertNull(controller.ui.value.chat.voice.draft)

        // Without any provider that can transcribe, the draft says so instead of failing silently.
        controller.startVoiceRecording()
        controller.ui.first { it.chat.voice.elapsedMillis >= 2_000 }
        controller.stopVoiceRecording().join()
        assertEquals(VoiceDraftFailure.NO_ROUTE, controller.ui.value.chat.voice.draft?.failure)
        controller.discardVoice()
        assertNull(controller.ui.value.chat.voice.draft)

        controller.reportMicrophoneDenied()
        assertEquals(ChatIssue.MICROPHONE, controller.ui.value.chat.issue)
    }

    @Test fun aMicrophoneThatFailsToStartEndsTheRecordingAndSaysSo() = flowTest { scope ->
        // The Android recorder ends its flow at once when it can't initialize; Kira used to show "Recording 0:00".
        val failing = ToneAudio(frames = 0, endsByItself = true)
        val kira = isolatedKira(testPlatform(directory, InMemorySecretStore(), audio = failing))
        val controller = KiraAppController(kira.koin, scope)
        assertNotNull(controller.start())
        controller.startVoiceRecording()
        val ended = controller.ui.first { !it.chat.voice.recording }
        assertEquals(ChatIssue.MICROPHONE_FAILED, ended.chat.issue)
        assertNull(ended.chat.voice.draft)

        // Capture that stops by itself after enough audio keeps the recording for review.
        val keptDirectory = Files.createTempDirectory("kira-voice-kept").toFile().apply { deleteOnExit() }
        val stopping = ToneAudio(frames = 15, endsByItself = true)
        val kept = isolatedKira(testPlatform(keptDirectory, InMemorySecretStore(), audio = stopping))
        val other = KiraAppController(kept.koin, scope)
        assertNotNull(other.start())
        other.startVoiceRecording()
        val draft = other.ui.first { it.chat.voice.draft != null }.chat.voice.draft
        assertEquals(1_500L, draft?.durationMillis)
        assertEquals(VoiceDraftFailure.NO_ROUTE, draft?.failure)
    }

    @Test fun directSendSendsImmediatelyAndBufferedPlaybackWaitsUntilDrained() = flowTest { scope ->
        val playbackGate = CompletableDeferred<Unit>()
        val audio = ToneAudio(holdPlaybackComplete = playbackGate)
        val kira = isolatedKira(testPlatform(directory, InMemorySecretStore(), audio = audio))
        val controller = KiraAppController(kira.koin, scope)
        val rt = assertNotNull(controller.start())
        assertTrue(
            controller.configureModel(
                ModelSetupInput(ModelProvider.COMPATIBLE, fixture.baseUrl, "", "fixture-chat", "", "fixture-transcribe"),
            ),
        )
        fixture.failTranscription = false

        // Enable direct send: recording sends immediately after transcription without opening the preview sheet.
        controller.setVoiceDirectSend(true)
        assertTrue(controller.ui.value.settings.voiceDirectSend)
        assertTrue(controller.ui.value.chat.voice.directSend)

        controller.startVoiceRecording()
        controller.ui.first { it.chat.voice.elapsedMillis >= 2_000 }
        controller.stopVoiceRecording().join()

        assertNull(controller.ui.value.chat.voice.draft, "direct send skips the preview sheet when transcription succeeds")
        assertTrue(fixture.chatBodies.any { "Remind me to water the plants" in it })
        controller.refreshAll()
        val sent = controller.ui.value.chat.messages.single { it.isUser }
        assertEquals("Remind me to water the plants", sent.text)
        assertEquals(2_000L, sent.voiceDurationMillis)
        assertTrue(rt.store.messages.parts(sent.id).any { it.kind == PartKind.AUDIO.wire && it.ref != null })

        // Non-blocking buffered playback (iOS AVAudioPlayerNode) must wait for awaitPlaybackComplete()
        // before stopping playback and clearing playingMessageId.
        val stopsBeforePlay = audio.playbackStops
        controller.playVoiceMessage(sent.id)
        controller.ui.first { it.chat.voice.playingMessageId == sent.id }
        while (!audio.awaitedPlaybackComplete) delay(10)
        assertEquals(sent.id, controller.ui.value.chat.voice.playingMessageId, "playback stays active until buffers finish draining")
        assertEquals(stopsBeforePlay, audio.playbackStops, "stopPlaybackNow must not cut off buffered playback before it finishes")

        playbackGate.complete(Unit)
        controller.ui.first { it.chat.voice.playingMessageId == null }
        assertEquals(16_000 * 2 * 2, audio.played.sumOf { it.pcm16Le.size })

        // When transcription fails even in direct-send mode, the review sheet opens so the recording is preserved.
        fixture.failTranscription = true
        controller.startVoiceRecording()
        controller.ui.first { it.chat.voice.elapsedMillis >= 2_000 }
        controller.stopVoiceRecording().join()
        val failedDraft = assertNotNull(controller.ui.value.chat.voice.draft)
        assertEquals(VoiceDraftFailure.FAILED, failedDraft.failure)
    }
}
