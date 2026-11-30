package dev.kira.domain.providers

import dev.kira.core.model.ChatId
import dev.kira.core.model.SpaceId

/**
 * A model call made outside the chat turn itself, such as the context planner or memory extraction. It is
 * billed like the turn, so its usage goes to the same ledger, cost meters and budgets (T-R1-PROV-07, AT-TOK-05).
 * [usage] is null when the provider reported none.
 */
data class BackgroundCall(
    val purpose: String,
    val route: ResolvedRoute,
    val usage: TokenUsage?,
    val chatId: ChatId? = null,
    val spaceId: SpaceId? = null,
)

/** Receives [BackgroundCall]s. The app records them in the usage ledger. */
fun interface BackgroundUsageSink {
    suspend fun record(call: BackgroundCall)
}
