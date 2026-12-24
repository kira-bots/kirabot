package dev.kira.domain.tools.daemon

import kotlinx.serialization.Serializable

/** Controls whether agent turns execute on a paired `kira-daemon` VPS or locally on device. */
enum class TurnExecutionMode(val wire: String) {
    /** Run on the paired Workspace Daemon whenever online; fall back per [OfflineFallbackPolicy]. */
    AUTO_DAEMON("auto_daemon"),

    /** Offload multi-step, tool-heavy, or long turns to VPS daemon; keep quick chat turns instant on phone. */
    SMART_OFFLOAD("smart_offload"),

    /** Never run LLM turns on a daemon — always execute 100% locally on device. */
    ON_DEVICE_ONLY("on_device_only"),
    ;

    companion object {
        fun fromWire(raw: String?, hasPairedDaemons: Boolean = false): TurnExecutionMode =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) }
                ?: if (hasPairedDaemons) AUTO_DAEMON else ON_DEVICE_ONLY
    }
}

/** What to do when a turn targets a daemon that is currently unreachable/offline. */
enum class OfflineFallbackPolicy(val wire: String) {
    AUTO_PHONE("auto_phone"),
    WAIT_OR_ASK("wait_or_ask"),
    ;

    companion object {
        fun fromWire(raw: String?): OfflineFallbackPolicy =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) } ?: AUTO_PHONE
    }
}

/** Controls whether chat messages remain cursor-synced on the paired daemon or purge after each offloaded turn. */
enum class ChatSyncPolicy(val wire: String) {
    KEEP_SYNCED("keep_synced"),
    EPHEMERAL_OFFLOAD("ephemeral_offload"),
    ;

    companion object {
        fun fromWire(raw: String?): ChatSyncPolicy =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) } ?: KEEP_SYNCED
    }
}

/** Controls when closed-app push notifications fire for backgrounded daemon turns. */
enum class BackgroundTurnNotifyPolicy(val wire: String) {
    EVERY_TURN("every_turn"),
    LONGER_THAN_N("longer_than_n"),
    APPROVALS_ERRORS_ONLY("approvals_errors_only"),
    ;

    companion object {
        fun fromWire(raw: String?): BackgroundTurnNotifyPolicy =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) } ?: EVERY_TURN
    }
}

/** Persisted user configuration for hybrid VPS daemon turn execution & incremental chat sync. */
data class ExecutionSyncSettings(
    val mode: TurnExecutionMode = TurnExecutionMode.AUTO_DAEMON,
    val primaryDaemonId: String? = null,
    val offlineFallback: OfflineFallbackPolicy = OfflineFallbackPolicy.AUTO_PHONE,
    val chatSyncPolicy: ChatSyncPolicy = ChatSyncPolicy.KEEP_SYNCED,
    val notifyPolicy: BackgroundTurnNotifyPolicy = BackgroundTurnNotifyPolicy.EVERY_TURN,
    val notifyThresholdSeconds: Int = 15,
) {
    companion object {
        const val KEY_MODE: String = "execution.mode"
        const val KEY_PRIMARY_DAEMON_ID: String = "execution.primary_daemon_id"
        const val KEY_OFFLINE_FALLBACK: String = "execution.offline_fallback"
        const val KEY_CHAT_SYNC_POLICY: String = "execution.chat_sync_policy"
        const val KEY_NOTIFY_POLICY: String = "execution.notify_policy"
        const val KEY_NOTIFY_THRESHOLD_SECS: String = "execution.notify_threshold_secs"
        const val KEY_CHAT_OVERRIDE_PREFIX: String = "execution.chat_override."
        const val KEY_SYNC_CURSOR_PREFIX: String = "sync.chat_cursor."

        const val CHAT_OVERRIDE_INHERIT: String = ""
        const val CHAT_OVERRIDE_ON_DEVICE: String = "on_device"
        const val CHAT_OVERRIDE_DAEMON_PREFIX: String = "daemon:"

        fun chatOverrideKey(chatId: String): String = "$KEY_CHAT_OVERRIDE_PREFIX$chatId"
        fun syncCursorKey(daemonId: String): String = "$KEY_SYNC_CURSOR_PREFIX$daemonId"
    }
}

/** Lightweight candidate descriptor for paired daemons when deciding turn placement. */
data class ExecutionDaemonCandidate(
    val id: String,
    val label: String,
    val enabled: Boolean,
    val online: Boolean,
    val supportsTurnOffload: Boolean,
    val supportsChatDeltaSync: Boolean,
)

/** Deterministic placement decision for an outgoing user turn. */
sealed interface TurnPlacementDecision {
    data object OnDevice : TurnPlacementDecision

    data class Daemon(
        val daemonId: String,
        val daemonLabel: String,
        val ephemeral: Boolean,
        val notifyPolicy: BackgroundTurnNotifyPolicy,
        val notifyThresholdSeconds: Int,
        val fallbackToPhoneOnError: Boolean,
    ) : TurnPlacementDecision

    data class WaitOrAsk(
        val daemonId: String?,
        val daemonLabel: String,
        val reason: String,
    ) : TurnPlacementDecision
}

/**
 * Pure, testable execution-placement resolver honoring global [ExecutionSyncSettings], optional
 * per-chat overrides (`inherit` / `on_device` / `daemon:<id>`), Smart Offload heuristics, and
 * [OfflineFallbackPolicy].
 */
object ExecutionPlacementResolver {
    private val QUICK_CHITCHAT = setOf(
        "hi", "hello", "hey", "ok", "okay", "thanks", "thank you", "thx", "yes", "no", "sure",
        "هاي", "اهلا", "مرحبا", "سلام", "شكرا", "تمام", "ماشي", "ايوه", "لا", "ازيك",
    )

    private val MULTI_STEP_SIGNALS = listOf(
        "browser", "browse", "tweet", "x.com", "website", "search", "research", "analyze",
        "report", "schedule", "daemon", "server", "shell", "command", "mcp", "github", "repo",
        "code", "build", "deploy", "audit", "compare", "write a", "step by step", "all ",
        "براوزر", "متصفح", "تويت", "اكس", "موقع", "ابحث", "حلل", "تقرير", "سيرفر", "ديمون",
        "جدول", "سجدجوال", "كود", "راجع", "قارن", "اكتب", "امسح", "نزل", "خش عل", "افتح",
    )

    fun resolve(
        settings: ExecutionSyncSettings,
        chatOverride: String?,
        daemons: List<ExecutionDaemonCandidate>,
        userText: String,
        hasAttachments: Boolean = false,
        hasActiveDaemonBrowser: Boolean = false,
        forceOnDevice: Boolean = false,
    ): TurnPlacementDecision {
        if (forceOnDevice) return TurnPlacementDecision.OnDevice
        // Local image/audio/PDF binary attachments currently stream directly from local encrypted blob store.
        if (hasAttachments) return TurnPlacementDecision.OnDevice

        val enabledDaemons = daemons.filter { it.enabled }
        val cleanOverride = chatOverride?.trim().orEmpty()
        if (cleanOverride.equals(ExecutionSyncSettings.CHAT_OVERRIDE_ON_DEVICE, ignoreCase = true)) {
            return TurnPlacementDecision.OnDevice
        }

        val overrideDaemonId = cleanOverride
            .takeIf { it.startsWith(ExecutionSyncSettings.CHAT_OVERRIDE_DAEMON_PREFIX) }
            ?.removePrefix(ExecutionSyncSettings.CHAT_OVERRIDE_DAEMON_PREFIX)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        val effectiveMode = if (overrideDaemonId != null) TurnExecutionMode.AUTO_DAEMON else settings.mode
        if (effectiveMode == TurnExecutionMode.ON_DEVICE_ONLY) {
            return TurnPlacementDecision.OnDevice
        }

        if (effectiveMode == TurnExecutionMode.SMART_OFFLOAD &&
            !shouldSmartOffload(userText, hasActiveDaemonBrowser)
        ) {
            return TurnPlacementDecision.OnDevice
        }

        if (enabledDaemons.isEmpty()) {
            return TurnPlacementDecision.OnDevice
        }

        val preferredId = overrideDaemonId ?: settings.primaryDaemonId
        val target = preferredId?.let { id -> enabledDaemons.firstOrNull { it.id == id } }
            ?: enabledDaemons.firstOrNull { it.online && it.supportsTurnOffload }
            ?: enabledDaemons.firstOrNull { it.online }
            ?: enabledDaemons.firstOrNull()
            ?: return TurnPlacementDecision.OnDevice

        if (!target.online || !target.supportsTurnOffload) {
            val reason = if (!target.online) {
                "${target.label} is currently offline."
            } else {
                "${target.label} needs a daemon update to run offloaded turns."
            }
            return if (settings.offlineFallback == OfflineFallbackPolicy.WAIT_OR_ASK) {
                TurnPlacementDecision.WaitOrAsk(target.id, target.label, reason)
            } else {
                TurnPlacementDecision.OnDevice
            }
        }

        return TurnPlacementDecision.Daemon(
            daemonId = target.id,
            daemonLabel = target.label,
            ephemeral = settings.chatSyncPolicy == ChatSyncPolicy.EPHEMERAL_OFFLOAD,
            notifyPolicy = settings.notifyPolicy,
            notifyThresholdSeconds = settings.notifyThresholdSeconds.coerceIn(5, 300),
            fallbackToPhoneOnError = settings.offlineFallback == OfflineFallbackPolicy.AUTO_PHONE,
        )
    }

    internal fun shouldSmartOffload(userText: String, hasActiveDaemonBrowser: Boolean): Boolean {
        if (hasActiveDaemonBrowser) return true
        val trimmed = userText.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase().trimEnd('.', '!', '?', '؟')
        if (lower in QUICK_CHITCHAT) return false
        if (trimmed.length >= 140) return true
        if (MULTI_STEP_SIGNALS.any { it in lower }) return true
        return false
    }
}

@Serializable
data class DaemonTurnUsageDto(
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cachedTokens: Long = 0L,
    val reasoningTokens: Long = 0L,
)

@Serializable
data class DaemonToolEventDto(
    val step: Int = 1,
    val tool: String = "",
    val callId: String = "",
    val ok: Boolean = true,
    val durationMs: Long = 0L,
    val argsPreview: String = "",
    val summary: String = "",
)

@Serializable
data class SyncedChatMessageDto(
    val cursor: Long = 0L,
    val spaceId: String,
    val chatId: String,
    val messageId: String,
    val clientMsgId: String? = null,
    val role: String,
    val text: String,
    val state: String = "complete",
    val parentId: String? = null,
    val modelId: String? = null,
    val providerLabel: String? = null,
    val turnId: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val usageJson: String? = null,
    val steps: Int? = null,
    val toolEventsJson: String? = null,
    val pausedReason: String? = null,
    val canContinue: Boolean = false,
)

@Serializable
data class DaemonTurnDeltaDto(
    val seq: Long = 0L,
    val kind: String = "",
    val text: String? = null,
    val toolName: String? = null,
    val callId: String? = null,
    val argsJson: String? = null,
    val ok: Boolean? = null,
    val summary: String? = null,
    val durationMs: Long? = null,
    val browserUrl: String? = null,
    val browserTitle: String? = null,
    val browserClosed: Boolean? = null,
)

@Serializable
data class DaemonTurnPollDto(
    val turnId: String = "",
    val status: String = "running",
    val finished: Boolean = false,
    val modelId: String? = null,
    val steps: Int = 1,
    val lastDeltaSeq: Long = 0L,
    val deltas: List<DaemonTurnDeltaDto> = emptyList(),
    val replyText: String = "",
    val thinkingText: String = "",
    val usage: DaemonTurnUsageDto? = null,
    val toolEvents: List<DaemonToolEventDto> = emptyList(),
    val error: String? = null,
    val pausedReason: String? = null,
    val canContinue: Boolean = false,
    val elapsedMs: Long = 0L,
)

@Serializable
data class ProvisionedDaemonProviderDto(
    val grantId: String = "",
    val label: String = "",
    val providerKey: String = "",
    val createdAt: Long = 0L,
    val expiresAt: Long? = null,
)
