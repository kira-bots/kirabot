package dev.kira.platform.notifications

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.LocalNotifierPort
import dev.kira.domain.notifications.NotificationPermissionState
import dev.kira.domain.notifications.ScheduledOsNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.GraphicsEnvironment
import java.awt.SystemTray
import java.awt.TrayIcon

/**
 * Real JVM desktop [LocalNotifierPort] that schedules coroutine timers and delivers OS notifications via
 * [SystemTray] when running in a headed desktop session (T-R1-NOTIF-01, Issue #10).
 */
class DesktopLocalNotifier(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val clock: KiraClock = KiraClock.System,
    private val trayIconProvider: () -> TrayIcon? = {
        if (!GraphicsEnvironment.isHeadless() && SystemTray.isSupported()) {
            SystemTray.getSystemTray().trayIcons.firstOrNull()
        } else {
            null
        }
    },
    private val onDelivered: (ScheduledOsNotification) -> Unit = {},
) : LocalNotifierPort {
    private val lock = SimpleLock()
    private val jobs = mutableListOf<Job>()

    /** Coroutine timers end with the process, so nothing armed here fires while Kira is closed (#100). */
    override val deliversWhileClosed: Boolean get() = false

    override suspend fun permissionState(): NotificationPermissionState =
        if (!GraphicsEnvironment.isHeadless() && SystemTray.isSupported()) {
            NotificationPermissionState.GRANTED
        } else {
            NotificationPermissionState.UNAVAILABLE
        }

    override suspend fun replaceScheduled(items: List<ScheduledOsNotification>): Outcome<Int> {
        cancelAll()
        val capped = items.take(maxPendingSlots)
        val launched = capped.map { item ->
            scope.launch {
                val waitMs = (item.triggerAtMillis - clock.nowMillis()).coerceAtLeast(0L)
                if (waitMs > 0L) delay(waitMs)
                runCatching {
                    trayIconProvider()?.displayMessage(item.title, item.body, TrayIcon.MessageType.INFO)
                }
                onDelivered(item)
            }
        }
        lock.withLock { jobs.addAll(launched) }
        return Outcome.Success(capped.size)
    }

    override suspend fun cancelAll() {
        val toCancel = lock.withLock {
            val copy = jobs.toList()
            jobs.clear()
            copy
        }
        toCancel.forEach { it.cancel() }
    }

    override suspend fun postImmediate(notification: ScheduledOsNotification): Outcome<Unit> {
        runCatching {
            val msgType = if (notification.highPriority) TrayIcon.MessageType.WARNING else TrayIcon.MessageType.INFO
            trayIconProvider()?.displayMessage(notification.title, notification.body, msgType)
        }
        onDelivered(notification)
        return Outcome.Success(Unit)
    }
}
