package dev.kira.ui.designsystem.security

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraAtmosphericCanvas
import dev.kira.ui.designsystem.components.KiraAuraOrb
import dev.kira.ui.designsystem.components.KiraHeroPillButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.theme.Kira
import dev.kira.ui.designsystem.theme.KiraSpacing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Platform biometric / device-credential authenticator SPI (T-R1-SEC-02). */
fun interface BiometricAuthenticator {
    suspend fun authenticate(reason: String): Boolean
}

/**
 * App lock state machine: locks on background timeout or explicit lock, gates deep links until unlocked
 * (T-R1-SEC-02, T-R1-UI-03, AT-SEC-18).
 */
class AppLockController(
    private val enabled: Boolean = false,
    private val timeoutMillis: Long = 60_000L,
    private val nowMillis: () -> Long = { 0L },
) {
    private val _locked = MutableStateFlow(enabled)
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
) {
    val strings = LocalKiraStrings.current
    KiraAtmosphericCanvas(
        modifier = modifier.testTag("kira.lockscreen"),
        centerGlow = true,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(KiraSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(KiraSpacing.l, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            KiraAuraOrb(size = 96.dp, active = false, showRings = true)
            Text(
                text = strings.lockedTitle,
                style = Kira.typography.display.copy(fontWeight = FontWeight.Bold),
                color = Kira.colors.onSurface,
            )
            Text(
                text = "Your local encrypted vault is protected.",
                style = Kira.typography.body,
                color = Kira.colors.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            KiraHeroPillButton(
                text = strings.unlock,
                icon = KiraIconKind.LOCK,
                onClick = onUnlock,
                modifier = Modifier.testTag("kira.unlock"),
            )
        }
    }
}
