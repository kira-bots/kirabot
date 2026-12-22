package dev.kira.platform.notifications

import dev.kira.core.common.KiraClock
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.LocalNotifierPort
import dev.kira.domain.notifications.NotificationPermissionState
import dev.kira.domain.notifications.ScheduledOsNotification
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusDenied
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter
import kotlin.coroutines.resume

/** Real iOS [LocalNotifierPort] backed by [UNUserNotificationCenter] honoring the 64-slot limit (T-R1-NOTIF-01, Issue #10). */
class IosLocalNotifier(
    private val clock: KiraClock = KiraClock.System,
) : LocalNotifierPort {
    private val center get() = UNUserNotificationCenter.currentNotificationCenter()

    private suspend fun ensureAuthorizationRequested() {
        val status = suspendCancellableCoroutine<Long?> { cont ->
            center.getNotificationSettingsWithCompletionHandler { settings ->
                if (cont.isActive) cont.resume(settings?.authorizationStatus)
            }
        }
        if (status == UNAuthorizationStatusNotDetermined) {
            suspendCancellableCoroutine<Boolean> { cont ->
                center.requestAuthorizationWithOptions(
                    UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge,
                ) { granted, _ ->
                    if (cont.isActive) cont.resume(granted)
                }
            }
        }
    }

    override suspend fun permissionState(): NotificationPermissionState = suspendCancellableCoroutine { cont ->
        center.getNotificationSettingsWithCompletionHandler { settings ->
            val state = when (settings?.authorizationStatus) {
                UNAuthorizationStatusAuthorized, UNAuthorizationStatusProvisional -> NotificationPermissionState.GRANTED
                UNAuthorizationStatusDenied -> NotificationPermissionState.DENIED
                else -> NotificationPermissionState.UNAVAILABLE
            }
            if (cont.isActive) cont.resume(state)
        }
    }

    override suspend fun replaceScheduled(items: List<ScheduledOsNotification>): Outcome<Int> {
        if (items.isNotEmpty()) ensureAuthorizationRequested()
        center.removeAllPendingNotificationRequests()
        val capped = items.take(maxPendingSlots)
        val now = clock.nowMillis()
        var added = 0
        for (item in capped) {
            val delaySeconds = ((item.triggerAtMillis - now).coerceAtLeast(1_000L)) / 1000.0
            val content = UNMutableNotificationContent().apply {
                setTitle(item.title)
                setBody(item.body)
                setCategoryIdentifier(item.category)
                if (item.highPriority) setSound(UNNotificationSound.defaultSound())
                setUserInfo(mapOf("deep_link" to item.deepLink))
            }
            val trigger = UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(delaySeconds, repeats = false)
            val request = UNNotificationRequest.requestWithIdentifier(item.id, content = content, trigger = trigger)
            val err = suspendCancellableCoroutine<String?> { cont ->
                center.addNotificationRequest(request) { nsError ->
                    if (cont.isActive) cont.resume(nsError?.localizedDescription)
                }
            }
            if (err != null) return Outcome.Failure(KiraError.Storage("UNUserNotificationCenter error: $err"))
            added++
        }
        return Outcome.Success(added)
    }

    override suspend fun cancelAll() {
        center.removeAllPendingNotificationRequests()
    }

    override suspend fun postImmediate(notification: ScheduledOsNotification): Outcome<Unit> {
        ensureAuthorizationRequested()
        val content = UNMutableNotificationContent().apply {
            setTitle(notification.title)
            setBody(notification.body)
            setCategoryIdentifier(notification.category)
            if (notification.highPriority) setSound(UNNotificationSound.defaultSound())
            setUserInfo(mapOf("deep_link" to notification.deepLink))
        }
        val request = UNNotificationRequest.requestWithIdentifier(notification.id, content = content, trigger = null)
        val err = suspendCancellableCoroutine<String?> { cont ->
            center.addNotificationRequest(request) { nsError ->
                if (cont.isActive) cont.resume(nsError?.localizedDescription)
            }
        }
        return if (err != null) {
            Outcome.Failure(KiraError.Storage("UNUserNotificationCenter error: $err"))
        } else {
            Outcome.Success(Unit)
        }
    }
}
