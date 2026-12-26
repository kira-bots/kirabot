@file:OptIn(ExperimentalKiraUiApi::class, ExperimentalMaterial3Api::class)

package dev.kira.ui.designsystem.components

import dev.kira.ui.kit.components.kiraWindowSemantics
import dev.kira.ui.kit.components.sheetFillsPresentationSurface
import dev.kira.ui.kit.components.ConfigureKiraSheetPresentation
import dev.kira.ui.kit.components.dismissPlatformKeyboard
import dev.kira.ui.kit.components.kiraSheetSurfaceSizing

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick as accessibilityClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kira.ui.kit.theme.Kira
import dev.kira.ui.kit.theme.KiraRadius
import io.github.apdelrahman1911.kira.ui.ExperimentalKiraUiApi
import io.github.apdelrahman1911.kira.ui.button.AdaptiveButton
import io.github.apdelrahman1911.kira.ui.button.AdaptiveIconButton
import io.github.apdelrahman1911.kira.ui.datepicker.AdaptiveDatePicker
import io.github.apdelrahman1911.kira.ui.datepicker.rememberAdaptiveDatePickerState
import io.github.apdelrahman1911.kira.ui.dialog.AdaptiveAlertDialog
import io.github.apdelrahman1911.kira.ui.dialog.uikit.AlertDialogIosActionStyle
import io.github.apdelrahman1911.kira.ui.dropdown.AdaptiveDropDown
import io.github.apdelrahman1911.kira.ui.dropdown.AdaptiveDropDownItem
import io.github.apdelrahman1911.kira.ui.gesture.adaptiveClickable
import io.github.apdelrahman1911.kira.ui.navigation.AdaptiveTopBar
import io.github.apdelrahman1911.kira.ui.progress.AdaptiveCircularProgressIndicator
import io.github.apdelrahman1911.kira.ui.sheet.AdaptiveBottomSheet
import io.github.apdelrahman1911.kira.ui.sheet.rememberAdaptiveSheetState
import io.github.apdelrahman1911.kira.ui.slider.AdaptiveSlider
import io.github.apdelrahman1911.kira.ui.timepicker.AdaptiveTimePicker
import io.github.apdelrahman1911.kira.ui.timepicker.rememberAdaptiveTimePickerState
import io.github.apdelrahman1911.kira.ui.toggle.AdaptiveSwitch
import io.github.apdelrahman1911.kira.ui.uikit.UIKitImage
import kotlinx.coroutines.launch

/*
 * Kira's wrappers over NativeCmpKit's adaptive controls (ADR-020, UI plan §2–3). Feature code uses only these;
 * `checkModuleRules` rejects a NativeCmpKit dependency outside :ui:designsystem.
 */

/**
 * NativeCmpKit-backed platform-adaptive clickable modifier with haptics, shape clipping, and semantics.
 */
@Composable
fun Modifier.kiraClickable(
    shape: Shape = RectangleShape,
    role: Role = Role.Button,
    contentDescriptionText: String? = null,
    selectedState: Boolean? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
): Modifier = this
    .clip(shape)
    .adaptiveClickable(
        enabled = enabled,
        onClickLabel = contentDescriptionText,
        role = role,
        shape = shape,
        hapticFeedbackEnabled = true,
        onClick = onClick,
    )
    .semantics {
        if (!contentDescriptionText.isNullOrBlank()) {
            contentDescription = contentDescriptionText
        }
        if (selectedState != null) {
            selected = selectedState
        }
    }

enum class KiraButtonStyle { Primary, Secondary, Destructive }

/** Keep identifiers, names, actions and selection on one native accessibility node. */
fun Modifier.kiraActionSemantics(
    name: String,
    role: Role,
    enabled: Boolean = true,
    selectedState: Boolean? = null,
    onClick: () -> Unit,
): Modifier = clearAndSetSemantics {
    contentDescription = name
    this.role = role
    if (selectedState != null) selected = selectedState
    if (enabled) {
        accessibilityClick {
            onClick()
            true
        }
    } else {
        disabled()
    }
}

@Composable
fun KiraButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: KiraButtonStyle = KiraButtonStyle.Primary,
    icon: KiraIconKind? = null,
    busy: Boolean = false,
) {
    val colors = Kira.colors
    if (style == KiraButtonStyle.Secondary) {
        // Soft tonal capsule/pill backed by NativeCmpKit adaptiveClickable; crisp 1dp border in Light theme.
        val shape = RoundedCornerShape(999.dp)
        val interactive = enabled && !busy
        val bg = if (interactive) {
            colors.surfaceElevated
        } else if (colors.isDark) {
            colors.surfaceVariant
        } else {
            colors.surfaceVariant.copy(alpha = 0.85f)
        }
        val fg = if (interactive) {
            colors.onSurface
        } else {
            colors.onSurface.copy(alpha = if (colors.isDark) 0.66f else 0.62f)
        }
        val buttonBorder = if (!colors.isDark) {
            Modifier.border(1.dp, colors.outline.copy(alpha = 0.25f), shape)
        } else {
            Modifier.border(1.dp, colors.outline.copy(alpha = 0.22f), shape)
        }
        Row(
            modifier = modifier
                .heightIn(min = 44.dp)
                .clip(shape)
                .background(bg, shape)
                .then(buttonBorder)
                .kiraClickable(
                    shape = shape,
                    role = Role.Button,
                    contentDescriptionText = text,
                    enabled = interactive,
                    onClick = onClick,
                )
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            if (busy) {
                KiraProgress(modifier = Modifier.size(14.dp), color = fg)
            } else if (icon != null) {
                KiraVectorIcon(kind = icon, tint = fg, size = 15.dp)
            }
            Text(text, style = Kira.typography.label, color = fg)
        }
        return
    }
    val disabledBg = if (colors.isDark) {
        lerp(colors.surfaceElevated, colors.onSurface, 0.16f)
    } else {
        lerp(colors.surfaceVariant, colors.onSurface, 0.06f)
    }
    val disabledFg = colors.onSurface.copy(alpha = if (colors.isDark) 0.76f else 0.64f)
    val buttonColors = when (style) {
        KiraButtonStyle.Primary -> ButtonDefaults.buttonColors(
            containerColor = colors.navPill,
            contentColor = colors.onNavPill,
            disabledContainerColor = disabledBg,
            disabledContentColor = disabledFg,
        )
        KiraButtonStyle.Secondary -> ButtonDefaults.buttonColors(
            containerColor = colors.surfaceElevated,
            contentColor = colors.onSurface,
            disabledContainerColor = disabledBg,
            disabledContentColor = disabledFg,
        )
        KiraButtonStyle.Destructive -> ButtonDefaults.buttonColors(
            containerColor = colors.danger,
            contentColor = colors.surface,
            disabledContainerColor = disabledBg,
            disabledContentColor = disabledFg,
        )
    }
    AdaptiveButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 44.dp),
        enabled = enabled && !busy,
        shape = RoundedCornerShape(999.dp),
        colors = buttonColors,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (busy) {
                KiraProgress(modifier = Modifier.size(14.dp), color = LocalContentColor.current)
            } else if (icon != null) {
                KiraVectorIcon(kind = icon, tint = LocalContentColor.current, size = 15.dp)
            }
            Text(text, style = Kira.typography.label)
        }
    }
}

/**
 * Cobalt-accented primary pill action button built on NativeCmpKit [AdaptiveButton].
 */
@Composable
fun KiraPrimaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: KiraIconKind? = null,
    enabled: Boolean = true,
) {
    val colors = Kira.colors
    val disabledBg = if (colors.isDark) {
        lerp(colors.surfaceElevated, colors.onSurface, 0.16f)
    } else {
        lerp(colors.surfaceVariant, colors.onSurface, 0.06f)
    }
    val disabledFg = colors.onSurface.copy(alpha = if (colors.isDark) 0.76f else 0.64f)
    AdaptiveButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 44.dp),
        enabled = enabled,
        shape = RoundedCornerShape(999.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.ctaSurface,
            contentColor = colors.onCtaSurface,
            disabledContainerColor = disabledBg,
            disabledContentColor = disabledFg,
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            if (icon != null) {
                KiraVectorIcon(
                    kind = icon,
                    tint = if (enabled) colors.onCtaSurface else disabledFg,
                    size = 15.dp,
                )
            }
            Text(
                text = text,
                style = Kira.typography.label.copy(fontWeight = FontWeight.SemiBold),
                color = if (enabled) colors.onCtaSurface else disabledFg,
            )
        }
    }
}

/** An icon button built on NativeCmpKit [AdaptiveIconButton]. [contentDescription] is required. */
@Composable
fun KiraIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = Color.Transparent,
    contentColor: Color = Kira.colors.onSurfaceVariant,
    icon: @Composable () -> Unit,
) {
    AdaptiveIconButton(
        onClick = onClick,
        modifier = modifier
            .clip(CircleShape)
            .kiraActionSemantics(contentDescription, Role.Button, enabled = enabled, onClick = onClick),
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = containerColor.copy(alpha = 0.45f),
            disabledContentColor = contentColor.copy(alpha = if (Kira.colors.isDark) 0.62f else 0.55f),
        ),
        content = icon,
    )
}

/** A plain borderless icon button (no iOS glass circle chrome) for inline message actions. */
@Composable
fun KiraPlainIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .kiraClickable(shape = CircleShape, role = Role.Button, enabled = enabled, onClick = onClick)
            .kiraActionSemantics(contentDescription, Role.Button, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        icon()
    }
}

@Composable
fun KiraSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: String? = null,
) {
    AdaptiveSwitch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier.semantics { if (label != null) contentDescription = label },
        enabled = enabled,
    )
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

/** An indeterminate progress indicator built on NativeCmpKit [AdaptiveCircularProgressIndicator]. */
@Composable
fun KiraProgress(modifier: Modifier = Modifier, color: Color = Kira.colors.primary) {
    AdaptiveCircularProgressIndicator(modifier = modifier, color = color)
}

/** Prevent a platform Back event from leaving the screen underneath an open Kira presentation. */
val LocalKiraModalCount = staticCompositionLocalOf<MutableIntState?> { null }

@Composable
private fun RegisterKiraModal() {
    val count = LocalKiraModalCount.current ?: return
    DisposableEffect(count) {
        count.intValue++
        onDispose { count.intValue-- }
    }
}

/**
 * A confirmation dialog. On iOS it is a native `UIAlertController`; elsewhere a Material dialog.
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
    RegisterKiraModal()
    AdaptiveAlertDialog(
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        confirmText = confirmText,
        dismissText = dismissText,
        title = title,
        text = text,
        materialConfirmButton = if (destructive) {
            { KiraButton(confirmText, onClick = onConfirm, style = KiraButtonStyle.Destructive) }
        } else {
            null
        },
        materialDismissButton = if (destructive && dismissText != null) {
            { KiraButton(dismissText, onClick = onDismiss, style = KiraButtonStyle.Secondary) }
        } else {
            null
        },
        shape = RoundedCornerShape(KiraRadius.l),
        containerColor = Kira.colors.surfaceElevated,
        titleContentColor = Kira.colors.onSurface,
        textContentColor = Kira.colors.onSurfaceVariant,
        tonalElevation = 0.dp,
        iosConfirmButtonStyle = if (destructive) AlertDialogIosActionStyle.Destructive else AlertDialogIosActionStyle.Default,
        iosDismissButtonStyle = AlertDialogIosActionStyle.Cancel,
        iosConfirmButtonIsPreferred = !destructive,
        modifier = modifier.kiraWindowSemantics(),
    )
}

/** A modal bottom sheet built on NativeCmpKit [AdaptiveBottomSheet]. */
@Composable
fun KiraSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    preferHalfHeight: Boolean = true,
    canDismiss: Boolean = true,
    content: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    RegisterKiraModal()
    val state = rememberAdaptiveSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val latestDismiss by rememberUpdatedState(onDismiss)
    val latestCanDismiss by rememberUpdatedState(canDismiss)
    var dismissed by remember { mutableStateOf(false) }
    val dismissIfAllowed: () -> Unit = {
        if (!dismissed && latestCanDismiss) {
            dismissed = true
            latestDismiss()
        }
    }
    val forceDismissOnce: () -> Unit = {
        if (!dismissed) {
            dismissed = true
            latestDismiss()
        }
    }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val dismissSheetKeyboard: () -> Unit = {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        dismissPlatformKeyboard()
    }
    val sheetScrollDismiss = remember(focusManager, keyboardController) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 16f) {
                    dismissSheetKeyboard()
                }
                return Offset.Zero
            }
        }
    }
    val sheetKeyboardDismissModifier = Modifier
        .nestedScroll(sheetScrollDismiss)
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                if (!down.isConsumed) {
                    val up = waitForUpOrCancellation(pass = PointerEventPass.Final)
                    if (up != null && !up.isConsumed) {
                        dismissSheetKeyboard()
                    }
                }
            }
        }
    val close: () -> Unit = {
        dismissSheetKeyboard()
        scope.launch { state.hide() }.invokeOnCompletion { forceDismissOnce() }
    }
    AdaptiveBottomSheet(
        onDismissRequest = {
            if (latestCanDismiss) {
                dismissSheetKeyboard()
                dismissIfAllowed()
            }
        },
        // UIKit's page sheet is taller than the form; Material keeps wrapping short content (#150).
        modifier = modifier
            .kiraWindowSemantics()
            .kiraSheetSurfaceSizing(),
        adaptiveSheetState = state,
        containerColor = Kira.colors.surfaceElevated,
    ) {
        ConfigureKiraSheetPresentation(preferHalfHeight)
        if (sheetFillsPresentationSurface) {
            // UIKit's UISheetPresentationController already adjusts the sheet for the keyboard;
            // consume IME insets so inner .imePadding() modifiers never add a double white gap.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .consumeWindowInsets(WindowInsets.ime)
                    .then(sheetKeyboardDismissModifier),
            ) {
                Spacer(Modifier.height(16.dp))
                content(close)
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(sheetKeyboardDismissModifier),
            ) {
                content(close)
            }
        }
    }
}

/** One menu entry. On iOS menus render natively from these values via NativeCmpKit [AdaptiveDropDown]. */
data class KiraMenuItem(
    val title: String,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    val testTag: String? = null,
    val icon: KiraIconKind? = null,
    val onClick: () -> Unit,
)

/** What a native menu entry shows, without its callback: two menus that look the same compare equal. */
private data class NativeMenuShape(val title: String, val destructive: Boolean, val enabled: Boolean, val icon: KiraIconKind?)

/**
 * NativeCmpKit replaces a UIKit menu whenever its item list changes, and a replaced menu closes
 * while it is open. Click lambdas are new on every recomposition, so the native items are
 * remembered by what they show and call the latest [KiraMenuItem.onClick].
 */
@Composable
internal fun rememberNativeMenuItems(
    items: List<KiraMenuItem>,
    onDismiss: () -> Unit = {},
): List<AdaptiveDropDownItem> {
    val latest by rememberUpdatedState(items)
    val latestDismiss by rememberUpdatedState(onDismiss)
    val shape = items.map { NativeMenuShape(it.title, it.destructive, it.enabled, it.icon) }
    return remember(shape) {
        shape.mapIndexed { index, item ->
            AdaptiveDropDownItem(
                title = item.title,
                iosIcon = item.icon?.let { UIKitImage.SystemName(it.iosSymbol) },
                isDestructive = item.destructive,
                isDisabled = !item.enabled,
                onClick = {
                    latestDismiss()
                    latest.getOrNull(index)?.onClick?.invoke()
                },
            )
        }
    }
}

/** A drop-down menu anchored in a [BoxScope], powered by NativeCmpKit [AdaptiveDropDown]. */
@Composable
fun BoxScope.KiraMenu(expanded: Boolean, onDismiss: () -> Unit, items: List<KiraMenuItem>, modifier: Modifier = Modifier) {
    if (expanded) RegisterKiraModal()
    AdaptiveDropDown(
        expanded = expanded,
        onDismissRequest = onDismiss,
        iosItems = rememberNativeMenuItems(items, onDismiss),
        modifier = modifier.kiraWindowSemantics(),
        shape = RoundedCornerShape(KiraRadius.l),
        containerColor = Kira.colors.surfaceElevated,
        border = BorderStroke(1.dp, Kira.colors.borderSubtle),
    ) {
        items.forEach { item ->
            val itemMod = if (item.testTag != null) {
                Modifier.kiraWindowSemantics().testTag(item.testTag)
            } else {
                Modifier.kiraWindowSemantics()
            }
            DropdownMenuItem(
                leadingIcon = item.icon?.let { glyph ->
                    { KiraVectorIcon(glyph, tint = if (item.destructive) Kira.colors.danger else Kira.colors.onSurfaceVariant) }
                },
                text = {
                    Text(
                        text = item.title,
                        style = Kira.typography.label,
                        color = if (item.destructive) Kira.colors.danger else Kira.colors.onSurface,
                    )
                },
                onClick = {
                    onDismiss()
                    item.onClick()
                },
                enabled = item.enabled,
                modifier = itemMod,
            )
        }
    }
}

/** Inline date selection built on NativeCmpKit [AdaptiveDatePicker]. */
@Composable
fun KiraDatePicker(initialDateMillis: Long?, onSelected: (Long?) -> Unit, modifier: Modifier = Modifier) {
    val state = rememberAdaptiveDatePickerState(initialSelectedDateMillis = initialDateMillis)
    val callback by rememberUpdatedState(onSelected)
    AdaptiveDatePicker(state = state, modifier = modifier, showModeToggle = false)
    LaunchedEffect(state) {
        snapshotFlow { state.selectedDateMillis }.collect { callback(it) }
    }
}

/** Time selection built on NativeCmpKit [AdaptiveTimePicker]. */
@Composable
fun KiraTimePicker(initialHour: Int, initialMinute: Int, is24Hour: Boolean, onSelected: (Int, Int) -> Unit, modifier: Modifier = Modifier) {
    val state = rememberAdaptiveTimePickerState(initialHour, initialMinute, is24Hour)
    val callback by rememberUpdatedState(onSelected)
    AdaptiveTimePicker(state = state, modifier = modifier)
    LaunchedEffect(state) {
        snapshotFlow { state.hour to state.minute }.collect { (h, m) -> callback(h, m) }
    }
}

/** The phone top bar built on NativeCmpKit [AdaptiveTopBar]. */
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
