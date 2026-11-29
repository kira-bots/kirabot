@file:OptIn(ExperimentalKiraUiApi::class, ExperimentalMaterial3Api::class)

package dev.kira.ui.designsystem.components

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import dev.kira.ui.designsystem.theme.Kira
import io.github.apdelrahman1911.kira.ui.ExperimentalKiraUiApi
import io.github.apdelrahman1911.kira.ui.button.AdaptiveButton
import io.github.apdelrahman1911.kira.ui.button.AdaptiveIconButton
import io.github.apdelrahman1911.kira.ui.datepicker.AdaptiveDatePicker
import io.github.apdelrahman1911.kira.ui.datepicker.rememberAdaptiveDatePickerState
import io.github.apdelrahman1911.kira.ui.dialog.AdaptiveAlertDialog
import io.github.apdelrahman1911.kira.ui.dialog.uikit.AlertDialogIosActionStyle
import io.github.apdelrahman1911.kira.ui.dropdown.AdaptiveDropDown
import io.github.apdelrahman1911.kira.ui.dropdown.AdaptiveDropDownItem
import io.github.apdelrahman1911.kira.ui.navigation.AdaptiveTopBar
import io.github.apdelrahman1911.kira.ui.progress.AdaptiveCircularProgressIndicator
import io.github.apdelrahman1911.kira.ui.sheet.AdaptiveBottomSheet
import io.github.apdelrahman1911.kira.ui.sheet.rememberAdaptiveSheetState
import io.github.apdelrahman1911.kira.ui.slider.AdaptiveSlider
import io.github.apdelrahman1911.kira.ui.timepicker.AdaptiveTimePicker
import io.github.apdelrahman1911.kira.ui.timepicker.rememberAdaptiveTimePickerState
import io.github.apdelrahman1911.kira.ui.toggle.AdaptiveSwitch
import kotlinx.coroutines.launch

/*
 * Kira's wrappers over NativeCmpKit's adaptive controls (ADR-020, UI plan §2–3). Feature code uses only these;
 * `checkModuleRules` rejects a NativeCmpKit dependency outside :ui:designsystem. The wrappers expose Kira-shaped
 * parameters, so a NativeCmpKit API change or a Kira-local replacement (T-R1-UI-01 gap decisions) stays here.
 */

enum class KiraButtonStyle { Primary, Secondary, Destructive }

@Composable
fun KiraButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: KiraButtonStyle = KiraButtonStyle.Primary,
) {
    val colors = Kira.colors
    val buttonColors = when (style) {
        KiraButtonStyle.Primary -> ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary)
        KiraButtonStyle.Secondary -> ButtonDefaults.buttonColors(containerColor = colors.surfaceVariant, contentColor = colors.onSurface)
        KiraButtonStyle.Destructive -> ButtonDefaults.buttonColors(containerColor = colors.danger, contentColor = colors.surface)
    }
    AdaptiveButton(onClick = onClick, modifier = modifier, enabled = enabled, colors = buttonColors) {
        Text(text, style = Kira.typography.label)
    }
}

/** An icon button. [contentDescription] is required: icon-only controls must be named for screen readers. */
@Composable
fun KiraIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {
    AdaptiveIconButton(
        onClick = onClick,
        modifier = modifier.semantics { this.contentDescription = contentDescription; role = Role.Button },
        enabled = enabled,
        content = icon,
    )
}

@Composable
fun KiraSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    AdaptiveSwitch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled)
}

@Composable
fun KiraSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    enabled: Boolean = true,
) {
    AdaptiveSlider(value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled, valueRange = valueRange, steps = steps)
}

/** An indeterminate progress indicator, for background operations only (UI plan §1: prefer skeletons). */
@Composable
fun KiraProgress(modifier: Modifier = Modifier) {
    AdaptiveCircularProgressIndicator(modifier = modifier, color = Kira.colors.primary)
}

/**
 * A confirmation dialog. On iOS it is a native `UIAlertController`; elsewhere a Material dialog.
 * [destructive] marks the confirm action, as for deletes and irreversible effects.
 */
@Composable
fun KiraDialog(
    title: String,
    text: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dismissText: String? = null,
    destructive: Boolean = false,
) {
    AdaptiveAlertDialog(
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        confirmText = confirmText,
        dismissText = dismissText,
        title = title,
        text = text,
        iosConfirmButtonStyle = if (destructive) AlertDialogIosActionStyle.Destructive else AlertDialogIosActionStyle.Default,
        iosDismissButtonStyle = AlertDialogIosActionStyle.Cancel,
        iosConfirmButtonIsPreferred = !destructive,
        modifier = modifier,
    )
}

/** A modal bottom sheet, shown while composed. [onDismiss] runs after the sheet has animated away. */
@Composable
fun KiraSheet(onDismiss: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    val state = rememberAdaptiveSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val close: () -> Unit = { scope.launch { state.hide() }.invokeOnCompletion { onDismiss() } }
    AdaptiveBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier.kiraWindowSemantics(),
        adaptiveSheetState = state,
        containerColor = Kira.colors.surface,
    ) { content(close) }
}

/** One menu entry. On iOS menus render natively from these values. */
data class KiraMenuItem(val title: String, val destructive: Boolean = false, val enabled: Boolean = true, val onClick: () -> Unit)

/** A drop-down menu anchored in a [BoxScope]. */
@Composable
fun BoxScope.KiraMenu(expanded: Boolean, onDismiss: () -> Unit, items: List<KiraMenuItem>, modifier: Modifier = Modifier) {
    AdaptiveDropDown(
        expanded = expanded,
        onDismissRequest = onDismiss,
        iosItems = items.map { AdaptiveDropDownItem(it.title, isDestructive = it.destructive, isDisabled = !it.enabled, onClick = it.onClick) },
        modifier = modifier,
    ) {
        items.forEach { item ->
            DropdownMenuItem(
                text = { Text(item.title, color = if (item.destructive) Kira.colors.danger else Kira.colors.onSurface) },
                onClick = { item.onClick(); onDismiss() },
                enabled = item.enabled,
            )
        }
    }
}

/** Inline date selection. [onSelected] gets the start of the chosen day in UTC epoch milliseconds. */
@Composable
fun KiraDatePicker(initialDateMillis: Long?, onSelected: (Long?) -> Unit, modifier: Modifier = Modifier) {
    val state = rememberAdaptiveDatePickerState(initialSelectedDateMillis = initialDateMillis)
    val callback by rememberUpdatedState(onSelected)
    AdaptiveDatePicker(state = state, modifier = modifier, showModeToggle = false)
    LaunchedEffect(state) {
        snapshotFlow { state.selectedDateMillis }.collect { callback(it) }
    }
}

/** Time selection. [onSelected] gets hour and minute. */
@Composable
fun KiraTimePicker(initialHour: Int, initialMinute: Int, is24Hour: Boolean, onSelected: (Int, Int) -> Unit, modifier: Modifier = Modifier) {
    val state = rememberAdaptiveTimePickerState(initialHour, initialMinute, is24Hour)
    val callback by rememberUpdatedState(onSelected)
    AdaptiveTimePicker(state = state, modifier = modifier)
    LaunchedEffect(state) {
        snapshotFlow { state.hour to state.minute }.collect { (h, m) -> callback(h, m) }
    }
}

/** The phone top bar. On iOS NativeCmpKit hosts a native `UINavigationBar` with [title]. */
@Composable
fun KiraTopBar(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    AdaptiveTopBar(
        modifier = modifier,
        title = { Text(title, style = Kira.typography.title) },
        navigationIcon = navigationIcon,
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Kira.colors.surface, titleContentColor = Kira.colors.onSurface),
        iosTitle = title,
    )
}
