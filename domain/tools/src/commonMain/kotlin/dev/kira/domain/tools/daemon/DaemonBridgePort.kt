package dev.kira.domain.tools.daemon

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class DaemonHostInfo(
    val nodeId: String,
    val label: String,
    val version: String,
    val osArch: String,
    val spkiSha256: String,
    val hostPubkeyHex: String,
    val status: String,
    val capabilities: Set<String> = emptySet(),
    val detectedServices: List<String> = emptyList(),
)

@Serializable
data class DaemonEventRecord(
    val seq: Long,
    val kind: String,
    val runId: String? = null,
    val chatId: String? = null,
    val payloadJson: String = "{}",
    val createdAt: Long = 0L,
    val pushDelivered: Boolean = false,
)

@Serializable
data class DaemonOtaRequest(
    val targetVersion: String,
    val artifactUrl: String,
    val expectedSha256: String,
    val releaseSignatureHex: String,
)

/**
 * Domain SPI for communicating with paired `kira-daemon` companion servers over SPKI-pinned TLS + Ed25519
 * (hosting 24/7 routines, universal `stdio`/SSE MCP servers, Tier 2 authenticated browser, and E2EE sync).
 */
interface DaemonBridgePort {
    val supported: Boolean

    suspend fun health(daemonId: String): Outcome<DaemonHostInfo>

    suspend fun callRpc(daemonId: String, method: String, params: JsonObject): Outcome<JsonObject>

    suspend fun pollEvents(daemonId: String, afterSeq: Long, limit: Int = 200): Outcome<List<DaemonEventRecord>>

    suspend fun requestOtaUpdate(daemonId: String, request: DaemonOtaRequest): Outcome<String>

    object Unsupported : DaemonBridgePort {
        override val supported: Boolean = false

        override suspend fun health(daemonId: String): Outcome<DaemonHostInfo> =
            Outcome.Failure(KiraError.Policy("Daemon bridge not configured"))

        override suspend fun callRpc(daemonId: String, method: String, params: JsonObject): Outcome<JsonObject> =
            Outcome.Failure(KiraError.Policy("Daemon bridge not configured"))

        override suspend fun pollEvents(daemonId: String, afterSeq: Long, limit: Int): Outcome<List<DaemonEventRecord>> =
            Outcome.Failure(KiraError.Policy("Daemon bridge not configured"))

        override suspend fun requestOtaUpdate(daemonId: String, request: DaemonOtaRequest): Outcome<String> =
            Outcome.Failure(KiraError.Policy("Daemon bridge not configured"))
    }
}
