package dev.kira.ui.designsystem.components

import androidx.compose.runtime.Composable

/** Material sheets wrap their content and must keep doing so. */
internal actual val sheetFillsPresentationSurface: Boolean = false

@Composable
internal actual fun ConfigureKiraSheetPresentation(preferHalfHeight: Boolean) = Unit

internal actual fun dismissPlatformKeyboard() = Unit
