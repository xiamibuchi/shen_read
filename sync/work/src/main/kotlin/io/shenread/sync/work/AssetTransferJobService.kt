package io.shenread.sync.work

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import dagger.hilt.android.AndroidEntryPoint
import io.shenread.core.contracts.repository.AssetDownloadScheduler
import io.shenread.core.data.download.AssetDownloadRunner
import io.shenread.core.database.dao.DownloadTaskDao
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

@AndroidEntryPoint
class AssetTransferJobService : JobService() {
    @Inject lateinit var runner: AssetDownloadRunner

    @Inject lateinit var records: DownloadTaskDao

    @Inject lateinit var scheduler: AssetDownloadScheduler
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobs = ConcurrentHashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val id = params.extras.getLong(AssetTransferScheduler.EXTRA_TASK, -1)
        if (id < 0) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && params.isUserInitiatedJob) {
            setNotification(
                params,
                params.jobId,
                AssetDownloadNotifications.notification(this, null),
                JOB_END_NOTIFICATION_POLICY_REMOVE,
            )
        }
        jobs[params.jobId] = scope.launch {
            val updates = launch {
                records.observe().collect { tasks ->
                    tasks.firstOrNull { it.id == id }?.let { task ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                            params.isUserInitiatedJob
                        ) {
                            setNotification(
                                params,
                                params.jobId,
                                AssetDownloadNotifications.notification(this@AssetTransferJobService, task),
                                JOB_END_NOTIFICATION_POLICY_REMOVE,
                            )
                        }
                    }
                }
            }
            try {
                runner.run(id)
                records.get(id)?.let { AssetDownloadNotifications.post(this@AssetTransferJobService, it) }
                jobFinished(params, false)
            } finally {
                updates.cancel()
                jobs.remove(params.jobId)
                // Also refill after a pause/cancel releases a slot.
                withContext(NonCancellable) {
                    records.pending().forEach { scheduler.schedule(it.id, userInitiated = false) }
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        jobs.remove(params.jobId)?.cancel()
        if (params.stopReason == JobParameters.STOP_REASON_USER) {
            val id = params.extras.getLong(AssetTransferScheduler.EXTRA_TASK, -1)
            scope.launch { withContext(NonCancellable) { records.pause(id) } }
            return false
        }
        // Constraints, runtime limits and quota may stop execution; rescheduling never resets retries.
        return params.stopReason != JobParameters.STOP_REASON_CANCELLED_BY_APP
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
