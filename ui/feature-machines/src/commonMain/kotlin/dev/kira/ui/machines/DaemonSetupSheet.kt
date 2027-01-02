@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.machines

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraDivider
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraPillTone
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraStatusPill
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.components.KiraVectorIcon
import dev.kira.ui.designsystem.components.kiraClickable
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.daemon_relay_advanced_toggle
import dev.kira.ui.designsystem.resources.daemon_relay_builtin_active
import dev.kira.ui.designsystem.resources.daemon_update_relay_placeholder
import dev.kira.ui.designsystem.resources.daemon_lan_empty
import dev.kira.ui.designsystem.resources.daemon_lan_scan
import dev.kira.ui.designsystem.resources.daemon_lan_select
import dev.kira.ui.designsystem.resources.daemon_err_conn_refused
import dev.kira.ui.designsystem.resources.daemon_err_dns
import dev.kira.ui.designsystem.resources.daemon_err_timeout
import dev.kira.ui.designsystem.resources.daemon_err_tls
import dev.kira.ui.designsystem.resources.daemon_manual_copy
import dev.kira.ui.designsystem.resources.daemon_manual_curl_heading
import dev.kira.ui.designsystem.resources.daemon_manual_docker_heading
import dev.kira.ui.designsystem.resources.daemon_manual_hint
import dev.kira.ui.designsystem.resources.daemon_manual_proxy_heading
import dev.kira.ui.designsystem.resources.daemon_qr_claim_action
import dev.kira.ui.designsystem.resources.daemon_qr_invalid_url
import dev.kira.ui.designsystem.resources.daemon_qr_preview
import dev.kira.ui.designsystem.resources.daemon_qr_scan_button
import dev.kira.ui.designsystem.resources.daemon_qr_url_placeholder
import dev.kira.ui.designsystem.resources.daemon_setup_subtitle
import dev.kira.ui.designsystem.resources.daemon_setup_title
import dev.kira.ui.designsystem.resources.daemon_setup_working
import dev.kira.ui.designsystem.resources.daemon_ssh_auth_key
import dev.kira.ui.designsystem.resources.daemon_ssh_auth_password
import dev.kira.ui.designsystem.resources.daemon_ssh_host
import dev.kira.ui.designsystem.resources.daemon_ssh_install_pair
import dev.kira.ui.designsystem.resources.daemon_ssh_password
import dev.kira.ui.designsystem.resources.daemon_ssh_port
import dev.kira.ui.designsystem.resources.daemon_ssh_private_key
import dev.kira.ui.designsystem.resources.daemon_ssh_probe_action
import dev.kira.ui.designsystem.resources.daemon_ssh_tofu_confirm
import dev.kira.ui.designsystem.resources.daemon_ssh_tofu_heading
import dev.kira.ui.designsystem.resources.daemon_ssh_unsupported_notice
import dev.kira.ui.designsystem.resources.daemon_ssh_username
import dev.kira.ui.designsystem.resources.daemon_tab_lan
import dev.kira.ui.designsystem.resources.daemon_tab_manual
import dev.kira.ui.designsystem.resources.daemon_tab_qr
import dev.kira.ui.designsystem.resources.daemon_tab_ssh
import dev.kira.ui.designsystem.resources.daemon_tab_tailscale
import dev.kira.ui.designsystem.resources.daemon_tailscale_address
import dev.kira.ui.designsystem.resources.daemon_tailscale_connect
import dev.kira.ui.designsystem.resources.daemon_tailscale_label
import dev.kira.ui.designsystem.resources.daemon_tailscale_nonce
import dev.kira.ui.designsystem.resources.daemon_tailscale_port
import dev.kira.ui.designsystem.resources.diagnostics_copied
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraRadius
import org.jetbrains.compose.resources.stringResource

enum class DaemonSetupTab(val tag: String) {
    SSH("ssh"),
    TAILSCALE("tailscale"),
    LAN("lan"),
    QR_URL("qr"),
    MANUAL("manual"),
}

enum class DaemonSshAuthKind(val tag: String) {
    SSH_KEY("key"),
    PASSWORD("password"),
}

@Immutable
data class DaemonSshFingerprintUi(
    val host: String,
    val port: Int,
    val algorithm: String,
    val sha256Fingerprint: String,
)

@Immutable
data class DaemonLanHostUi(
    val nodeId: String,
    val label: String,
    val endpointUrl: String,
    val version: String = "",
    val spkiPrefix: String = "",
)

@Immutable
data class DaemonSetupUiState(
    val busy: Boolean = false,
    val sshSupported: Boolean = true,
    val probedHostKey: DaemonSshFingerprintUi? = null,
    val discoveredHosts: List<DaemonLanHostUi> = emptyList(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val relayUrl: String = "",
    val curlCommand: String = DEFAULT_CURL_INSTALL_COMMAND,
    val proxyCurlCommand: String = DEFAULT_PROXY_CURL_INSTALL_COMMAND,
    val dockerComposeYaml: String = DEFAULT_DOCKER_COMPOSE_YAML,
)

@Immutable
data class DaemonSshInstallInput(
    val host: String,
    val port: Int,
    val username: String,
    val authKind: DaemonSshAuthKind,
    val privateKeyPem: String?,
    val password: String?,
    val confirmedHostKeySha256: String,
)

@Immutable
data class DaemonTailscaleInput(
    val host: String,
    val port: Int,
    val label: String,
    val nonceOrPairingUrl: String,
)

private val ltrUriKeyboard = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    keyboardType = KeyboardType.Uri,
    imeAction = ImeAction.Next,
)

private val numericKeyboard = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    keyboardType = KeyboardType.Number,
    imeAction = ImeAction.Next,
)

@Immutable
internal data class ParsedPairingPreview(
    val nodeId: String,
    val spkiPrefix: String,
    val hasRelay: Boolean = false,
)

internal fun parsePairingUrlPreview(raw: String): ParsedPairingPreview? {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("kira://pair?", ignoreCase = true)) return null
    val query = trimmed.substringAfter('?', "")
    val params = query.split('&').mapNotNull { pair ->
        val idx = pair.indexOf('=')
        if (idx <= 0) null else pair.substring(0, idx) to pair.substring(idx + 1)
    }.toMap()
    val node = params["node"]?.takeIf { it.isNotBlank() } ?: return null
    val spki = params["spki"]?.lowercase()?.takeIf { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } }
        ?: return null
    val pubkey = params["pubkey"]?.lowercase()?.takeIf { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } }
        ?: return null
    val nonce = params["nonce"]?.takeIf { it.isNotBlank() } ?: return null
    val url = params["url"]?.takeIf { it.isNotBlank() }.orEmpty()
    val relay = params["relay"]?.takeIf { it.isNotBlank() }.orEmpty()
    if (pubkey.isEmpty() || nonce.isEmpty() || (url.isEmpty() && relay.isEmpty())) return null
    return ParsedPairingPreview(nodeId = node, spkiPrefix = spki.take(16), hasRelay = relay.isNotEmpty())
}

/**
 * Multi-method onboarding sheet for pairing or provisioning a self-hosted `kira-daemon` server:
 * SSH (with explicit TOFU host key fingerprint confirmation), Tailscale IP/MagicDNS,
 * LAN mDNS discovered hosts, QR / `kira://pair?...` URL, and 1-line `curl | sh` / Docker copy tab.
 */
@Composable
fun DaemonSetupSheet(
    state: DaemonSetupUiState,
    onProbeSshHostKey: (host: String, port: Int) -> Unit,
    onInstallViaSsh: (DaemonSshInstallInput) -> Unit,
    onConnectTailscale: (DaemonTailscaleInput) -> Unit,
    onScanLan: () -> Unit,
    onSelectLanHost: (DaemonLanHostUi) -> Unit,
    onClaimPairingUrl: (String) -> Unit,
    onCopyText: (String) -> Unit,
    onDismiss: () -> Unit,
    initialTab: DaemonSetupTab = DaemonSetupTab.SSH,
    onScanQr: (() -> Unit)? = null,
    onRelayUrlChange: ((String) -> Unit)? = null,
) {
    val strings = LocalKiraStrings.current
    var activeTab by rememberSaveable { mutableStateOf(initialTab) }

    // SSH tab state
    var sshHost by rememberSaveable { mutableStateOf("") }
    var sshPort by rememberSaveable { mutableStateOf("22") }
    var sshUser by rememberSaveable { mutableStateOf("ubuntu") }
    var sshAuthKind by rememberSaveable { mutableStateOf(DaemonSshAuthKind.SSH_KEY) }
    var sshPrivateKey by remember { mutableStateOf("") }
    var sshPassword by remember { mutableStateOf("") }

    // Tailscale tab state
    var tsHost by rememberSaveable { mutableStateOf("") }
    var tsPort by rememberSaveable { mutableStateOf("8443") }
    var tsLabel by rememberSaveable { mutableStateOf("") }
    var tsNonceOrUrl by remember { mutableStateOf("") }

    // QR / URL tab state
    var pairingUrl by remember { mutableStateOf("") }

    // Copy feedback state
    var copiedBlock by remember { mutableStateOf<String?>(null) }

    // Reset TOFU confirmation whenever host/port/fingerprint changes without mutating state in composition.
    val parsedSshPort = sshPort.trim().toIntOrNull() ?: 22
    val matchingFingerprint = state.probedHostKey?.takeIf {
        it.host.equals(sshHost.trim(), ignoreCase = true) && it.port == parsedSshPort
    }
    var tofuConfirmed by remember(matchingFingerprint?.sha256Fingerprint, sshHost.trim(), parsedSshPort) {
        mutableStateOf(false)
    }

    DisposableEffect(Unit) {
        onDispose {
            sshPrivateKey = ""
            sshPassword = ""
            tsNonceOrUrl = ""
            pairingUrl = ""
        }
    }

    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val hideKeyboard: () -> Unit = {
        focusManager.clearFocus()
        keyboardController?.hide()
    }
    val doneKeyboardOptions = KeyboardOptions(
        capitalization = KeyboardCapitalization.None,
        autoCorrectEnabled = false,
        keyboardType = KeyboardType.Uri,
        imeAction = ImeAction.Done,
    )

    KiraSheet(
        onDismiss = onDismiss,
        preferHalfHeight = false,
        modifier = Modifier.testTag("daemon.setup.sheet"),
    ) { close ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(Res.string.daemon_setup_title),
                    style = Kira.typography.title,
                    color = Kira.colors.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = strings.cancel,
                    onClick = {
                        hideKeyboard()
                        close()
                    },
                    modifier = Modifier.testTag("daemon.setup.close"),
                )
            }
            Text(
                text = stringResource(Res.string.daemon_setup_subtitle),
                style = Kira.typography.body,
                color = Kira.colors.onSurfaceVariant,
            )

            // Wrap transport mode chips cleanly so all 5 options stay visible without right-margin clipping
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                DaemonSetupTab.entries.forEach { tab ->
                    KiraChip(
                        label = stringResource(
                            when (tab) {
                                DaemonSetupTab.SSH -> Res.string.daemon_tab_ssh
                                DaemonSetupTab.TAILSCALE -> Res.string.daemon_tab_tailscale
                                DaemonSetupTab.LAN -> Res.string.daemon_tab_lan
                                DaemonSetupTab.QR_URL -> Res.string.daemon_tab_qr
                                DaemonSetupTab.MANUAL -> Res.string.daemon_tab_manual
                            },
                        ),
                        selected = activeTab == tab,
                        onClick = {
                            if (!state.busy) {
                                hideKeyboard()
                                activeTab = tab
                            }
                        },
                        modifier = Modifier.testTag("daemon.setup.tab.${tab.tag}"),
                    )
                }
            }

            KiraDivider()

            when (activeTab) {
                DaemonSetupTab.SSH -> {
                    if (!state.sshSupported) {
                        Text(
                            text = stringResource(Res.string.daemon_ssh_unsupported_notice),
                            style = Kira.typography.body,
                            color = Kira.colors.warning,
                            modifier = Modifier.testTag("daemon.ssh.unsupported"),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(Res.string.daemon_ssh_host),
                            style = Kira.typography.caption,
                            color = Kira.colors.onSurfaceVariant,
                            modifier = Modifier.testTag("daemon.ssh.host.label"),
                        )
                        KiraTextField(
                            value = sshHost,
                            onValueChange = { raw ->
                                val split = parseSshTargetPaste(raw)
                                if (split != null) {
                                    sshHost = split.host
                                    if (!split.username.isNullOrBlank()) sshUser = split.username
                                    if (split.port != null) sshPort = split.port.toString()
                                } else {
                                    sshHost = raw
                                }
                            },
                            placeholder = "server.example.com",
                            singleLine = true,
                            enabled = !state.busy,
                            textDirection = TextDirection.Ltr,
                            keyboardOptions = ltrUriKeyboard,
                            modifier = Modifier.fillMaxWidth(),
                            inputModifier = Modifier.testTag("daemon.ssh.host"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1.4f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(Res.string.daemon_ssh_username),
                                style = Kira.typography.caption,
                                color = Kira.colors.onSurfaceVariant,
                                modifier = Modifier.testTag("daemon.ssh.username.label"),
                            )
                            KiraTextField(
                                value = sshUser,
                                onValueChange = { sshUser = it },
                                placeholder = "ubuntu",
                                singleLine = true,
                                enabled = !state.busy,
                                textDirection = TextDirection.Ltr,
                                modifier = Modifier.fillMaxWidth(),
                                inputModifier = Modifier.testTag("daemon.ssh.username"),
                            )
                        }
                        Column(
                            modifier = Modifier.weight(0.8f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(Res.string.daemon_ssh_port),
                                style = Kira.typography.caption,
                                color = Kira.colors.onSurfaceVariant,
                                modifier = Modifier.testTag("daemon.ssh.port.label"),
                            )
                            KiraTextField(
                                value = sshPort,
                                onValueChange = { sshPort = it.filter(Char::isDigit).take(5) },
                                placeholder = "22",
                                singleLine = true,
                                enabled = !state.busy,
                                textDirection = TextDirection.Ltr,
                                keyboardOptions = numericKeyboard,
                                modifier = Modifier.fillMaxWidth(),
                                inputModifier = Modifier.testTag("daemon.ssh.port"),
                            )
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DaemonSshAuthKind.entries.forEach { kind ->
                            KiraChip(
                                label = stringResource(
                                    when (kind) {
                                        DaemonSshAuthKind.SSH_KEY -> Res.string.daemon_ssh_auth_key
                                        DaemonSshAuthKind.PASSWORD -> Res.string.daemon_ssh_auth_password
                                    },
                                ),
                                selected = sshAuthKind == kind,
                                onClick = { if (!state.busy) sshAuthKind = kind },
                                modifier = Modifier.testTag("daemon.ssh.auth.${kind.tag}"),
                            )
                        }
                    }
                    if (sshAuthKind == DaemonSshAuthKind.SSH_KEY) {
                        KiraTextField(
                            value = sshPrivateKey,
                            onValueChange = { sshPrivateKey = it },
                            placeholder = stringResource(Res.string.daemon_ssh_private_key),
                            singleLine = false,
                            maxLines = 4,
                            enabled = !state.busy,
                            textDirection = TextDirection.Ltr,
                            modifier = Modifier.fillMaxWidth(),
                            inputModifier = Modifier.testTag("daemon.ssh.key"),
                        )
                    } else {
                        KiraTextField(
                            value = sshPassword,
                            onValueChange = { sshPassword = it },
                            placeholder = stringResource(Res.string.daemon_ssh_password),
                            singleLine = true,
                            password = true,
                            enabled = !state.busy,
                            textDirection = TextDirection.Ltr,
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.None,
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                            inputModifier = Modifier.testTag("daemon.ssh.password"),
                        )
                    }

                    KiraButton(
                        text = stringResource(Res.string.daemon_ssh_probe_action),
                        onClick = { onProbeSshHostKey(sshHost.trim(), parsedSshPort) },
                        enabled = !state.busy && state.sshSupported && sshHost.isNotBlank() && parsedSshPort in 1..65_535,
                        style = KiraButtonStyle.Secondary,
                        icon = KiraIconKind.SHIELD,
                        modifier = Modifier.testTag("daemon.ssh.probe"),
                    )

                    if (matchingFingerprint != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Kira.colors.surfaceVariant, RoundedCornerShape(KiraRadius.m))
                                .border(1.dp, Kira.colors.outline, RoundedCornerShape(KiraRadius.m))
                                .padding(12.dp)
                                .testTag("daemon.ssh.tofu.card"),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = stringResource(Res.string.daemon_ssh_tofu_heading),
                                style = Kira.typography.label,
                                color = Kira.colors.onSurface,
                            )
                            Text(
                                text = "${matchingFingerprint.algorithm} · ${matchingFingerprint.sha256Fingerprint}",
                                style = Kira.typography.body.copy(fontFamily = FontFamily.Monospace),
                                color = Kira.colors.onSurface,
                                modifier = Modifier.testTag("daemon.ssh.tofu.fingerprint"),
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                val confirmText = stringResource(Res.string.daemon_ssh_tofu_confirm)
                                KiraSwitch(
                                    checked = tofuConfirmed,
                                    onCheckedChange = { tofuConfirmed = it },
                                    enabled = !state.busy,
                                    label = confirmText,
                                    modifier = Modifier.testTag("daemon.ssh.tofu.confirm"),
                                )
                                Text(confirmText, style = Kira.typography.body, color = Kira.colors.onSurface)
                            }
                        }
                    }

                    val hasCreds = when (sshAuthKind) {
                        DaemonSshAuthKind.SSH_KEY -> sshPrivateKey.isNotBlank()
                        DaemonSshAuthKind.PASSWORD -> sshPassword.isNotEmpty()
                    }
                    KiraButton(
                        text = stringResource(Res.string.daemon_ssh_install_pair),
                        onClick = {
                            hideKeyboard()
                            val fp = matchingFingerprint?.sha256Fingerprint ?: return@KiraButton
                            onInstallViaSsh(
                                DaemonSshInstallInput(
                                    host = sshHost.trim(),
                                    port = parsedSshPort,
                                    username = sshUser.trim(),
                                    authKind = sshAuthKind,
                                    privateKeyPem = if (sshAuthKind == DaemonSshAuthKind.SSH_KEY) sshPrivateKey.trim() else null,
                                    password = if (sshAuthKind == DaemonSshAuthKind.PASSWORD) sshPassword else null,
                                    confirmedHostKeySha256 = fp,
                                ),
                            )
                        },
                        enabled = !state.busy && state.sshSupported && sshHost.isNotBlank() &&
                            sshUser.isNotBlank() && hasCreds && matchingFingerprint != null && tofuConfirmed,
                        busy = state.busy,
                        icon = KiraIconKind.TERMINAL,
                        modifier = Modifier.fillMaxWidth().testTag("daemon.ssh.install"),
                    )
                }

                DaemonSetupTab.TAILSCALE -> {
                    KiraTextField(
                        value = tsHost,
                        onValueChange = { tsHost = it },
                        placeholder = stringResource(Res.string.daemon_tailscale_address),
                        singleLine = true,
                        enabled = !state.busy,
                        textDirection = TextDirection.Ltr,
                        keyboardOptions = ltrUriKeyboard,
                        modifier = Modifier.fillMaxWidth(),
                        inputModifier = Modifier.testTag("daemon.tailscale.host"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        KiraTextField(
                            value = tsLabel,
                            onValueChange = { tsLabel = it },
                            placeholder = stringResource(Res.string.daemon_tailscale_label),
                            singleLine = true,
                            enabled = !state.busy,
                            modifier = Modifier.weight(1.4f),
                            inputModifier = Modifier.testTag("daemon.tailscale.label"),
                        )
                        KiraTextField(
                            value = tsPort,
                            onValueChange = { tsPort = it.filter(Char::isDigit).take(5) },
                            placeholder = stringResource(Res.string.daemon_tailscale_port),
                            singleLine = true,
                            enabled = !state.busy,
                            textDirection = TextDirection.Ltr,
                            keyboardOptions = numericKeyboard,
                            modifier = Modifier.weight(0.8f),
                            inputModifier = Modifier.testTag("daemon.tailscale.port"),
                        )
                    }
                    KiraTextField(
                        value = tsNonceOrUrl,
                        onValueChange = { tsNonceOrUrl = it },
                        placeholder = stringResource(Res.string.daemon_tailscale_nonce),
                        singleLine = true,
                        enabled = !state.busy,
                        textDirection = TextDirection.Ltr,
                        keyboardOptions = doneKeyboardOptions,
                        modifier = Modifier.fillMaxWidth(),
                        inputModifier = Modifier.testTag("daemon.tailscale.nonce"),
                    )
                    val parsedTsPort = tsPort.trim().toIntOrNull() ?: 8443
                    KiraButton(
                        text = stringResource(Res.string.daemon_tailscale_connect),
                        onClick = {
                            hideKeyboard()
                            onConnectTailscale(
                                DaemonTailscaleInput(
                                    host = tsHost.trim(),
                                    port = parsedTsPort,
                                    label = tsLabel.trim(),
                                    nonceOrPairingUrl = tsNonceOrUrl.trim(),
                                ),
                            )
                        },
                        enabled = !state.busy && tsHost.isNotBlank() && parsedTsPort in 1..65_535,
                        busy = state.busy,
                        icon = KiraIconKind.GLOBE,
                        modifier = Modifier.fillMaxWidth().testTag("daemon.tailscale.connect"),
                    )
                }

                DaemonSetupTab.LAN -> {
                    KiraButton(
                        text = stringResource(Res.string.daemon_lan_scan),
                        onClick = onScanLan,
                        enabled = !state.busy,
                        style = KiraButtonStyle.Secondary,
                        icon = KiraIconKind.REFRESH,
                        modifier = Modifier.testTag("daemon.lan.scan"),
                    )
                    if (state.discoveredHosts.isEmpty()) {
                        Text(
                            text = stringResource(Res.string.daemon_lan_empty),
                            style = Kira.typography.body,
                            color = Kira.colors.onSurfaceVariant,
                            modifier = Modifier.testTag("daemon.lan.empty"),
                        )
                    } else {
                        state.discoveredHosts.forEach { host ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Kira.colors.surfaceVariant, RoundedCornerShape(KiraRadius.m))
                                    .padding(12.dp)
                                    .testTag("daemon.lan.host.${host.nodeId}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(host.label, style = Kira.typography.label, color = Kira.colors.onSurface)
                                    Text(
                                        host.endpointUrl,
                                        style = Kira.typography.body.copy(fontFamily = FontFamily.Monospace),
                                        color = Kira.colors.onSurfaceVariant,
                                    )
                                    if (host.spkiPrefix.isNotBlank()) {
                                        Text(
                                            "SPKI ${host.spkiPrefix}…",
                                            style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                            color = Kira.colors.onSurfaceVariant,
                                        )
                                    }
                                }
                                KiraButton(
                                    text = stringResource(Res.string.daemon_lan_select),
                                    onClick = { onSelectLanHost(host) },
                                    enabled = !state.busy,
                                    modifier = Modifier.testTag("daemon.lan.select.${host.nodeId}"),
                                )
                            }
                        }
                    }
                }

                DaemonSetupTab.QR_URL -> {
                    if (onScanQr != null) {
                        KiraButton(
                            text = stringResource(Res.string.daemon_qr_scan_button),
                            onClick = onScanQr,
                            enabled = !state.busy,
                            style = KiraButtonStyle.Secondary,
                            icon = KiraIconKind.EYE,
                            modifier = Modifier.testTag("daemon.qr.scan"),
                        )
                    }
                    KiraTextField(
                        value = pairingUrl,
                        onValueChange = { pairingUrl = it },
                        placeholder = stringResource(Res.string.daemon_qr_url_placeholder),
                        singleLine = false,
                        maxLines = 3,
                        enabled = !state.busy,
                        textDirection = TextDirection.Ltr,
                        keyboardOptions = doneKeyboardOptions,
                        modifier = Modifier.fillMaxWidth(),
                        inputModifier = Modifier.testTag("daemon.qr.url"),
                    )
                    if (onRelayUrlChange != null) {
                        var showAdvancedQrRelay by remember { mutableStateOf(state.relayUrl.isNotBlank()) }
                        Text(
                            text = stringResource(Res.string.daemon_relay_builtin_active),
                            style = Kira.typography.caption,
                            color = Kira.colors.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .kiraClickable(onClick = { showAdvancedQrRelay = !showAdvancedQrRelay })
                                .padding(vertical = 4.dp)
                                .testTag("daemon.relay.advanced.toggle"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(Res.string.daemon_relay_advanced_toggle),
                                style = Kira.typography.caption,
                                color = Kira.colors.onSurfaceVariant,
                            )
                            KiraVectorIcon(
                                kind = if (showAdvancedQrRelay) KiraIconKind.CHEVRON_DOWN else KiraIconKind.CHEVRON_RIGHT,
                                tint = Kira.colors.onSurfaceVariant,
                                size = 16.dp,
                            )
                        }
                        if (showAdvancedQrRelay) {
                            KiraTextField(
                                value = state.relayUrl,
                                onValueChange = onRelayUrlChange,
                                placeholder = stringResource(Res.string.daemon_update_relay_placeholder),
                                singleLine = true,
                                enabled = !state.busy,
                                textDirection = TextDirection.Ltr,
                                keyboardOptions = ltrUriKeyboard,
                                modifier = Modifier.fillMaxWidth(),
                                inputModifier = Modifier.testTag("daemon.relay.url"),
                            )
                        }
                    }
                    val preview = remember(pairingUrl) { parsePairingUrlPreview(pairingUrl) }
                    if (pairingUrl.isNotBlank()) {
                        if (preview != null) {
                            KiraStatusPill(
                                text = stringResource(Res.string.daemon_qr_preview, preview.nodeId, preview.spkiPrefix),
                                tone = KiraPillTone.SUCCESS,
                                modifier = Modifier.testTag("daemon.qr.preview"),
                            )
                        } else {
                            Text(
                                text = stringResource(Res.string.daemon_qr_invalid_url),
                                style = Kira.typography.body,
                                color = Kira.colors.danger,
                                modifier = Modifier.testTag("daemon.qr.invalid"),
                            )
                        }
                    }
                    KiraButton(
                        text = stringResource(Res.string.daemon_qr_claim_action),
                        onClick = {
                            hideKeyboard()
                            onClaimPairingUrl(pairingUrl.trim())
                        },
                        enabled = !state.busy && preview != null,
                        busy = state.busy,
                        icon = KiraIconKind.CHECK,
                        modifier = Modifier.fillMaxWidth().testTag("daemon.qr.claim"),
                    )
                }

                DaemonSetupTab.MANUAL -> {
                    Text(
                        text = stringResource(Res.string.daemon_manual_hint),
                        style = Kira.typography.body,
                        color = Kira.colors.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(Res.string.daemon_relay_builtin_active),
                        style = Kira.typography.caption,
                        color = Kira.colors.onSurfaceVariant,
                    )
                    if (onRelayUrlChange != null) {
                        var showAdvancedManualRelay by remember { mutableStateOf(state.relayUrl.isNotBlank()) }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .kiraClickable(onClick = { showAdvancedManualRelay = !showAdvancedManualRelay })
                                .padding(vertical = 4.dp)
                                .testTag("daemon.manual.relay.advanced.toggle"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(Res.string.daemon_relay_advanced_toggle),
                                style = Kira.typography.caption,
                                color = Kira.colors.onSurfaceVariant,
                            )
                            KiraVectorIcon(
                                kind = if (showAdvancedManualRelay) KiraIconKind.CHEVRON_DOWN else KiraIconKind.CHEVRON_RIGHT,
                                tint = Kira.colors.onSurfaceVariant,
                                size = 16.dp,
                            )
                        }
                        if (showAdvancedManualRelay) {
                            KiraTextField(
                                value = state.relayUrl,
                                onValueChange = onRelayUrlChange,
                                placeholder = stringResource(Res.string.daemon_update_relay_placeholder),
                                singleLine = true,
                                enabled = !state.busy,
                                textDirection = TextDirection.Ltr,
                                keyboardOptions = ltrUriKeyboard,
                                modifier = Modifier.fillMaxWidth(),
                                inputModifier = Modifier.testTag("daemon.manual.relay.url"),
                            )
                        }
                    }
                    CommandCopyCard(
                        heading = stringResource(Res.string.daemon_manual_curl_heading),
                        command = state.curlCommand,
                        copied = copiedBlock == "curl",
                        onCopy = {
                            onCopyText(state.curlCommand)
                            copiedBlock = "curl"
                        },
                        buttonTag = "daemon.manual.copy.curl",
                    )
                    CommandCopyCard(
                        heading = stringResource(Res.string.daemon_manual_proxy_heading),
                        command = state.proxyCurlCommand,
                        copied = copiedBlock == "proxy",
                        onCopy = {
                            onCopyText(state.proxyCurlCommand)
                            copiedBlock = "proxy"
                        },
                        buttonTag = "daemon.manual.copy.proxy",
                    )
                    CommandCopyCard(
                        heading = stringResource(Res.string.daemon_manual_docker_heading),
                        command = state.dockerComposeYaml,
                        copied = copiedBlock == "docker",
                        onCopy = {
                            onCopyText(state.dockerComposeYaml)
                            copiedBlock = "docker"
                        },
                        buttonTag = "daemon.manual.copy.docker",
                    )
                }
            }

            if (state.busy) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Kira.colors.surfaceVariant, RoundedCornerShape(KiraRadius.m))
                        .border(1.dp, Kira.colors.outline, RoundedCornerShape(KiraRadius.m))
                        .padding(12.dp)
                        .testTag("daemon.setup.busy")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = state.statusMessage ?: stringResource(Res.string.daemon_setup_working),
                        style = Kira.typography.body,
                        color = Kira.colors.onSurface,
                    )
                }
            }
            state.errorMessage?.takeIf { it.isNotBlank() && !state.busy }?.let { err ->
                val friendlyErr = formatFriendlyDaemonError(err)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Kira.colors.danger.copy(alpha = 0.12f), RoundedCornerShape(KiraRadius.m))
                        .border(1.dp, Kira.colors.danger.copy(alpha = 0.35f), RoundedCornerShape(KiraRadius.m))
                        .padding(12.dp)
                        .testTag("daemon.setup.error")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Text(
                        text = friendlyErr,
                        style = Kira.typography.body,
                        color = Kira.colors.danger,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun CommandCopyCard(
    heading: String,
    command: String,
    copied: Boolean,
    onCopy: () -> Unit,
    buttonTag: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Kira.colors.surfaceVariant, RoundedCornerShape(KiraRadius.m))
            .border(1.dp, Kira.colors.outline, RoundedCornerShape(KiraRadius.m))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(heading, style = Kira.typography.label, color = Kira.colors.onSurface, modifier = Modifier.weight(1f))
            KiraButton(
                text = if (copied) stringResource(Res.string.diagnostics_copied) else stringResource(Res.string.daemon_manual_copy),
                onClick = onCopy,
                style = KiraButtonStyle.Secondary,
                icon = if (copied) KiraIconKind.CHECK else KiraIconKind.COPY,
                modifier = Modifier.testTag(buttonTag),
            )
        }
        Text(
            text = command,
            style = Kira.typography.caption.copy(fontFamily = FontFamily.Monospace),
            color = Kira.colors.onSurface,
        )
    }
}

@Immutable
data class ParsedSshTarget(
    val host: String,
    val username: String? = null,
    val port: Int? = null,
)

private val SSH_PORT_REGEX = Regex("""(?:^|\s)-p\s+(\d{1,5})(?:\s|$)""")
private val SSH_WHITESPACE_REGEX = Regex("""\s+""")

/**
 * Auto-splits pasted SSH strings such as `user@ssh.oblien.com`, `ssh 'user@ssh.oblien.com'`,
 * `ssh -p 2222 user@host`, or `user@host:2222` so users never end up with Host & Username swapped.
 */
fun parseSshTargetPaste(raw: String): ParsedSshTarget? {
    val trimmed = raw.trim()
    if (!trimmed.contains('@') && !trimmed.startsWith("ssh ", ignoreCase = true)) return null
    var work = trimmed
    if (work.startsWith("ssh ", ignoreCase = true)) {
        work = work.removePrefix("ssh ").removePrefix("SSH ").trim()
    }
    var port: Int? = null
    SSH_PORT_REGEX.find(work)?.let { m ->
        port = m.groupValues[1].toIntOrNull()?.takeIf { it in 1..65_535 }
        work = work.removeRange(m.range).trim()
    }
    val tokens = work.split(SSH_WHITESPACE_REGEX).map { it.trim('\'', '"') }.filter { it.isNotEmpty() }
    val targetToken = tokens.firstOrNull { '@' in it } ?: tokens.lastOrNull() ?: return null
    val atIdx = targetToken.indexOf('@')
    if (atIdx <= 0 || atIdx >= targetToken.lastIndex) return null
    val user = targetToken.substring(0, atIdx).trim()
    val hostAndPort = targetToken.substring(atIdx + 1).trim()
    val colonIdx = hostAndPort.lastIndexOf(':')
    val (host, inlinePort) = if (colonIdx > 0 && hostAndPort.count { it == ':' } == 1) {
        val p = hostAndPort.substring(colonIdx + 1).toIntOrNull()?.takeIf { it in 1..65_535 }
        if (p != null) hostAndPort.substring(0, colonIdx) to p else hostAndPort to null
    } else {
        hostAndPort to null
    }
    if (host.isBlank() || user.isBlank()) return null
    return ParsedSshTarget(host = host, username = user, port = port ?: inlinePort)
}

@Composable
private fun formatFriendlyDaemonError(raw: String): String {
    val lower = raw.lowercase()
    return when {
        "_kcfstreamerrorcodekey=61" in lower || "code=-1004" in lower || "connection refused" in lower || "econnrefused" in lower ->
            stringResource(Res.string.daemon_err_conn_refused)
        "code=-1001" in lower || "timed out" in lower || "timeout" in lower ->
            stringResource(Res.string.daemon_err_timeout)
        "code=-1003" in lower || "unknownhost" in lower || "failed to lookup address" in lower || "nodename nor servname" in lower ->
            stringResource(Res.string.daemon_err_dns)
        "code=-1200" in lower || "code=-1202" in lower || "spki" in lower || "ssl" in lower || "tls" in lower || "certificate" in lower ->
            stringResource(Res.string.daemon_err_tls)
        else -> raw
    }
}

const val DEFAULT_CURL_INSTALL_COMMAND: String =
    "curl -fsSL https://raw.githubusercontent.com/kira-bots/kirabot/main/daemon/scripts/install.sh | sh"

const val DEFAULT_PROXY_CURL_INSTALL_COMMAND: String =
    "KIRA_PUBLIC_HOST=https://daemon.example.com KIRA_BEHIND_PROXY=1 curl -fsSL https://raw.githubusercontent.com/kira-bots/kirabot/main/daemon/scripts/install.sh | sh"

val DEFAULT_DOCKER_COMPOSE_YAML: String = """
services:
  kira-daemon:
    image: ghcr.io/kira-bots/kira-daemon:latest
    restart: unless-stopped
    ports:
      - "8443:8443"
    volumes:
      - kira_daemon_data:/data
    security_opt:
      - no-new-privileges:true
volumes:
  kira_daemon_data:
""".trimIndent()
