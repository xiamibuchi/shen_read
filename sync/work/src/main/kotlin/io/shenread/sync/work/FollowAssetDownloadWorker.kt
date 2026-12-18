package io.shenread.sync.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import io.shenread.core.data.download.AssetDownloadRunner

/** Background media follows use constrained WorkManager jobs, never a user-initiated foreground launch. */
@HiltWorker
class FollowAssetDownloadWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val runner: AssetDownloadRunner,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val taskId = inputData.getLong(KEY_TASK, -1)
        if (taskId < 0) return Result.failure()
        // Runner persists partial progress and pause/cancel intent. System stops can resume safely.
        runner.run(taskId)
        return Result.success()
    }
    companion object {
        const val KEY_TASK = "follow-asset-task"
    }
}

internal fun followAssetRequest(id: Long, wifiOnly: Boolean) = OneTimeWorkRequestBuilder<FollowAssetDownloadWorker>()
    .setInputData(workDataOf(FollowAssetDownloadWorker.KEY_TASK to id))
    .setConstraints(
        Constraints.Builder().setRequiredNetworkType(
            if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED,
        ).build(),
    )
    .build()
