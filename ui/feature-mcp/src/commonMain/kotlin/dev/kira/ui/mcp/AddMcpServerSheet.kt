package dev.kira.ui.mcp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.mcp_add_address
import dev.kira.ui.designsystem.resources.mcp_add_body
import dev.kira.ui.designsystem.resources.mcp_add_failed
import dev.kira.ui.designsystem.resources.mcp_add_failed_browser
import dev.kira.ui.designsystem.resources.mcp_add_failed_cancelled
import dev.kira.ui.designsystem.resources.mcp_add_failed_denied
import dev.kira.ui.designsystem.resources.mcp_add_failed_invalid_url
import dev.kira.ui.designsystem.resources.mcp_add_failed_needs_https
import dev.kira.ui.designsystem.resources.mcp_add_failed_not_mcp
import dev.kira.ui.designsystem.resources.mcp_add_failed_unreachable
import dev.kira.ui.designsystem.resources.mcp_add_name
import dev.kira.ui.designsystem.resources.mcp_add_start
import dev.kira.ui.designsystem.resources.mcp_add_title
import dev.kira.ui.designsystem.resources.mcp_add_token
import dev.kira.ui.designsystem.resources.mcp_add_waiting
import dev.kira.ui.designsystem.theme.Kira
import org.jetbrains.compose.resources.stringResource

/** Why the last attempt to add an MCP server stopped (#55). */
enum class McpConnectProblem { INVALID_URL, NEEDS_HTTPS, UNREACHABLE, NOT_MCP, BROWSER_UNAVAILABLE, CANCELLED, DENIED, FAILED }

/** The open add-server sheet: whether Kira is connecting (or waiting on a browser sign-in) and why it last failed. */
@Immutable
data class McpConnectUi(
    val busy: Boolean = false,
    val problem: McpConnectProblem? = null,
)

/** What the user entered to add a server. */
data class McpConnectInput(val name: String, val address: String, val token: String)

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
    KiraSheet(
        onDismiss = {
            if (state.busy) onCancelConnect()
            onDismiss()
        },
        modifier = Modifier.testTag("mcp.add.sheet"),
    ) { close ->
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(Res.string.mcp_add_title),
                style = Kira.typography.title,
                color = Kira.colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(Res.string.mcp_add_body),
                style = Kira.typography.body,
                color = Kira.colors.onSurfaceVariant,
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
                        },
                    ),
                    style = Kira.typography.body,
                    color = Kira.colors.danger,
                    modifier = Modifier.testTag("mcp.add.problem").semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                KiraButton(
                    text = strings.cancel,
                    onClick = { if (state.busy) onCancelConnect() else close() },
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.weight(1f).testTag("mcp.add.cancel"),
                )
                KiraButton(
                    text = stringResource(Res.string.mcp_add_start),
                    onClick = { onConnect(McpConnectInput(name.trim(), address.trim(), token.trim())) },
                    enabled = !state.busy && address.isNotBlank(),
                    busy = state.busy,
                    modifier = Modifier.weight(1f).testTag("mcp.add.start"),
                )
            }
        }
    }
}
