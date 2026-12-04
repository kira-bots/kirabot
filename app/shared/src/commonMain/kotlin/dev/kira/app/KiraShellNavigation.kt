package dev.kira.app

/** The four workspace tabs replace each other. Secondary screens return to the route that opened them. */
internal data class KiraShellNavigation(
    val current: KiraRoute = KiraRoute.Chat(),
    private val parents: List<KiraRoute> = emptyList(),
) {
    val canGoBack: Boolean get() = current.isSecondaryScreen()

    fun open(target: KiraRoute): KiraShellNavigation {
        if (current == target) return this
        if (!target.isSecondaryScreen()) return KiraShellNavigation(target)
        val previous = parents.indexOf(target)
        if (previous >= 0) return KiraShellNavigation(target, parents.take(previous))
        return KiraShellNavigation(target, parents + current)
    }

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
    this is KiraRoute.Search || this == KiraRoute.Settings || this == KiraRoute.Voice || this == KiraRoute.Gallery

internal enum class ShellBackAction { None, HideKeyboard, Return }
