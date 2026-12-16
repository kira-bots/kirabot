package dev.kira.platform.background

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import dev.kira.core.common.SimpleLock
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.BackgroundJobKind
import dev.kira.domain.notifications.BackgroundSchedulerPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Android [JobService] executing Kira's periodic background jobs (T-R1-NOTIF-03, Issue #10). */
class KiraBackgroundJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = SimpleLock()
    private val activeJobs = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val kind = BackgroundJobKind.entries.firstOrNull { jobIdFor(it) == params.jobId }
            ?: return false
        val handler = registeredRunner ?: return false
        val job = scope.launch {
            try {
                runCatching { handler(kind) }
            } finally {
                lock.withLock { activeJobs.remove(params.jobId) }
                jobFinished(params, false)
            }
        }
        lock.withLock { activeJobs.put(params.jobId, job) }?.cancel()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        lock.withLock { activeJobs.remove(params.jobId) }?.cancel()
        return true
    }

    companion object {
        @Volatile
        var registeredRunner: (suspend (BackgroundJobKind) -> Unit)? = null

        fun jobIdFor(kind: BackgroundJobKind): Int = 41_000 + kind.ordinal
    }
}

/** Real Android [BackgroundSchedulerPort] backed by Android's OS [JobScheduler] (T-R1-NOTIF-03, Issue #10). */
class AndroidBackgroundScheduler(private val context: Context) : BackgroundSchedulerPort {
    private val appContext = context.applicationContext

    override fun registerRunner(runner: suspend (BackgroundJobKind) -> Unit) {
        KiraBackgroundJobService.registeredRunner = runner
    }

    override suspend fun schedulePeriodic(kind: BackgroundJobKind, intervalMinutes: Long): Outcome<Unit> {
        val scheduler = appContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            ?: return Outcome.Failure(KiraError.Storage("JobScheduler unavailable"))
        val component = ComponentName(appContext, KiraBackgroundJobService::class.java)
        val periodMs = intervalMinutes.coerceAtLeast(15L) * 60_000L
        val builder = JobInfo.Builder(KiraBackgroundJobService.jobIdFor(kind), component)
            .setPeriodic(periodMs)
        if (appContext.checkSelfPermission(Manifest.permission.RECEIVE_BOOT_COMPLETED) == PackageManager.PERMISSION_GRANTED) {
            builder.setPersisted(true)
        }
        if (kind == BackgroundJobKind.T3_POLL) {
            builder.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        }
        val res = scheduler.schedule(builder.build())
        return if (res == JobScheduler.RESULT_SUCCESS) {
            Outcome.Success(Unit)
        } else {
            Outcome.Failure(KiraError.Storage("JobScheduler failed to schedule $kind"))
        }
    }

    override suspend fun cancel(kind: BackgroundJobKind) {
        val scheduler = appContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        scheduler.cancel(KiraBackgroundJobService.jobIdFor(kind))
    }
}
