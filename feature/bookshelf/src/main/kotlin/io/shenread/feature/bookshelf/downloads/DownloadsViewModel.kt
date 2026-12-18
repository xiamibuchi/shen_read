package io.shenread.feature.bookshelf.downloads

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.data.repository.AssetDownloadTask
import io.shenread.core.data.repository.BookAssetDownloads
import io.shenread.core.data.repository.BookDownloadStats
import io.shenread.core.data.repository.BookDownloadStatsRepository
import io.shenread.core.model.book.BookId
import io.shenread.sync.work.BookDownloadQueue
import io.shenread.sync.work.BookDownloadTask
import io.shenread.sync.work.DownloadState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class NamedBookDownload(
    val task: BookDownloadTask,
    val title: String,
    val totalChapters: Int = task.total,
    val cachedBytes: Long = 0,
    val hasCompleteCache: Boolean = false,
    val loadingDetails: Boolean = false,
)
data class DownloadsUiState(
    val loading: Boolean = true,
    val books: List<NamedBookDownload> = emptyList(),
    val assets: List<AssetDownloadTask> = emptyList(),
    val error: String? = null,
    val transfers: Map<String, DownloadTransferMetrics> = emptyMap(),
) {
    val taskIds: Set<String> get() = books.map { it.task.id.toString() }.toSet() + assets.map { "asset:${it.id}" }
}

private data class ChapterQueue(val tasks: List<BookDownloadTask>, val error: String? = null)

private data class BookTaskDetails(
    val titles: Map<String, String> = emptyMap(),
    val storage: Map<String, BookDownloadStats> = emptyMap(),
    val error: String? = null,
) {
    fun forTask(task: BookDownloadTask): NamedBookDownload {
        val stats = storage[task.bookUrl]
        return NamedBookDownload(
            task,
            titles[task.bookUrl] ?: "章节下载",
            stats?.chapters?.takeIf { it > 0 } ?: task.total,
            stats?.cachedBytes ?: 0,
            task.state == DownloadState.COMPLETED && stats != null &&
                stats.chapters > 0 && stats.cachedChapters == stats.chapters,
            loadingDetails = stats == null && error == null,
        )
    }
}

@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadsViewModel @Inject constructor(
    private val queue: BookDownloadQueue,
    private val assets: BookAssetDownloads,
    books: BookRepository,
    stats: BookDownloadStatsRepository,
    private val savedState: SavedStateHandle,
) : ViewModel() {
    private val messages = MutableStateFlow<String?>(null)
    val message = messages.asStateFlow()
    private val working = MutableStateFlow(false)
    val busy = working.asStateFlow()
    private val selection = MutableStateFlow<Set<String>>(emptySet())
    val selected = selection.asStateFlow()
    val filter = savedState.getStateFlow("downloads_filter", DownloadFilter.ALL)
    val sort = savedState.getStateFlow("downloads_sort", DownloadSort.DEFAULT)
    val resource = savedState.getStateFlow("downloads_resource", DownloadResourceFilter.ALL)
    private val chapterQueue = queue.tasks.map { ChapterQueue(it) }
        .catch { error ->
            if (error is CancellationException) throw error
            emit(ChapterQueue(emptyList(), "章节任务加载失败：${error.message.orEmpty()}"))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    private val bookTaskDetails = chapterQueue.map { snapshot -> snapshot?.tasks.orEmpty().map { it.bookUrl }.toSet() }
        .distinctUntilChanged().flatMapLatest { urls ->
            flow {
                emit(BookTaskDetails())
                val titles = urls.associateWith { books.getBook(BookId(it))?.name ?: "已移除的书籍" }
                emit(BookTaskDetails(titles))
                stats.observe(urls.toList()).collect { emit(BookTaskDetails(titles, it)) }
            }.catch { error ->
                if (error is CancellationException) throw error
                emit(BookTaskDetails(error = "章节任务详情加载失败：${error.message.orEmpty()}"))
            }
        }.onStart { emit(BookTaskDetails()) }
    private val assetTasks = assets.tasks.map { DownloadsUiState(loading = false, assets = it) }
        .catch { error ->
            if (error is CancellationException) throw error
            emit(DownloadsUiState(loading = false, error = "文件下载加载失败：${error.message.orEmpty()}"))
        }.onStart { emit(DownloadsUiState()) }
    val state = combine(chapterQueue, bookTaskDetails, assetTasks) { queueState, details, assetsState ->
        DownloadsUiState(
            loading = queueState == null || assetsState.loading,
            books = queueState?.tasks.orEmpty().map(details::forTask),
            assets = assetsState.assets,
            error = listOfNotNull(queueState?.error, details.error, assetsState.error)
                .joinToString("；").ifEmpty { null },
        )
    }.withTransferMetrics().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsUiState())
    internal val visibleTasks = combine(state, filter, sort, resource, ::downloadList)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setFilter(value: DownloadFilter) {
        savedState["downloads_filter"] = value
        clearSelection()
    }

    fun setSort(value: DownloadSort) {
        savedState["downloads_sort"] = value
    }

    fun setResource(value: DownloadResourceFilter) {
        savedState["downloads_resource"] = value
        clearSelection()
    }

    fun toggle(id: String) {
        if (id !in state.value.taskIds) return
        selection.value = if (id in selection.value) selection.value - id else selection.value + id
    }

    fun selectAll() {
        val ids = visibleTasks.value.map { it.id }.toSet()
        selection.value = if (selection.value.containsAll(ids)) emptySet() else ids
    }

    fun clearSelection() {
        selection.value = emptySet()
    }
    fun clearMessage() {
        messages.value = null
    }
    fun pause(id: UUID) = action { queue.pause(id) }
    fun resume(id: UUID) = action { queue.resume(id) }
    fun pauseAsset(id: Long) = action { assets.pause(id) }
    fun resumeAsset(id: Long) = action { assets.resume(id) }
    fun openAsset(context: android.content.Context, id: Long) = action {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, assets.fileUri(id))
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
    }
    fun cancel(ids: Set<String>) = action {
        queue.cancel(ids.filterNot { it.startsWith("asset:") }.map(UUID::fromString).toSet())
        assets.cancel(ids.mapNotNull { it.removePrefix("asset:").toLongOrNull() }.toSet())
        selection.value = selection.value - ids
        messages.value = "已取消所选任务，已缓存章节保留"
    }

    fun delete(ids: Set<String>, deleteCompletedFiles: Set<String>) = action {
        queue.delete(ids.bookIds(), deleteCompletedFiles.bookIds())
        assets.delete(ids.assetIds(), deleteCompletedFiles.assetIds())
        selection.value = selection.value - ids
        messages.value = "已删除 ${ids.size} 个任务"
    }

    private fun Set<String>.bookIds() = filterNot { it.startsWith("asset:") }.map(UUID::fromString).toSet()

    private fun Set<String>.assetIds() = mapNotNull { it.removePrefix("asset:").toLongOrNull() }.toSet()

    @Suppress("TooGenericExceptionCaught") // Report queue, DataStore and system download failures at the UI boundary.
    private fun action(block: suspend () -> Unit) {
        if (working.value) return
        working.value = true
        viewModelScope.launch {
            try {
                block()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                messages.value = "操作失败，请重试：${error.message.orEmpty()}"
            } finally {
                working.value = false
            }
        }
    }
}
