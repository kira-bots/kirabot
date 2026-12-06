@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.kira.ui.designsystem.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.uikit.LocalUIViewController
import io.github.apdelrahman1911.kira.ui.navigation.UIKitUIBarButtonItem
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.UIKit.NSLayoutConstraint
import platform.UIKit.UIAction
import platform.UIKit.UIBarButtonItem
import platform.UIKit.UIButton
import platform.UIKit.UIButtonTypeCustom
import platform.UIKit.UIControlEventTouchCancel
import platform.UIKit.UIControlEventTouchDown
import platform.UIKit.UIControlEventTouchUpInside
import platform.UIKit.UIControlEventTouchUpOutside
import platform.UIKit.UIControlStateNormal
import platform.UIKit.UINavigationBar
import platform.UIKit.UIView
import platform.UIKit.setAccessibilityLabel
import platform.UIKit.setIsAccessibilityElement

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
                    // The visible glass button draws the item. The bar lays it out 36pt tall on iOS 26 and its item
                    // container ignores touches outside that, so a transparent 44 × 44 pt target on the bar itself,
                    // centred on it, takes the touches, the menu and the accessibility label (#137).
                    val visible = KiraBarButton()
                    visible.setImage(item.image, forState = UIControlStateNormal)
                    visible.enabled = item.enabled
                    visible.tintColor = bar.tintColor
                    visible.userInteractionEnabled = false
                    visible.setIsAccessibilityElement(false)
                    visible.translatesAutoresizingMaskIntoConstraints = false
                    NSLayoutConstraint.activateConstraints(listOf(
                        visible.widthAnchor.constraintEqualToConstant(MIN_TARGET_PT),
                        visible.heightAnchor.constraintEqualToConstant(MIN_TARGET_PT),
                    ))
                    val target = UIButton.buttonWithType(UIButtonTypeCustom)
                    target.setAccessibilityLabel(model.accessibilityLabel)
                    target.enabled = item.enabled
                    if (item.menu != null) {
                        target.menu = item.menu
                        target.showsMenuAsPrimaryAction = true
                    } else {
                        item.action?.let { target.addTarget(item.target, it, forControlEvents = UIControlEventTouchUpInside) }
                    }
                    // The glass button still shows the press.
                    target.addAction(UIAction.actionWithHandler { visible.highlighted = true }, forControlEvents = UIControlEventTouchDown)
                    target.addAction(
                        UIAction.actionWithHandler { visible.highlighted = false },
                        forControlEvents = UIControlEventTouchUpInside or UIControlEventTouchUpOutside or UIControlEventTouchCancel,
                    )
                    bar.addSubview(target)
                    visible.overlay = target
                    item.customView = visible
                }
            }
        }
        size(current.leftBarButtonItems, leading)
        size(current.rightBarButtonItems, trailing)
    }
}

/**
 * The glass button the navigation bar shows for an item. It keeps [overlay], a transparent 44 × 44 pt button on the
 * bar, centred on itself whenever it is laid out or moves, because the bar's item container may lay it out smaller
 * than the minimum and does not pass touches outside its own bounds (#137).
 */
private class KiraBarButton : UIButton(frame = CGRectMake(0.0, 0.0, MIN_TARGET_PT, MIN_TARGET_PT)) {
    var overlay: UIView? = null
        set(value) {
            field = value
            place()
        }

    override fun layoutSubviews() {
        super.layoutSubviews()
        place()
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        overlay?.hidden = window == null
        place()
    }

    private fun place() {
        val view = overlay ?: return
        val host = view.superview ?: return
        if (window == null) return
        val centre = bounds.useContents { CGPointMake(origin.x + size.width / 2, origin.y + size.height / 2) }
        val inHost = convertPoint(centre, toView = host)
        inHost.useContents {
            view.setFrame(CGRectMake(x - MIN_TARGET_PT / 2, y - MIN_TARGET_PT / 2, MIN_TARGET_PT, MIN_TARGET_PT))
        }
    }
}

private const val MIN_TARGET_PT = 44.0
