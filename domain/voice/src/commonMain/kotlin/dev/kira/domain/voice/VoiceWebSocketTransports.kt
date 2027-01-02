package dev.kira.domain.voice

import dev.kira.core.common.SimpleLock
import dev.kira.core.logging.KiraLog
import dev.kira.core.model.KiraError
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.core.net.toKiraError
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.providers.ToolDefinition
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.encodeURLParameter
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * OpenAI Realtime GA WebSocket transport over [EgressBroker] (T-R1-VOICE-04, ADR-016, Issue #11).
 * - Uses ONLY ephemeral client secrets (`ek_*`), never long-lived `sk-` keys.
 * - Uses the GA Realtime protocol (no `OpenAI-Beta: realtime=v1` header, GA `response.output_audio.delta`
 *   & `response.output_audio_transcript.delta` event names, `input_audio_buffer.speech_started` -> barge-in).
 * - Preserves base URL path and URL-encodes `model`.
 * - Confines WebSocket session state behind a [Mutex] and performs bounded reconnects on unexpected drops.
 */
@OptIn(ExperimentalEncodingApi::class)
class OpenAiRealtimeTransport(
    private val broker: EgressBroker,
    private val maxReconnectAttempts: Int = 3,
    private val reconnectBaseDelayMs: Long = 500L,
) : VoiceTransport {
    override val dialectName: String = "openai_realtime"
    private val json = Json { ignoreUnknownKeys = true }
    private val sessionMutex = Mutex()
    private val sendMutex = Mutex()
    private var session: DefaultClientWebSocketSession? = null
    private var closedByCaller = false

    private suspend fun safeSend(frame: Frame) {
        val ws = sessionMutex.withLock { session } ?: return
        sendMutex.withLock {
            try {
                ws.send(frame)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                KiraLog.w("OpenAiRealtime", "send failed on closing socket: ${t::class.simpleName}")
            }
        }
    }

    internal fun buildRealtimeUrl(baseUrl: String, modelId: String): String? {
        val origin = Origin.parse(baseUrl) ?: return null
        val parsed = runCatching { Url(baseUrl) }.getOrNull() ?: return null
        val wsScheme = if (origin.scheme == "http") "ws" else "wss"
        val basePath = parsed.encodedPath.trimEnd('/')
        val realtimePath = when {
            basePath.endsWith("/realtime") -> basePath
            basePath.endsWith("/v1") -> "$basePath/realtime"
            basePath.isEmpty() -> "/v1/realtime"
            else -> "$basePath/v1/realtime"
        }
        return "$wsScheme://${origin.host}:${origin.port}$realtimePath?model=${modelId.encodeURLParameter()}"
    }

    /** True for `response.done`: the reply is finished, whether or not it carried usage. */
    internal fun isResponseDone(rawText: String): Boolean =
        "response.done" in rawText &&
            runCatching { json.parseToJsonElement(rawText).jsonObject["type"]?.jsonPrimitive?.contentOrNull }.getOrNull() == "response.done"

    internal fun parseServerEvent(rawText: String): VoiceEvent? {
        val obj = runCatching { json.parseToJsonElement(rawText).jsonObject }.getOrNull() ?: return null
        return when (obj["type"]?.jsonPrimitive?.contentOrNull) {
            "input_audio_buffer.speech_started" -> VoiceEvent.UserSpeechStarted
            "response.output_audio.delta", "response.audio.delta" -> {
                val b64 = obj["delta"]?.jsonPrimitive?.contentOrNull ?: return null
                val pcm = runCatching { Base64.decode(b64) }.getOrNull() ?: return null
                VoiceEvent.AssistantAudioChunk(PcmFrame(24_000, 1, pcm), itemId = obj["item_id"]?.jsonPrimitive?.contentOrNull)
            }
            "response.output_audio_transcript.delta", "response.output_text.delta",
            "response.audio_transcript.delta", "response.text.delta",
            -> {
                val delta = obj["delta"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() } ?: return null
                VoiceEvent.AssistantTextDelta(delta, obj["item_id"]?.jsonPrimitive?.contentOrNull)
            }
            "conversation.item.input_audio_transcription.completed" -> {
                val text = obj["transcript"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() } ?: return null
                VoiceEvent.UserTranscriptDelta(text, isFinal = true)
            }
            "response.function_call_arguments.done" -> {
                val callId = obj["call_id"]?.jsonPrimitive?.contentOrNull ?: return null
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return null
                val args = runCatching { json.parseToJsonElement(obj["arguments"]?.jsonPrimitive?.contentOrNull ?: "{}").jsonObject }
                    .getOrDefault(JsonObject(emptyMap()))
                VoiceEvent.ToolCallRequested(callId, name, args)
            }
            "response.done" -> {
                val usageObj = (obj["response"] as? JsonObject)?.get("usage") as? JsonObject ?: return null
                val inputDetails = usageObj["input_token_details"] as? JsonObject
                VoiceEvent.ProviderUsage(
                    TokenUsage(
                        inputTokens = usageObj["input_tokens"]?.jsonPrimitive?.longOrNull ?: 0L,
                        cachedInputTokens = inputDetails?.get("cached_tokens")?.jsonPrimitive?.longOrNull ?: 0L,
                        outputTokens = usageObj["output_tokens"]?.jsonPrimitive?.longOrNull ?: 0L,
                    ),
                )
            }
            "error" -> {
                val msg = (obj["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: "realtime error"
                VoiceEvent.Failed(KiraError.ProviderUnavailable(msg))
            }
            else -> null
        }
    }

    /** Builds the GA Realtime `session.update` payload including input transcription and semantic VAD. */
    internal fun buildSessionUpdateJson(config: VoiceSessionConfig): String = buildJsonObject {
        put("type", "session.update")
        put("session", buildJsonObject {
            put("type", "realtime")
            put("instructions", config.instructions)
            if (config.tools.isNotEmpty()) {
                put("tools", VoiceToolDeclarations.openAiRealtime(config.tools))
                put("tool_choice", "auto")
            }
            put("audio", buildJsonObject {
                put("input", buildJsonObject {
                    put("format", buildJsonObject { put("type", "audio/pcm"); put("rate", 24_000) })
                    put("transcription", buildJsonObject { put("model", "gpt-4o-mini-transcribe") })
                    put("turn_detection", buildJsonObject { put("type", "semantic_vad") })
                })
                put("output", buildJsonObject {
                    put("voice", config.voiceName)
                    put("format", buildJsonObject { put("type", "audio/pcm"); put("rate", 24_000) })
                })
            })
        })
    }.toString()

    override fun connect(config: VoiceSessionConfig): Flow<VoiceEvent> = flow {
        if (config.ephemeralSecret.startsWith("sk-")) {
            emit(VoiceEvent.Failed(KiraError.Policy("long-lived API keys are forbidden on OpenAI Realtime WebSockets")))
            return@flow
        }
        val origin = Origin.parse(config.account.baseUrl) ?: run {
            emit(VoiceEvent.Failed(KiraError.InvalidRequest("invalid OpenAI base URL")))
            return@flow
        }
        val wsUrl = buildRealtimeUrl(config.account.baseUrl, config.route.modelId) ?: run {
            emit(VoiceEvent.Failed(KiraError.InvalidRequest("invalid OpenAI Realtime URL")))
            return@flow
        }
        sessionMutex.withLock { closedByCaller = false }
        val client = broker.client(EgressPurpose.VOICE, origin)
        var attempt = 0
        while (true) {
            var activeWs: DefaultClientWebSocketSession? = null
            var shouldReconnect = false
            try {
                val ws = client.webSocketSession(wsUrl) {
                    header(HttpHeaders.Authorization, "Bearer ${config.ephemeralSecret}")
                }
                activeWs = ws
                sessionMutex.withLock { session = ws }
                // Send GA session.update with semantic_vad, input transcription, and instructions
                ws.send(Frame.Text(buildSessionUpdateJson(config)))
                emit(VoiceEvent.Connected(sessionId = "oai-rt", dialect = dialectName))
                for (frame in ws.incoming) {
                    if (frame !is Frame.Text) continue
                    val text = frame.readText()
                    parseServerEvent(text)?.let { ev ->
                        if (ev is VoiceEvent.AssistantAudioChunk || ev is VoiceEvent.UserTranscriptDelta) {
                            attempt = 0
                        }
                        emit(ev)
                    }
                    if (isResponseDone(text)) {
                        attempt = 0
                        emit(VoiceEvent.TurnComplete)
                    }
                }
                val wasClosed = sessionMutex.withLock {
                    if (session === activeWs) session = null
                    closedByCaller
                }
                if (wasClosed || attempt >= maxReconnectAttempts) {
                    emit(VoiceEvent.Ended("closed"))
                    return@flow
                }
                shouldReconnect = true
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                KiraLog.e("OpenAiRealtime", "transport error model=${config.route.modelId} attempt=$attempt", t)
                val wasClosed = sessionMutex.withLock {
                    if (session === activeWs) session = null
                    closedByCaller
                }
                if (wasClosed || attempt >= maxReconnectAttempts) {
                    emit(VoiceEvent.Failed(t.toKiraError()))
                    return@flow
                }
                shouldReconnect = true
            } finally {
                withContext(NonCancellable) {
                    val toClose = sessionMutex.withLock {
                        if (session === activeWs) session = null
                        activeWs
                    }
                    runCatching { toClose?.close() }
                }
            }
            if (shouldReconnect) {
                attempt++
                emit(VoiceEvent.Reconnecting(attempt))
                delay(reconnectBaseDelayMs * attempt)
            }
        }
    }

    override suspend fun sendAudio(frame: PcmFrame) {
        safeSend(
            Frame.Text(
                buildJsonObject {
                    put("type", "input_audio_buffer.append")
                    put("audio", Base64.encode(frame.pcm16Le))
                }.toString(),
            ),
        )
    }

    override suspend fun sendToolResult(callId: String, outputJson: String) {
        safeSend(
            Frame.Text(
                buildJsonObject {
                    put("type", "conversation.item.create")
                    put("item", buildJsonObject {
                        put("type", "function_call_output")
                        put("call_id", callId)
                        put("output", outputJson)
                    })
                }.toString(),
            ),
        )
        safeSend(Frame.Text("""{"type":"response.create"}"""))
    }

    override suspend fun cancelResponse() {
        safeSend(Frame.Text("""{"type":"response.cancel"}"""))
    }

    override suspend fun truncateAssistantItem(itemId: String, playedMillis: Long) {
        safeSend(
            Frame.Text(
                buildJsonObject {
                    put("type", "conversation.item.truncate")
                    put("item_id", itemId)
                    put("content_index", 0)
                    put("audio_end_ms", playedMillis.coerceAtLeast(0L))
                }.toString(),
            ),
        )
    }

    override suspend fun updateInstructions(instructions: String) {
        safeSend(
            Frame.Text(
                buildJsonObject {
                    put("type", "session.update")
                    put("session", buildJsonObject { put("type", "realtime"); put("instructions", instructions) })
                }.toString(),
            ),
        )
    }

    override suspend fun close() {
        val ws = sessionMutex.withLock {
            closedByCaller = true
            session.also { session = null }
        }
        ws?.close()
    }
}

/**
 * Gemini Live (`BidiGenerateContent`) WebSocket transport over [EgressBroker] (T-R1-VOICE-04, ADR-016, Issue #11).
 */
@OptIn(ExperimentalEncodingApi::class)
class GeminiLiveTransport(
    private val broker: EgressBroker,
    private val maxReconnectAttempts: Int = 3,
    private val reconnectBaseDelayMs: Long = 500L,
) : VoiceTransport {
    override val dialectName: String = "gemini_live"
    private val json = Json { ignoreUnknownKeys = true }
    private val sessionMutex = Mutex()
    private val sendMutex = Mutex()
    private var session: DefaultClientWebSocketSession? = null
    private var closedByCaller = false

    private suspend fun safeSend(frame: Frame) {
        val ws = sessionMutex.withLock { session } ?: return
        sendMutex.withLock {
            try {
                ws.send(frame)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                KiraLog.w("GeminiLive", "send failed on closing socket: ${t::class.simpleName}")
            }
        }
    }

    private class SetupRefused(message: String) : Exception(message)

    /** The user's words so far this turn: Gemini sends input transcription in pieces. */
    private val userTranscript = StringBuilder()

    // Gemini's function response names the function it answers; the call's name is kept until then (#103).
    private val pendingCallLock = SimpleLock()
    private val pendingCallNames = mutableMapOf<String, String>()

    /** Gemini Live sends its JSON messages in binary frames; text frames are read the same way. */
    internal fun serverText(frame: Frame): String? = when (frame) {
        is Frame.Text -> frame.readText()
        is Frame.Binary -> frame.readBytes().decodeToString()
        else -> null
    }

    /** True for the `setupComplete` message, after which the client may send audio. */
    internal fun isSetupComplete(rawText: String): Boolean =
        runCatching { json.parseToJsonElement(rawText).jsonObject }.getOrNull()?.containsKey("setupComplete") == true

    internal fun parseServerMessage(rawText: String): List<VoiceEvent> {
        val obj = runCatching { json.parseToJsonElement(rawText).jsonObject }.getOrNull() ?: return emptyList()
        val events = mutableListOf<VoiceEvent>()
        // The user's turn ends when the model starts answering, is interrupted, or ends its turn.
        fun flushUserTranscript() {
            val text = userTranscript.toString().trim()
            userTranscript.setLength(0)
            if (text.isNotEmpty()) events += VoiceEvent.UserTranscriptDelta(text, isFinal = true)
        }
        val sc = obj["serverContent"] as? JsonObject
        (sc?.get("inputTranscription") as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull?.let { userTranscript.append(it) }
        if (sc?.get("interrupted")?.jsonPrimitive?.booleanOrNull == true) {
            // The barge-in comes first: what the user says now belongs after the reply they interrupted.
            events += VoiceEvent.UserSpeechStarted
            flushUserTranscript()
        }
        val modelTurn = sc?.get("modelTurn") as? JsonObject
        val outputText = (sc?.get("outputTranscription") as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
        if (modelTurn != null || !outputText.isNullOrEmpty()) flushUserTranscript()
        modelTurn?.get("parts")?.jsonArray.orEmpty().forEach { partEl ->
            val part = partEl as? JsonObject ?: return@forEach
            // With AUDIO output the spoken words come as outputTranscription; text parts are the model's thoughts.
            val inlineData = part["inlineData"] as? JsonObject
            val b64 = inlineData?.get("data")?.jsonPrimitive?.contentOrNull
            if (b64 != null) {
                runCatching { Base64.decode(b64) }.getOrNull()?.let { pcm ->
                    events += VoiceEvent.AssistantAudioChunk(PcmFrame(24_000, 1, pcm))
                }
            }
        }
        outputText?.takeIf { it.isNotEmpty() }?.let { events += VoiceEvent.AssistantTextDelta(it) }
        val turnComplete = sc?.get("turnComplete")?.jsonPrimitive?.booleanOrNull == true
        if (turnComplete) flushUserTranscript()
        (obj["usageMetadata"] as? JsonObject)?.let { u ->
            events += VoiceEvent.ProviderUsage(
                TokenUsage(
                    inputTokens = u["promptTokenCount"]?.jsonPrimitive?.longOrNull ?: 0L,
                    outputTokens = (u["responseTokenCount"]?.jsonPrimitive?.longOrNull ?: 0L) +
                        (u["thoughtsTokenCount"]?.jsonPrimitive?.longOrNull ?: 0L),
                ),
            )
        }
        if (turnComplete) events += VoiceEvent.TurnComplete
        (obj["toolCall"] as? JsonObject)?.get("functionCalls")?.jsonArray.orEmpty().forEach { fcEl ->
            val fc = fcEl as? JsonObject ?: return@forEach
            val id = fc["id"]?.jsonPrimitive?.contentOrNull ?: "gem_call"
            val name = fc["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val args = (fc["args"] as? JsonObject) ?: JsonObject(emptyMap())
            pendingCallLock.withLock { pendingCallNames[id] = name }
            events += VoiceEvent.ToolCallRequested(id, name, args)
        }
        return events
    }

    override fun connect(config: VoiceSessionConfig): Flow<VoiceEvent> = flow {
        val origin = Origin.parse(config.account.baseUrl) ?: run {
            emit(VoiceEvent.Failed(KiraError.InvalidRequest("invalid Gemini base URL")))
            return@flow
        }
        val wsScheme = if (origin.scheme == "http") "ws" else "wss"
        val wsUrl = "$wsScheme://${origin.host}:${origin.port}/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        KiraLog.i("GeminiLive", "connect model=${config.route.modelId} tools=${config.tools.size}")
        sessionMutex.withLock { closedByCaller = false }
        val client = broker.client(EgressPurpose.VOICE, origin)
        var attempt = 0
        while (true) {
            var activeWs: DefaultClientWebSocketSession? = null
            var shouldReconnect = false
            try {
                val ws = client.webSocketSession(wsUrl) {
                    header("x-goog-api-key", config.ephemeralSecret)
                }
                activeWs = ws
                val modelPath = if (config.route.modelId.startsWith("models/")) config.route.modelId else "models/${config.route.modelId}"
                ws.send(
                    Frame.Text(
                        buildJsonObject {
                            put("setup", buildJsonObject {
                                put("model", modelPath)
                                put("generationConfig", buildJsonObject {
                                    put("responseModalities", JsonArray(listOf(JsonPrimitive("AUDIO"))))
                                })
                                put("systemInstruction", buildJsonObject {
                                    put("parts", JsonArray(listOf(buildJsonObject { put("text", config.instructions) })))
                                })
                                // Captions for both sides: the user's speech and the model's spoken answer.
                                put("inputAudioTranscription", JsonObject(emptyMap()))
                                put("outputAudioTranscription", JsonObject(emptyMap()))
                                if (config.tools.isNotEmpty()) put("tools", VoiceToolDeclarations.geminiLive(config.tools))
                            })
                        }.toString(),
                    ),
                )
                // The client must wait for setupComplete before sending anything else, so audio is accepted only after.
                var ready = false
                for (frame in ws.incoming) {
                    val text = serverText(frame) ?: continue
                    if (isSetupComplete(text)) {
                        ready = true
                        break
                    }
                }
                if (!ready) {
                    // The server's close reason says why (an unknown model, a refused key), so it travels with the error.
                    val reason = runCatching { ws.closeReason.await() }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                    KiraLog.e("GeminiLive", "setup refused model=${config.route.modelId} code=${reason?.code} reason=${reason?.message.orEmpty()}")
                    throw SetupRefused("Gemini Live closed before setupComplete: ${reason?.code} ${reason?.message.orEmpty()}".trim())
                }
                KiraLog.i("GeminiLive", "setupComplete model=${config.route.modelId}")
                userTranscript.setLength(0)
                pendingCallLock.withLock { pendingCallNames.clear() }
                sessionMutex.withLock { session = ws }
                emit(VoiceEvent.Connected(sessionId = "gem-live", dialect = dialectName))
                for (frame in ws.incoming) {
                    val text = serverText(frame) ?: continue
                    parseServerMessage(text).forEach { ev ->
                        if (ev is VoiceEvent.TurnComplete || ev is VoiceEvent.AssistantAudioChunk) {
                            attempt = 0
                        }
                        emit(ev)
                    }
                }
                val closeReason = runCatching { ws.closeReason.await() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                if (closeReason != null) {
                    KiraLog.i("GeminiLive", "socket closed model=${config.route.modelId} code=${closeReason.code} reason=${closeReason.message}")
                }
                val wasClosed = sessionMutex.withLock {
                    if (session === activeWs) session = null
                    closedByCaller
                }
                if (wasClosed || attempt >= maxReconnectAttempts) {
                    emit(VoiceEvent.Ended("closed"))
                    return@flow
                }
                shouldReconnect = true
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                KiraLog.e("GeminiLive", "transport error model=${config.route.modelId} attempt=$attempt", t)
                val wasClosed = sessionMutex.withLock {
                    if (session === activeWs) session = null
                    closedByCaller
                }
                if (wasClosed || t is SetupRefused || attempt >= maxReconnectAttempts) {
                    emit(VoiceEvent.Failed(if (t is SetupRefused) KiraError.ProviderUnavailable(t.message) else t.toKiraError()))
                    return@flow
                }
                shouldReconnect = true
            } finally {
                pendingCallLock.withLock { pendingCallNames.clear() }
                withContext(NonCancellable) {
                    val toClose = sessionMutex.withLock {
                        if (session === activeWs) session = null
                        activeWs
                    }
                    runCatching { toClose?.close() }
                }
            }
            if (shouldReconnect) {
                attempt++
                emit(VoiceEvent.Reconnecting(attempt))
                delay(reconnectBaseDelayMs * attempt)
            }
        }
    }

    override suspend fun sendAudio(frame: PcmFrame) {
        safeSend(
            Frame.Text(
                buildJsonObject {
                    // `audio` replaces the deprecated `mediaChunks` (Live API reference, 2026-12-01).
                    put("realtimeInput", buildJsonObject {
                        put("audio", buildJsonObject {
                            put("mimeType", "audio/pcm;rate=${frame.sampleRateHz}")
                            put("data", Base64.encode(frame.pcm16Le))
                        })
                    })
                }.toString(),
            ),
        )
    }

    override suspend fun sendToolResult(callId: String, outputJson: String) {
        safeSend(
            Frame.Text(
                buildJsonObject {
                    put("toolResponse", buildJsonObject {
                        put("functionResponses", JsonArray(listOf(buildJsonObject {
                            put("id", callId)
                            pendingCallLock.withLock { pendingCallNames.remove(callId) }?.let { put("name", it) }
                            put("response", buildJsonObject { put("output", outputJson) })
                        })))
                    })
                }.toString(),
            ),
        )
    }

    override suspend fun cancelResponse() {
        // Gemini Live cancels its response server-side on barge-in (emitting `serverContent.interrupted = true`).
        // Sending an unknown top-level field (such as OpenAI's `{"type":"response.cancel"}`) causes Gemini Live
        // to close the WebSocket with 1007 Invalid JSON payload.
    }

    override suspend fun truncateAssistantItem(itemId: String, playedMillis: Long) {
        // Gemini Live handles barge-in server-side on incoming user audio frames.
    }

    override suspend fun updateInstructions(instructions: String) {
        safeSend(
            Frame.Text(
                buildJsonObject {
                    put("clientContent", buildJsonObject {
                        put("turns", JsonArray(listOf(buildJsonObject {
                            put("role", "user")
                            put("parts", JsonArray(listOf(buildJsonObject { put("text", "[System update] $instructions") })))
                        })))
                        put("turnComplete", false)
                    })
                }.toString(),
            ),
        )
    }

    override suspend fun close() {
        val ws = sessionMutex.withLock {
            closedByCaller = true
            session.also { session = null }
        }
        pendingCallLock.withLock { pendingCallNames.clear() }
        ws?.close()
    }
}

/** Kira tools in each live provider's own declaration format (L-06, AT-LIVE-04, #103). */
internal object VoiceToolDeclarations {
    /** OpenAI Realtime `session.tools`: flat function entries with a JSON Schema. */
    fun openAiRealtime(tools: List<ToolDefinition>): JsonArray = JsonArray(
        tools.map { tool ->
            buildJsonObject {
                put("type", "function")
                put("name", tool.name)
                put("description", tool.description)
                put("parameters", tool.inputSchema)
            }
        },
    )

    /** Gemini Live `setup.tools`: one entry of function declarations, in the OpenAPI subset Gemini accepts. */
    fun geminiLive(tools: List<ToolDefinition>): JsonArray = JsonArray(
        listOf(
            buildJsonObject {
                put(
                    "functionDeclarations",
                    JsonArray(
                        tools.map { tool ->
                            buildJsonObject {
                                put("name", tool.name)
                                put("description", tool.description)
                                val sanitized = geminiSchema(tool.inputSchema, isRoot = true) as? JsonObject
                                val hasProps = (sanitized?.get("properties") as? JsonObject)?.isNotEmpty() == true
                                if (sanitized != null && hasProps) {
                                    put("parameters", sanitized)
                                }
                            }
                        },
                    ),
                )
            },
        ),
    )

    private val UNSUPPORTED_KEYS = setOf(
        "\$schema", "\$defs", "definitions", "\$id", "additionalProperties",
        "default", "examples", "title", "const", "exclusiveMinimum", "exclusiveMaximum",
    )

    // Gemini refuses unsupported JSON Schema keywords and any OBJECT schema with empty/missing properties.
    private fun geminiSchema(element: JsonElement, isRoot: Boolean = false): JsonElement = when (element) {
        is JsonObject -> {
            val filtered = buildMap<String, JsonElement> {
                element.forEach { (k, v) ->
                    if (k in UNSUPPORTED_KEYS) return@forEach
                    if (k == "type" && v is JsonArray) {
                        val types = v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        val nonNull = types.firstOrNull { !it.equals("null", ignoreCase = true) } ?: "string"
                        put("type", JsonPrimitive(nonNull))
                        if (types.any { it.equals("null", ignoreCase = true) }) {
                            put("nullable", JsonPrimitive(true))
                        }
                        return@forEach
                    }
                    if (k == "properties" && v is JsonObject) {
                        if (v.isEmpty()) return@forEach
                        // Keys inside "properties" are parameter names (e.g. "title", "default"), not schema keywords.
                        put(k, JsonObject(v.mapValues { (_, propSchema) -> geminiSchema(propSchema, isRoot = false) }))
                        return@forEach
                    }
                    put(k, geminiSchema(v, isRoot = false))
                }
            }.toMutableMap()
            val propsObj = filtered["properties"] as? JsonObject
            val reqArr = filtered["required"] as? JsonArray
            if (reqArr != null) {
                val validReq = reqArr.filter { reqEl ->
                    val name = (reqEl as? JsonPrimitive)?.contentOrNull
                    name != null && propsObj?.containsKey(name) == true
                }
                if (validReq.isEmpty()) filtered.remove("required")
                else filtered["required"] = JsonArray(validReq)
            }
            val typeName = (filtered["type"] as? JsonPrimitive)?.contentOrNull
            val hasProps = propsObj?.isNotEmpty() == true
            if (!isRoot && typeName.equals("object", ignoreCase = true) && !hasProps) {
                filtered.remove("required")
                JsonObject(filtered + ("type" to JsonPrimitive("string")))
            } else {
                JsonObject(filtered)
            }
        }
        is JsonArray -> JsonArray(element.map { geminiSchema(it, isRoot = false) })
        else -> element
    }
}
