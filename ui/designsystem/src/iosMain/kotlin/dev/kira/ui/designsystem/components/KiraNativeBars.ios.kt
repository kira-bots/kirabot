@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.kira.ui.designsystem.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.uikit.LocalUIViewController
import io.github.apdelrahman1911.kira.ui.navigation.UIKitUIBarButtonItem
import kotlinx.cinterop.CValue
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGRect
import platform.CoreGraphics.CGRectContainsPoint
import platform.CoreGraphics.CGRectInset
import platform.CoreGraphics.CGRectMake
import platform.UIKit.NSLayoutConstraint
import platform.UIKit.UIAccessibilityConvertFrameToScreenCoordinates
import platform.UIKit.UIBarButtonItem
import platform.UIKit.UIButton
import platform.UIKit.UIControlEventTouchUpInside
import platform.UIKit.UIControlStateNormal
import platform.UIKit.UIEvent
import platform.UIKit.UINavigationBar
import platform.UIKit.setAccessibilityFrame
import platform.UIKit.setAccessibilityLabel

internal actual val nativeBarsAreUIKit: Boolean = true

/**
 * NativeCmpKit attaches a UINavigationBar directly to the Compose host. Its compact system items
 * measure 36pt tall on iOS 26. Keep the library's items, targets, images and UIMenu, and give
 * each public UIBarButtonItem a native 44pt button for both physical and VoiceOver activation.
 * On iOS 26 the bar still lays each item out 36pt tall (#137), so the button reaches 44 × 44 pt
 * itself: see [KiraBarButton].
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
                    val button = KiraBarButton()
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

/**
 * A bar button whose touch target and accessibility frame are at least 44 × 44 pt even when the navigation bar
 * lays it out smaller (#137). Touches within the 44pt area count as inside, and the accessibility frame is set to
 * the same area, in screen coordinates, whenever the button is laid out or moves to a window.
 */
private class KiraBarButton : UIButton(frame = CGRectMake(0.0, 0.0, MIN_TARGET_PT, MIN_TARGET_PT)) {
    private fun target(): CValue<CGRect> = bounds.useContents {
        val dx = maxOf(0.0, (MIN_TARGET_PT - size.width) / 2)
        val dy = maxOf(0.0, (MIN_TARGET_PT - size.height) / 2)
        CGRectInset(bounds, -dx, -dy)
    }

    override fun pointInside(point: CValue<CGPoint>, withEvent: UIEvent?): Boolean = CGRectContainsPoint(target(), point)

    override fun layoutSubviews() {
        super.layoutSubviews()
        publishTarget()
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        publishTarget()
    }

    private fun publishTarget() {
        if (window == null) return
        setAccessibilityFrame(UIAccessibilityConvertFrameToScreenCoordinates(target(), this))
    }
}

private const val MIN_TARGET_PT = 44.0
