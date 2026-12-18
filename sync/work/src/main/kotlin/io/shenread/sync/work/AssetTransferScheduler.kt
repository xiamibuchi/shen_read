package io.shenread.sync.work

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import androidx.core.content.ContextCompat
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.AssetDownloadScheduler
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AssetTransferScheduler @Inject constructor(@ApplicationContext private val context: Context) :
    AssetDownloadScheduler {
    @Synchronized
    override fun schedule(id: Long, userInitiated: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            val jobId = jobId(id)
            // A visible activity may re-attach while the same job is still running.
            val pending = scheduler.getPendingJob(jobId)
            if (pending != null && (!userInitiated || pending.isUserInitiated)) return
            // Keep the durable queue in Room; do not exhaust JobScheduler's per-app job limit.
            if (pending == null && scheduler.allPendingJobs.count {
                    it.service.className == AssetTransferJobService::class.java.name
                } >= MAX_SCHEDULED_TRANSFERS
            ) {
                return
            }
            if (pending != null) scheduler.cancel(jobId)
            fun request(user: Boolean): JobInfo = JobInfo.Builder(
                jobId,
                ComponentName(context, AssetTransferJobService::class.java),
            )
                .setExtras(PersistableBundle().apply { putLong(EXTRA_TASK, id) })
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(INITIAL_BACKOFF_MILLIS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setUserInitiated(user).setPersisted(!user).build()
            // Background recovery cannot always start a UIDT job. A regular constrained job
            // may wait for quota, but preserves the task instead of failing or restarting its data.
            val accepted = if (userInitiated) {
                runCatching { scheduler.schedule(request(true)) }
                    .getOrDefault(JobScheduler.RESULT_FAILURE)
            } else {
                JobScheduler.RESULT_FAILURE
            }
            if (accepted != JobScheduler.RESULT_SUCCESS) {
                // A system scheduling rejection leaves the record waiting for the next refill.
                runCatching { scheduler.schedule(request(false)) }
            }
        } else {
            ContextCompat.startForegroundService(
                context,
                Intent(context, AssetTransferService::class.java).putExtra(EXTRA_TASK, id),
            )
        }
    }

    override fun cancel(id: Long) {
        if (Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {
            context.getSystemService(JobScheduler::class.java).cancel(jobId(id))
        }
        // The repository also cancels and joins the active runner on every Android version.
    }

    private fun jobId(id: Long): Int = Math.toIntExact(id + JOB_OFFSET)

    companion object {
        const val EXTRA_TASK = "asset_download_id"
        private const val JOB_OFFSET = 500_000L
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AssetTransferModule {
    @Binds abstract fun scheduler(impl: AssetTransferScheduler): AssetDownloadScheduler
}

private const val INITIAL_BACKOFF_MILLIS = 30_000L
private const val MAX_SCHEDULED_TRANSFERS = 8
