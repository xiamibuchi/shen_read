package io.shenread.sync.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import io.shenread.core.domain.usecase.DownloadBookUseCase
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 整本缓存的后台任务。
 *
 * 用 WorkManager 而不是裸协程：下载几十上百章可能要几分钟，
 * 必须能在切后台、进程被杀后继续，并且要参与系统的电量/网络调度。
 */
@HiltWorker
class DownloadBookWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val downloadBook: DownloadBookUseCase,
    private val settings: io.shenread.core.datastore.DownloadSettingsStore,
    private val taskStore: io.shenread.core.datastore.DownloadTaskStore,
    private val followScopes: FollowDownloadScopes,
    private val limiter: io.shenread.core.data.download.DownloadExecutionLimiter,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val bookUrl = inputData.getString(KEY_BOOK_URL) ?: return Result.failure()
        if (id.toString() in taskStore.deletedIds.first() || id.toString() in taskStore.stopped.first()) {
            return Result.failure()
        }
        return try {
            // 并发从设置里读：入队时也允许覆盖（inputData 优先）
            val requested = inputData.getInt(KEY_CONCURRENCY, 0)
            val concurrency = if (requested > 0) {
                requested
            } else {
                settings.concurrency.first()
            }
            var lastProgress = DownloadBookUseCase.Progress(0, 0, 0)
            coroutineScope {
                val updates = Channel<DownloadBookUseCase.Progress>(Channel.CONFLATED)
                val writer = launch { for (progress in updates) saveHistory(bookUrl, concurrency, progress, "RUNNING") }
                try {
                    limiter.execute {
                        downloadBook(BookId(bookUrl), concurrency, followScopes.read(id)?.chapterKeys) { progress ->
                            lastProgress = progress
                            updates.trySend(progress)
                            // setProgress 是 suspend 的，回调里不能直接调用；
                            // 用同步的 setProgressAsync（WorkManager 提供的非挂起入口）
                            setProgressAsync(
                                workDataOf(
                                    KEY_COMPLETED to progress.completed,
                                    KEY_TOTAL to progress.total,
                                    KEY_FAILED to progress.failed,
                                ),
                            )
                        }
                    }
                } finally {
                    updates.close()
                    writer.join()
                }
            }
            saveHistory(
                bookUrl,
                concurrency,
                lastProgress,
                if (lastProgress.total == 0 || lastProgress.failed > 0) "FAILED" else "COMPLETED",
            )
            if (lastProgress.total == 0) return Result.failure()
            Result.success(
                workDataOf(
                    KEY_COMPLETED to lastProgress.completed,
                    KEY_TOTAL to lastProgress.total,
                    KEY_FAILED to lastProgress.failed,
                ),
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            // WorkManager 取消任务时必须透传，否则会被当成可重试错误
            throw e
        } catch (e: java.io.IOException) {
            if (shouldRetryBookDownload(runAttemptCount, e)) {
                Result.retry().also { timber.log.Timber.w(e, "下载网络错误，将退避重试") }
            } else {
                Result.failure().also { timber.log.Timber.e(e, "下载失败，已停止自动重试") }
            }
        } catch (e: IllegalStateException) {
            // 书源/数据类错误重试也不会好，直接失败并保留已缓存的章节
            Result.failure()
                .also { timber.log.Timber.e(e, "下载失败：书源规则或数据异常") }
        }
    }

    private suspend fun saveHistory(
        url: String,
        concurrency: Int,
        progress: DownloadBookUseCase.Progress,
        state: String,
    ) {
        val startedAt = tags.firstOrNull { it.startsWith("shelf-start:") }
            ?.removePrefix("shelf-start:")?.toLongOrNull() ?: 0
        taskStore.record(
            listOf(
                io.shenread.core.datastore.StoppedDownload(
                    id.toString(), false, progress.completed, progress.total, progress.failed, url, concurrency,
                    startedAt,
                    state,
                    addedAt = tags.firstOrNull { it.startsWith("shelf-added:") }
                        ?.removePrefix("shelf-added:")?.toLongOrNull() ?: startedAt,
                ),
            ),
        )
    }

    companion object {
        const val KEY_BOOK_URL = "bookUrl"
        const val DOWNLOAD_TAG = "book-download"
        const val KEY_CONCURRENCY = "concurrency"
        const val KEY_COMPLETED = "completed"
        const val KEY_TOTAL = "total"
        const val KEY_FAILED = "failed"

        /** 同一本书只保留一个下载任务。 */
        fun uniqueWorkName(bookUrl: String) = "download-$bookUrl"
    }
}

internal fun shouldRetryBookDownload(attempt: Int, error: java.io.IOException): Boolean =
    error is io.shenread.core.contracts.source.TransientNetworkException &&
        attempt < io.shenread.core.domain.usecase.DownloadRetryPolicy.MAX_RETRIES &&
        (error.retryAfterMillis ?: 0) <= io.shenread.core.domain.usecase.DownloadRetryPolicy.MAX_DELAY_MILLIS
