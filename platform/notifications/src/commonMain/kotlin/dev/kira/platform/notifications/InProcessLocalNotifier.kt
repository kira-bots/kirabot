package dev.kira.platform.notifications

import dev.kira.core.common.SimpleLock
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.LocalNotifierPort
import dev.kira.domain.notifications.NotificationPermissionState
import dev.kira.domain.notifications.ScheduledOsNotification

/** In-process projection of OS-scheduled notifications (T-R1-NOTIF-01), wrapped by OS-native shells on mobile/macOS. */
class InProcessLocalNotifier(
    override val maxPendingSlots: Int = 64,
    private var permission: NotificationPermissionState = NotificationPermissionState.GRANTED,
) : LocalNotifierPort {
    private val lock = SimpleLock()
    private val scheduled = mutableListOf<ScheduledOsNotification>()

    override suspend fun permissionState(): NotificationPermissionState = permission

    override suspend fun replaceScheduled(items: List<ScheduledOsNotification>): Outcome<Int> {
        val capped = items.take(maxPendingSlots)
        lock.withLock {
            scheduled.clear()
            scheduled.addAll(capped)
        }
        return Outcome.Success(capped.size)
    }

    override suspend fun cancelAll() {
        lock.withLock { scheduled.clear() }
    }

    fun snapshot(): List<ScheduledOsNotification> = lock.withLock { scheduled.toList() }
}
