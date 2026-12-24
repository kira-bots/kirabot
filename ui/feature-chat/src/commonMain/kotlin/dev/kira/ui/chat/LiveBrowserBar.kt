package dev.kira.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.kiraClickable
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
import dev.kira.ui.designsystem.resources.browser_target_daemon
import dev.kira.ui.designsystem.resources.browser_target_daemon_fmt
import dev.kira.ui.designsystem.resources.browser_target_phone
import dev.kira.ui.designsystem.resources.browser_takeover_unavailable
import dev.kira.ui.designsystem.theme.Kira
import org.jetbrains.compose.resources.stringResource

enum class LiveBrowserStatusUi {
    LOADING,
    BROWSING,
    WAITING_APPROVAL,
    USER_CONTROL,
    ERROR,
}

@Immutable
data class LiveBrowserBarUi(
    val url: String,
    val domain: String,
    val title: String,
    val status: LiveBrowserStatusUi = LiveBrowserStatusUi.BROWSING,
    val userHasControl: Boolean = false,
    val sheetOpen: Boolean = false,
    val incognito: Boolean = false,
    val isDaemonTarget: Boolean = false,
    val daemonLabel: String? = null,
    val canSyncToWorkspace: Boolean = false,
    val syncingToWorkspace: Boolean = false,
    val syncStatusMessage: String? = null,
    val takeoverConnecting: Boolean = false,
    val takeoverUnavailable: Boolean = false,
)

/**
 * Slim single-row live browser pill docked tightly above the chat composer while an
 * on-device (or daemon) live browser session is active.
 */
@Composable
fun KiraLiveBrowserBar(
    session: LiveBrowserBarUi,
    onTakeControl: () -> Unit,
    onReturnControl: () -> Unit,
    onClose: () -> Unit,
    onSyncToWorkspace: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val strings = LocalKiraStrings.current
    val shape = RoundedCornerShape(14.dp)
    val (statusText, dotColor) = when {
        session.userHasControl || session.status == LiveBrowserStatusUi.USER_CONTROL ->
            stringResource(Res.string.browser_status_user_control) to colors.success
        session.status == LiveBrowserStatusUi.WAITING_APPROVAL ->
            stringResource(Res.string.browser_status_waiting_approval) to colors.warning
        session.status == LiveBrowserStatusUi.ERROR ->
            stringResource(Res.string.browser_status_error) to colors.danger
        session.status == LiveBrowserStatusUi.LOADING ->
            stringResource(Res.string.browser_status_loading) to colors.onSurfaceVariant
        else ->
            stringResource(Res.string.browser_status_browsing) to colors.primary
    }
    val takeoverUnavailableMsg = if (session.takeoverUnavailable) {
        stringResource(Res.string.browser_takeover_unavailable)
    } else {
        null
    }
    val headline = buildString {
        if (takeoverUnavailableMsg != null) {
            append(takeoverUnavailableMsg)
        } else if (!session.syncStatusMessage.isNullOrBlank()) {
            append(session.syncStatusMessage)
        } else {
            append(session.domain.ifBlank { strings.liveBrowserTitle })
            val cleanTitle = session.title.trim()
            if (cleanTitle.isNotEmpty() && !cleanTitle.equals(session.domain, ignoreCase = true)) {
                append(" · ")
                append(cleanTitle)
            }
        }
    }
    val targetBadgeText = when {
        session.isDaemonTarget && !session.daemonLabel.isNullOrBlank() ->
            stringResource(Res.string.browser_target_daemon_fmt, session.daemonLabel)
        session.isDaemonTarget ->
            stringResource(Res.string.browser_target_daemon)
        else ->
            stringResource(Res.string.browser_target_phone)
    }
    val targetBadgeShape = RoundedCornerShape(999.dp)
    val targetBadgeBg = if (session.isDaemonTarget) colors.primary.copy(alpha = 0.16f) else colors.surfaceVariant
    val targetBadgeFg = if (session.isDaemonTarget) colors.primary else colors.onSurfaceVariant
    val controlLabel = when {
        session.userHasControl -> strings.browserReturnToKira
        session.takeoverConnecting -> stringResource(Res.string.browser_status_loading)
        else -> strings.browserTakeControl
    }
    val controlShape = RoundedCornerShape(999.dp)
    val controlBg = if (session.userHasControl || session.takeoverConnecting) colors.surfaceVariant else colors.primary
    val controlFg = if (session.userHasControl || session.takeoverConnecting) colors.onSurface else colors.onPrimary
    val showSyncAction = session.canSyncToWorkspace && onSyncToWorkspace != null

    val targetBadge: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .widthIn(max = 132.dp)
                .clip(targetBadgeShape)
                .background(targetBadgeBg)
                .border(1.dp, targetBadgeFg.copy(alpha = 0.28f), targetBadgeShape)
                .padding(horizontal = 7.dp, vertical = 2.dp)
                .testTag("chat.browser.target-badge"),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = targetBadgeText,
                style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = targetBadgeFg,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    val controlButton: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .clip(controlShape)
                .background(controlBg)
                .kiraClickable(
                    shape = controlShape,
                    role = Role.Button,
                    enabled = !session.takeoverConnecting,
                    contentDescriptionText = controlLabel,
                    onClick = if (session.userHasControl) onReturnControl else onTakeControl,
                )
                .heightIn(min = 30.dp)
                .padding(horizontal = 11.dp, vertical = 5.dp)
                .testTag("chat.browser.take-control"),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = controlLabel,
                style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = controlFg,
                maxLines = 1,
                softWrap = false,
            )
        }
    }

    val closeButton: @Composable () -> Unit = {
        KiraCircleIconButton(
            icon = KiraIconKind.CLOSE,
            contentDescriptionText = stringResource(Res.string.browser_close_session),
            onClick = onClose,
            sizeDp = 26,
            modifier = Modifier.testTag("chat.browser.close"),
        )
    }

    if (showSyncAction) {
        val syncLabel = stringResource(
            if (session.syncingToWorkspace) Res.string.browser_sync_syncing
            else Res.string.browser_sync_to_workspace,
        )
        val syncCd = stringResource(Res.string.browser_sync_to_workspace_cd)
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surfaceElevated)
                .border(1.dp, colors.borderSubtle, shape)
                .padding(horizontal = 10.dp, vertical = 7.dp)
                .testTag("chat.browser.bar"),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                        .semantics { contentDescription = statusText }
                        .testTag("chat.browser.status"),
                )
                targetBadge()
                KiraVectorIcon(
                    kind = if (session.incognito) KiraIconKind.SHIELD else KiraIconKind.GLOBE,
                    tint = dotColor,
                    size = 14.dp,
                )
                Text(
                    text = headline,
                    style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).testTag("chat.browser.title"),
                )
                closeButton()
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
            ) {
                Box(
                    modifier = Modifier
                        .clip(controlShape)
                        .background(colors.surfaceVariant)
                        .border(1.dp, colors.borderSubtle, controlShape)
                        .kiraClickable(
                            shape = controlShape,
                            role = Role.Button,
                            enabled = !session.syncingToWorkspace,
                            contentDescriptionText = syncCd,
                            onClick = onSyncToWorkspace,
                        )
                        .heightIn(min = 30.dp)
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                        .testTag("chat.browser.sync-workspace"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = syncLabel,
                        style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurface,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                controlButton()
            }
        }
    } else {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surfaceElevated)
                .border(1.dp, colors.borderSubtle, shape)
                .padding(horizontal = 10.dp, vertical = 6.dp)
                .testTag("chat.browser.bar"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
                    .semantics { contentDescription = statusText }
                    .testTag("chat.browser.status"),
            )
            targetBadge()
            KiraVectorIcon(
                kind = if (session.incognito) KiraIconKind.SHIELD else KiraIconKind.GLOBE,
                tint = dotColor,
                size = 14.dp,
            )
            Text(
                text = headline,
                style = Kira.typography.caption.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).testTag("chat.browser.title"),
            )
            controlButton()
            closeButton()
        }
    }
}
