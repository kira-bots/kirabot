package dev.kira.platform.browser

import dev.kira.domain.orchestrator.BrowserSessionPort

/** Desktop relies on Tier 2 (`kira-daemon`) rather than an embedded on-device WebView. */
object DesktopLiveBrowser : BrowserSessionPort by BrowserSessionPort.Unsupported

fun desktopLiveBrowser(): BrowserSessionPort = BrowserSessionPort.Unsupported
