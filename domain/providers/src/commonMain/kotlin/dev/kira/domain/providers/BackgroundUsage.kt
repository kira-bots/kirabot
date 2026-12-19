package dev.kira.domain.providers

import dev.kira.core.model.ChatId
import dev.kira.core.model.MessageId
import dev.kira.core.model.SpaceId

/**
 * A model call made outside the chat turn itself, such as the context planner, decision router, web grounding,
 * embeddings, or memory extraction. It is billed like the turn, so its usage goes to the same ledger, cost meters,
 * budgets, and per-message cost breakdown (T-R1-PROV-07, AT-TOK-05).
 * [usage] is null when the provider reported none.
 */
data class BackgroundCall(
    val purpose: String,
    val route: ResolvedRoute,
    val usage: TokenUsage?,
    val chatId: ChatId? = null,
    val spaceId: SpaceId? = null,
    val triggerMessageId: MessageId? = null,
    val latencyMs: Long = 0L,
    val costMicrosOverride: Long? = null,
)

/** Receives [BackgroundCall]s. The app records them in the usage ledger. */
fun interface BackgroundUsageSink {
    suspend fun record(call: BackgroundCall)
}
