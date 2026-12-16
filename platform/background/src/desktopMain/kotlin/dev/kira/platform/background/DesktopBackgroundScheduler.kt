package dev.kira.platform.background

import dev.kira.core.common.SimpleLock
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.BackgroundJobKind
import dev.kira.domain.notifications.BackgroundSchedulerPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Real JVM desktop periodic scheduler running background tasks while the tray app stays alive (T-R1-NOTIF-03, Issue #10). */
class DesktopBackgroundScheduler(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    runner: suspend (BackgroundJobKind) -> Unit = {},
) : BackgroundSchedulerPort {
    private val lock = SimpleLock()
    private val jobs = mutableMapOf<BackgroundJobKind, Job>()

    @Volatile
    private var activeRunner: suspend (BackgroundJobKind) -> Unit = runner

    override fun registerRunner(runner: suspend (BackgroundJobKind) -> Unit) {
        activeRunner = runner
    }

    override suspend fun schedulePeriodic(kind: BackgroundJobKind, intervalMinutes: Long): Outcome<Unit> {
        val intervalMs = intervalMinutes.coerceAtLeast(15L) * 60_000L
        val job = scope.launch {
            while (isActive) {
                delay(intervalMs)
                runCatching { activeRunner(kind) }
            }
        }
        val prev = lock.withLock { jobs.put(kind, job) }
        prev?.cancel()
        return Outcome.Success(Unit)
    }

    override suspend fun cancel(kind: BackgroundJobKind) {
        lock.withLock { jobs.remove(kind) }?.cancel()
    }
}
