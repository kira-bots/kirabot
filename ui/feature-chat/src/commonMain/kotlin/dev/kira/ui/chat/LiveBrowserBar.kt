package dev.kira.ui.chat

import dev.kira.ui.designsystem.components.KiraLayers
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import dev.kira.browser.ui.BrowserUiColors
import dev.kira.browser.ui.BrowserUiStrings
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.browser_close_session
import dev.kira.ui.designsystem.resources.browser_status_browsing
import dev.kira.ui.designsystem.resources.browser_status_error
import dev.kira.ui.designsystem.resources.browser_status_loading
import dev.kira.ui.designsystem.resources.browser_status_user_control
import dev.kira.ui.designsystem.resources.browser_status_waiting_approval
import dev.kira.ui.designsystem.resources.browser_sync_syncing
import dev.kira.ui.designsystem.resources.browser_sync_to_workspace
import dev.kira.ui.designsystem.resources.browser_sync_to_workspace_cd
import dev.kira.ui.designsystem.resources.browser_takeover_unavailable
import dev.kira.ui.designsystem.resources.browser_target_daemon
import dev.kira.ui.designsystem.resources.browser_target_daemon_fmt
import dev.kira.ui.designsystem.resources.browser_target_phone
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

typealias LiveBrowserStatusUi = dev.kira.browser.ui.LiveBrowserStatusUi
typealias LiveBrowserBarUi = dev.kira.browser.ui.LiveBrowserBarUi

/** Kira-themed wrapper over `kira-browser-kit`'s [dev.kira.browser.ui.LiveBrowserBar]. */
@Composable
fun KiraLiveBrowserBar(
    session: LiveBrowserBarUi,
    onTakeControl: () -> Unit,
    onReturnControl: () -> Unit,
    onClose: () -> Unit,
    onSyncToWorkspace: (() -> Unit)? = null,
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
    val strings = LocalKiraStrings.current
    val targetDaemonFmtText = session.daemonLabel?.takeIf { it.isNotBlank() }?.let { label ->
        stringResource(Res.string.browser_target_daemon_fmt, label)
    }
    val statusLoading = stringResource(Res.string.browser_status_loading)
    val statusBrowsing = stringResource(Res.string.browser_status_browsing)
    val statusWaitingApproval = stringResource(Res.string.browser_status_waiting_approval)
    val statusUserControl = stringResource(Res.string.browser_status_user_control)
    val statusError = stringResource(Res.string.browser_status_error)
    val targetPhone = stringResource(Res.string.browser_target_phone)
    val targetDaemon = stringResource(Res.string.browser_target_daemon)
    val closeSession = stringResource(Res.string.browser_close_session)
    val syncToWorkspace = stringResource(Res.string.browser_sync_to_workspace)
    val syncingToWorkspace = stringResource(Res.string.browser_sync_syncing)
    val syncToWorkspaceCd = stringResource(Res.string.browser_sync_to_workspace_cd)
    val takeoverUnavailable = stringResource(Res.string.browser_takeover_unavailable)
    val browserStrings = remember(
        strings.liveBrowserTitle,
        strings.browserTakeControl,
        strings.browserReturnToKira,
        statusLoading,
        statusBrowsing,
        statusWaitingApproval,
        statusUserControl,
        statusError,
        targetPhone,
        targetDaemon,
        targetDaemonFmtText,
        closeSession,
        syncToWorkspace,
        syncingToWorkspace,
        syncToWorkspaceCd,
        takeoverUnavailable,
    ) {
        BrowserUiStrings(
            liveBrowserTitle = strings.liveBrowserTitle,
            statusLoading = statusLoading,
            statusBrowsing = statusBrowsing,
            statusWaitingApproval = statusWaitingApproval,
            statusUserControl = statusUserControl,
            statusError = statusError,
            targetPhone = targetPhone,
            targetDaemon = targetDaemon,
            targetDaemonFmt = { label -> targetDaemonFmtText ?: label },
            takeControl = strings.browserTakeControl,
            returnControl = strings.browserReturnToKira,
            closeSession = closeSession,
            syncToWorkspace = syncToWorkspace,
            syncingToWorkspace = syncingToWorkspace,
            syncToWorkspaceCd = syncToWorkspaceCd,
            takeoverUnavailable = takeoverUnavailable,
        )
    }
    dev.kira.browser.ui.LiveBrowserBar(
        session = session,
        onTakeControl = onTakeControl,
        onReturnControl = onReturnControl,
        onClose = onClose,
        onSyncToWorkspace = onSyncToWorkspace,
        modifier = modifier,
        colors = browserColors,
        strings = browserStrings,
    )
}
