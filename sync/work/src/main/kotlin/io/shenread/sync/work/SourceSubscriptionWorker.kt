package io.shenread.sync.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import io.shenread.core.data.repository.SourceSubscriptionRepository

/** Periodic work resumes after process death; each subscription records its own bounded failure. */
@HiltWorker
class SourceSubscriptionWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val subscriptions: SourceSubscriptionRepository,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val result = subscriptions.checkAutomatically()
        // A failed endpoint waits until the next configured period rather than retrying without a bound.
        return Result.success(workDataOf("checked" to result.checked, "failed" to result.failed))
    }
}
