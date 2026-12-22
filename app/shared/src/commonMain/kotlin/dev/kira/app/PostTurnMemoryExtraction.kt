package dev.kira.app

import dev.kira.app.di.KiraRuntime
import dev.kira.core.database.toModel
import dev.kira.core.model.ChatId
import dev.kira.core.model.KiraError
import dev.kira.core.model.MessageId
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.domain.memory.ExtractionOutcome
import dev.kira.domain.memory.UserTurnSample
import dev.kira.domain.providers.DecisionProfile
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ResolvedRoute
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Automatic memory after each turn (T-R1-MEM-02, ADR-015). A turn starts a [debounceMillis] window for its chat;
 * when the window closes without another turn, one Fast-route call reads the user's messages since the last
 * extraction. [dev.kira.domain.memory.AutomaticMemoryExtractor] then saves only what the user stated, verified
 * against a quote, with sensitive items held for confirmation. Assistant text is never read.
 *
 * A failed call is retried once after [retryMillis] and then skipped, so memory never blocks chat. The position
 * is stored per chat, so messages from a run that ended before its window closed are read after the next turn.
 */
class PostTurnMemoryExtraction(
    private val runtime: KiraRuntime,
    private val scope: CoroutineScope,
    private val debounceMillis: Long = DEBOUNCE_MILLIS,
    private val retryMillis: Long = RETRY_MILLIS,
    /** Called after a window that saved or proposed at least one memory. */
    private val onSaved: () -> Unit = {},
) {
    private val lock = Mutex()
    private val windows = mutableMapOf<String, Job>()
    /** (accountId, modelId) pairs whose profile-substituted extraction model was refused; guarded by [lock]. */
    private val refusedExtractionModels = mutableSetOf<Pair<String, String>>()

    /** Why the last extraction call failed (chat id and error), for diagnostics; held in memory only. */
    @Volatile
    var lastFailure: String? = null
        private set

    /** What the last successful window did with its candidates, as counts only (for example "applied 2, unverified_quote 3"). */
    @Volatile
    var lastOutcomes: String? = null
        private set

    /** The last window's rejected candidates, kept in memory only, for the memory eval to say why a fact was dropped. */
    @Volatile
    var lastRejected: List<ExtractionOutcome.Rejected> = emptyList()
        private set

    /** The last chat whose unread window was skipped after its retry also failed, so its turns were not read. */
    @Volatile
    var lastSkipped: String? = null
        private set

    /**
     * Starts or restarts [chatId]'s window. The Space is read when the window runs, not here: the chat can be moved
     * to another Space meanwhile, and its messages are then read under that Space's memory policy (#129).
     */
    fun schedule(chatId: ChatId) {
        scope.launch {
            lock.withLock {
                windows.remove(chatId.value)?.cancel()
                windows[chatId.value] = scope.launch {
                    delay(debounceMillis)
                    extractWithRetry(chatId)
                }
            }
        }
    }

    private suspend fun extractWithRetry(chatId: ChatId) {
        val first = extractOnceResult(chatId)
        if (first == ExtractAttempt.DONE) return
        if (first == ExtractAttempt.OFFLINE_DEFER) return
        delay(retryMillis)
        val second = extractOnceResult(chatId)
        if (second == ExtractAttempt.FAILED) {
            lastSkipped = chatId.value
            skipTo(chatId, lastUserMessage(chatId))
        }
    }

    private enum class ExtractAttempt { DONE, FAILED, OFFLINE_DEFER }

    /** One extraction call. False only when the model call failed and may be retried. */
    internal suspend fun extractOnce(chatId: ChatId): Boolean =
        extractOnceResult(chatId) == ExtractAttempt.DONE

    private suspend fun extractOnceResult(chatId: ChatId): ExtractAttempt {
        val store = runtime.store
        val chat = store.chats.get(chatId.value) ?: return ExtractAttempt.DONE
        if (chat.incognito != 0L || runtime.memoryService.isLearningPaused()) {
            return ExtractAttempt.DONE
        }
        val spaceId = SpaceId(chat.space_id)
        val turns = unreadUserTurns(chatId)
        if (turns.isEmpty()) return ExtractAttempt.DONE
        // Without a usable route the position stays put, so these messages are read once one is configured.
        val fastRoute = (runtime.routeSelector.select(ModelRole.FAST) as? Outcome.Success)?.value ?: return ExtractAttempt.DONE
        val port = (runtime.dialects.requirePort(fastRoute.account.dialect) as? Outcome.Success)?.value ?: return ExtractAttempt.DONE
        val route = extractionRoute(fastRoute, port.decisionProfile)
        val substituted = route.route.modelId != fastRoute.route.modelId
        val result = runtime.automaticExtractor(port).extractAfterTurn(
            spaceId = spaceId,
            route = route,
            userTurns = turns,
            chatIncognito = chat.incognito != 0L,
            memoryPaused = runtime.memoryService.isLearningPaused(),
            chatId = chatId,
            triggerMessageId = MessageId(turns.last().messageId),
        )
        return when (result) {
            is Outcome.Failure -> {
                if (substituted && (result.error is KiraError.InvalidRequest || result.error is KiraError.ProviderUnavailable)) {
                    lock.withLock { refusedExtractionModels += fastRoute.account.id.value to route.route.modelId }
                }
                lastFailure = "${chatId.value}: ${result.error.messageKey}" + result.error.detail?.let { " ($it)" }.orEmpty()
                if (result.error is KiraError.Network) ExtractAttempt.OFFLINE_DEFER else ExtractAttempt.FAILED
            }
            is Outcome.Success -> {
                skipTo(chatId, turns.last().messageId)
                // A blocked credential or a sensitive fact the user turned off is never held, even here.
                lastRejected = result.value.filterIsInstance<ExtractionOutcome.Rejected>()
                    .filter { it.reason != "credential_blocked" && it.reason != "sensitive_disabled" }
                lastOutcomes = result.value
                    .groupingBy { if (it is ExtractionOutcome.Rejected) it.reason else "applied" }
                    .eachCount().entries.sortedBy { it.key }.joinToString { "${it.key} ${it.value}" }
                    .ifEmpty { "no candidates" }
                if (result.value.any { it is ExtractionOutcome.Applied }) onSaved()
                ExtractAttempt.DONE
            }
        }
    }

    /**
     * Resolves the extraction route using [DecisionProfile.extractionModel] when no explicit [ModelRole.FAST] route
     * is configured and the substituted model has not been refused on this account.
     */
    private suspend fun extractionRoute(fastRoute: ResolvedRoute, profile: DecisionProfile): ResolvedRoute {
        if (fastRoute.route.role == ModelRole.FAST) return fastRoute
        val preferred = profile.extractionModel ?: return fastRoute
        if (preferred == fastRoute.route.modelId) return fastRoute
        val refused = lock.withLock { (fastRoute.account.id.value to preferred) in refusedExtractionModels }
        return if (refused) fastRoute else runtime.routeSelector.withModel(fastRoute, preferred)
    }

    private fun unreadUserTurns(chatId: ChatId): List<UserTurnSample> {
        val store = runtime.store
        val messages = store.messages.list(chatId.value)
        val read = store.settings.get(positionKey(chatId))?.let { id -> messages.indexOfFirst { it.id == id } } ?: -1
        return messages.drop(read + 1)
            .filter { msg ->
                msg.role == "user" && !isSyntheticClientMsgId(msg.client_msg_id)
            }
            .map { UserTurnSample(it.id, it.toModel(store.messages.parts(it.id)).text) }
            .filter { sample ->
                sample.text.isNotBlank() &&
                    !sample.text.startsWith("Branched thread context:") &&
                    !sample.text.startsWith("[[kira-schedule|")
            }
    }

    private fun lastUserMessage(chatId: ChatId): String? =
        runtime.store.messages.list(chatId.value).lastOrNull {
            it.role == "user" && !isSyntheticClientMsgId(it.client_msg_id)
        }?.id

    private fun skipTo(chatId: ChatId, messageId: String?) {
        if (messageId != null) runtime.store.settings.putQuiet(positionKey(chatId), messageId)
    }

    companion object {
        const val DEBOUNCE_MILLIS: Long = 20_000
        const val RETRY_MILLIS: Long = 60_000
        const val POSITION_PREFIX: String = "memory.extracted."

        fun positionKey(chatId: ChatId): String = POSITION_PREFIX + chatId.value

        /** Excludes AI-generated spawn prompts, daemon relays, and schedule cards from user memory extraction. */
        internal fun isSyntheticClientMsgId(clientMsgId: String?): Boolean {
            val id = clientMsgId?.trim().orEmpty()
            return id.startsWith("spawn-init:") ||
                id.startsWith("relay:") ||
                id.startsWith("daemon-event:")
        }
    }
}
