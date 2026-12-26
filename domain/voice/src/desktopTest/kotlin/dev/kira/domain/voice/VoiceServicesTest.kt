package dev.kira.domain.voice

import dev.kira.core.common.KiraClock
import dev.kira.core.database.AttachmentStore
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKey
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemoryBlobStorage
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.orchestrator.EffectClass
import dev.kira.domain.orchestrator.KiraTool
import dev.kira.domain.orchestrator.ToolContext
import dev.kira.domain.orchestrator.ToolOutcome
import dev.kira.domain.orchestrator.ToolRegistry
import dev.kira.domain.orchestrator.ToolScope
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.tools.effects.EffectBroker
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.TaintTracker
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Voice messages persist-before-transcribe, barge-in truncation, voice-cannot-approve, ephemeral secrets, cost cap (T-R1-VOICE-03/04). */
class VoiceServicesTest {
    @Test fun voiceMessagePersistsAudioBeforeTranscriptionAndSupportsRetry() = runTest {
        val dir = Files.createTempDirectory("kira-vmsg-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val attStore = AttachmentStore(store, StoreKey(Random.nextBytes(StoreKey.SIZE)), InMemoryBlobStorage())
            val svc = VoiceMessageService(store, attStore)

            val failingTx = object : TranscriptionPort {
                override val sourceId = "openai"
                override suspend fun transcribe(request: TranscriptionRequest) = Outcome.Failure(KiraError.Network("offline"))
            }
            val succeedingTx = object : TranscriptionPort {
                override val sourceId = "gemini"
                override suspend fun transcribe(request: TranscriptionRequest) =
                    Outcome.Success(TranscriptionResult("مرحبا كيرا", "ar", "gemini"))
            }

            // Failure still preserves encrypted audio
            val draft1 = assertIs<Outcome.Success<VoiceMessageService.RecordedVoiceDraft>>(
                svc.persistAndTranscribe(spaceId, byteArrayOf(1, 2, 3, 4), "audio/wav", 2000L, failingTx, "ar"),
            ).value
            assertNull(draft1.transcript)
            assertNotNull(draft1.transcriptionError)
            assertNotNull(attStore.getMetadata(draft1.attachmentSha256))

            // Retry with another route succeeds using preserved blob
            val draft2 = assertIs<Outcome.Success<VoiceMessageService.RecordedVoiceDraft>>(
                svc.retryTranscription(draft1.attachmentSha256, "audio/wav", 2000L, succeedingTx, "ar"),
            ).value
            assertEquals("مرحبا كيرا", draft2.transcript)
            assertEquals("ar", draft2.detectedLanguage)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun liveVoiceEnforcesEphemeralSecretBargeInCostCapAndNoVoiceApproval() = runTest {
        val dir = Files.createTempDirectory("kira-live-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val broker = EffectBroker(store, KiraClock.System, TaintTracker(store))
            val registry = ToolRegistry(
                listOf(
                    object : KiraTool {
                        override val name = "t3_send"
                        override val description = "Send to T3"
                        override val inputSchema = JsonObject(emptyMap())
                        override val effectClass = EffectClass.EXTERNAL_WRITE
                        override val scope = ToolScope.T3
                        override suspend fun invoke(ctx: ToolContext, args: JsonObject) = ToolOutcome.ProposedEffect(
                            EffectRequest(ctx.spaceId, ctx.runId, "t3.send", name, "m1/t1", args),
                            "Send to T3",
                        )
                    },
                ),
            )
            // VoiceToolBridge only receives broker.proposer, NEVER approvalSheet (AT-LIVE-04)
            val taintTracker = TaintTracker(store)
            val bridge = VoiceToolBridge(
                registry = registry,
                effectProposer = broker.proposer,
                taintTracker = taintTracker,
                allowedScopesProvider = { setOf(ToolScope.BASE, ToolScope.MEMORY, ToolScope.T3) },
            )
            var stopped = 0
            val fakeAudio = object : AudioIOPort {
                override val route = MutableStateFlow(AudioRoute.BUILT_IN_SPEAKER)
                override val micActive = MutableStateFlow(true)
                override fun startCapture(sampleRateHz: Int) = emptyFlow<PcmFrame>()
                override suspend fun playPcm(frame: PcmFrame) {}
                override fun stopPlaybackNow() { stopped++ }
                override fun stopCapture() {}
            }
            var truncatedItem: String? = null
            var truncatedMs = -1L
            val sentToolOutputs = mutableListOf<String>()
            var closed = false
            val fakeTransport = object : VoiceTransport {
                override val dialectName = "openai_realtime"
                override fun connect(config: VoiceSessionConfig) = emptyFlow<VoiceEvent>()
                override suspend fun sendAudio(frame: PcmFrame) {}
                override suspend fun sendToolResult(callId: String, outputJson: String) { sentToolOutputs += outputJson }
                override suspend fun truncateAssistantItem(itemId: String, playedMillis: Long) {
                    truncatedItem = itemId; truncatedMs = playedMillis
                }
                override suspend fun updateInstructions(instructions: String) {}
                override suspend fun close() { closed = true }
            }

            val mgr = VoiceSessionManager(fakeAudio, bridge)
            // Reject long-lived sk- key for OpenAI Realtime
            assertIs<Outcome.Failure>(mgr.validateEphemeralSecret("openai_realtime", "sk-long-lived"))
            assertIs<Outcome.Success<Unit>>(mgr.validateEphemeralSecret("openai_realtime", "ek_ephemeral_123"))

            val cfg = VoiceSessionConfig(
                spaceId = spaceId,
                chatId = ChatId("c1"),
                route = ProviderRoute(RouteId("r1"), ProviderAccountId("a1"), "gpt-realtime-mini", "Realtime", ModelRole.VOICE_LIVE, 0, true, createdAt = 0L, updatedAt = 0L),
                account = ProviderAccount(ProviderAccountId("a1"), "OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", false, null, emptyMap(), true, null, 0L, 0L),
                ephemeralSecret = "ek_ephemeral_123",
                instructions = "Be concise",
            )
            val meter = VoiceCostMeter(outputMicrosPerMinute = 600_000L, softCapMicros = 50_000L, hardCapMicros = 100_000L)

            // Tool call creates pending approval card, NEVER auto-approves!
            mgr.onTransportEvent(
                VoiceEvent.ToolCallRequested("call-1", "t3_send", buildJsonObject { put("message", "deploy") }),
                cfg, RunId("run-1"), fakeTransport, meter,
            )
            assertTrue("awaiting_user_approval" in sentToolOutputs.single())
            assertEquals(1, broker.approvalSheet.pending(spaceId).first().size)

            // Assistant plays 1s of audio -> barge-in truncates immediately
            mgr.onTransportEvent(
                VoiceEvent.AssistantAudioChunk(PcmFrame(24_000, 1, ByteArray(48_000)), itemId = "item-7"),
                cfg, RunId("run-1"), fakeTransport, meter,
            )
            val barge = mgr.handleBargeIn(fakeTransport)
            assertEquals(1, stopped)
            assertEquals("item-7", truncatedItem)
            assertEquals(1000L, truncatedMs)
            assertEquals(1L, barge.generation)

            // Hard cost cap ends session automatically
            val keepGoing = mgr.onTransportEvent(
                VoiceEvent.AssistantAudioChunk(PcmFrame(24_000, 1, ByteArray(48_000 * 15)), itemId = "item-8"),
                cfg, RunId("run-1"), fakeTransport, meter,
            )
            assertEquals(false, keepGoing)
            assertTrue(closed)
            assertTrue(meter.snapshot.value.hardCapReached)

            // Server VAD speech_started automatically triggers barge-in (Issue #11)
            val prevStopped = stopped
            mgr.onTransportEvent(VoiceEvent.UserSpeechStarted, cfg, RunId("run-1"), fakeTransport, meter)
            assertEquals(prevStopped + 1, stopped)

            // Scope enforcement: bridge with default BASE+MEMORY scopes rejects T3 tool calls (Issue #11)
            val restrictedBridge = VoiceToolBridge(registry, broker.proposer, taintTracker)
            val denied = restrictedBridge.handleToolCall(spaceId, ChatId("c1"), RunId("run-2"), "t3_send", buildJsonObject { put("message", "hi") })
            assertTrue("scope_denied" in denied)
            // The session is told about exactly the tools its scopes allow (#103).
            assertEquals(listOf("t3_send"), bridge.declarations(spaceId).map { it.name })
            assertTrue(restrictedBridge.declarations(spaceId).isEmpty())

            // OpenAI GA Realtime transport URL encoding & GA event parsing (Issue #11)
            val rt = OpenAiRealtimeTransport(dev.kira.security.net.EgressBroker(dev.kira.security.net.DestinationPolicy(), dev.kira.security.net.EgressLogSink { }))
            val url = rt.buildRealtimeUrl("https://proxy.example.com/openai/v1", "gpt-realtime/mini v1")
            assertEquals("wss://proxy.example.com:443/openai/v1/realtime?model=gpt-realtime%2Fmini%20v1", url)
            assertEquals(VoiceEvent.UserSpeechStarted, rt.parseServerEvent("""{"type":"input_audio_buffer.speech_started"}"""))
            assertIs<VoiceEvent.AssistantTextDelta>(rt.parseServerEvent("""{"type":"response.output_audio_transcript.delta","delta":"Hi","item_id":"i1"}"""))
            assertIs<VoiceEvent.ProviderUsage>(rt.parseServerEvent("""{"type":"response.done","response":{"usage":{"input_tokens":50,"output_tokens":20}}}"""))
            // response.done also ends the turn, with or without usage (#105); other events do not.
            assertTrue(rt.isResponseDone("""{"type":"response.done","response":{}}"""))
            assertFalse(rt.isResponseDone("""{"type":"response.output_audio_transcript.delta","delta":"response.done"}"""))
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    /** #114: barge-in truncates at consumed playback position and isolates item/session durations. */
    @Test fun bargeInTruncatesAtAudiblePlaybackPositionNotQueuedDuration() = runTest {
        val dir = Files.createTempDirectory("kira-live-bargein").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val spaceId = SpaceId(store.spaces.list().first().id)
            val broker = EffectBroker(store, KiraClock.System, TaintTracker(store))
            val bridge = VoiceToolBridge(ToolRegistry(emptyList()), broker.proposer, TaintTracker(store))

            class BufferedFakeAudio : AudioIOPort {
                override val route = MutableStateFlow(AudioRoute.BUILT_IN_SPEAKER)
                override val micActive = MutableStateFlow(true)
                var queuedMs = 0L
                var consumedMs = 0L
                var stops = 0
                override fun startCapture(sampleRateHz: Int) = emptyFlow<PcmFrame>()
                override suspend fun playPcm(frame: PcmFrame) { queuedMs += frame.durationMillis }
                override fun playedPlaybackMillis(): Long = consumedMs
                override fun stopPlaybackNow() {
                    stops++
                    queuedMs = 0L
                    consumedMs = 0L
                }
                override fun stopCapture() {}
            }

            val truncations = mutableListOf<Pair<String, Long>>()
            val fakeTransport = object : VoiceTransport {
                override val dialectName = "openai_realtime"
                override fun connect(config: VoiceSessionConfig) = emptyFlow<VoiceEvent>()
                override suspend fun sendAudio(frame: PcmFrame) {}
                override suspend fun sendToolResult(callId: String, outputJson: String) {}
                override suspend fun truncateAssistantItem(itemId: String, playedMillis: Long) {
                    truncations += itemId to playedMillis
                }
                override suspend fun updateInstructions(instructions: String) {}
                override suspend fun close() {}
            }

            val audio = BufferedFakeAudio()
            val mgr = VoiceSessionManager(audio, bridge)
            val cfg = VoiceSessionConfig(
                spaceId = spaceId,
                chatId = ChatId("c1"),
                route = ProviderRoute(RouteId("r1"), ProviderAccountId("a1"), "gpt-realtime-mini", "Realtime", ModelRole.VOICE_LIVE, 0, true, createdAt = 0L, updatedAt = 0L),
                account = ProviderAccount(ProviderAccountId("a1"), "OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", false, null, emptyMap(), true, null, 0L, 0L),
                ephemeralSecret = "ek_ephemeral_123",
                instructions = "Be concise",
            )
            val meter = VoiceCostMeter(outputMicrosPerMinute = 600_000L, softCapMicros = 500_000L, hardCapMicros = 1_000_000L)
            fun frameMs(ms: Long) = PcmFrame(24_000, 1, ByteArray((24_000 * 2 * ms / 1000L).toInt()))

            // 1. 1,000 ms queued, only 100 ms consumed -> UserSpeechStarted truncates at 100 ms (not 1,000 ms).
            mgr.onTransportEvent(VoiceEvent.AssistantAudioChunk(frameMs(1_000L), itemId = "item-1"), cfg, RunId("run-1"), fakeTransport, meter)
            assertEquals(1_000L, audio.queuedMs)
            audio.consumedMs = 100L
            mgr.onTransportEvent(VoiceEvent.UserSpeechStarted, cfg, RunId("run-1"), fakeTransport, meter)
            assertEquals("item-1" to 100L, truncations.last())
            assertEquals(0L, audio.queuedMs, "discarded buffers cleared on barge-in")

            // 2. Switching assistant item: item-2 (500 ms) finished playing, item-3 (1,000 ms) played 100 ms (total 600 ms).
            //    Truncate must send item-3 at 100 ms, never carrying item-2's 500 ms forward.
            mgr.onTransportEvent(VoiceEvent.AssistantAudioChunk(frameMs(500L), itemId = "item-2"), cfg, RunId("run-1"), fakeTransport, meter)
            mgr.onTransportEvent(VoiceEvent.AssistantAudioChunk(frameMs(1_000L), itemId = "item-3"), cfg, RunId("run-1"), fakeTransport, meter)
            audio.consumedMs = 600L
            mgr.onTransportEvent(VoiceEvent.UserSpeechStarted, cfg, RunId("run-1"), fakeTransport, meter)
            assertEquals("item-3" to 100L, truncations.last())

            // 3. Interruption while earlier buffered item is still playing (200 ms into item-4 while item-5 is already queued).
            mgr.onTransportEvent(VoiceEvent.AssistantAudioChunk(frameMs(500L), itemId = "item-4"), cfg, RunId("run-1"), fakeTransport, meter)
            mgr.onTransportEvent(VoiceEvent.AssistantAudioChunk(frameMs(1_000L), itemId = "item-5"), cfg, RunId("run-1"), fakeTransport, meter)
            audio.consumedMs = 200L
            mgr.onTransportEvent(VoiceEvent.UserSpeechStarted, cfg, RunId("run-1"), fakeTransport, meter)
            assertEquals("item-4" to 200L, truncations.last())

            // 4. Starting a new session (Connected) or ending one (Ended) clears prior item duration so it cannot leak.
            mgr.onTransportEvent(VoiceEvent.AssistantAudioChunk(frameMs(800L), itemId = "old-session-item"), cfg, RunId("run-1"), fakeTransport, meter)
            audio.consumedMs = 800L
            mgr.onTransportEvent(VoiceEvent.Connected("session-2", "openai_realtime"), cfg, RunId("run-2"), fakeTransport, meter)
            mgr.onTransportEvent(VoiceEvent.AssistantAudioChunk(frameMs(600L), itemId = "new-session-item"), cfg, RunId("run-2"), fakeTransport, meter)
            audio.consumedMs = 75L
            mgr.onTransportEvent(VoiceEvent.UserSpeechStarted, cfg, RunId("run-2"), fakeTransport, meter)
            assertEquals("new-session-item" to 75L, truncations.last())

            // 5. After Ended, barge-in sends no stale truncation for the ended session.
            mgr.onTransportEvent(VoiceEvent.AssistantAudioChunk(frameMs(400L), itemId = "ended-item"), cfg, RunId("run-2"), fakeTransport, meter)
            val countBeforeEnd = truncations.size
            mgr.onTransportEvent(VoiceEvent.Ended("completed"), cfg, RunId("run-2"), fakeTransport, meter)
            val afterEnd = mgr.handleBargeIn(fakeTransport)
            assertNull(afterEnd.itemId)
            assertEquals(0L, afterEnd.playedMillis)
            assertEquals(countBeforeEnd, truncations.size)

            // 6. Even when an AudioIOPort does not report playback position (null), switching items does not carry prior duration forward.
            val untrackedAudio = object : AudioIOPort {
                override val route = MutableStateFlow(AudioRoute.BUILT_IN_SPEAKER)
                override val micActive = MutableStateFlow(true)
                override fun startCapture(sampleRateHz: Int) = emptyFlow<PcmFrame>()
                override suspend fun playPcm(frame: PcmFrame) {}
                override fun stopPlaybackNow() {}
                override fun stopCapture() {}
            }
            val untrackedMgr = VoiceSessionManager(untrackedAudio, bridge)
            untrackedMgr.onTransportEvent(VoiceEvent.AssistantAudioChunk(frameMs(500L), itemId = "item-a"), cfg, RunId("run-3"), fakeTransport, meter)
            untrackedMgr.onTransportEvent(VoiceEvent.AssistantAudioChunk(frameMs(300L), itemId = "item-b"), cfg, RunId("run-3"), fakeTransport, meter)
            untrackedMgr.handleBargeIn(fakeTransport)
            assertEquals("item-b" to 300L, truncations.last())
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun openAiRealtimeEnablesInputTranscriptionAndBargeInCancelsAndDropsStaleChunks() = runTest {
        val broker = dev.kira.security.net.EgressBroker(dev.kira.security.net.DestinationPolicy(), dev.kira.security.net.InMemoryEgressLog())
        val transport = OpenAiRealtimeTransport(broker)
        val cfg = VoiceSessionConfig(
            spaceId = SpaceId("s1"),
            chatId = ChatId("c1"),
            route = ProviderRoute(RouteId("r1"), ProviderAccountId("a1"), "gpt-realtime-mini", "Realtime", ModelRole.VOICE_LIVE, 0, true, createdAt = 0L, updatedAt = 0L),
            account = ProviderAccount(ProviderAccountId("a1"), "OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", false, null, emptyMap(), true, null, 0L, 0L),
            ephemeralSecret = "ek_test",
            instructions = "Be concise",
        )
        val payload = transport.buildSessionUpdateJson(cfg)
        assertTrue("\"gpt-4o-mini-transcribe\"" in payload, "session.update must enable input transcription: $payload")
        assertTrue("\"semantic_vad\"" in payload, "session.update must configure semantic_vad: $payload")

        val dir = Files.createTempDirectory("kira-voice-barge").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val bridge = VoiceToolBridge(ToolRegistry(), EffectBroker(store, KiraClock.System, TaintTracker(store)).proposer)
            var cancels = 0
            val playedFrames = mutableListOf<String>()
            val fakeTransport = object : VoiceTransport {
                override val dialectName = "openai_realtime"
                override fun connect(config: VoiceSessionConfig) = emptyFlow<VoiceEvent>()
                override suspend fun sendAudio(frame: PcmFrame) {}
                override suspend fun sendToolResult(callId: String, outputJson: String) {}
                override suspend fun cancelResponse() { cancels++ }
                override suspend fun truncateAssistantItem(itemId: String, playedMillis: Long) {}
                override suspend fun updateInstructions(instructions: String) {}
                override suspend fun close() {}
            }
            val fakeAudio = object : AudioIOPort {
                override val route = MutableStateFlow(AudioRoute.BUILT_IN_SPEAKER)
                override val micActive = MutableStateFlow(true)
                override fun startCapture(sampleRateHz: Int) = emptyFlow<PcmFrame>()
                override suspend fun playPcm(frame: PcmFrame) { playedFrames += "${frame.durationMillis}" }
                override fun stopPlaybackNow() {}
                override fun stopCapture() {}
            }
            val mgr = VoiceSessionManager(fakeAudio, bridge)
            val meter = VoiceCostMeter()
            fun frameMs(ms: Long) = PcmFrame(24_000, 1, ByteArray((24_000 * 2 * ms / 1000L).toInt()))

            mgr.onTransportEvent(VoiceEvent.AssistantAudioChunk(frameMs(200L), itemId = "item-old"), cfg, RunId("r1"), fakeTransport, meter)
            assertEquals(1, playedFrames.size)
            mgr.handleBargeIn(fakeTransport)
            assertEquals(1, cancels, "barge-in must send response.cancel")

            // Stale late packet for interrupted item must be dropped
            mgr.onTransportEvent(VoiceEvent.AssistantAudioChunk(frameMs(200L), itemId = "item-old"), cfg, RunId("r1"), fakeTransport, meter)
            assertEquals(1, playedFrames.size, "stale audio chunk from interrupted item must be dropped")

            // Next turn's fresh item plays normally
            mgr.onTransportEvent(VoiceEvent.AssistantAudioChunk(frameMs(300L), itemId = "item-new"), cfg, RunId("r1"), fakeTransport, meter)
            assertEquals(2, playedFrames.size)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun voiceCostMeterReconcilesAudioEstimateWithoutDoubleCounting() {
        val meter = VoiceCostMeter(
            inputMicrosPerMinute = 60_000L,
            outputMicrosPerMinute = 240_000L,
            softCapMicros = 500_000L,
            hardCapMicros = 1_000_000L,
        )
        // 30s audio in ($0.03) + 30s audio out ($0.12) = 150,000 micros estimated
        val afterAudio = meter.addAudio(inSeconds = 30.0, outSeconds = 30.0)
        assertEquals(150_000L, afterAudio.costMicros)

        // Provider reports equivalent 100,000 micros -> reconciled via maxOf, NOT summed to 250,000
        val pricing = dev.kira.domain.providers.ModelPricing(
            inputMicrosPerMillion = 1_000_000L,
            outputMicrosPerMillion = 1_000_000L,
        )
        val afterUsage = meter.addProviderUsage(
            dev.kira.domain.providers.TokenUsage(inputTokens = 50_000L, outputTokens = 50_000L),
            pricing,
        )
        assertEquals(150_000L, afterUsage.costMicros)

        // When provider reports higher cost (200,000 total across turns), meter reflects authoritative higher cost
        val afterHigher = meter.addProviderUsage(
            dev.kira.domain.providers.TokenUsage(inputTokens = 50_000L, outputTokens = 50_000L),
            pricing,
        )
        assertEquals(200_000L, afterHigher.costMicros)
    }
}
