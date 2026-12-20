package dev.kira.ui.designsystem.components

import androidx.compose.runtime.Composable
import io.github.apdelrahman1911.kira.ui.navigation.UIKitUIBarButtonItem

internal actual val nativeBarsAreUIKit: Boolean = false

@Composable
internal actual fun SizeNativeBarActions(
    leading: List<UIKitUIBarButtonItem>,
    trailing: List<UIKitUIBarButtonItem>,
    barKey: Any,
) = Unit

@Composable
internal actual fun SyncNativeBarHidden(hidden: Boolean) = Unit
