package dev.kira.platform.background

import dev.kira.core.common.SimpleLock
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.BackgroundJobKind
import dev.kira.domain.notifications.BackgroundSchedulerPort

/** Platform-neutral background job registry (WorkManager on Android, BGAppRefreshTask on iOS, tray monitor on desktop) (T-R1-NOTIF-03). */
class InProcessBackgroundScheduler : BackgroundSchedulerPort {
    private val lock = SimpleLock()
    private val intervals = mutableMapOf<BackgroundJobKind, Long>()

    override suspend fun schedulePeriodic(kind: BackgroundJobKind, intervalMinutes: Long): Outcome<Unit> {
        lock.withLock { intervals[kind] = intervalMinutes.coerceAtLeast(15L) }
        return Outcome.Success(Unit)
    }

    override suspend fun cancel(kind: BackgroundJobKind) {
        lock.withLock { intervals.remove(kind) }
    }

    fun activeJobs(): Map<BackgroundJobKind, Long> = lock.withLock { intervals.toMap() }
}
