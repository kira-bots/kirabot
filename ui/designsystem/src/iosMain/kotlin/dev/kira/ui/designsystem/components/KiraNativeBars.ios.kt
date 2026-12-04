@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.kira.ui.designsystem.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.uikit.LocalUIViewController
import io.github.apdelrahman1911.kira.ui.navigation.UIKitUIBarButtonItem
import platform.UIKit.NSLayoutConstraint
import platform.UIKit.UIBarButtonItem
import platform.UIKit.UIButton
import platform.UIKit.UIButtonTypeSystem
import platform.UIKit.UIControlEventTouchUpInside
import platform.UIKit.UIControlStateNormal
import platform.UIKit.UINavigationBar
import platform.UIKit.setAccessibilityLabel

internal actual val nativeBarsAreUIKit: Boolean = true

/**
 * NativeCmpKit attaches a UINavigationBar directly to the Compose host. Its compact system items
 * measure 36pt tall on iOS 26. Keep the library's items, targets, images and UIMenu, and give
 * each public UIBarButtonItem a native 44pt button for both physical and VoiceOver activation.
 */
@Composable
internal actual fun SizeNativeBarActions(leading: List<UIKitUIBarButtonItem>, trailing: List<UIKitUIBarButtonItem>) {
    val host = LocalUIViewController.current
    LaunchedEffect(host, leading, trailing) {
        // NativeCmpKit installs the bar and sets its UINavigationItem in separate composition effects.
        withFrameMillis { }
        val bar = host.view.subviews.filterIsInstance<UINavigationBar>().lastOrNull() ?: return@LaunchedEffect
        val current = bar.topItem ?: return@LaunchedEffect
        fun size(items: List<*>?, models: List<UIKitUIBarButtonItem>) {
            items.orEmpty().filterIsInstance<UIBarButtonItem>().zip(models).forEach { (item, model) ->
                if (item.customView == null) {
                    val button = UIButton.buttonWithType(UIButtonTypeSystem)
                    button.setImage(item.image, forState = UIControlStateNormal)
                    button.setAccessibilityLabel(model.accessibilityLabel)
                    button.enabled = item.enabled
                    button.tintColor = bar.tintColor
                    if (item.menu != null) {
                        button.menu = item.menu
                        button.showsMenuAsPrimaryAction = true
                    } else {
                        item.action?.let { button.addTarget(item.target, it, forControlEvents = UIControlEventTouchUpInside) }
                    }
                    button.translatesAutoresizingMaskIntoConstraints = false
                    NSLayoutConstraint.activateConstraints(listOf(
                        button.widthAnchor.constraintEqualToConstant(44.0),
                        button.heightAnchor.constraintEqualToConstant(44.0),
                    ))
                    item.customView = button
                }
            }
        }
        size(current.leftBarButtonItems, leading)
        size(current.rightBarButtonItems, trailing)
    }
}
