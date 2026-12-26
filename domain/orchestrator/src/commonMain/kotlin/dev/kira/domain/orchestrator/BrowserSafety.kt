package dev.kira.domain.orchestrator

import dev.kira.security.net.Origin

/** Outcome of validating a URL for the live browser (delegating core logic to `kira-browser-kit`). */
sealed interface BrowserUrlCheck {
    data class Allowed(val normalizedUrl: String, val origin: Origin) : BrowserUrlCheck

    data class Blocked(val reason: String) : BrowserUrlCheck
}

object BrowserUrlGuard {
    fun validate(rawUrl: String): BrowserUrlCheck = when (
        val res = dev.kira.browser.core.BrowserUrlGuard.validate(rawUrl)
    ) {
        is dev.kira.browser.core.BrowserUrlCheck.Allowed ->
            BrowserUrlCheck.Allowed(res.normalizedUrl, Origin(res.origin.scheme, res.origin.host, res.origin.port))
        is dev.kira.browser.core.BrowserUrlCheck.Blocked ->
            BrowserUrlCheck.Blocked(res.reason)
    }

    fun isAllowed(rawUrl: String): Boolean = dev.kira.browser.core.BrowserUrlGuard.isAllowed(rawUrl)
}

typealias BrowserActionClassification = dev.kira.browser.core.BrowserActionClassification
typealias BrowserActionClassifier = dev.kira.browser.core.BrowserActionClassifier
