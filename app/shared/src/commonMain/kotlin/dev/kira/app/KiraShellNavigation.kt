package dev.kira.app

import androidx.compose.runtime.Immutable

/**
 * The workspace tabs replace each other. Secondary screens and sub-screens opened from Settings
 * push onto [parents] so Back always returns to the screen that opened them.
 */
@Immutable
internal data class KiraShellNavigation(
    val current: KiraRoute = KiraRoute.Chat(),
    private val parents: List<KiraRoute> = emptyList(),
) {
    val hasParent: Boolean get() = parents.isNotEmpty()

    val canGoBack: Boolean get() = parents.isNotEmpty() || current.isSecondaryScreen()

    fun open(target: KiraRoute): KiraShellNavigation {
        if (current == target) return this
        if (!target.isSecondaryScreen()) return KiraShellNavigation(target)
        val previous = parents.indexOf(target)
        if (previous >= 0) return KiraShellNavigation(target, parents.take(previous))
        return KiraShellNavigation(target, parents + current)
    }

    /** Opens [target] as a child of [current] even when [target] is normally a top-level workspace route (e.g. Settings -> MCP or Setup Guide). */
    fun openSubscreen(target: KiraRoute): KiraShellNavigation {
        if (current == target) return this
        val previous = parents.indexOf(target)
        if (previous >= 0) return KiraShellNavigation(target, parents.take(previous))
        return KiraShellNavigation(target, parents + current)
    }

    /** Switches between peer tabs (e.g. Machines <-> MCP) while preserving [parents] if opened as a sub-screen. */
    fun switchPeer(target: KiraRoute): KiraShellNavigation =
        if (current == target) this else KiraShellNavigation(target, parents)

    fun backAction(source: KiraRoute, modalOpen: Boolean, keyboardOpen: Boolean): ShellBackAction = when {
        modalOpen || source != current || !canGoBack -> ShellBackAction.None
        keyboardOpen -> ShellBackAction.HideKeyboard
        else -> ShellBackAction.Return
    }

    fun backFrom(source: KiraRoute): KiraShellNavigation = when {
        source != current || !canGoBack -> this
        parents.isEmpty() -> KiraShellNavigation()
        else -> KiraShellNavigation(parents.last(), parents.dropLast(1))
    }
}

private fun KiraRoute.isSecondaryScreen(): Boolean =
    this is KiraRoute.Search ||
        this is KiraRoute.Inbox ||
        this is KiraRoute.SettingsSectionRoute ||
        this == KiraRoute.Voice ||
        this == KiraRoute.Gallery ||
        this == KiraRoute.Onboarding

internal enum class ShellBackAction { None, HideKeyboard, Return }
