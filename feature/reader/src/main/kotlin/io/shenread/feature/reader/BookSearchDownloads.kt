package io.shenread.feature.reader

import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import com.google.common.util.concurrent.ListenableFuture
import io.shenread.core.datastore.DownloadSettingsStore
import io.shenread.core.model.book.BookId
import io.shenread.sync.work.BookDownloadQueue
import io.shenread.sync.work.BookDownloadTask
import io.shenread.sync.work.DownloadBookWorker
import io.shenread.sync.work.DownloadState
import io.shenread.sync.work.bookDownloadRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.UUID
import java.util.concurrent.ExecutionException
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class BookSearchDownloadState(
    val running: Boolean = false,
    val completed: Int = 0,
    val total: Int = 0,
    val failed: Int = 0,
    val message: String? = null,
)

/** Explicit search downloads share the application's unique, durable book-download work. */
class BookSearchDownloads @Inject constructor(
    private val manager: WorkManager,
    private val queue: BookDownloadQueue,
    private val settings: DownloadSettingsStore,
) {
    fun open(
        scope: CoroutineScope,
        bookId: BookId,
        onState: (BookSearchDownloadState) -> Unit,
        onFinished: () -> Unit,
    ): BookSearchDownloadSession = BookSearchDownloadSession(
        scope,
        bookId,
        WorkSearchDownloadQueue(manager, queue, settings),
        onState,
        onFinished,
    )
}

/** Cancelling the owning scope only stops observation; WorkManager keeps the shared download alive. */
class BookSearchDownloadSession internal constructor(
    private val scope: CoroutineScope,
    private val bookId: BookId,
    private val queue: SearchDownloadQueue,
    private val onState: (BookSearchDownloadState) -> Unit,
    private val onFinished: () -> Unit,
) {
    private var observation: Job? = null
    private var currentTask: UUID? = null
    private var cancelRequested = false
    private var finished = false

    @Suppress("TooGenericExceptionCaught") // UI boundary; coroutine cancellation still propagates.
    fun start() {
        if (observation?.isActive == true) return
        cancelRequested = false
        currentTask = null
        finished = false
        observation = scope.launch {
            onState(BookSearchDownloadState(running = true, message = "正在加入全书下载队列"))
            try {
                val previous = searchDownloadTask(queue.tasks.first(), bookId)
                val id = if (previous?.state == DownloadState.PAUSED) {
                    queue.resume(previous.id, bookId)
                } else {
                    queue.enqueue(bookId)
                }
                currentTask = id
                if (cancelRequested) queue.cancel(id)
                queue.tasks.first { tasks ->
                    val task = tasks.firstOrNull { it.id == id && it.bookUrl == bookId.value }
                    if (task == null) {
                        false
                    } else {
                        val state = task.searchState()
                        onState(state)
                        !state.running
                    }
                }
                finish()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                onState(BookSearchDownloadState(message = "联网搜索下载未完成：" + (error.message ?: "请重试")))
                finish()
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Queue cancellation errors must be visible to the user.
    fun cancel() {
        if (observation?.isActive != true || cancelRequested) return
        cancelRequested = true
        scope.launch {
            try {
                currentTask?.let { queue.cancel(it) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                observation?.cancel()
                onState(BookSearchDownloadState(message = "停止下载失败：" + (error.message ?: "请在下载管理重试")))
                finish()
            }
        }
    }

    private fun finish() {
        if (finished) return
        finished = true
        onFinished()
    }
}

/** Test seam for orchestration, not an alternative downloader. */
internal interface SearchDownloadQueue {
    val tasks: Flow<List<BookDownloadTask>>
    suspend fun enqueue(bookId: BookId): UUID
    suspend fun resume(id: UUID, bookId: BookId): UUID
    suspend fun cancel(id: UUID)
}

private class WorkSearchDownloadQueue(
    private val manager: WorkManager,
    private val queue: BookDownloadQueue,
    private val settings: DownloadSettingsStore,
) : SearchDownloadQueue {
    override val tasks = queue.tasks

    override suspend fun enqueue(bookId: BookId): UUID {
        val request = bookDownloadRequest(bookId.value, settings.concurrency.first())
        manager.enqueueUniqueWork(
            DownloadBookWorker.uniqueWorkName(bookId.value),
            ExistingWorkPolicy.KEEP,
            request,
        ).result.awaitSearchDownload()
        // KEEP may discard request.id and attach us to an already-running shared task.
        val infos = manager.getWorkInfosForUniqueWork(DownloadBookWorker.uniqueWorkName(bookId.value))
            .awaitSearchDownload()
        return requireNotNull(
            infos.firstOrNull { !it.state.isFinished } ?: infos.firstOrNull { it.id == request.id }
                ?: infos.firstOrNull(),
        ) { "下载任务未入队，请重试" }.id
    }

    override suspend fun resume(id: UUID, bookId: BookId): UUID {
        queue.resume(id)
        val infos = manager.getWorkInfosForUniqueWork(DownloadBookWorker.uniqueWorkName(bookId.value))
            .awaitSearchDownload()
        return requireNotNull(infos.firstOrNull { !it.state.isFinished } ?: infos.firstOrNull { it.id != id }) {
            "下载任务未继续，请重试"
        }.id
    }

    override suspend fun cancel(id: UUID) = queue.cancel(setOf(id))
}

internal fun searchDownloadTask(tasks: List<BookDownloadTask>, bookId: BookId): BookDownloadTask? {
    val matching = tasks.filter { it.bookUrl == bookId.value }
    return matching.filter { it.state == DownloadState.RUNNING || it.state == DownloadState.WAITING }
        .maxByOrNull { it.startedAt }
        ?: matching.filter { it.state == DownloadState.PAUSED }.maxByOrNull { it.startedAt }
}

private fun BookDownloadTask.searchState(): BookSearchDownloadState {
    val running = state == DownloadState.RUNNING || state == DownloadState.WAITING
    val message = when (state) {
        DownloadState.WAITING -> "等待网络或下载调度；可在下载管理查看"
        DownloadState.RUNNING -> "正在下载缺少的正文，已缓存章节会保留"
        DownloadState.PAUSED -> "下载已暂停；点击联网搜索全书可继续"
        DownloadState.COMPLETED -> "下载完成，已重新搜索缓存正文"
        DownloadState.FAILED -> if (failed > 0) "部分章节下载失败，已搜索下载成功的正文；可重试" else "下载失败，可重试"
        DownloadState.CANCELLED -> "已停止联网搜索，已下载章节保留并参与搜索"
    }
    return BookSearchDownloadState(running, completed, total, failed, message)
}

private suspend fun <T> ListenableFuture<T>.awaitSearchDownload(): T = suspendCancellableCoroutine { continuation ->
    addListener(
        {
            try {
                continuation.resume(get())
            } catch (error: ExecutionException) {
                continuation.resumeWithException(error.cause ?: error)
            } catch (error: java.util.concurrent.CancellationException) {
                continuation.cancel(error)
            }
        },
        java.util.concurrent.Executor { it.run() },
    )
}
