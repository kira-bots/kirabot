package dev.kira.ui.mcp

import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.designsystem.components.KiraButtonStyle
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraSegmentedControl
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.close
import dev.kira.ui.designsystem.resources.mcp_add_address
import dev.kira.ui.designsystem.resources.mcp_add_args
import dev.kira.ui.designsystem.resources.mcp_add_command
import dev.kira.ui.designsystem.resources.mcp_add_env
import dev.kira.ui.designsystem.resources.mcp_add_folder
import dev.kira.ui.designsystem.resources.mcp_add_kind_local
import dev.kira.ui.designsystem.resources.mcp_add_kind_remote
import dev.kira.ui.designsystem.resources.mcp_add_local_warning
import dev.kira.ui.designsystem.resources.mcp_add_body
import dev.kira.ui.designsystem.resources.mcp_add_failed
import dev.kira.ui.designsystem.resources.mcp_add_failed_browser
import dev.kira.ui.designsystem.resources.mcp_add_failed_cancelled
import dev.kira.ui.designsystem.resources.mcp_add_failed_denied
import dev.kira.ui.designsystem.resources.mcp_add_failed_invalid_url
import dev.kira.ui.designsystem.resources.mcp_add_failed_local
import dev.kira.ui.designsystem.resources.mcp_add_failed_local_variable
import dev.kira.ui.designsystem.resources.mcp_add_failed_needs_https
import dev.kira.ui.designsystem.resources.mcp_add_failed_not_mcp
import dev.kira.ui.designsystem.resources.mcp_add_failed_unreachable
import dev.kira.ui.designsystem.resources.mcp_add_name
import dev.kira.ui.designsystem.resources.mcp_add_start
import dev.kira.ui.designsystem.resources.mcp_add_title
import dev.kira.ui.designsystem.resources.mcp_add_token
import dev.kira.ui.designsystem.resources.mcp_add_waiting
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

/** Why the last attempt to add an MCP server stopped (#55). */
enum class McpConnectProblem {
    INVALID_URL, NEEDS_HTTPS, UNREACHABLE, NOT_MCP, BROWSER_UNAVAILABLE, CANCELLED, DENIED, FAILED,

    /** A local server's command could not start or did not speak MCP (#99). */
    LOCAL_START_FAILED,

    /** A variable line is not `NAME=value` (#99). */
    LOCAL_BAD_VARIABLE,
}

/** The open add-server sheet: whether Kira is connecting (or waiting on a browser sign-in) and why it last failed. */
@Immutable
data class McpConnectUi(
    val busy: Boolean = false,
    val problem: McpConnectProblem? = null,
    /** True on desktop, where a local server can be started as a program (X-02, #99). */
    val stdioSupported: Boolean = false,
)

/** A local server to start on this computer (X-02, #99). */
@Immutable
data class McpLocalInput(
    val command: String,
    val args: List<String>,
    val folder: String,
    /** Raw `NAME=value` lines; parsed by [parseVariables]. */
    val variables: String,
) {
    /** The entered variables, or null when a non-blank line is not `NAME=value`. */
    fun parseVariables(): Map<String, String>? {
        val out = linkedMapOf<String, String>()
        for (line in variables.lines().map(String::trim).filter(String::isNotEmpty)) {
            val eq = line.indexOf('=')
            if (eq <= 0) return null
            out[line.substring(0, eq).trim()] = line.substring(eq + 1)
        }
        return out
    }

    companion object {
        /** Splits arguments on spaces; text in double quotes stays one argument. */
        fun splitArgs(text: String): List<String> {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            var quoted = false
            var any = false
            for (c in text) {
                when {
                    c == '"' -> { quoted = !quoted; any = true }
                    c.isWhitespace() && !quoted -> { if (any) out += cur.toString(); cur.clear(); any = false }
                    else -> { cur.append(c); any = true }
                }
            }
            if (any) out += cur.toString()
            return out
        }
    }
}

/** What the user entered to add a server: a remote address, or a local server when [local] is set. */
@Immutable
data class McpConnectInput(val name: String, val address: String, val token: String, val local: McpLocalInput? = null)

private val addressKeyboard = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    keyboardType = KeyboardType.Uri,
    imeAction = ImeAction.Next,
)

/**
 * Adds a remote MCP server (T-R1-MCP-02, #55): a name, the address, and an optional access token. A server that asks
 * for OAuth sends the user to its sign-in page in the browser while the sheet waits and offers Cancel.
 */
@Composable
fun AddMcpServerSheet(
    state: McpConnectUi,
    onConnect: (McpConnectInput) -> Unit,
    onCancelConnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = LocalKiraStrings.current
    var name by rememberSaveable { mutableStateOf("") }
    var address by rememberSaveable { mutableStateOf("") }
    // The token is never saved into instance state; it goes to the secret store once connected.
    var token by remember { mutableStateOf("") }
    var local by rememberSaveable { mutableStateOf(false) }
    var command by rememberSaveable { mutableStateOf("") }
    var args by rememberSaveable { mutableStateOf("") }
    var folder by rememberSaveable { mutableStateOf("") }
    // Variable values may be secrets: never saved into instance state, like the token.
    var variables by remember { mutableStateOf("") }
    val isLocal = local && state.stdioSupported
    KiraSheet(
        onDismiss = {
            if (state.busy) onCancelConnect()
            onDismiss()
        },
        modifier = Modifier.testTag("mcp.add.sheet"),
    ) { close ->
        Column(
            modifier = Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(Res.string.mcp_add_title),
                    style = Kira.typography.title,
                    color = Kira.colors.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = {
                        if (state.busy) onCancelConnect()
                        close()
                    },
                    sizeDp = 34,
                )
            }
            if (state.stdioSupported) {
                KiraSegmentedControl(
                    options = listOf(stringResource(Res.string.mcp_add_kind_remote), stringResource(Res.string.mcp_add_kind_local)),
                    selectedIndex = if (local) 1 else 0,
                    onSelect = { if (!state.busy) local = it == 1 },
                    optionTagPrefix = "mcp.add.kind",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                text = stringResource(if (isLocal) Res.string.mcp_add_local_warning else Res.string.mcp_add_body),
                style = Kira.typography.body,
                color = if (isLocal) Kira.colors.danger else Kira.colors.onSurfaceVariant,
                modifier = if (isLocal) Modifier.testTag("mcp.add.localWarning") else Modifier,
            )
            KiraTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = stringResource(Res.string.mcp_add_name),
                singleLine = true,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
                inputModifier = Modifier.testTag("mcp.add.name"),
            )
            if (isLocal) {
                KiraTextField(
                    value = command,
                    onValueChange = { command = it },
                    placeholder = stringResource(Res.string.mcp_add_command),
                    singleLine = true,
                    enabled = !state.busy,
                    textDirection = TextDirection.Ltr,
                    keyboardOptions = addressKeyboard,
                    modifier = Modifier.fillMaxWidth(),
                    inputModifier = Modifier.testTag("mcp.add.command"),
                )
                KiraTextField(
                    value = args,
                    onValueChange = { args = it },
                    placeholder = stringResource(Res.string.mcp_add_args),
                    singleLine = true,
                    enabled = !state.busy,
                    textDirection = TextDirection.Ltr,
                    keyboardOptions = addressKeyboard,
                    modifier = Modifier.fillMaxWidth(),
                    inputModifier = Modifier.testTag("mcp.add.args"),
                )
                KiraTextField(
                    value = folder,
                    onValueChange = { folder = it },
                    placeholder = stringResource(Res.string.mcp_add_folder),
                    singleLine = true,
                    enabled = !state.busy,
                    textDirection = TextDirection.Ltr,
                    keyboardOptions = addressKeyboard,
                    modifier = Modifier.fillMaxWidth(),
                    inputModifier = Modifier.testTag("mcp.add.folder"),
                )
                KiraTextField(
                    value = variables,
                    onValueChange = { variables = it },
                    placeholder = stringResource(Res.string.mcp_add_env),
                    singleLine = false,
                    enabled = !state.busy,
                    textDirection = TextDirection.Ltr,
                    modifier = Modifier.fillMaxWidth(),
                    inputModifier = Modifier.testTag("mcp.add.env"),
                )
            } else {
                KiraTextField(
                    value = address,
                    onValueChange = { address = it },
                    placeholder = stringResource(Res.string.mcp_add_address),
                    singleLine = true,
                    enabled = !state.busy,
                    textDirection = TextDirection.Ltr,
                    keyboardOptions = addressKeyboard,
                    modifier = Modifier.fillMaxWidth(),
                    inputModifier = Modifier.testTag("mcp.add.address"),
                )
                KiraTextField(
                    value = token,
                    onValueChange = { token = it },
                    placeholder = stringResource(Res.string.mcp_add_token),
                    singleLine = true,
                    enabled = !state.busy,
                    password = true,
                    textDirection = TextDirection.Ltr,
                    modifier = Modifier.fillMaxWidth(),
                    inputModifier = Modifier.testTag("mcp.add.token"),
                )
            }
            if (state.busy) {
                Text(
                    text = stringResource(Res.string.mcp_add_waiting),
                    style = Kira.typography.body,
                    color = Kira.colors.onSurface,
                    modifier = Modifier.testTag("mcp.add.waiting").semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            state.problem?.takeIf { !state.busy }?.let { problem ->
                Text(
                    text = stringResource(
                        when (problem) {
                            McpConnectProblem.INVALID_URL -> Res.string.mcp_add_failed_invalid_url
                            McpConnectProblem.NEEDS_HTTPS -> Res.string.mcp_add_failed_needs_https
                            McpConnectProblem.UNREACHABLE -> Res.string.mcp_add_failed_unreachable
                            McpConnectProblem.NOT_MCP -> Res.string.mcp_add_failed_not_mcp
                            McpConnectProblem.BROWSER_UNAVAILABLE -> Res.string.mcp_add_failed_browser
                            McpConnectProblem.CANCELLED -> Res.string.mcp_add_failed_cancelled
                            McpConnectProblem.DENIED -> Res.string.mcp_add_failed_denied
                            McpConnectProblem.FAILED -> Res.string.mcp_add_failed
                            McpConnectProblem.LOCAL_START_FAILED -> Res.string.mcp_add_failed_local
                            McpConnectProblem.LOCAL_BAD_VARIABLE -> Res.string.mcp_add_failed_local_variable
                        },
                    ),
                    style = Kira.typography.body,
                    color = Kira.colors.danger,
                    modifier = Modifier.testTag("mcp.add.problem").semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KiraButton(
                    text = strings.cancel,
                    onClick = { if (state.busy) onCancelConnect() else close() },
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.weight(1f).heightIn(min = 42.dp).testTag("mcp.add.cancel"),
                )
                KiraButton(
                    text = stringResource(Res.string.mcp_add_start),
                    onClick = {
                        val localInput = if (isLocal) {
                            McpLocalInput(command.trim(), McpLocalInput.splitArgs(args), folder.trim(), variables)
                        } else {
                            null
                        }
                        onConnect(McpConnectInput(name.trim(), address.trim(), token.trim(), localInput))
                    },
                    enabled = !state.busy && if (isLocal) command.isNotBlank() && folder.isNotBlank() else address.isNotBlank(),
                    busy = state.busy,
                    modifier = Modifier.weight(1f).heightIn(min = 42.dp).testTag("mcp.add.start"),
                )
            }
        }
    }
}
