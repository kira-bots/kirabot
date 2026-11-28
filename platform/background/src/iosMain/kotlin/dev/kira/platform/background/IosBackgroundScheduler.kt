package dev.kira.platform.background

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.BackgroundJobKind
import dev.kira.domain.notifications.BackgroundSchedulerPort
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.BackgroundTasks.BGAppRefreshTaskRequest
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.dateWithTimeIntervalSinceNow

/** Real iOS [BackgroundSchedulerPort] backed by [BGTaskScheduler] (T-R1-NOTIF-03, Issue #10). */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosBackgroundScheduler : BackgroundSchedulerPort {
    override suspend fun schedulePeriodic(kind: BackgroundJobKind, intervalMinutes: Long): Outcome<Unit> {
        val identifier = taskIdentifier(kind)
        val request = BGAppRefreshTaskRequest(identifier = identifier).apply {
            earliestBeginDate = NSDate.dateWithTimeIntervalSinceNow(intervalMinutes.coerceAtLeast(15L) * 60.0)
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

    override suspend fun cancel(kind: BackgroundJobKind) {
        BGTaskScheduler.sharedScheduler().cancelTaskRequestWithIdentifier(taskIdentifier(kind))
    }

    companion object {
        fun taskIdentifier(kind: BackgroundJobKind): String = "dev.kira.bg.${kind.name.lowercase()}"
    }
}
