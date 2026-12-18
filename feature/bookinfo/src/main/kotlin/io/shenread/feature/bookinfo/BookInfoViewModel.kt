package io.shenread.feature.bookinfo

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.domain.usecase.ChangeBookSourceUseCase
import io.shenread.core.domain.usecase.FindAlternativeSourcesUseCase
import io.shenread.core.domain.usecase.ObserveBookDetailUseCase
import io.shenread.core.domain.usecase.SearchSourceCandidates
import io.shenread.core.domain.usecase.UpdateReadingProgressUseCase
import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.SearchHit
import io.shenread.sync.work.DownloadBookWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
@Suppress("TooGenericExceptionCaught") // Repository failures are surfaced as user-facing messages.
class BookInfoViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    observeBookDetail: ObserveBookDetailUseCase,
    private val updateReadingProgress: UpdateReadingProgressUseCase,
    private val findAlternatives: FindAlternativeSourcesUseCase,
    private val sourceCandidates: SearchSourceCandidates,
    private val changeSource: ChangeBookSourceUseCase,
    private val workManager: WorkManager,
    private val downloadSettings: io.shenread.core.datastore.DownloadSettingsStore,
    private val chapterRepository: io.shenread.core.contracts.repository.ChapterRepository,
    private val loadChapter: io.shenread.core.domain.usecase.LoadChapterUseCase,
    private val assetDownloads: io.shenread.core.data.repository.BookAssetDownloads,
    private val downloadQueue: io.shenread.sync.work.BookDownloadQueue,
    private val coverRepository: io.shenread.core.data.repository.BookCoverRepository? = null,
    val exports: io.shenread.core.contracts.repository.BookExportRepository? = null,
    private val books: io.shenread.core.contracts.repository.BookRepository,
    private val publications: io.shenread.core.contracts.repository.LocalPublicationRepository,
    private val sourceEvents: io.shenread.core.contracts.source.SourceEvents,
    private val sourceActions: io.shenread.core.data.source.BookSourceActions,
    private val addToShelf: io.shenread.core.domain.usecase.AddBookToShelfUseCase,
) : ViewModel() {

    private val bookId: BookId = BookId(checkNotNull(savedStateHandle.get<String>("bookId")))
    private val _publicationDetails = MutableStateFlow<io.shenread.core.model.book.PublicationDetails?>(null)
    val publicationDetails = _publicationDetails.asStateFlow()
    private val _publicationError = MutableStateFlow<String?>(null)
    val publicationError = _publicationError.asStateFlow()

    @Suppress("TooGenericExceptionCaught") // Present format and IO failures at the details UI boundary.
    fun loadPublicationDetails() {
        viewModelScope.launch {
            _publicationError.value = null
            try {
                _publicationDetails.value = publications.details(bookId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _publicationError.value = error.message ?: "出版信息读取失败"
            }
        }
    }
    val onShelf = books.observeShelfMembership(
        bookId,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    private var shelfJob: kotlinx.coroutines.Job? = null
    fun toggleShelf() {
        val value = onShelf.value ?: return
        if (shelfJob?.isActive == true) return
        shelfJob = viewModelScope.launch {
            try {
                if (value) {
                    books.setShelfMembership(
                        bookId,
                        false,
                    )
                } else {
                    addToShelf(requireNotNull(books.getBook(bookId)))
                }
                assetMessage.value = if (value) "已移出书架，阅读记录和进度已保留" else "已加入书架"
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                assetMessage.value = error.message ?: "书架操作失败，请重试"
            }
        }
    }

    internal val covers = BookCoverController(viewModelScope, bookId) { requireNotNull(coverRepository) }
    val assetMessage = MutableStateFlow<String?>(null)
    init {
        loadPublicationDetails()
        viewModelScope.launch {
            try {
                books.refreshMetadata(bookId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                assetMessage.value = "详情刷新失败：${error.message ?: "请检查书源或网络"}"
            }
        }
    }
    val hasCustomButton = books.observeBook(bookId).map { sourceEvents.hasCustomButton(bookId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val hasPayAction = books.observeBook(bookId).map { sourceActions.hasPayAction(bookId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun customButton(longClick: Boolean = false) {
        viewModelScope.launch {
            try {
                sourceEvents.dispatch(bookId, if (longClick) "longClickCustomButton" else "clickCustomButton")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                assetMessage.value = "书源按钮执行失败：${error.message}"
            }
        }
    }

    private var assetJob: kotlinx.coroutines.Job? = null
    fun sourceAction(event: String, result: String? = null, fallback: (String) -> Unit = {}) {
        viewModelScope.launch {
            try {
                sourceActions.perform(bookId, event, result, fallback)
            } catch (
                error: CancellationException,
            ) {
                throw error
            } catch (error: Exception) {
                assetMessage.value = "书源操作失败：${error.message}"
            }
        }
    }

    // UI boundary: download and parsing failures must be visible to the user.
    @Suppress("TooGenericExceptionCaught")
    fun downloadFile() {
        if (assetJob?.isActive == true) return
        assetJob = viewModelScope.launch {
            assetMessage.value = "正在获取下载链接…"
            try {
                chapterRepository.syncChapters(bookId)
                val content = loadChapter(bookId, 0).getOrThrow()
                val body = content.body as? io.shenread.core.model.book.ChapterBody.File ?: error("没有找到文件下载链接")
                assetDownloads.enqueue(bookId, body.url, chapterIndex = 0)
                assetMessage.value = "已加入下载管理，完成后可打开文件"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                assetMessage.value = "下载失败：${e.message ?: "请重试"}"
            }
        }
    }

    /** 整本缓存进度；null 表示没有进行中的任务。 */
    val downloadProgress: StateFlow<DownloadProgress?> = downloadQueue.tasks
        .map { tasks ->
            tasks.firstOrNull { it.bookUrl == bookId.value }?.let { task ->
                DownloadProgress(
                    completed = task.completed,
                    total = task.total,
                    failed = task.failed,
                    isRunning = task.state in listOf(
                        io.shenread.sync.work.DownloadState.RUNNING,
                        io.shenread.sync.work.DownloadState.WAITING,
                    ),
                    isFinished = !task.canCancel,
                    isCancelled = task.state == io.shenread.sync.work.DownloadState.CANCELLED,
                    isFailed = task.state == io.shenread.sync.work.DownloadState.FAILED,
                    isPaused = task.state == io.shenread.sync.work.DownloadState.PAUSED,
                )
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null,
        )

    /** 当前下载并发数（持久化在 DataStore，下次仍生效）。 */
    val downloadConcurrency: StateFlow<Int> = downloadSettings.concurrency.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = io.shenread.core.datastore.DownloadSettingsStore.DEFAULT_CONCURRENCY,
    )

    fun onConcurrencyChanged(value: Int) {
        viewModelScope.launch { downloadSettings.setConcurrency(value) }
    }

    /** 加入后台缓存队列。同一本书重复点击不会重复排队。 */
    fun onDownload(concurrency: Int = io.shenread.core.datastore.DownloadSettingsStore.DEFAULT_CONCURRENCY) {
        val request = io.shenread.sync.work.bookDownloadRequest(bookId.value, concurrency)
        workManager.enqueueUniqueWork(
            DownloadBookWorker.uniqueWorkName(bookId.value),
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    private val _sourceState = MutableStateFlow<SourceSwitchState>(SourceSwitchState.Idle)
    private var sourceJob: kotlinx.coroutines.Job? = null
    val sourceState: StateFlow<SourceSwitchState> = _sourceState.asStateFlow()

    /** 路由参数由类型安全导航直接反序列化，无需手工 getString + 判空。 */

    val uiState: StateFlow<BookInfoUiState> = observeBookDetail(bookId)
        .map { book ->
            if (book == null) BookInfoUiState.Deleted else BookInfoUiState.Success(book)
        }
        .catch { throwable ->
            if (throwable is CancellationException) throw throwable
            emit(BookInfoUiState.Error("书籍信息加载失败", throwable))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = BookInfoUiState.Loading,
        )

    /**
     * 换源完成事件。书籍 Id 保持不变，书架和标注继续关联同一本书。
     */
    private val _switched = kotlinx.coroutines.channels.Channel<io.shenread.core.model.book.BookId>(
        kotlinx.coroutines.channels.Channel.BUFFERED,
    )
    val switched = _switched.receiveAsFlow()

    fun onFindAlternatives() = findSources(refresh = false)

    fun onRefreshAlternatives() = findSources(refresh = true)

    @Suppress("TooGenericExceptionCaught")
    private fun findSources(refresh: Boolean) {
        if (sourceJob?.isActive == true) return
        sourceJob = viewModelScope.launch {
            _sourceState.value = SourceSwitchState.Loading
            try {
                val book = (uiState.value as? BookInfoUiState.Success)?.book
                if (book == null) {
                    _sourceState.value = SourceSwitchState.Idle
                    return@launch
                }
                val previous = sourceCandidates.get(bookId)
                val alternatives = if (!refresh && previous != null) {
                    findAlternatives.reuse(book, previous)
                } else {
                    findAlternatives(book).also { found ->
                        val current = previous.orEmpty().filter { it.sourceUrl == book.origin }
                        sourceCandidates.put(bookId, current + found)
                    }
                }
                _sourceState.value = if (alternatives.isEmpty()) {
                    SourceSwitchState.Empty
                } else {
                    SourceSwitchState.Ready(alternatives)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _sourceState.value = SourceSwitchState.Error(e.message ?: "换源失败")
            }
        }
    }

    fun onSourceChosen(
        hit: SearchHit,
        options: io.shenread.core.model.book.SourceMigrationOptions =
            io.shenread.core.model.book.SourceMigrationOptions(),
    ) {
        if (sourceJob?.isActive == true) return
        sourceJob = viewModelScope.launch {
            _sourceState.value = SourceSwitchState.Loading
            runCatching { changeSource(bookId, hit, options) }
                .onSuccess { newId ->
                    _sourceState.value = SourceSwitchState.Idle
                    _switched.send(newId)
                }
                .onFailure {
                    if (it is CancellationException) throw it
                    _sourceState.value = SourceSwitchState.Error(it.message ?: "换源失败")
                }
        }
    }

    fun onDismissSourceSheet() {
        sourceJob?.cancel()
        _sourceState.value = SourceSwitchState.Idle
    }

    fun onReadClicked(chapterTitle: String?) {
        viewModelScope.launch {
            updateReadingProgress(bookId, chapterTitle, System.currentTimeMillis())
        }
    }
}
