package io.shenread.sync.work

import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.google.common.util.concurrent.ListenableFuture
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.datastore.DownloadTaskStore
import io.shenread.core.datastore.StoppedDownload
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class DownloadState { WAITING, RUNNING, PAUSED, COMPLETED, FAILED, CANCELLED }

data class BookDownloadTask(
    val id: UUID,
    val bookUrl: String,
    val state: DownloadState,
    val completed: Int,
    val total: Int,
    val failed: Int,
    val concurrency: Int,
    val startedAt: Long,
    val retryAttempt: Int = 0,
    val addedAt: Long = startedAt,
) {
    val canCancel: Boolean get() = state in listOf(DownloadState.RUNNING, DownloadState.WAITING, DownloadState.PAUSED)
}

/** The same unique queue is shared by bookshelf, book details and download management. */
@Singleton
class BookDownloadQueue @Inject constructor(
    private val workManager: WorkManager,
    private val store: DownloadTaskStore,
    private val followScopes: FollowDownloadScopes,
    private val chapters: ChapterRepository,
) {
    private val mutex = Mutex()
    val tasks = combine(
        workManager.getWorkInfosByTagFlow(DownloadBookWorker.DOWNLOAD_TAG),
        store.stopped,
        store.history,
        store.deletedIds,
    ) { infos, stopped, history, deleted -> bookDownloadTasks(infos, stopped, history, deleted) }
        .onEach { tasks ->
            store.record(tasks.map { it.stopped(it.state == DownloadState.PAUSED).copy(state = it.state.name) })
        }

    suspend fun pause(id: UUID) = mutex.withLock {
        val task = tasks.first().firstOrNull { it.id == id } ?: return@withLock
        if (task.state !in listOf(DownloadState.RUNNING, DownloadState.WAITING)) return@withLock
        if (workManager.getWorkInfoById(id).awaitDownload()?.state?.isFinished != false) return@withLock
        store.save(task.stopped(paused = true))
        workManager.cancelWorkById(id).result.awaitDownload()
        if (workManager.getWorkInfoById(id).awaitDownload()?.state == WorkInfo.State.SUCCEEDED) {
            store.save(task.stopped(paused = false))
        }
    }

    suspend fun resume(id: UUID) = mutex.withLock {
        val task = tasks.first().firstOrNull { it.id == id } ?: return@withLock
        if (task.state !in listOf(DownloadState.PAUSED, DownloadState.FAILED, DownloadState.CANCELLED)) return@withLock
        // Also finish a pause interrupted by process death before enqueueing its replacement.
        workManager.cancelWorkById(id).result.awaitDownload()
        val scope = followScopes.read(id)
        val request = bookDownloadRequest(task.bookUrl, task.concurrency, scope?.wifiOnly ?: false, task.addedAt)
        if (scope != null) followScopes.save(request.id, scope)
        workManager.enqueueUniqueWork(
            DownloadBookWorker.uniqueWorkName(task.bookUrl),
            ExistingWorkPolicy.KEEP,
            request,
        ).result.awaitDownload()
        store.save(task.stopped(paused = false))
    }

    suspend fun cancel(ids: Set<UUID>) = mutex.withLock {
        tasks.first().filter { it.id in ids && it.canCancel }.forEach { task ->
            store.save(task.stopped(paused = false))
            workManager.cancelWorkById(task.id).result.awaitDownload()
        }
    }

    suspend fun delete(ids: Set<UUID>, deleteCompletedFiles: Set<UUID>) = mutex.withLock {
        if (ids.isEmpty()) return@withLock
        tasks.first().filter { it.id in ids }.forEach { task ->
            val workName = DownloadBookWorker.uniqueWorkName(task.bookUrl)
            val previousAttempts = workManager.getWorkInfosForUniqueWork(workName)
                .awaitDownload().filter {
                    (it.tags.tagValue("shelf-start:")?.toLongOrNull() ?: 0L) <= task.startedAt
                }.map { it.id }.toSet() + task.id
            previousAttempts.forEach { workManager.cancelWorkById(it).result.awaitDownload() }
            val finished = task.state == DownloadState.COMPLETED ||
                (
                    workManager.getWorkInfoById(task.id).awaitDownload()?.let {
                        it.state == WorkInfo.State.SUCCEEDED &&
                            it.outputData.getInt(DownloadBookWorker.KEY_FAILED, 0) == 0
                    } == true
                    )
            if (finished && task.id in deleteCompletedFiles) {
                chapters.clearCachedContent(BookId(task.bookUrl))
            }
            previousAttempts.forEach(followScopes::delete)
            store.delete(task.bookUrl, previousAttempts.map { it.toString() }.toSet())
        }
    }
}

private fun BookDownloadTask.stopped(paused: Boolean) = StoppedDownload(
    id.toString(),
    paused,
    completed,
    total,
    failed,
    bookUrl,
    concurrency,
    startedAt,
    addedAt = addedAt,
)

internal fun bookDownloadTasks(
    infos: List<WorkInfo>,
    stopped: Map<String, StoppedDownload>,
    history: Map<String, StoppedDownload> = emptyMap(),
    deleted: Set<String> = emptySet(),
): List<BookDownloadTask> = (
    infos.mapNotNull { info ->
        val url = info.tags.tagValue("shelf-book:") ?: return@mapNotNull null
        val saved = stopped[info.id.toString()].takeUnless { info.state == WorkInfo.State.SUCCEEDED }
        val data = if (info.state == WorkInfo.State.SUCCEEDED) info.outputData else info.progress
        val failed = saved?.failed ?: data.getInt(DownloadBookWorker.KEY_FAILED, 0)
        val state = when {
            info.state == WorkInfo.State.SUCCEEDED -> if (failed > 0) DownloadState.FAILED else DownloadState.COMPLETED
            saved?.paused == true -> DownloadState.PAUSED
            saved != null || info.state == WorkInfo.State.CANCELLED -> DownloadState.CANCELLED
            info.state == WorkInfo.State.FAILED -> DownloadState.FAILED
            info.state == WorkInfo.State.RUNNING -> DownloadState.RUNNING
            else -> DownloadState.WAITING
        }
        BookDownloadTask(
            info.id,
            url,
            state,
            saved?.completed ?: data.getInt(DownloadBookWorker.KEY_COMPLETED, 0),
            saved?.total ?: data.getInt(DownloadBookWorker.KEY_TOTAL, 0),
            failed,
            info.tags.tagValue("download-concurrency:")?.toIntOrNull() ?: 0,
            info.tags.tagValue("shelf-start:")?.toLongOrNull() ?: 0L,
            info.runAttemptCount,
            addedAt = info.tags.tagValue("shelf-added:")?.toLongOrNull()
                ?: info.tags.tagValue("shelf-start:")?.toLongOrNull() ?: 0L,
        )
    } + stopped.values.filter { saved -> saved.paused && infos.none { it.id.toString() == saved.id } }.map { saved ->
        BookDownloadTask(
            UUID.fromString(saved.id),
            saved.bookUrl,
            DownloadState.PAUSED,
            saved.completed,
            saved.total,
            saved.failed,
            saved.concurrency,
            saved.startedAt,
            addedAt = saved.addedAt,
        )
    }
    ).let { live ->
    live + history.values.filter { saved -> live.none { it.id.toString() == saved.id } }.map { saved ->
        BookDownloadTask(
            UUID.fromString(saved.id),
            saved.bookUrl,
            runCatching { DownloadState.valueOf(saved.state) }.getOrDefault(DownloadState.FAILED),
            saved.completed,
            saved.total,
            saved.failed,
            saved.concurrency,
            saved.startedAt,
            addedAt = saved.addedAt,
        )
    }
}.filterNot { it.id.toString() in deleted }.sortedByDescending { it.startedAt }.distinctBy { it.bookUrl }

private fun Set<String>.tagValue(prefix: String) = firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)

fun bookDownloadRequest(bookUrl: String, concurrency: Int = 0, wifiOnly: Boolean = false, addedAt: Long? = null) =
    OneTimeWorkRequestBuilder<DownloadBookWorker>()
        .addTag(DownloadBookWorker.DOWNLOAD_TAG)
        .addTag("shelf-book:$bookUrl")
        .addTag("shelf-start:${System.currentTimeMillis()}")
        .apply { if (addedAt != null) addTag("shelf-added:$addedAt") }
        .addTag("download-concurrency:$concurrency")
        .setConstraints(
            Constraints.Builder().setRequiredNetworkType(
                if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED,
            ).build(),
        )
        .setBackoffCriteria(
            androidx.work.BackoffPolicy.EXPONENTIAL,
            DOWNLOAD_BACKOFF_SECONDS,
            java.util.concurrent.TimeUnit.SECONDS,
        )
        .setInputData(
            workDataOf(
                DownloadBookWorker.KEY_BOOK_URL to bookUrl,
                DownloadBookWorker.KEY_CONCURRENCY to concurrency,
            ),
        )
        .build()

private suspend fun <T> ListenableFuture<T>.awaitDownload(): T = suspendCancellableCoroutine { continuation ->
    addListener(
        {
            try {
                continuation.resume(get())
            } catch (error: java.util.concurrent.ExecutionException) {
                continuation.resumeWithException(error.cause ?: error)
            } catch (error: java.util.concurrent.CancellationException) {
                continuation.cancel(error)
            }
        },
        java.util.concurrent.Executor { it.run() },
    )
}

private const val DOWNLOAD_BACKOFF_SECONDS = 30L
