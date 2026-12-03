package dev.kira.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.ProvideKiraLocale
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.settings_backup_wrong_passphrase
import dev.kira.ui.designsystem.security.KiraLockScreen
import dev.kira.ui.designsystem.theme.KiraTheme
import dev.kira.ui.settings.BackupFailure
import dev.kira.ui.settings.SettingsStatus
import dev.kira.ui.settings.StoreRecoverySheet
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class RecoveryLayoutTest {
    @Composable
    private fun LargeArabicContent(content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
            ProvideKiraLocale(KiraLanguage.AR) { KiraTheme(dark = true, content = content) }
        }
    }

    @Test fun failedRestoreLeavesTheErrorAndCancelReachableOnACompactScreen() = runDesktopComposeUiTest(width = 320, height = 480) {
        var open by mutableStateOf(true)
        var status by mutableStateOf<SettingsStatus?>(null)
        val attempts = mutableListOf<String>()
        setContent {
            LargeArabicContent {
                if (open) {
                    StoreRecoverySheet(
                        status = status, backupAvailable = true, busy = false,
                        onRestore = {
                            attempts += it
                            status = SettingsStatus.BackupFailed(BackupFailure.WRONG_PASSPHRASE)
                        },
                        onDismiss = { open = false },
                    )
                }
            }
        }
        onNodeWithTag("store.recovery.restore").assertIsNotEnabled()
        onNodeWithTag("store.recovery.passphrase").performScrollTo().performTextInput("example passphrase")
        onNodeWithTag("store.recovery.restore").performScrollTo().assertIsDisplayed().performClick()
        val error = localizedText(Res.string.settings_backup_wrong_passphrase, "ar")
        onNodeWithText(error).performScrollTo().assertIsDisplayed()
        onNodeWithTag("store.recovery.close").performScrollTo().assertIsDisplayed().performClick()
        waitForIdle()
        onNodeWithTag("store.recovery.sheet").assertDoesNotExist()
        assertEquals(listOf("example passphrase"), attempts)
    }

    @Test fun lockFailureAndRetryRemainReachableAtLargeText() = runDesktopComposeUiTest(width = 320, height = 420) {
        var unlockAttempts = 0
        val message = "تعذر التحقق من هويتك. حاول مرة أخرى لفتح التطبيق."
        setContent {
            LargeArabicContent {
                KiraLockScreen(onUnlock = { unlockAttempts++ }, message = message)
            }
        }
        onNodeWithText(message).performScrollTo().assertIsDisplayed()
        onNodeWithTag("kira.unlock").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, unlockAttempts)
    }
}
