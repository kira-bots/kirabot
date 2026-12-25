@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCard
import dev.kira.ui.designsystem.components.KiraIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraProgress
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.kiraClickable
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
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraRadius
import dev.kira.ui.designsystem.theme.KiraSpacing
import org.jetbrains.compose.resources.stringResource
import kotlin.math.min
import kotlin.time.TimeSource

enum class RemoteViewportMode(val cssWidth: Int, val cssHeight: Int) {
    MOBILE(cssWidth = 390, cssHeight = 844),
    DESKTOP(cssWidth = 1280, cssHeight = 800),
}

enum class RemoteTakeoverReasonUi {
    PASSWORD,
    PAYMENT,
    OTP,
    CAPTCHA,
}

data class CssPoint(val x: Double, val y: Double)

data class CssScrollDelta(val deltaX: Double, val deltaY: Double)

@Immutable
data class RemoteBrowserCanvasUiState(
    val url: String,
    val title: String = "",
    val daemonLabel: String? = null,
    val frameSeq: Long = 0L,
    val jpegBytes: ByteArray? = null,
    val viewportWidthCss: Int = RemoteViewportMode.MOBILE.cssWidth,
    val viewportHeightCss: Int = RemoteViewportMode.MOBILE.cssHeight,
    val viewportMode: RemoteViewportMode = RemoteViewportMode.MOBILE,
    val passwordFieldFocused: Boolean = false,
    val passkeyDetected: Boolean = false,
    val takeoverReason: RemoteTakeoverReasonUi? = null,
) {
    override fun equals(other: Any?): Boolean =
        other is RemoteBrowserCanvasUiState &&
            url == other.url &&
            title == other.title &&
            daemonLabel == other.daemonLabel &&
            frameSeq == other.frameSeq &&
            viewportWidthCss == other.viewportWidthCss &&
            viewportHeightCss == other.viewportHeightCss &&
            viewportMode == other.viewportMode &&
            passwordFieldFocused == other.passwordFieldFocused &&
            passkeyDetected == other.passkeyDetected &&
            takeoverReason == other.takeoverReason &&
            (
                jpegBytes === other.jpegBytes ||
                    (frameSeq > 0L && frameSeq == other.frameSeq && jpegBytes?.size == other.jpegBytes?.size) ||
                    (jpegBytes != null && other.jpegBytes != null && jpegBytes.contentEquals(other.jpegBytes))
                )

    override fun hashCode(): Int =
        listOf(url, title, daemonLabel, frameSeq, viewportWidthCss, viewportHeightCss, viewportMode, passwordFieldFocused, passkeyDetected, takeoverReason).hashCode()
}

interface RemoteBrowserCallbacks {
    fun onTap(cssX: Double, cssY: Double)
    fun onScroll(cssX: Double, cssY: Double, deltaX: Double, deltaY: Double)
    fun onInsertText(text: String)
    fun onKey(key: String)
    fun onToggleViewport(mode: RemoteViewportMode)
    fun onContinueOnPhone(url: String)
    fun onDoneHandBack()
}

/**
 * Maps a canvas pointer tap into CSS viewport coordinates accounting for [ContentScale.Fit]
 * letterboxing/pillarboxing. Returns `null` if the canvas or viewport is empty or tap is outside the frame.
 */
internal fun mapCanvasPointToCssViewport(
    tap: Offset,
    canvasSize: IntSize,
    viewportWidthCss: Int,
    viewportHeightCss: Int,
): CssPoint? {
    if (canvasSize.width <= 0 || canvasSize.height <= 0 || viewportWidthCss <= 0 || viewportHeightCss <= 0) {
        return null
    }
    val cw = canvasSize.width.toDouble()
    val ch = canvasSize.height.toDouble()
    val vw = viewportWidthCss.toDouble()
    val vh = viewportHeightCss.toDouble()
    val scale = min(cw / vw, ch / vh)
    val drawnW = vw * scale
    val drawnH = vh * scale
    val offsetX = (cw - drawnW) / 2.0
    val offsetY = (ch - drawnH) / 2.0
    val localX = tap.x.toDouble() - offsetX
    val localY = tap.y.toDouble() - offsetY
    if (localX < 0.0 || localY < 0.0 || localX > drawnW || localY > drawnH) return null
    return CssPoint(
        x = (localX / scale).coerceIn(0.0, vw),
        y = (localY / scale).coerceIn(0.0, vh),
    )
}

/** Converts a touch drag delta on the fitted canvas into CSS wheel scroll deltas (natural touch scroll). */
internal fun mapCanvasDragToCssScroll(
    dragAmount: Offset,
    canvasSize: IntSize,
    viewportWidthCss: Int,
    viewportHeightCss: Int,
): CssScrollDelta {
    if (canvasSize.width <= 0 || canvasSize.height <= 0 || viewportWidthCss <= 0 || viewportHeightCss <= 0) {
        return CssScrollDelta(0.0, 0.0)
    }
    val scale = min(
        canvasSize.width.toDouble() / viewportWidthCss.toDouble(),
        canvasSize.height.toDouble() / viewportHeightCss.toDouble(),
    ).coerceAtLeast(0.01)
    return CssScrollDelta(
        deltaX = -dragAmount.x.toDouble() / scale,
        deltaY = -dragAmount.y.toDouble() / scale,
    )
}

/**
 * Live interactive mobile takeover canvas for Tier 2 `kira-cdp` server browser sessions.
 * Retains strictly a single decoded [ImageBitmap] in memory and pauses/blinds the LLM while active.
 */
@Composable
fun RemoteBrowserCanvas(
    state: RemoteBrowserCanvasUiState,
    callbacks: RemoteBrowserCallbacks,
    modifier: Modifier = Modifier,
) {
    // Strictly 1 ImageBitmap in memory: replaced atomically per frame and released on dispose.
    var activeBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(state.frameSeq, state.jpegBytes) {
        val bytes = state.jpegBytes
        activeBitmap = if (bytes != null && bytes.isNotEmpty()) {
            withContext(Dispatchers.Default) { decodeJpegToImageBitmap(bytes) }
        } else {
            null
        }
    }
    DisposableEffect(Unit) {
        onDispose { activeBitmap = null }
    }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var draftText by remember { mutableStateOf("") }
    var maskInput by remember(state.passwordFieldFocused) { mutableStateOf(state.passwordFieldFocused) }
    val latestCallbacks by rememberUpdatedState(callbacks)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Kira.colors.surface)
            .windowInsetsPadding(
                WindowInsets.statusBars
                    .union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            .padding(KiraSpacing.m),
        verticalArrangement = Arrangement.spacedBy(KiraSpacing.s),
    ) {
        // Header: Target badge (Daemon · <label>) + Human Control / Kira Blind badge + Viewport toggle
        val targetBadgeText = state.daemonLabel?.takeIf { it.isNotBlank() }?.let { label ->
            stringResource(Res.string.browser_target_daemon_fmt, label)
        } ?: stringResource(Res.string.browser_target_daemon)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KiraSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(KiraSpacing.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            KiraStatusPill(
                text = targetBadgeText,
                tone = KiraPillTone.ACCENT,
                showDot = false,
                maxLines = 1,
                modifier = Modifier.testTag("remote_browser_target_badge"),
            )
            KiraStatusPill(
                text = stringResource(Res.string.remote_browser_human_control_badge),
                tone = KiraPillTone.WARNING,
                showDot = true,
                maxLines = 1,
                modifier = Modifier.testTag("remote_browser_blind_badge"),
            )
            ViewportModeToggle(
                mode = state.viewportMode,
                onSelect = callbacks::onToggleViewport,
            )
        }

        // URL stays LTR even in Arabic RTL layout so domains remain readable
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                text = state.url,
                style = Kira.typography.caption,
                color = Kira.colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().testTag("remote_browser_url"),
            )
        }

        // Optional Passkey BLE-proximity notice + 1-tap Tier 1 phone handoff
        if (state.passkeyDetected) {
            KiraCard(
                containerColor = Kira.colors.surfaceElevated,
                borderColor = Kira.colors.primary.copy(alpha = 0.35f),
                modifier = Modifier.testTag("remote_browser_passkey_banner"),
            ) {
                Text(
                    text = stringResource(Res.string.remote_browser_passkey_title),
                    style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                    color = Kira.colors.onSurface,
                )
                Text(
                    text = stringResource(Res.string.remote_browser_passkey_body),
                    style = Kira.typography.caption,
                    color = Kira.colors.onSurfaceVariant,
                )
                KiraButton(
                    text = stringResource(Res.string.remote_browser_continue_on_phone),
                    onClick = { callbacks.onContinueOnPhone(state.url) },
                    style = KiraButtonStyle.Primary,
                    icon = KiraIconKind.GLOBE,
                    modifier = Modifier.testTag("remote_browser_continue_phone_btn"),
                )
            }
        }

        // Optional human takeover reason hint
        state.takeoverReason?.let { reason ->
            val reasonRes = when (reason) {
                RemoteTakeoverReasonUi.PASSWORD -> Res.string.remote_browser_takeover_reason_password
                RemoteTakeoverReasonUi.PAYMENT -> Res.string.remote_browser_takeover_reason_payment
                RemoteTakeoverReasonUi.OTP -> Res.string.remote_browser_takeover_reason_otp
                RemoteTakeoverReasonUi.CAPTCHA -> Res.string.remote_browser_takeover_reason_captcha
            }
            Text(
                text = stringResource(reasonRes),
                style = Kira.typography.caption,
                color = Kira.colors.warning,
                modifier = Modifier.fillMaxWidth().testTag("remote_browser_reason_hint"),
            )
        }

        // Live JPEG screencast canvas with tap & scroll coordinate mapping
        val canvasCd = stringResource(Res.string.remote_browser_canvas_cd)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(KiraRadius.l))
                .background(Kira.colors.surfaceVariant)
                .border(1.dp, Kira.colors.borderSubtle, RoundedCornerShape(KiraRadius.l))
                .onSizeChanged { canvasSize = it }
                .semantics { contentDescription = canvasCd }
                .testTag("remote_browser_canvas")
                .pointerInput(state.viewportWidthCss, state.viewportHeightCss) {
                    detectTapGestures { offset ->
                        mapCanvasPointToCssViewport(
                            tap = offset,
                            canvasSize = canvasSize,
                            viewportWidthCss = state.viewportWidthCss,
                            viewportHeightCss = state.viewportHeightCss,
                        )?.let { pt -> latestCallbacks.onTap(pt.x, pt.y) }
                    }
                }
                .pointerInput(state.viewportWidthCss, state.viewportHeightCss) {
                    var accDx = 0.0
                    var accDy = 0.0
                    var lastAnchor = CssPoint(state.viewportWidthCss / 2.0, state.viewportHeightCss / 2.0)
                    var lastFlushMark = TimeSource.Monotonic.markNow()
                    fun flushAccumulatedScroll() {
                        if (accDx != 0.0 || accDy != 0.0) {
                            latestCallbacks.onScroll(lastAnchor.x, lastAnchor.y, accDx, accDy)
                            accDx = 0.0
                            accDy = 0.0
                            lastFlushMark = TimeSource.Monotonic.markNow()
                        }
                    }
                    detectDragGestures(
                        onDragEnd = { flushAccumulatedScroll() },
                        onDragCancel = {
                            accDx = 0.0
                            accDy = 0.0
                        },
                    ) { change, dragAmount ->
                        change.consume()
                        lastAnchor = mapCanvasPointToCssViewport(
                            tap = change.position,
                            canvasSize = canvasSize,
                            viewportWidthCss = state.viewportWidthCss,
                            viewportHeightCss = state.viewportHeightCss,
                        ) ?: CssPoint(state.viewportWidthCss / 2.0, state.viewportHeightCss / 2.0)
                        val delta = mapCanvasDragToCssScroll(
                            dragAmount = dragAmount,
                            canvasSize = canvasSize,
                            viewportWidthCss = state.viewportWidthCss,
                            viewportHeightCss = state.viewportHeightCss,
                        )
                        accDx += delta.deltaX
                        accDy += delta.deltaY
                        if (lastFlushMark.elapsedNow().inWholeMilliseconds >= 150L) {
                            flushAccumulatedScroll()
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val frame = activeBitmap
            if (frame != null) {
                Image(
                    bitmap = frame,
                    contentDescription = canvasCd,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(KiraSpacing.s),
                ) {
                    KiraProgress(modifier = Modifier.size(24.dp))
                    Text(
                        text = stringResource(Res.string.remote_browser_waiting_frame),
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
                }
            }
        }

        // Arabic/RTL-safe text input bar sending Input.insertText + masked Password mode
        val submitDraftText: () -> Unit = {
            if (draftText.isNotEmpty()) {
                val payload = draftText
                draftText = ""
                callbacks.onInsertText(payload)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(KiraSpacing.xs),
        ) {
            KiraTextField(
                value = draftText,
                onValueChange = { draftText = it },
                placeholder = stringResource(
                    if (maskInput) Res.string.remote_browser_password_placeholder
                    else Res.string.remote_browser_text_placeholder,
                ),
                singleLine = true,
                password = maskInput,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (maskInput) KeyboardType.Password else KeyboardType.Text,
                    imeAction = ImeAction.Send,
                ),
                onImeAction = submitDraftText,
                trailingAction = {
                    KiraIconButton(
                        contentDescription = stringResource(Res.string.remote_browser_mask_toggle_cd),
                        onClick = { maskInput = !maskInput },
                        modifier = Modifier.testTag("remote_browser_mask_toggle"),
                    ) {
                        KiraVectorIcon(
                            kind = if (maskInput) KiraIconKind.LOCK else KiraIconKind.EYE,
                            tint = if (maskInput) Kira.colors.warning else Kira.colors.onSurfaceVariant,
                            size = 16.dp,
                        )
                    }
                },
                modifier = Modifier.weight(1f),
                inputModifier = Modifier.testTag("remote_browser_text_input"),
            )
            KiraButton(
                text = stringResource(Res.string.remote_browser_send_text),
                enabled = draftText.isNotEmpty(),
                onClick = submitDraftText,
                modifier = Modifier.testTag("remote_browser_insert_btn"),
            )
        }

        // Special keys (Backspace / Enter / Tab) + primary "Done — Hand Back to Kira" CTA
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KiraSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(KiraSpacing.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            KiraButton(
                text = stringResource(Res.string.remote_browser_key_backspace),
                style = KiraButtonStyle.Secondary,
                onClick = { callbacks.onKey("Backspace") },
                modifier = Modifier.testTag("remote_browser_key_backspace"),
            )
            KiraButton(
                text = stringResource(Res.string.remote_browser_key_tab),
                style = KiraButtonStyle.Secondary,
                onClick = { callbacks.onKey("Tab") },
                modifier = Modifier.testTag("remote_browser_key_tab"),
            )
            KiraButton(
                text = stringResource(Res.string.remote_browser_key_enter),
                style = KiraButtonStyle.Secondary,
                onClick = { callbacks.onKey("Enter") },
                modifier = Modifier.testTag("remote_browser_key_enter"),
            )
        }

        KiraPrimaryPillButton(
            text = stringResource(Res.string.remote_browser_done_hand_back),
            icon = KiraIconKind.CHECK,
            onClick = {
                draftText = ""
                callbacks.onDoneHandBack()
            },
            modifier = Modifier.fillMaxWidth().testTag("remote_browser_done_btn"),
        )
    }
}

@Composable
private fun ViewportModeToggle(
    mode: RemoteViewportMode,
    onSelect: (RemoteViewportMode) -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Kira.colors.surfaceVariant)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        ViewportChip(
            label = stringResource(Res.string.remote_browser_viewport_mobile),
            selected = mode == RemoteViewportMode.MOBILE,
            tag = "remote_browser_viewport_mobile",
            onClick = { onSelect(RemoteViewportMode.MOBILE) },
        )
        ViewportChip(
            label = stringResource(Res.string.remote_browser_viewport_desktop),
            selected = mode == RemoteViewportMode.DESKTOP,
            tag = "remote_browser_viewport_desktop",
            onClick = { onSelect(RemoteViewportMode.DESKTOP) },
        )
    }
}

@Composable
private fun ViewportChip(
    label: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) Kira.colors.primary else Kira.colors.surfaceVariant)
            .kiraClickable(shape = RoundedCornerShape(999.dp), role = Role.Tab, selectedState = selected, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .testTag(tag),
    ) {
        Text(
            text = label,
            style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
            color = if (selected) Kira.colors.onPrimary else Kira.colors.onSurfaceVariant,
        )
    }
}
