@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.browser_close_session
import dev.kira.ui.designsystem.resources.browser_incognito_badge
import dev.kira.ui.designsystem.resources.browser_status_browsing
import dev.kira.ui.designsystem.resources.browser_status_error
import dev.kira.ui.designsystem.resources.browser_status_loading
import dev.kira.ui.designsystem.resources.browser_status_user_control
import dev.kira.ui.designsystem.resources.browser_status_waiting_approval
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
)

/**
 * Compact docked live browser control bar shown cleanly above the chat composer while an
 * on-device (or daemon) live browser session is active.
 */
@Composable
fun KiraLiveBrowserBar(
    session: LiveBrowserBarUi,
    onTakeControl: () -> Unit,
    onReturnControl: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Kira.colors
    val strings = LocalKiraStrings.current
    val shape = RoundedCornerShape(14.dp)
    val (statusText, statusTone) = when {
        session.userHasControl || session.status == LiveBrowserStatusUi.USER_CONTROL ->
            stringResource(Res.string.browser_status_user_control) to KiraPillTone.SUCCESS
        session.status == LiveBrowserStatusUi.WAITING_APPROVAL ->
            stringResource(Res.string.browser_status_waiting_approval) to KiraPillTone.WARNING
        session.status == LiveBrowserStatusUi.ERROR ->
            stringResource(Res.string.browser_status_error) to KiraPillTone.DANGER
        session.status == LiveBrowserStatusUi.LOADING ->
            stringResource(Res.string.browser_status_loading) to KiraPillTone.NEUTRAL
        else ->
            stringResource(Res.string.browser_status_browsing) to KiraPillTone.ACCENT
    }
    val headline = buildString {
        append(session.domain.ifBlank { strings.liveBrowserTitle })
        val cleanTitle = session.title.trim()
        if (cleanTitle.isNotEmpty() && !cleanTitle.equals(session.domain, ignoreCase = true)) {
            append(" · ")
            append(cleanTitle)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceElevated)
            .border(1.dp, colors.borderSubtle, shape)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("chat.browser.bar"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KiraVectorIcon(
                kind = if (session.incognito) KiraIconKind.SHIELD else KiraIconKind.GLOBE,
                tint = colors.accent,
                size = 16.dp,
            )
            Text(
                text = headline,
                style = Kira.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).testTag("chat.browser.title"),
            )
            KiraCircleIconButton(
                icon = KiraIconKind.CLOSE,
                contentDescriptionText = stringResource(Res.string.browser_close_session),
                onClick = onClose,
                sizeDp = 28,
                modifier = Modifier.testTag("chat.browser.close"),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f),
            ) {
                KiraStatusPill(
                    text = statusText,
                    tone = statusTone,
                    showDot = true,
                    modifier = Modifier.testTag("chat.browser.status"),
                )
                if (session.incognito) {
                    KiraStatusPill(
                        text = stringResource(Res.string.browser_incognito_badge),
                        tone = KiraPillTone.NEUTRAL,
                    )
                }
            }
            KiraButton(
                text = if (session.userHasControl) strings.browserReturnToKira else strings.browserTakeControl,
                onClick = if (session.userHasControl) onReturnControl else onTakeControl,
                style = if (session.userHasControl) KiraButtonStyle.Secondary else KiraButtonStyle.Primary,
                modifier = Modifier.testTag("chat.browser.take-control"),
            )
        }
    }
}
