package io.shenread.feature.bookshelf.downloads

import io.shenread.sync.work.DownloadState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import java.util.concurrent.TimeUnit

/** Resampling also ages stalled transfers when neither cache size nor WorkManager progress changes. */
internal fun Flow<DownloadsUiState>.withTransferMetrics(
    nowMillis: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
): Flow<DownloadsUiState> = flow {
    val estimator = DownloadTransferEstimator()
    val ticks = flow {
        while (currentCoroutineContext().isActive) {
            emit(nowMillis())
            delay(1000)
        }
    }
    combine(this@withTransferMetrics, ticks) { state, now ->
        val samples = downloadList(state, DownloadFilter.ALL, DownloadSort.DEFAULT).map { task ->
            when (task) {
                is DownloadListTask.Book -> DownloadTransferSample(
                    task.id,
                    task.state == DownloadState.RUNNING,
                    task.downloadedBytes,
                    task.book.task.completed.toLong(),
                    task.book.totalChapters.toLong().takeIf { it > 0 },
                )

                is DownloadListTask.Asset -> DownloadTransferSample(
                    task.id,
                    task.state == DownloadState.RUNNING,
                    task.downloadedBytes,
                    task.downloadedBytes,
                    task.totalBytes,
                )
            }
        }
        state.copy(transfers = estimator.update(samples, now))
    }.collect { emit(it) }
}
