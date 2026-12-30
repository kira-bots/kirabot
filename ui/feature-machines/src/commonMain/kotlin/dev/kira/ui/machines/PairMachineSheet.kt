@file:OptIn(ExperimentalLayoutApi::class)

package dev.kira.ui.machines

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import dev.kira.ui.designsystem.components.KiraChip
import dev.kira.ui.designsystem.components.KiraCircleIconButton
import dev.kira.ui.designsystem.components.KiraIconKind
import dev.kira.ui.designsystem.components.KiraSheet
import dev.kira.ui.designsystem.components.KiraSwitch
import dev.kira.ui.designsystem.components.KiraTextField
import dev.kira.ui.designsystem.i18n.LocalKiraStrings
import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.close
import dev.kira.ui.designsystem.resources.machines_mode_full
import dev.kira.ui.designsystem.resources.machines_mode_read_only
import dev.kira.ui.designsystem.resources.machines_mode_supervised
import dev.kira.ui.designsystem.resources.machines_pair_access
import dev.kira.ui.designsystem.resources.machines_pair_address
import dev.kira.ui.designsystem.resources.machines_pair_body
import dev.kira.ui.designsystem.resources.machines_pair_confirm_full
import dev.kira.ui.designsystem.resources.machines_pair_failed
import dev.kira.ui.designsystem.resources.machines_pair_failed_browser
import dev.kira.ui.designsystem.resources.machines_pair_failed_cancelled
import dev.kira.ui.designsystem.resources.machines_pair_failed_denied
import dev.kira.ui.designsystem.resources.machines_pair_failed_invalid_url
import dev.kira.ui.designsystem.resources.machines_pair_failed_needs_https
import dev.kira.ui.designsystem.resources.machines_pair_failed_not_t3
import dev.kira.ui.designsystem.resources.machines_pair_failed_unreachable
import dev.kira.ui.designsystem.resources.machines_pair_full_warning
import dev.kira.ui.designsystem.resources.machines_pair_name
import dev.kira.ui.designsystem.resources.machines_pair_start
import dev.kira.ui.designsystem.resources.machines_pair_title
import dev.kira.ui.designsystem.resources.machines_pair_waiting
import dev.kira.ui.kit.theme.Kira
import org.jetbrains.compose.resources.stringResource

/** Why the last pairing attempt stopped (#55). */
enum class MachinePairingProblem { INVALID_URL, NEEDS_HTTPS, UNREACHABLE, NOT_T3, BROWSER_UNAVAILABLE, CANCELLED, DENIED, FAILED }

/** How much a paired machine's agents may do without asking; wire values match `T3ModeLimit`. */
enum class MachineAccess(val wire: String) { READ_ONLY("read_only"), SUPERVISED("supervised"), FULL_ACCESS("full_access") }

/** The open pairing sheet: whether the browser step is under way and why the last attempt failed. */
@Immutable
data class MachinePairingUi(
    val busy: Boolean = false,
    val problem: MachinePairingProblem? = null,
)

/** What the user entered to pair a machine. */
@Immutable
data class MachinePairingInput(
    val name: String,
    val address: String,
    val access: MachineAccess,
    val fullAccessConfirmed: Boolean,
)

private val addressKeyboard = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    keyboardType = KeyboardType.Uri,
    imeAction = ImeAction.Done,
)

/**
 * Pairs a T3 Code machine (T-R1-T3-02, #55). Kira opens the machine's approval page in the browser; the owner enters
 * a one-time pairing code from T3 Code there. While that happens the sheet waits and offers Cancel.
 */
@Composable
fun PairMachineSheet(
    state: MachinePairingUi,
    onPair: (MachinePairingInput) -> Unit,
    onCancelPairing: () -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = LocalKiraStrings.current
    var name by rememberSaveable { mutableStateOf("") }
    var address by rememberSaveable { mutableStateOf("") }
    var access by rememberSaveable { mutableStateOf(MachineAccess.SUPERVISED) }
    var confirmed by remember { mutableStateOf(false) }
    KiraSheet(
        onDismiss = {
            if (state.busy) onCancelPairing()
            onDismiss()
        },
        modifier = Modifier.testTag("machines.pair.sheet"),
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
                    text = stringResource(Res.string.machines_pair_title),
                    style = Kira.typography.title,
                    color = Kira.colors.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                KiraCircleIconButton(
                    icon = KiraIconKind.CLOSE,
                    contentDescriptionText = stringResource(Res.string.close),
                    onClick = {
                        if (state.busy) onCancelPairing()
                        close()
                    },
                    sizeDp = 34,
                )
            }
            Text(
                text = stringResource(Res.string.machines_pair_body),
                style = Kira.typography.body,
                color = Kira.colors.onSurfaceVariant,
            )
            KiraTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = stringResource(Res.string.machines_pair_name),
                singleLine = true,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
                inputModifier = Modifier.testTag("machines.pair.name"),
            )
            KiraTextField(
                value = address,
                onValueChange = { address = it },
                placeholder = stringResource(Res.string.machines_pair_address),
                singleLine = true,
                enabled = !state.busy,
                textDirection = TextDirection.Ltr,
                keyboardOptions = addressKeyboard,
                modifier = Modifier.fillMaxWidth(),
                inputModifier = Modifier.testTag("machines.pair.address"),
            )
            Text(
                text = stringResource(Res.string.machines_pair_access),
                style = Kira.typography.label,
                color = Kira.colors.onSurface,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MachineAccess.entries.forEach { option ->
                    KiraChip(
                        label = stringResource(
                            when (option) {
                                MachineAccess.READ_ONLY -> Res.string.machines_mode_read_only
                                MachineAccess.SUPERVISED -> Res.string.machines_mode_supervised
                                MachineAccess.FULL_ACCESS -> Res.string.machines_mode_full
                            },
                        ),
                        selected = access == option,
                        onClick = {
                            if (!state.busy) {
                                access = option
                                confirmed = false
                            }
                        },
                        modifier = Modifier.testTag("machines.pair.mode.${option.wire}"),
                    )
                }
            }
            if (access == MachineAccess.FULL_ACCESS) {
                Text(
                    text = stringResource(Res.string.machines_pair_full_warning),
                    style = Kira.typography.body,
                    color = Kira.colors.danger,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val confirmLabel = stringResource(Res.string.machines_pair_confirm_full)
                    KiraSwitch(
                        checked = confirmed,
                        onCheckedChange = { confirmed = it },
                        enabled = !state.busy,
                        label = confirmLabel,
                        modifier = Modifier.testTag("machines.pair.confirm"),
                    )
                    Text(confirmLabel, style = Kira.typography.body, color = Kira.colors.onSurface)
                }
            }
            if (state.busy) {
                Text(
                    text = stringResource(Res.string.machines_pair_waiting),
                    style = Kira.typography.body,
                    color = Kira.colors.onSurface,
                    modifier = Modifier.testTag("machines.pair.waiting").semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            state.problem?.takeIf { !state.busy }?.let { problem ->
                Text(
                    text = stringResource(
                        when (problem) {
                            MachinePairingProblem.INVALID_URL -> Res.string.machines_pair_failed_invalid_url
                            MachinePairingProblem.NEEDS_HTTPS -> Res.string.machines_pair_failed_needs_https
                            MachinePairingProblem.UNREACHABLE -> Res.string.machines_pair_failed_unreachable
                            MachinePairingProblem.NOT_T3 -> Res.string.machines_pair_failed_not_t3
                            MachinePairingProblem.BROWSER_UNAVAILABLE -> Res.string.machines_pair_failed_browser
                            MachinePairingProblem.CANCELLED -> Res.string.machines_pair_failed_cancelled
                            MachinePairingProblem.DENIED -> Res.string.machines_pair_failed_denied
                            MachinePairingProblem.FAILED -> Res.string.machines_pair_failed
                        },
                    ),
                    style = Kira.typography.body,
                    color = Kira.colors.danger,
                    modifier = Modifier.testTag("machines.pair.problem").semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KiraButton(
                    text = strings.cancel,
                    onClick = {
                        if (state.busy) onCancelPairing() else close()
                    },
                    style = KiraButtonStyle.Secondary,
                    modifier = Modifier.weight(1f).heightIn(min = 42.dp).testTag("machines.pair.cancel"),
                )
                KiraButton(
                    text = stringResource(Res.string.machines_pair_start),
                    onClick = { onPair(MachinePairingInput(name.trim(), address.trim(), access, confirmed)) },
                    enabled = !state.busy && address.isNotBlank() && (access != MachineAccess.FULL_ACCESS || confirmed),
                    busy = state.busy,
                    modifier = Modifier.weight(1f).heightIn(min = 42.dp).testTag("machines.pair.start"),
                )
            }
        }
    }
}
