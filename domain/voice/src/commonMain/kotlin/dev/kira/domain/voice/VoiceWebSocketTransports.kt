package dev.kira.domain.voice

import dev.kira.core.model.KiraError
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EgressPurpose
import dev.kira.core.net.Origin
import dev.kira.core.net.toKiraError
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * OpenAI Realtime WebSocket transport over [EgressBroker] (T-R1-VOICE-04, ADR-016).
 * Uses ONLY ephemeral client secrets (`ek_*`), `semantic_vad` by default, and `conversation.item.truncate` on barge-in.
 */
@OptIn(ExperimentalEncodingApi::class)
class OpenAiRealtimeTransport(private val broker: EgressBroker) : VoiceTransport {
    override val dialectName: String = "openai_realtime"
    private val json = Json { ignoreUnknownKeys = true }
    private var session: DefaultClientWebSocketSession? = null

    override fun connect(config: VoiceSessionConfig): Flow<VoiceEvent> = flow {
        if (config.ephemeralSecret.startsWith("sk-")) {
            emit(VoiceEvent.Failed(KiraError.Policy("long-lived API keys are forbidden on OpenAI Realtime WebSockets")))
            return@flow
        }
        val origin = Origin.parse(config.account.baseUrl) ?: run {
            emit(VoiceEvent.Failed(KiraError.InvalidRequest("invalid OpenAI base URL")))
            return@flow
        }
        val wsScheme = if (origin.scheme == "http") "ws" else "wss"
        val wsUrl = "$wsScheme://${origin.host}:${origin.port}/v1/realtime?model=${config.route.modelId}"
        val client = broker.client(EgressPurpose.VOICE, origin)
        try {
            val ws = client.webSocketSession(wsUrl) {
                header(HttpHeaders.Authorization, "Bearer ${config.ephemeralSecret}")
                header("OpenAI-Beta", "realtime=v1")
            }
            session = ws
            // Send initial session.update with semantic_vad and instructions
            ws.send(
                Frame.Text(
                    buildJsonObject {
                        put("type", "session.update")
                        put("session", buildJsonObject {
                            put("instructions", config.instructions)
                            put("voice", config.voiceName)
                            put("input_audio_format", "pcm16")
                            put("output_audio_format", "pcm16")
                            put("turn_detection", buildJsonObject { put("type", "semantic_vad") })
                        })
                    }.toString(),
                ),
            )
            emit(VoiceEvent.Connected(sessionId = "oai-rt", dialect = dialectName))
            for (frame in ws.incoming) {
                if (frame !is Frame.Text) continue
                val obj = runCatching { json.parseToJsonElement(frame.readText()).jsonObject }.getOrNull() ?: continue
                when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                    "response.audio.delta" -> {
                        val b64 = obj["delta"]?.jsonPrimitive?.contentOrNull ?: continue
                        val pcm = runCatching { Base64.decode(b64) }.getOrNull() ?: continue
                        emit(VoiceEvent.AssistantAudioChunk(PcmFrame(24_000, 1, pcm), itemId = obj["item_id"]?.jsonPrimitive?.contentOrNull))
                    }
                    "response.audio_transcript.delta", "response.text.delta" -> {
                        val delta = obj["delta"]?.jsonPrimitive?.contentOrNull
                        if (!delta.isNullOrEmpty()) emit(VoiceEvent.AssistantTextDelta(delta, obj["item_id"]?.jsonPrimitive?.contentOrNull))
                    }
                    "conversation.item.input_audio_transcription.completed" -> {
                        val text = obj["transcript"]?.jsonPrimitive?.contentOrNull
                        if (!text.isNullOrEmpty()) emit(VoiceEvent.UserTranscriptDelta(text, isFinal = true))
                    }
                    "response.function_call_arguments.done" -> {
                        val callId = obj["call_id"]?.jsonPrimitive?.contentOrNull ?: continue
                        val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: continue
                        val args = runCatching { json.parseToJsonElement(obj["arguments"]?.jsonPrimitive?.contentOrNull ?: "{}").jsonObject }
                            .getOrDefault(JsonObject(emptyMap()))
                        emit(VoiceEvent.ToolCallRequested(callId, name, args))
                    }
                    "error" -> {
                        val msg = (obj["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: "realtime error"
                        emit(VoiceEvent.Failed(KiraError.ProviderUnavailable(msg)))
                    }
                }
            }
            emit(VoiceEvent.Ended("closed"))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            emit(VoiceEvent.Failed(t.toKiraError()))
        } finally {
            session = null
        }
    }

    override suspend fun sendAudio(frame: PcmFrame) {
        val ws = session ?: return
        ws.send(
            Frame.Text(
                buildJsonObject {
                    put("type", "input_audio_buffer.append")
                    put("audio", Base64.encode(frame.pcm16Le))
                }.toString(),
            ),
        )
    }

    override suspend fun sendToolResult(callId: String, outputJson: String) {
        val ws = session ?: return
        ws.send(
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
        ws.send(Frame.Text("""{"type":"response.create"}"""))
    }

    override suspend fun truncateAssistantItem(itemId: String, playedMillis: Long) {
        val ws = session ?: return
        ws.send(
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
        val ws = session ?: return
        ws.send(
            Frame.Text(
                buildJsonObject {
                    put("type", "session.update")
                    put("session", buildJsonObject { put("instructions", instructions) })
                }.toString(),
            ),
        )
    }

    override suspend fun close() {
        session?.close()
        session = null
    }
}

/**
 * Gemini Live (`BidiGenerateContent`) WebSocket transport over [EgressBroker] (T-R1-VOICE-04, ADR-016).
 */
@OptIn(ExperimentalEncodingApi::class)
class GeminiLiveTransport(private val broker: EgressBroker) : VoiceTransport {
    override val dialectName: String = "gemini_live"
    private val json = Json { ignoreUnknownKeys = true }
    private var session: DefaultClientWebSocketSession? = null

    override fun connect(config: VoiceSessionConfig): Flow<VoiceEvent> = flow {
        val origin = Origin.parse(config.account.baseUrl) ?: run {
            emit(VoiceEvent.Failed(KiraError.InvalidRequest("invalid Gemini base URL")))
            return@flow
        }
        val wsScheme = if (origin.scheme == "http") "ws" else "wss"
        val wsUrl = "$wsScheme://${origin.host}:${origin.port}/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        val client = broker.client(EgressPurpose.VOICE, origin)
        try {
            val ws = client.webSocketSession(wsUrl) {
                header("x-goog-api-key", config.ephemeralSecret)
            }
            session = ws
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
                        })
                    }.toString(),
                ),
            )
            emit(VoiceEvent.Connected(sessionId = "gem-live", dialect = dialectName))
            for (frame in ws.incoming) {
                if (frame !is Frame.Text) continue
                val obj = runCatching { json.parseToJsonElement(frame.readText()).jsonObject }.getOrNull() ?: continue
                val sc = obj["serverContent"] as? JsonObject
                val modelTurn = sc?.get("modelTurn") as? JsonObject
                modelTurn?.get("parts")?.jsonArray.orEmpty().forEach { partEl ->
                    val part = partEl as? JsonObject ?: return@forEach
                    part["text"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let {
                        emit(VoiceEvent.AssistantTextDelta(it))
                    }
                    val inlineData = part["inlineData"] as? JsonObject
                    val b64 = inlineData?.get("data")?.jsonPrimitive?.contentOrNull
                    if (b64 != null) {
                        runCatching { Base64.decode(b64) }.getOrNull()?.let { pcm ->
                            emit(VoiceEvent.AssistantAudioChunk(PcmFrame(24_000, 1, pcm)))
                        }
                    }
                }
                (obj["toolCall"] as? JsonObject)?.get("functionCalls")?.jsonArray.orEmpty().forEach { fcEl ->
                    val fc = fcEl as? JsonObject ?: return@forEach
                    val id = fc["id"]?.jsonPrimitive?.contentOrNull ?: "gem_call"
                    val name = fc["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val args = (fc["args"] as? JsonObject) ?: JsonObject(emptyMap())
                    emit(VoiceEvent.ToolCallRequested(id, name, args))
                }
            }
            emit(VoiceEvent.Ended("closed"))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            emit(VoiceEvent.Failed(t.toKiraError()))
        } finally {
            session = null
        }
    }

    override suspend fun sendAudio(frame: PcmFrame) {
        val ws = session ?: return
        ws.send(
            Frame.Text(
                buildJsonObject {
                    put("realtimeInput", buildJsonObject {
                        put("mediaChunks", JsonArray(listOf(buildJsonObject {
                            put("mimeType", "audio/pcm;rate=${frame.sampleRateHz}")
                            put("data", Base64.encode(frame.pcm16Le))
                        })))
                    })
                }.toString(),
            ),
        )
    }

    override suspend fun sendToolResult(callId: String, outputJson: String) {
        val ws = session ?: return
        ws.send(
            Frame.Text(
                buildJsonObject {
                    put("toolResponse", buildJsonObject {
                        put("functionResponses", JsonArray(listOf(buildJsonObject {
                            put("id", callId)
                            put("response", buildJsonObject { put("output", outputJson) })
                        })))
                    })
                }.toString(),
            ),
        )
    }

    override suspend fun truncateAssistantItem(itemId: String, playedMillis: Long) {
        // Gemini Live handles barge-in server-side on incoming user audio frames.
    }

    override suspend fun updateInstructions(instructions: String) {
        val ws = session ?: return
        ws.send(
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
        session?.close()
        session = null
    }
}
