package dev.kira.ui.designsystem.components

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Whether the host presents a sheet in a surface of its own, taller than the sheet content.
 *
 * UIKit presents [KiraSheet] as a page sheet whose Compose host covers the whole presentation
 * (issue #150). Material represents the sheet as a wrap-height panel, so it keeps the default.
 */
internal expect val sheetFillsPresentationSurface: Boolean

/** Configures native sheet detents (e.g. UIKit medium + large detents so sheets open at half-screen on iOS). */
@Composable
internal expect fun ConfigureKiraSheetPresentation(preferHalfHeight: Boolean)

/**
 * Forces the native platform software keyboard to dismiss even inside modal presentation controllers
 * (such as UIKit `UISheetPresentationController` on iOS where Compose's `LocalSoftwareKeyboardController`
 * alone may not resign a first responder).
 */
internal expect fun dismissPlatformKeyboard()

/**
 * Sizes the surface [KiraSheet] renders its content on.
 *
 * A UIKit page sheet is taller than a short form; wrapping the surface leaves the remainder of the
 * presentation unpainted. Filling the height only sizes the surface: the content column keeps its
 * own arrangement, so short content stays at the top. Material sheets keep wrapping their content.
 */
internal fun Modifier.kiraSheetSurfaceSizing(
    fillPresentationSurface: Boolean = sheetFillsPresentationSurface,
): Modifier = if (fillPresentationSurface) fillMaxHeight() else this
