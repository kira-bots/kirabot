package dev.kira.ui.designsystem.security

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPrimaryPillButton
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.lock_unlock_to_continue
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.jetbrains.compose.resources.stringResource

/**
 * Platform biometric / device-credential authenticator SPI (T-R1-SEC-02). The app adapts the platform's user-presence
 * vault to it; there is no default that succeeds without a real prompt.
 */
fun interface BiometricAuthenticator {
    suspend fun authenticate(reason: String): Boolean
}

/**
 * App lock state machine: locks on background timeout or explicit lock, gates deep links until unlocked
 * (T-R1-SEC-02, T-R1-UI-03, AT-SEC-18). [startLocked] is false when the user has just authenticated to open the
 * store, so the same launch does not ask twice.
 */
class AppLockController(
    private val enabled: Boolean = false,
    private val timeoutMillis: Long = 60_000L,
    private val nowMillis: () -> Long = { 0L },
    startLocked: Boolean = enabled,
) {
    private val _locked = MutableStateFlow(enabled && startLocked)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()
    private var backgroundedAt: Long? = null

    fun onBackground() {
        if (!enabled) return
        backgroundedAt = nowMillis()
        if (timeoutMillis == 0L) _locked.value = true
    }

    fun onForeground() {
        if (!enabled) return
        val bg = backgroundedAt ?: return
        if (nowMillis() - bg >= timeoutMillis) {
            _locked.value = true
        }
        backgroundedAt = null
    }

    fun lockNow() {
        if (enabled) _locked.value = true
    }

    suspend fun unlock(authenticator: BiometricAuthenticator, reason: String = "Unlock Kira"): Boolean {
        val ok = authenticator.authenticate(reason)
        if (ok) _locked.value = false
        return ok
    }
}

@Composable
fun KiraLockScreen(
    onUnlock: () -> Unit,
    modifier: Modifier = Modifier,
    message: String? = null,
) {
    val strings = LocalKiraStrings.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Kira.colors.surface)
            .safeDrawingPadding()
            .testTag("kira.lockscreen"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 460.dp).verticalScroll(rememberScrollState()).padding(KiraSpacing.l),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier.size(48.dp).clip(CircleShape).background(Kira.colors.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                KiraVectorIcon(kind = KiraIconKind.LOCK, tint = Kira.colors.primary, size = 22.dp)
            }
            Text(strings.lockedTitle, style = Kira.typography.title, color = Kira.colors.onSurface, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
            Text(stringResource(Res.string.lock_unlock_to_continue), style = Kira.typography.body, color = Kira.colors.onSurfaceVariant, textAlign = TextAlign.Center)
            if (message != null) {
                Text(
                    message,
                    style = Kira.typography.caption,
                    color = Kira.colors.danger,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("kira.lockscreen.message").semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Spacer(Modifier.height(8.dp))
            KiraPrimaryPillButton(
                text = strings.unlock,
                onClick = onUnlock,
                modifier = Modifier.testTag("kira.unlock"),
            )
        }
    }
}
