package dev.kira.ui.chat

import dev.kira.ui.designsystem.components.KiraLayers
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import dev.kira.browser.ui.BrowserUiColors
import dev.kira.browser.ui.BrowserUiStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.browser_target_daemon
import dev.kira.ui.designsystem.resources.browser_target_daemon_fmt
import dev.kira.ui.designsystem.resources.remote_browser_canvas_cd
import dev.kira.ui.designsystem.resources.remote_browser_continue_on_phone
import dev.kira.ui.designsystem.resources.remote_browser_done_hand_back
import dev.kira.ui.designsystem.resources.remote_browser_human_control_badge
import dev.kira.ui.designsystem.resources.remote_browser_key_backspace
import dev.kira.ui.designsystem.resources.remote_browser_key_enter
import dev.kira.ui.designsystem.resources.remote_browser_key_tab
import dev.kira.ui.designsystem.resources.remote_browser_mask_toggle_cd
import dev.kira.ui.designsystem.resources.remote_browser_passkey_body
import dev.kira.ui.designsystem.resources.remote_browser_passkey_title
import dev.kira.ui.designsystem.resources.remote_browser_password_placeholder
import dev.kira.ui.designsystem.resources.remote_browser_send_text
import dev.kira.ui.designsystem.resources.remote_browser_takeover_reason_captcha
import dev.kira.ui.designsystem.resources.remote_browser_takeover_reason_otp
import dev.kira.ui.designsystem.resources.remote_browser_takeover_reason_password
import dev.kira.ui.designsystem.resources.remote_browser_takeover_reason_payment
import dev.kira.ui.designsystem.resources.remote_browser_text_placeholder
import dev.kira.ui.designsystem.resources.remote_browser_viewport_desktop
import dev.kira.ui.designsystem.resources.remote_browser_viewport_mobile
import dev.kira.ui.designsystem.resources.remote_browser_waiting_frame
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

typealias RemoteViewportMode = dev.kira.browser.ui.RemoteViewportMode
typealias RemoteTakeoverReasonUi = dev.kira.browser.ui.RemoteTakeoverReasonUi
typealias CssPoint = dev.kira.browser.ui.CssPoint
typealias CssScrollDelta = dev.kira.browser.ui.CssScrollDelta
typealias RemoteBrowserCanvasUiState = dev.kira.browser.ui.RemoteBrowserCanvasUiState
typealias RemoteBrowserCallbacks = dev.kira.browser.ui.RemoteBrowserCallbacks

internal fun mapCanvasPointToCssViewport(
    tap: Offset,
    canvasSize: IntSize,
    viewportWidthCss: Int,
    viewportHeightCss: Int,
): CssPoint? = dev.kira.browser.ui.mapCanvasPointToCssViewport(tap, canvasSize, viewportWidthCss, viewportHeightCss)

internal fun mapCanvasDragToCssScroll(
    dragAmount: Offset,
    canvasSize: IntSize,
    viewportWidthCss: Int,
    viewportHeightCss: Int,
): CssScrollDelta = dev.kira.browser.ui.mapCanvasDragToCssScroll(dragAmount, canvasSize, viewportWidthCss, viewportHeightCss)

/** Kira-themed wrapper over `kira-browser-kit`'s [dev.kira.browser.ui.RemoteBrowserCanvas]. */
@Composable
fun RemoteBrowserCanvas(
    state: RemoteBrowserCanvasUiState,
    callbacks: RemoteBrowserCallbacks,
    modifier: Modifier = Modifier,
) {
    val c = Kira.colors
    val canvas = KiraLayers.canvas
    val card = KiraLayers.card
    val raised = KiraLayers.raised
    val line = KiraLayers.line
    val browserColors = remember(c, canvas, card, raised, line) {
        BrowserUiColors(
            surface = canvas,
            surfaceElevated = card,
            surfaceVariant = raised,
            borderSubtle = line,
            primary = c.primary,
            onPrimary = c.onPrimary,
            onSurface = c.onSurface,
            onSurfaceVariant = c.onSurfaceVariant,
            success = c.success,
            warning = c.warning,
            danger = c.danger,
        )
    }
    val targetDaemonFmtText = state.daemonLabel?.takeIf { it.isNotBlank() }?.let { label ->
        stringResource(Res.string.browser_target_daemon_fmt, label)
    }
    dev.kira.browser.ui.RemoteBrowserCanvas(
        state = state,
        callbacks = callbacks,
        modifier = modifier,
        colors = browserColors,
        strings = BrowserUiStrings(
            targetDaemon = stringResource(Res.string.browser_target_daemon),
            targetDaemonFmt = { label -> targetDaemonFmtText ?: label },
            humanControlBadge = stringResource(Res.string.remote_browser_human_control_badge),
            passkeyTitle = stringResource(Res.string.remote_browser_passkey_title),
            passkeyBody = stringResource(Res.string.remote_browser_passkey_body),
            continueOnPhone = stringResource(Res.string.remote_browser_continue_on_phone),
            reasonPassword = stringResource(Res.string.remote_browser_takeover_reason_password),
            reasonPayment = stringResource(Res.string.remote_browser_takeover_reason_payment),
            reasonOtp = stringResource(Res.string.remote_browser_takeover_reason_otp),
            reasonCaptcha = stringResource(Res.string.remote_browser_takeover_reason_captcha),
            canvasContentDescription = stringResource(Res.string.remote_browser_canvas_cd),
            waitingForFrame = stringResource(Res.string.remote_browser_waiting_frame),
            textPlaceholder = stringResource(Res.string.remote_browser_text_placeholder),
            passwordPlaceholder = stringResource(Res.string.remote_browser_password_placeholder),
            maskToggleCd = stringResource(Res.string.remote_browser_mask_toggle_cd),
            sendText = stringResource(Res.string.remote_browser_send_text),
            keyBackspace = stringResource(Res.string.remote_browser_key_backspace),
            keyTab = stringResource(Res.string.remote_browser_key_tab),
            keyEnter = stringResource(Res.string.remote_browser_key_enter),
            doneHandBack = stringResource(Res.string.remote_browser_done_hand_back),
            viewportMobile = stringResource(Res.string.remote_browser_viewport_mobile),
            viewportDesktop = stringResource(Res.string.remote_browser_viewport_desktop),
        ),
    )
}
