package dev.kira.platform.background

import dev.kira.core.common.SimpleLock
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.BackgroundJobKind
import dev.kira.domain.notifications.BackgroundSchedulerPort
import kotlin.concurrent.Volatile
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import platform.BackgroundTasks.BGAppRefreshTaskRequest
import platform.BackgroundTasks.BGTask
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSUserDefaults
import platform.Foundation.dateWithTimeIntervalSinceNow

/** Real iOS [BackgroundSchedulerPort] backed by [BGTaskScheduler] (T-R1-NOTIF-03, Issue #10). */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosBackgroundScheduler : BackgroundSchedulerPort {
    override fun registerRunner(runner: suspend (BackgroundJobKind) -> Unit) {
        registeredRunner = runner
    }

    override suspend fun schedulePeriodic(kind: BackgroundJobKind, intervalMinutes: Long): Outcome<Unit> {
        val minutes = intervalMinutes.coerceAtLeast(15L)
        stateLock.withLock {
            scheduledIntervals[kind] = minutes
        }
        NSUserDefaults.standardUserDefaults.setInteger(minutes, forKey = intervalDefaultsKey(kind))
        return submitRequest(kind, minutes)
    }

    override suspend fun cancel(kind: BackgroundJobKind) {
        stateLock.withLock {
            scheduledIntervals.remove(kind)
        }
        NSUserDefaults.standardUserDefaults.removeObjectForKey(intervalDefaultsKey(kind))
        BGTaskScheduler.sharedScheduler().cancelTaskRequestWithIdentifier(taskIdentifier(kind))
    }

    companion object {
        private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val stateLock = SimpleLock()
        private val scheduledIntervals = mutableMapOf<BackgroundJobKind, Long>()

        @Volatile
        private var registeredRunner: (suspend (BackgroundJobKind) -> Unit)? = null

        @Volatile
        private var handlersInstalled = false

        fun taskIdentifier(kind: BackgroundJobKind): String = "dev.kira.bg.${kind.name.lowercase()}"

        private fun intervalDefaultsKey(kind: BackgroundJobKind): String = "kira.bg.interval.${kind.name.lowercase()}"

        private fun loadScheduledInterval(kind: BackgroundJobKind): Long? {
            val cached = stateLock.withLock { scheduledIntervals[kind] }
            if (cached != null) return cached
            val stored = NSUserDefaults.standardUserDefaults.integerForKey(intervalDefaultsKey(kind))
            return stored.takeIf { it >= 15L }?.also { persisted ->
                stateLock.withLock { scheduledIntervals[kind] = persisted }
            }
        }

        /**
         * Registers launch handlers with [BGTaskScheduler] for every [BackgroundJobKind].
         * Must be called before `didFinishLaunching` completes (e.g., from `KiraIOSApp.init()`).
         */
        fun registerLaunchHandlers() {
            val shouldInstall = stateLock.withLock {
                if (handlersInstalled) {
                    false
                } else {
                    handlersInstalled = true
                    true
                }
            }
            if (!shouldInstall) return
            val scheduler = BGTaskScheduler.sharedScheduler()
            for (kind in BackgroundJobKind.entries) {
                scheduler.registerForTaskWithIdentifier(
                    identifier = taskIdentifier(kind),
                    usingQueue = null,
                ) { task: BGTask? ->
                    if (task == null) return@registerForTaskWithIdentifier
                    val interval = loadScheduledInterval(kind)
                    if (interval != null) {
                        submitRequest(kind, interval)
                    }
                    val completeLock = SimpleLock()
                    var completed = false
                    fun completeOnce(success: Boolean) {
                        val first = completeLock.withLock {
                            if (completed) false else {
                                completed = true
                                true
                            }
                        }
                        if (first) {
                            task.setTaskCompletedWithSuccess(success)
                        }
                    }

                    val runner = registeredRunner
                    if (runner == null) {
                        completeOnce(false)
                        return@registerForTaskWithIdentifier
                    }
                    val job = bgScope.launch {
                        val ok = try {
                            runner(kind)
                            true
                        } catch (ce: CancellationException) {
                            completeOnce(false)
                            throw ce
                        } catch (_: Throwable) {
                            false
                        }
                        completeOnce(ok)
                    }
                    task.expirationHandler = {
                        job.cancel()
                        completeOnce(false)
                    }
                }
            }
        }

        private fun submitRequest(kind: BackgroundJobKind, intervalMinutes: Long): Outcome<Unit> {
            val identifier = taskIdentifier(kind)
            val request = BGAppRefreshTaskRequest(identifier = identifier).apply {
                earliestBeginDate = NSDate.dateWithTimeIntervalSinceNow(intervalMinutes * 60.0)
            }
            return memScoped {
                val errPtr = alloc<ObjCObjectVar<NSError?>>()
                val ok = BGTaskScheduler.sharedScheduler().submitTaskRequest(request, error = errPtr.ptr)
                if (ok) {
                    Outcome.Success(Unit)
                } else {
                    Outcome.Failure(KiraError.Storage(errPtr.value?.localizedDescription ?: "BGTaskScheduler submit failed"))
                }
            }
        }
    }
}
