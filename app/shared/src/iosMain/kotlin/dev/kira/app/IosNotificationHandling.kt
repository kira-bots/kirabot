package dev.kira.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationPresentationOptionBanner
import platform.UserNotifications.UNNotificationPresentationOptionList
import platform.UserNotifications.UNNotificationPresentationOptionSound
import platform.UserNotifications.UNNotificationPresentationOptions
import platform.UserNotifications.UNNotificationResponse
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject

/**
 * Kira's [UNUserNotificationCenter] delegate. Without one, iOS drops a reminder that comes due while Kira is open,
 * and a tapped reminder only opens the app. Android opens the Inbox (`KiraReminderReceiver.EXTRA_DEEP_LINK`). This
 * delegate shows reminders as banners while Kira is open and turns a tap into the reminder's `kira://` deep link
 * for [KiraApp].
 */
private class KiraNotificationDelegate : NSObject(), UNUserNotificationCenterDelegateProtocol {
    val tappedLinks = MutableStateFlow<String?>(null)

    override fun userNotificationCenter(
        center: UNUserNotificationCenter,
        willPresentNotification: UNNotification,
        withCompletionHandler: (UNNotificationPresentationOptions) -> Unit,
    ) {
        withCompletionHandler(UNNotificationPresentationOptionBanner or UNNotificationPresentationOptionList or UNNotificationPresentationOptionSound)
    }

    override fun userNotificationCenter(
        center: UNUserNotificationCenter,
        didReceiveNotificationResponse: UNNotificationResponse,
        withCompletionHandler: () -> Unit,
    ) {
        val link = didReceiveNotificationResponse.notification.request.content.userInfo["deep_link"] as? String
        if (link != null && link.startsWith("kira://")) tappedLinks.value = link
        withCompletionHandler()
    }
}

/** The center holds its delegate weakly, so this reference keeps it alive for the process. */
private val notificationDelegate = KiraNotificationDelegate()

/** Deep links from tapped notifications and `kira://` URL launches, for [KiraApp]'s `deepLinks`. */
internal val notificationDeepLinks: StateFlow<String?> get() = notificationDelegate.tappedLinks

/** Routes an inbound `kira://` URL scheme launch (e.g. `kira://voice/start`, `kira://chat/new`) into [KiraApp]. */
internal fun publishIosDeepLink(url: String): Boolean {
    val clean = url.trim()
    if (!clean.startsWith("kira://", ignoreCase = true)) return false
    // Reset to null first so repeated launches of the same deep link (e.g. kira://chat/new) still re-trigger StateFlow.
    notificationDelegate.tappedLinks.value = null
    notificationDelegate.tappedLinks.value = clean
    return true
}

/**
 * Installs the delegate. The SwiftUI host calls this from its `init`, before launch finishes, so a tap that cold-starts
 * Kira is delivered too. [MainViewController] calls it again; installing twice is harmless.
 */
@Suppress("unused")
fun installNotificationHandling() {
    UNUserNotificationCenter.currentNotificationCenter().delegate = notificationDelegate
    dev.kira.platform.background.IosBackgroundScheduler.registerLaunchHandlers()
}
