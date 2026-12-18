package io.shenread.sync.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import io.shenread.core.data.sync.ContentSubscriptionSync
import kotlinx.coroutines.CancellationException

@HiltWorker
class ContentStateSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val sync: ContentSubscriptionSync,
) : CoroutineWorker(context, params) {
    @Suppress("TooGenericExceptionCaught") // Keep the durable journal and retry transport/provider failures.
    override suspend fun doWork(): Result = try {
        sync.exchange()
        Result.success()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (failure: Exception) {
        android.util.Log.w("SubscriptionSync", "订阅状态稍后重试", failure)
        Result.retry()
    }
}
