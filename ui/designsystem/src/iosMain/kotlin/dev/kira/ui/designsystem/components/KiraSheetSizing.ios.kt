package dev.kira.ui.designsystem.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.uikit.LocalUIViewController
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSSelectorFromString
import platform.UIKit.UIApplication
import platform.UIKit.UISheetPresentationControllerDetent
import platform.UIKit.UISheetPresentationControllerDetentIdentifierLarge
import platform.UIKit.UISheetPresentationControllerDetentIdentifierMedium
import platform.UIKit.sheetPresentationController

/** UIKit hosts KiraSheet in a presentation controller whose surface must stay painted. */
internal actual val sheetFillsPresentationSurface: Boolean = true

@OptIn(ExperimentalForeignApi::class)
internal actual fun dismissPlatformKeyboard() {
    UIApplication.sharedApplication.sendAction(
        NSSelectorFromString("resignFirstResponder"),
        to = null,
        from = null,
        forEvent = null,
    )
}

@Composable
internal actual fun ConfigureKiraSheetPresentation(preferHalfHeight: Boolean) {
    val controller = LocalUIViewController.current
    LaunchedEffect(controller, preferHalfHeight) {
        var sheet = controller.presentedViewController?.sheetPresentationController
            ?: controller.sheetPresentationController
            ?: controller.parentViewController?.sheetPresentationController
        var tries = 0
        while (sheet == null && tries < 6) {
            withFrameMillis { }
            sheet = controller.presentedViewController?.sheetPresentationController
                ?: controller.sheetPresentationController
                ?: controller.parentViewController?.sheetPresentationController
            tries++
        }
        val activeSheet = sheet ?: return@LaunchedEffect
        activeSheet.prefersGrabberVisible = true
        activeSheet.prefersScrollingExpandsWhenScrolledToEdge = true
        activeSheet.animateChanges {
            activeSheet.detents = if (preferHalfHeight) {
                listOf(
                    UISheetPresentationControllerDetent.mediumDetent(),
                    UISheetPresentationControllerDetent.largeDetent(),
                )
            } else {
                listOf(UISheetPresentationControllerDetent.largeDetent())
            }
            activeSheet.selectedDetentIdentifier = if (preferHalfHeight) {
                UISheetPresentationControllerDetentIdentifierMedium
            } else {
                UISheetPresentationControllerDetentIdentifierLarge
            }
        }
    }
}
