package io.shenread.sync.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import io.shenread.core.contracts.repository.ProgressSyncRepository
import kotlinx.coroutines.flow.first
import java.io.IOException

@HiltWorker
class ProgressSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val progress: ProgressSyncRepository,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        progress.synchronize()
        if (progress.books.first().any { it.pendingUpload } && progress.settings.first().enabled) {
            Result.retry()
        } else {
            Result.success()
        }
    } catch (_: IOException) {
        Result.retry()
    }
}
