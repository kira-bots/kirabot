package dev.kira.platform.notifications

import dev.kira.core.common.KiraClock
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.LocalNotifierPort
import dev.kira.domain.notifications.NotificationPermissionState
import dev.kira.domain.notifications.NotificationPriority
import dev.kira.domain.notifications.QuietHoursPolicy
import dev.kira.domain.notifications.ScheduledOsNotification
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusDenied
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationInterruptionLevel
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

    private fun buildContent(item: ScheduledOsNotification): UNMutableNotificationContent =
        UNMutableNotificationContent().apply {
            setTitle(item.title)
            setBody(item.body)
            setCategoryIdentifier(item.category)
            when (item.priority) {
                NotificationPriority.HIGH -> {
                    setSound(UNNotificationSound.soundNamed(QuietHoursPolicy.RINGTONE_IOS_SOUND))
                    setInterruptionLevel(UNNotificationInterruptionLevel.UNNotificationInterruptionLevelTimeSensitive)
                    setRelevanceScore(1.0)
                }
                NotificationPriority.MEDIUM -> {
                    setSound(UNNotificationSound.defaultSound())
                    setInterruptionLevel(UNNotificationInterruptionLevel.UNNotificationInterruptionLevelActive)
                    setRelevanceScore(0.6)
                }
                NotificationPriority.LOW -> {
                    setSound(null)
                    setInterruptionLevel(UNNotificationInterruptionLevel.UNNotificationInterruptionLevelPassive)
                    setRelevanceScore(0.1)
                }
                null -> if (item.highPriority) {
                    val sound = if (item.ringtoneSound) {
                        UNNotificationSound.soundNamed(QuietHoursPolicy.RINGTONE_IOS_SOUND)
                    } else {
                        UNNotificationSound.defaultSound()
                    }
                    setSound(sound)
                    setInterruptionLevel(UNNotificationInterruptionLevel.UNNotificationInterruptionLevelTimeSensitive)
                    setRelevanceScore(1.0)
                }
            }
            val info = buildMap<Any?, Any?> {
                put("deep_link", item.deepLink)
                if (item.id.startsWith("reminder:")) {
                    put("reminder_id", item.id.removePrefix("reminder:"))
                }
                if (item.id.startsWith("daemon:") || item.id.startsWith("daemon-event:")) {
                    put("kira_event_id", item.id)
                }
            }
            setUserInfo(info)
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
        center.removeAllPendingNotificationRequests()
        val capped = items.take(maxPendingSlots)
        val now = clock.nowMillis()
        var added = 0
        for (item in capped) {
            val delaySeconds = ((item.triggerAtMillis - now).coerceAtLeast(1_000L)) / 1000.0
            val content = buildContent(item)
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
        val content = buildContent(notification)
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

    override suspend fun deliveredEventIds(): Set<String> = suspendCancellableCoroutine { cont ->
        center.getDeliveredNotificationsWithCompletionHandler { list ->
            val ids = buildSet<String> {
                list.orEmpty().forEach { entry ->
                    val notif = entry as? UNNotification ?: return@forEach
                    val req = notif.request
                    val reqId = req.identifier.trim()
                    if (reqId.startsWith("daemon:") || reqId.startsWith("daemon-event:")) {
                        add(reqId)
                    }
                    val info = req.content.userInfo
                    (info["kira_event_id"] as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let { evId ->
                        add(evId)
                        if (evId.startsWith("daemon:")) {
                            add("daemon-event:" + evId.removePrefix("daemon:"))
                        }
                    }
                }
            }
            if (cont.isActive) cont.resume(ids)
        }
    }
}
