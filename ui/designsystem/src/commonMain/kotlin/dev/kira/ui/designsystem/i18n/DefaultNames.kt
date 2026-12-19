package dev.kira.ui.designsystem.i18n

import androidx.compose.runtime.Composable
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.chat_general
import dev.kira.ui.designsystem.resources.chat_main_kira
import dev.kira.ui.designsystem.resources.chat_new_title
import dev.kira.ui.designsystem.resources.space_personal
import dev.kira.ui.designsystem.resources.space_work
import dev.kira.ui.designsystem.resources.untitled_conversation
import org.jetbrains.compose.resources.stringResource

/**
 * Kira creates spaces and chats with default English names ("Personal", "Main Kira", "General", "New chat").
 * They are stored as data, so the UI shows them in the current language; names the user typed are shown as they are.
 * A chat with no title yet (it is named after its first prompt) shows as "New chat" (or "Main Kira" if it is home).
 */
@Composable
fun localizedSpaceName(name: String): String = when (name.trim().lowercase()) {
    "personal" -> stringResource(Res.string.space_personal)
    "work" -> stringResource(Res.string.space_work)
    else -> name
}

@Composable
fun localizedChatTitle(title: String, isHome: Boolean = false): String = when (title.trim().lowercase()) {
    "untitled" -> stringResource(Res.string.untitled_conversation)
    "", "new chat" -> stringResource(if (isHome) Res.string.chat_main_kira else Res.string.chat_new_title)
    "main kira" -> stringResource(Res.string.chat_main_kira)
    "general" -> stringResource(if (isHome) Res.string.chat_main_kira else Res.string.chat_general)
    else -> title
}
