package dev.kira.app

import androidx.compose.runtime.Immutable
import dev.kira.ui.settings.SettingsSection

/** Typed navigation destinations for the Kira R1 app shell (T-R1-UI-03, UI plan §4). */
@Immutable
sealed interface KiraRoute {
    /** [focusMessageId] is the message a search hit opened; [spaceId] switches space when deep-linking from notifications. */
    @Immutable
    data class Chat(val chatId: String? = null, val focusMessageId: String? = null, val spaceId: String? = null) : KiraRoute
    /** Dedicated full-screen Chats & Threads directory tab. */
    @Immutable
    data object Chats : KiraRoute
    @Immutable
    data class Search(val initialQuery: String = "") : KiraRoute
    @Immutable
    data object Memory : KiraRoute
    @Immutable
    data class Machines(val machineId: String? = null, val threadId: String? = null) : KiraRoute
    @Immutable
    data object Voice : KiraRoute
    @Immutable
    data object Mcp : KiraRoute
    @Immutable
    data class Inbox(
        val reminderId: String? = null,
        val action: String? = null,
        val snoozeMinutes: Long? = null,
    ) : KiraRoute
    @Immutable
    data object Settings : KiraRoute
    /** Drill-down sub-screen inside grouped Settings. */
    @Immutable
    data class SettingsSectionRoute(val section: SettingsSection) : KiraRoute
    @Immutable
    data object Onboarding : KiraRoute
    @Immutable
    data object Gallery : KiraRoute
}

enum class KiraTopTab(val route: KiraRoute, val tag: String) {
    CHAT(KiraRoute.Chat(), "nav.chat"),
    CHATS(KiraRoute.Chats, "nav.threads"),
    SEARCH(KiraRoute.Search(), "nav.search"),
    MEMORY(KiraRoute.Memory, "nav.memory"),
    MACHINES(KiraRoute.Machines(), "nav.machines"),
    VOICE(KiraRoute.Voice, "nav.voice"),
    INBOX(KiraRoute.Inbox(), "nav.inbox"),
    SETTINGS(KiraRoute.Settings, "nav.settings"),
}

/**
 * Parses `kira://` and `https://links.*` deep links into typed [KiraRoute] values (T-R1-UI-03, AT-UI-03, AT-NOTIFY-02).
 * Unknown paths safely fall back to [KiraRoute.Chat] with a user-visible notice.
 */
object DeepLinkRouter {
    @Immutable
    data class ResolvedLink(
        val route: KiraRoute,
        val notice: String? = null,
        val action: String? = null,
    )

    fun resolve(uri: String): ResolvedLink {
        val trimmed = uri.trim()
        val path = when {
            trimmed.startsWith("kira://") -> trimmed.removePrefix("kira://")
            trimmed.startsWith("https://") -> trimmed.substringAfter("://").substringAfter("/", "")
            else -> return ResolvedLink(KiraRoute.Chat(), "Unrecognized link; opened Home.")
        }
        val query = path.substringAfter("?", "")
        val queryAction = query.split("&")
            .firstOrNull { it.startsWith("action=") }
            ?.substringAfter("action=")
            ?.takeIf { it.isNotBlank() }
        val queryMinutes = query.split("&")
            .firstOrNull { it.startsWith("minutes=") }
            ?.substringAfter("minutes=")
            ?.toLongOrNull()
            ?.coerceIn(1L, 10_080L)
        val querySpace = query.split("&")
            .firstOrNull { it.startsWith("space=") }
            ?.substringAfter("space=")
            ?.takeIf { it.isNotBlank() }
        val segments = path.substringBefore("?").split("/").filter { it.isNotBlank() }
        return when (segments.firstOrNull()?.lowercase()) {
            null, "", "home" -> ResolvedLink(KiraRoute.Chat(spaceId = querySpace), action = "home")
            "chat" -> when (val sub = segments.getOrNull(1)) {
                null -> ResolvedLink(KiraRoute.Chat(spaceId = querySpace))
                "new" -> ResolvedLink(KiraRoute.Chat(spaceId = querySpace), action = "new")
                "home" -> ResolvedLink(KiraRoute.Chat(spaceId = querySpace), action = "home")
                else -> ResolvedLink(KiraRoute.Chat(sub, spaceId = querySpace))
            }
            "chats" -> when (val sub = segments.getOrNull(1)) {
                null -> ResolvedLink(KiraRoute.Chats)
                "new" -> ResolvedLink(KiraRoute.Chat(spaceId = querySpace), action = "new")
                "home" -> ResolvedLink(KiraRoute.Chat(spaceId = querySpace), action = "home")
                else -> ResolvedLink(KiraRoute.Chat(sub, spaceId = querySpace))
            }
            "search" -> ResolvedLink(KiraRoute.Search())
            "memory" -> ResolvedLink(KiraRoute.Memory)
            "machines" -> {
                val mid = segments.getOrNull(1)
                val tid = if (segments.getOrNull(2) == "threads") segments.getOrNull(3) else null
                ResolvedLink(KiraRoute.Machines(mid, tid))
            }
            "voice" -> {
                val sub = segments.getOrNull(1)?.lowercase()
                ResolvedLink(KiraRoute.Voice, action = if (sub == "start") "start" else queryAction)
            }
            "mcp" -> ResolvedLink(KiraRoute.Mcp)
            "inbox" -> ResolvedLink(KiraRoute.Inbox())
            "reminders" -> ResolvedLink(KiraRoute.Inbox(segments.getOrNull(1), queryAction, queryMinutes))
            "settings" -> ResolvedLink(KiraRoute.Settings)
            "onboarding" -> ResolvedLink(KiraRoute.Onboarding)
            "gallery" -> ResolvedLink(KiraRoute.Gallery)
            "share-intake" -> ResolvedLink(KiraRoute.Chat(), action = "share-intake")
            else -> ResolvedLink(KiraRoute.Chat(), "Unknown destination '${segments.first()}'; opened Home.")
        }
    }
}
