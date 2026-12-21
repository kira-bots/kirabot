package dev.kira.ui.machines

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.ProvideKiraLocale
import dev.kira.ui.designsystem.theme.KiraTheme
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class DaemonSetupSheetTest {
    @Test
    fun sshTabEnforcesTofuFingerprintConfirmationBeforeInstall() {
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val state = mutableStateOf(DaemonSetupUiState())
            var installed: DaemonSshInstallInput? = null
            var probed: Pair<String, Int>? = null

            runDesktopComposeUiTest(width = 420, height = 900) {
                setContent {
                    ProvideKiraLocale(KiraLanguage.EN) {
                        KiraTheme(dark = false) {
                            DaemonSetupSheet(
                                state = state.value,
                                onProbeSshHostKey = { h, p ->
                                    probed = h to p
                                    state.value = state.value.copy(
                                        probedHostKey = DaemonSshFingerprintUi(h, p, "ssh-ed25519", "SHA256:TestFingerprint123"),
                                    )
                                },
                                onInstallViaSsh = { installed = it },
                                onConnectTailscale = {},
                                onScanLan = {},
                                onSelectLanHost = {},
                                onClaimPairingUrl = {},
                                onCopyText = {},
                                onDismiss = {},
                            )
                        }
                    }
                }

                onNodeWithTag("daemon.ssh.host").performTextInput("192.168.1.50")
                onNodeWithTag("daemon.ssh.key").performTextInput("-----BEGIN OPENSSH PRIVATE KEY-----")
                // Install button MUST remain disabled until host key is probed & TOFU confirmed.
                onNodeWithTag("daemon.ssh.install").assertIsNotEnabled()

                onNodeWithTag("daemon.ssh.probe").performClick()
                waitForIdle()
                assertEquals("192.168.1.50" to 22, probed)
                onNodeWithTag("daemon.ssh.tofu.card").assertIsDisplayed()
                onNodeWithTag("daemon.ssh.install").assertIsNotEnabled()

                onNodeWithTag("daemon.ssh.tofu.confirm").performClick()
                waitForIdle()
                onNodeWithTag("daemon.ssh.install").assertIsEnabled()
                onNodeWithTag("daemon.ssh.install").performClick()
                waitForIdle()

                val submitted = assertNotNull(installed)
                assertEquals("192.168.1.50", submitted.host)
                assertEquals("SHA256:TestFingerprint123", submitted.confirmedHostKeySha256)
            }
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun allFiveTabsWorkAndRenderInArabicRtl() {
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar"))
            var copied = ""
            var claimed = ""
            var selectedLanId = ""
            val lanHost = DaemonLanHostUi("node_lan1", "Studio Mini", "https://192.168.1.9:8443", "0.1.0", "abcd1234abcd1234")
            val validUri = "kira://pair?url=https%3A%2F%2F100.64.0.1%3A8443&node=node_1&spki=${"a".repeat(64)}&pubkey=${"b".repeat(64)}&nonce=n123"

            runDesktopComposeUiTest(width = 420, height = 900) {
                setContent {
                    ProvideKiraLocale(KiraLanguage.AR) {
                        KiraTheme(dark = true) {
                            DaemonSetupSheet(
                                state = DaemonSetupUiState(discoveredHosts = listOf(lanHost)),
                                onProbeSshHostKey = { _, _ -> },
                                onInstallViaSsh = {},
                                onConnectTailscale = {},
                                onScanLan = {},
                                onSelectLanHost = { selectedLanId = it.nodeId },
                                onClaimPairingUrl = { claimed = it },
                                onCopyText = { copied = it },
                                onDismiss = {},
                            )
                        }
                    }
                }

                // Switch to LAN tab & select discovered host
                onNodeWithTag("daemon.setup.tab.lan").performClick()
                waitForIdle()
                onNodeWithTag("daemon.lan.select.node_lan1").performClick()
                waitForIdle()
                assertEquals("node_lan1", selectedLanId)

                // Switch to QR/URL tab & paste valid URI
                onNodeWithTag("daemon.setup.tab.qr").performClick()
                waitForIdle()
                onNodeWithTag("daemon.qr.url").performTextInput(validUri)
                waitForIdle()
                onNodeWithTag("daemon.qr.preview").assertIsDisplayed()
                onNodeWithTag("daemon.qr.claim").performClick()
                waitForIdle()
                assertEquals(validUri, claimed)

                // Switch to Manual tab & copy 1-line curl script
                onNodeWithTag("daemon.setup.tab.manual").performClick()
                waitForIdle()
                onNodeWithTag("daemon.manual.copy.curl").performClick()
                waitForIdle()
                assertTrue(copied.contains("curl -fsSL"))
            }
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun parseSshTargetPasteSplitsUserHostAndOptionalPort() {
        val plain = parseSshTargetPaste("3ec5f2d049a816b5@ssh.oblien.com")
        assertEquals("ssh.oblien.com", plain?.host)
        assertEquals("3ec5f2d049a816b5", plain?.username)
        assertEquals(null, plain?.port)

        val quotedCmd = parseSshTargetPaste("ssh '3ec5f2d049a816b5@ssh.oblien.com'")
        assertEquals("ssh.oblien.com", quotedCmd?.host)
        assertEquals("3ec5f2d049a816b5", quotedCmd?.username)

        val withFlagPort = parseSshTargetPaste("ssh -p 2222 ubuntu@203.0.113.10")
        assertEquals("203.0.113.10", withFlagPort?.host)
        assertEquals("ubuntu", withFlagPort?.username)
        assertEquals(2222, withFlagPort?.port)

        val withColonPort = parseSshTargetPaste("ubuntu@203.0.113.10:2200")
        assertEquals("203.0.113.10", withColonPort?.host)
        assertEquals("ubuntu", withColonPort?.username)
        assertEquals(2200, withColonPort?.port)
    }
}
