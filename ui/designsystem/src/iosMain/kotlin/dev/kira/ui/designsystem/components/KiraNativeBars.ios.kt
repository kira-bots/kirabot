@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package dev.kira.ui.designsystem.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.uikit.LocalUIViewController
import io.github.apdelrahman1911.kira.ui.navigation.UIKitUIBarButtonItem
import kotlin.native.ref.WeakReference
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGAffineTransformIdentity
import platform.CoreGraphics.CGAffineTransformMakeTranslation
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
import platform.UIKit.UIViewAnimationOptionBeginFromCurrentState
import platform.UIKit.UIViewAnimationOptionCurveEaseInOut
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
        fun installOverlays() {
            val bar = host.view.subviews.filterIsInstance<UINavigationBar>().lastOrNull() ?: return
            val current = bar.topItem ?: return
            val activeOverlays = mutableSetOf<UIView>()
            fun size(items: List<*>?, models: List<UIKitUIBarButtonItem>) {
                items.orEmpty().filterIsInstance<UIBarButtonItem>().zip(models).forEach { (item, model) ->
                    val existing = item.customView as? KiraBarButton
                    if (existing != null) {
                        existing.overlay?.let { activeOverlays += it }
                        return@forEach
                    }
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
                        target.tag = OVERLAY_TAG
                        target.setAccessibilityLabel(model.accessibilityLabel)
                        target.enabled = item.enabled
                        if (item.menu != null) {
                            target.menu = item.menu
                            target.showsMenuAsPrimaryAction = true
                        } else {
                            val action = item.action
                            val targetObj = item.target
                            if (action != null && targetObj != null) {
                                target.addTarget(targetObj, action, forControlEvents = UIControlEventTouchUpInside)
                            } else {
                                val click = model.onClick
                                target.addAction(
                                    UIAction.actionWithHandler { click() },
                                    forControlEvents = UIControlEventTouchUpInside,
                                )
                            }
                        }
                        // WeakReference breaks the visible -> overlay -> UIAction -> visible retain cycle.
                        val weakVisible = WeakReference(visible)
                        target.addAction(UIAction.actionWithHandler { weakVisible.value?.highlighted = true }, forControlEvents = UIControlEventTouchDown)
                        target.addAction(
                            UIAction.actionWithHandler { weakVisible.value?.highlighted = false },
                            forControlEvents = UIControlEventTouchUpInside or UIControlEventTouchUpOutside or UIControlEventTouchCancel,
                        )
                        bar.addSubview(target)
                        visible.hostBar = WeakReference(bar)
                        visible.overlay = target
                        activeOverlays += target
                        item.customView = visible
                    }
                }
            }
            size(current.leftBarButtonItems, leading)
            size(current.rightBarButtonItems, trailing)
            // Remove any orphaned overlay targets left behind by previous UIBarButtonItems on this bar.
            bar.subviews.filterIsInstance<UIView>()
                .filter { it.tag == OVERLAY_TAG && it !in activeOverlays }
                .forEach { it.removeFromSuperview() }
        }
        // NativeCmpKit installs the bar and sets its UINavigationItem in separate composition effects;
        // run across two frames so route transitions that swap drawer <-> back never miss an item.
        withFrameMillis { }
        installOverlays()
        withFrameMillis { }
        installOverlays()
    }
}

/**
 * Smoothly slides and fades the host UIKit [UINavigationBar] instead of abruptly unmounting it on scroll,
 * preventing layout jumps and giving a fluid iOS feel.
 */
@Composable
internal actual fun SyncNativeBarHidden(hidden: Boolean) {
    val host = LocalUIViewController.current
    LaunchedEffect(host, hidden) {
        val bar = host.view.subviews.filterIsInstance<UINavigationBar>().lastOrNull() ?: return@LaunchedEffect
        bar.userInteractionEnabled = !hidden
        val slideOffset = bar.bounds.useContents { size.height }.coerceAtLeast(44.0) * 0.65
        UIView.animateWithDuration(
            duration = 0.30,
            delay = 0.0,
            options = UIViewAnimationOptionCurveEaseInOut or UIViewAnimationOptionBeginFromCurrentState,
            animations = {
                bar.alpha = if (hidden) 0.0 else 1.0
                bar.transform = if (hidden) {
                    CGAffineTransformMakeTranslation(0.0, -slideOffset)
                } else {
                    CGAffineTransformIdentity.readValue()
                }
            },
            completion = null,
        )
    }
}

/**
 * The glass button the navigation bar shows for an item. It keeps [overlay], a transparent 44 × 44 pt button on the
 * bar, centred on itself whenever it is laid out or moves, because the bar's item container may lay it out smaller
 * than the minimum and does not pass touches outside its own bounds (#137).
 */
private class KiraBarButton : UIButton(frame = CGRectMake(0.0, 0.0, MIN_TARGET_PT, MIN_TARGET_PT)) {
    var hostBar: WeakReference<UINavigationBar>? = null
    var overlay: UIView? = null
        set(value) {
            field?.removeFromSuperview()
            field = value
            place()
        }

    override fun layoutSubviews() {
        super.layoutSubviews()
        place()
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        val view = overlay ?: return
        if (window == null) {
            view.removeFromSuperview()
        } else {
            if (view.superview == null) {
                hostBar?.value?.addSubview(view)
            }
            view.hidden = false
            place()
        }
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
        host.bringSubviewToFront(view)
    }
}

private const val MIN_TARGET_PT = 44.0
private const val OVERLAY_TAG = 0x4B495241L // "KIRA"
