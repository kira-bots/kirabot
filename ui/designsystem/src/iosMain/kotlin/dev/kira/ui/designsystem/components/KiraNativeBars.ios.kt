@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package dev.kira.ui.designsystem.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.uikit.LocalUIViewController
import io.github.apdelrahman1911.kira.ui.navigation.UIKitUIBarButtonItem
import kotlin.math.abs
import kotlin.native.ref.WeakReference
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.delay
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
 * measure 36pt tall on iOS 26. Keep the library's items, images and UIMenu, wire click handlers
 * directly via UIAction (never weak target/action), and give each public UIBarButtonItem a native
 * 44pt target for both physical and VoiceOver activation (#137).
 */
@Composable
internal actual fun SizeNativeBarActions(
    leading: List<UIKitUIBarButtonItem>,
    trailing: List<UIKitUIBarButtonItem>,
    barKey: Any,
) {
    val host = LocalUIViewController.current
    DisposableEffect(host) {
        onDispose {
            host.view.subviews.filterIsInstance<UINavigationBar>().forEach { bar ->
                bar.subviews.filterIsInstance<UIView>()
                    .filter { it.tag == OVERLAY_TAG }
                    .forEach { it.removeFromSuperview() }
            }
        }
    }
    LaunchedEffect(host, barKey, leading, trailing) {
        fun syncItem(
            visible: KiraBarButton,
            target: UIButton,
            item: UIBarButtonItem,
            model: UIKitUIBarButtonItem,
            bar: UINavigationBar,
        ) {
            visible.setImage(item.image, forState = UIControlStateNormal)
            visible.enabled = item.enabled
            visible.tintColor = bar.tintColor
            visible.userInteractionEnabled = true
            visible.setIsAccessibilityElement(false)

            target.setAccessibilityLabel(model.accessibilityLabel ?: model.title)
            target.setIsAccessibilityElement(true)
            target.enabled = item.enabled

            val menu = item.menu
            if (menu != null) {
                visible.onPrimaryClick = {}
                if (visible.menu !== menu) {
                    visible.menu = menu
                }
                if (!visible.showsMenuAsPrimaryAction) {
                    visible.showsMenuAsPrimaryAction = true
                }
                if (target.menu !== menu) {
                    target.menu = menu
                }
                if (!target.showsMenuAsPrimaryAction) {
                    target.showsMenuAsPrimaryAction = true
                }
            } else {
                if (visible.menu != null) {
                    visible.menu = null
                }
                if (visible.showsMenuAsPrimaryAction) {
                    visible.showsMenuAsPrimaryAction = false
                }
                if (target.menu != null) {
                    target.menu = null
                }
                if (target.showsMenuAsPrimaryAction) {
                    target.showsMenuAsPrimaryAction = false
                }
                visible.onPrimaryClick = model.onClick
            }
        }

        fun installOverlays() {
            val bar = host.view.subviews.filterIsInstance<UINavigationBar>().lastOrNull() ?: return
            val current = bar.topItem ?: return
            val activeOverlays = mutableSetOf<UIView>()
            fun size(items: List<*>?, models: List<UIKitUIBarButtonItem>) {
                items.orEmpty().filterIsInstance<UIBarButtonItem>().zip(models).forEach { (item, model) ->
                    val existing = item.customView as? KiraBarButton
                    if (existing != null) {
                        val overlay = existing.overlay
                        if (overlay != null) {
                            existing.hostBar = WeakReference(bar)
                            if (overlay.superview !== bar) {
                                overlay.removeFromSuperview()
                                bar.addSubview(overlay)
                            }
                            syncItem(existing, overlay, item, model, bar)
                            activeOverlays += overlay
                        }
                        bar.layoutIfNeeded()
                        existing.place()
                        return@forEach
                    }
                    if (item.customView == null) {
                        // Wire UIAction directly onto BOTH the visible glass button and the 44x44pt
                        // transparent hit-target on the bar: UIKit routes any single touch to at most
                        // one responder, so it cannot double-fire and still responds if iOS 26 Liquid
                        // Glass platters z-order above the overlay (#137).
                        val visible = KiraBarButton()
                        visible.translatesAutoresizingMaskIntoConstraints = false
                        NSLayoutConstraint.activateConstraints(listOf(
                            visible.widthAnchor.constraintEqualToConstant(MIN_TARGET_PT),
                            visible.heightAnchor.constraintEqualToConstant(MIN_TARGET_PT),
                        ))
                        val target = UIButton.buttonWithType(UIButtonTypeCustom)
                        target.tag = OVERLAY_TAG

                        // WeakReference breaks the visible -> overlay -> UIAction -> visible retain cycle.
                        // Skip manual highlight/click dispatch when showsMenuAsPrimaryAction is enabled so
                        // UIKit's UIContextMenuInteraction owns press feedback without mid-touch layout churn (#146).
                        val weakVisible = WeakReference(visible)
                        val weakTarget = WeakReference(target)
                        visible.addAction(
                            UIAction.actionWithHandler { _ ->
                                val btn = weakVisible.value ?: return@actionWithHandler
                                if (!btn.showsMenuAsPrimaryAction) btn.onPrimaryClick()
                            },
                            forControlEvents = UIControlEventTouchUpInside,
                        )
                        target.addAction(
                            UIAction.actionWithHandler { _ ->
                                val t = weakTarget.value ?: return@actionWithHandler
                                if (!t.showsMenuAsPrimaryAction) weakVisible.value?.onPrimaryClick?.invoke()
                            },
                            forControlEvents = UIControlEventTouchUpInside,
                        )
                        target.addAction(
                            UIAction.actionWithHandler { _ ->
                                val t = weakTarget.value ?: return@actionWithHandler
                                if (!t.showsMenuAsPrimaryAction) weakVisible.value?.highlighted = true
                            },
                            forControlEvents = UIControlEventTouchDown,
                        )
                        target.addAction(
                            UIAction.actionWithHandler { _ ->
                                val t = weakTarget.value ?: return@actionWithHandler
                                if (!t.showsMenuAsPrimaryAction) weakVisible.value?.highlighted = false
                            },
                            forControlEvents = UIControlEventTouchUpInside or UIControlEventTouchUpOutside or UIControlEventTouchCancel,
                        )

                        syncItem(visible, target, item, model, bar)
                        bar.addSubview(target)
                        visible.hostBar = WeakReference(bar)
                        visible.overlay = target
                        activeOverlays += target
                        item.customView = visible
                        bar.layoutIfNeeded()
                        visible.place()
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
        // run across two frames plus a post-layout settle pass so transitions never leave stale targets.
        withFrameMillis { }
        installOverlays()
        withFrameMillis { }
        installOverlays()
        delay(150L)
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
    var onPrimaryClick: () -> Unit = {}
    var overlay: UIButton? = null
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

    fun place() {
        val view = overlay ?: return
        val host = view.superview ?: return
        if (window == null) return
        val centre = bounds.useContents { CGPointMake(origin.x + size.width / 2, origin.y + size.height / 2) }
        val inHost = convertPoint(centre, toView = host)
        inHost.useContents {
            val targetX = x - MIN_TARGET_PT / 2
            val targetY = y - MIN_TARGET_PT / 2
            val changed = view.frame.useContents {
                abs(origin.x - targetX) > 0.5 ||
                    abs(origin.y - targetY) > 0.5 ||
                    abs(size.width - MIN_TARGET_PT) > 0.5 ||
                    abs(size.height - MIN_TARGET_PT) > 0.5
            }
            if (changed) {
                view.setFrame(CGRectMake(targetX, targetY, MIN_TARGET_PT, MIN_TARGET_PT))
            }
        }
        if (host.subviews.lastOrNull() !== view) {
            host.bringSubviewToFront(view)
        }
    }
}

private const val MIN_TARGET_PT = 44.0
private const val OVERLAY_TAG = 0x4B495241L // "KIRA"
