package io.shenread.feature.reader

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.animation.ReaderRetryBackoff
import io.shenread.core.common.di.ApplicationScope
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.contracts.repository.ReadingSessionRepository
import io.shenread.core.contracts.repository.ReplaceRuleRepository
import io.shenread.core.data.repository.BookmarkRepository
import io.shenread.core.data.repository.HighlightRepository
import io.shenread.core.data.repository.ReaderSettingsRepository
import io.shenread.core.domain.usecase.LoadChapterUseCase
import io.shenread.core.domain.usecase.SyncChaptersUseCase
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.ui.component.copyReaderImageUri
import io.shenread.feature.reader.aloud.ReadAloudService
import io.shenread.feature.reader.aloud.ReadAloudStateHolder
import io.shenread.feature.reader.navigation.ReaderRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
// UI boundary: surface operation failures and always rethrow coroutine cancellation.
@Suppress("TooGenericExceptionCaught", "TooManyFunctions")
@HiltViewModel
class ReaderViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val loadChapter: LoadChapterUseCase,
    private val syncChapters: SyncChaptersUseCase,
    private val settingsRepository: ReaderSettingsRepository,
    private val bookmarkRepository: BookmarkRepository,
    private val highlightRepository: HighlightRepository,
    private val localBooks: LocalBookRepository,
    private val syncedPositions: io.shenread.core.contracts.repository.ProgressSyncRepository,
    private val books: BookRepository,
    private val rules: ReplaceRuleRepository,
    private val assetDownloads: io.shenread.core.data.repository.BookAssetDownloads,
    private val publications: io.shenread.core.contracts.repository.LocalPublicationRepository,
    @ApplicationScope private val applicationScope: CoroutineScope,
    private val searchBook: io.shenread.core.domain.usecase.SearchBookUseCase,
    private val corrections: io.shenread.core.data.repository.BookCorrectionRepository? = null,
    private val searchDownloads: BookSearchDownloads? = null,
    val exports: io.shenread.core.contracts.repository.BookExportRepository? = null,
    private val readingSessions: ReadingSessionRepository? = null,
    comicPageRules: io.shenread.core.datastore.ComicPageRulesStore? = null,
) : ViewModel() {
    private val route: ReaderRoute = savedStateHandle.toRoute()
    val openTocOnStart = route.openToc
    val initialChapterIndex get() = route.chapterIndex
    internal val bookId = BookId(route.bookId)
    private var readingSessionId: String? = null

    internal val correction = CorrectionController(viewModelScope, { requireNotNull(corrections) }, {
        ReadAloudService.stop(context)
        positionSession?.flush()
    }, ::afterCorrection, { messageState.value = it })

    internal fun correctionSnapshot(range: IntRange? = null): Pair<ReadingLocator, ReadingLocator?>? {
        val content = current ?: return null
        return locator(content, visibleOffset) to range?.let { highlightController.selectionAnchor(content, it) }
    }

    private var sourceMutation = false
    internal suspend fun changeChapterSource(anchor: ReadingLocator, mutation: suspend () -> Unit) {
        val previous = current ?: error("本章尚未载入，请重新打开本章换源")
        check(
            !sourceMutation && restoreState.value == null && previous.chapter.index == anchor.chapterIndex &&
                previous.revision == anchor.revision,
        ) { "阅读内容已变化，请重新打开本章换源" }
        ReadAloudService.stop(context)
        val previousRequest = request.value
        val previousOffset = previous.windowOffset + previous.offsetMap.toOriginal(visibleOffset)
        sourceMutation = true
        jumpJob?.cancel()
        prefetchJob?.cancel()
        val ticket = ++serial
        current = null
        request.value = null
        try {
            positionSession?.flush()
            mutation()
        } catch (error: Exception) {
            sourceMutation = false
            current = previous
            request.value = previousRequest?.copy(offset = previousOffset, last = false, nonce = ++serial)
                ?: Request(previous.chapter.index, previousOffset, nonce = ++serial)
            throw error
        }
        try {
            positionSession = localBooks.openPositionSession(bookId)
            searchController.resetNavigation()
            highlightController.invalidate()
            history.clear()
            historyState.value = false
            jump(anchor, ticket, initial = true)
            if (restoreState.value != null) request.value = Request(anchor.chapterIndex, nonce = ++serial)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            restoreState.value = PendingReadingRestore(
                anchor,
                ReadingAnchorMatch(
                    AnchorMatchKind.MISSING,
                    candidates = chapters.value.filter { it.index == anchor.chapterIndex },
                ),
                initial = true,
            )
            request.value = Request(anchor.chapterIndex, nonce = ++serial)
            messageState.value = "来源已切换，请重新确认阅读位置"
        } finally {
            sourceMutation = false
        }
    }

    private suspend fun afterCorrection(resume: ReadingLocator) {
        searchController.invalidate()
        documentLength = localBooks.length(bookId) ?: 0
        highlightController.invalidate()
        history.clear()
        historyState.value = false
        positionSession = localBooks.openPositionSession(bookId)
        positionSession?.record(resume)
        current = null
        request.value = Request(resume.chapterIndex, resume.offsetInChapter ?: 0, nonce = ++serial)
        positionSession?.flush()
    }
    private val searchController = ReaderBookSearchController(
        viewModelScope,
        bookId,
        searchBook,
        context,
        object : ReaderBookSearchHost {
            override val active get() = readerActive
            override fun content() = current
            override fun locator() = current?.let { locator(it, visibleOffset) }
            override fun isCurrent(ticket: Long) = ticket == serial
            override fun message(text: String) {
                messageState.value = text
            }
            override fun cancelNavigation() {
                jumpJob?.cancel()
                serial++
            }
            override fun navigate(action: suspend (Long) -> Unit) {
                val ticket = ++serial
                jumpJob?.cancel()
                jumpJob = viewModelScope.launch { action(ticket) }
            }
            override fun request(hit: BookSearchHit, ticket: Long) {
                restoreState.value = null
                request.value = Request(
                    hit.locator.chapterIndex,
                    hit.locator.offsetInChapter ?: hit.locator.offset,
                    nonce = ticket,
                    searchHit = hit,
                )
            }
            override suspend fun restore(locator: ReadingLocator, ticket: Long) = jump(locator, ticket)
        },
        { requireNotNull(searchDownloads) },
    )
    internal val bookSearchState = searchController.state
    internal val bookSearchVisible = searchController.visible
    internal val bookSearchDownload = searchController.download
    val searchAnchor = searchController.anchor
    internal val searchHit = searchController.hit
    val canReturnFromSearch = searchController.canReturn
    fun startFullBookSearch() = searchController.startDownload()
    fun cancelFullBookSearch() = searchController.cancelDownload()
    fun returnFromSearch() = searchController.returnToReading()
    fun openBookSearch() = searchController.open()
    fun updateBookSearch(query: BookSearchQuery) = searchController.update(query)
    fun cancelBookSearch() = searchController.cancel()
    fun closeBookSearch() = searchController.close()
    fun openSearchHit(hit: BookSearchHit) = searchController.openHit(hit)
    fun nextSearchPage() = searchController.nextPage()
    fun nextSearchHit() = searchController.step(true)
    fun previousSearchHit() = searchController.step(false)
    private var readerActive = true
    private fun speechOwnsProgress() = readAloudState.value.let {
        it.bookId == bookId.value && (it.isPlaying || it.isPaused) && !it.isPreview
    }

    private fun canRecordProgress() = ReaderProgressWritePolicy.canRecord(
        active = readerActive,
        restoreBlocked = restoreState.value != null,
        sourceMutation = sourceMutation,
        correctionBusy = correction.busy.value,
        speechOwnsProgress = speechOwnsProgress(),
    )

    private fun canFlushProgress() = ReaderProgressWritePolicy.canFlush(
        restoreBlocked = restoreState.value != null,
        sourceMutation = sourceMutation,
        correctionBusy = correction.busy.value,
        speechOwnsProgress = speechOwnsProgress(),
    )
    private var positionSession = if (ReadAloudStateHolder.state.value.let {
            it.bookId == bookId.value && (it.isPlaying || it.isPaused) && !it.isPreview
        }
    ) {
        null
    } else {
        localBooks.openPositionSession(bookId)
    }
    fun setReaderActive(active: Boolean) {
        val resumed = !readerActive && active
        readerActive = active
        if (!active) {
            searchController.cancel()
            return
        }
        val speech = ReadAloudStateHolder.state.value
        val speechOwnsProgress = speech.bookId == bookId.value &&
            (speech.isPlaying || speech.isPaused) && !speech.isPreview
        if (!speechOwnsProgress && (resumed || positionSession == null)) {
            positionSession = localBooks.openPositionSession(bookId)
        }
    }
    private val positionResolver = io.shenread.core.domain.usecase.ResolveReadingPositionUseCase(
        localBooks,
        loadChapter,
        books,
    )
    private val restoreState = MutableStateFlow<PendingReadingRestore?>(null)
    internal val pendingRestore = restoreState.asStateFlow()
    private val restoreController = ReaderRestoreController(
        bookId,
        bookmarkRepository,
        loadChapter,
        object : ReaderRestoreHost {
            override var pending: PendingReadingRestore?
                get() = restoreState.value
                set(value) {
                    restoreState.value = value
                }
            override fun navigate(action: suspend (Long) -> Unit) {
                val ticket = ++serial
                jumpJob?.cancel()
                jumpJob = viewModelScope.launch { action(ticket) }
            }
            override fun isCurrent(ticket: Long) = ticket == serial
            override suspend fun resolve(anchor: ReadingLocator, ticket: Long, title: String, bookmarkId: Long) =
                jump(anchor, ticket, title, bookmarkId = bookmarkId)
            override fun apply(anchor: ReadingLocator) {
                restoreState.value = null
                if (anchor.resource in setOf("images", "media", "page-v1", "pdf-page-v1")) {
                    bodyPosition = anchor
                    if (anchor.resource == "media") {
                        val player = io.shenread.feature.reader.media.BookMediaService.playback.value.player
                        io.shenread.feature.reader.media.BookMediaService.start(
                            context,
                            bookId.value,
                            anchor.chapterIndex,
                            anchor.offset,
                            anchor.sourceKey,
                            play = player?.playWhenReady == true,
                        )
                    }
                    request.value = Request(
                        anchor.chapterIndex,
                        nonce = ++serial,
                        fixedNavigation = true,
                        resolvedPosition = true,
                    )
                } else {
                    val offset = (anchor.offsetInChapter ?: anchor.offset).coerceAtLeast(0)
                    request.value = Request(anchor.chapterIndex, offset, nonce = ++serial, resolvedPosition = true)
                }
            }
            override fun chapter(index: Int) = onJumpToChapter(index)
            override fun message(text: String) {
                messageState.value = text
            }
        },
    )
    val book = books.observeBook(bookId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    private var refreshJob: Job? = null
    private var lastRefreshAt = 0L
    fun refreshDirectory() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRefreshAt < DIRECTORY_REFRESH_MIN_INTERVAL_MS) return
        lastRefreshAt = now
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            delay(DIRECTORY_REFRESH_DEBOUNCE_MS)
            reloadDirectory(force = true)
        }
    }
    private val request = MutableStateFlow<Request?>(null)
    private var current: ChapterContent? = null
    private var bodyPosition: ReadingLocator? = null
    private val bodyJumpState = MutableStateFlow(0L)
    val bodyJump = bodyJumpState.asStateFlow()
    internal val comicReading = ComicReadingController()
    internal val comicPages =
        ComicPageRulesController(viewModelScope, bookId, comicPageRules) { messageState.value = it }
    private val fixedTurns = FixedPageTurnController(bookId, loadChapter)
    internal fun fixedPageNavigationTarget(): Int? = current?.body?.fixedPage()?.index

    /** Preparation does not navigate, publish a position, or change the logical book identity. */
    internal suspend fun prepareFixedPage(index: Int): ChapterContent = fixedTurns.prepare(current, index)

    internal fun settleFixedPage(content: ChapterContent, viewport: PageViewport, generation: Long) {
        if (!canRecordProgress() || bookSearchVisible.value || generation != bodyJumpState.value) {
            return
        }
        if (request.value?.fixedNavigation == true && request.value?.nonce != fixedTurns.displayedRequestNonce) return
        val page = fixedTurns.acceptedPage(current, content) ?: return
        val active = current?.body?.fixedPage() ?: return
        if (page.index == active.index) {
            recordPagePosition(page, viewport, generation)
            return
        }
        // This page is already visible. Record it before loading it as the active chapter.
        savePagePosition(page, viewport)
        fixedTurns.pendingTurn = page to viewport
        if (request.value?.chapter != page.index || !loadingState.value) {
            request.value = Request(page.index, nonce = ++serial)
        }
    }
    private val assetHeadersState = MutableStateFlow<Map<String, String>>(emptyMap())
    val assetHeaders = assetHeadersState.asStateFlow()
    fun bodyPosition(chapter: Int): ReadingLocator? = bodyPosition?.takeIf { it.chapterIndex == chapter }
    fun recordPagePosition(page: LocalPage, viewport: PageViewport, generation: Long? = null) {
        // A modal search keyboard can temporarily resize the underlying page.
        if (!canRecordProgress() || bookSearchVisible.value) return
        if (generation != null && generation != bodyJumpState.value) return
        val activePage = current?.body?.fixedPage() ?: return
        if (activePage.index != page.index || activePage.id != page.id || activePage.revision != page.revision ||
            restoreState.value != null
        ) {
            return
        }
        savePagePosition(page, viewport)
    }

    private fun savePagePosition(page: LocalPage, viewport: PageViewport) {
        val anchor = ReadingLocator(
            page.revision,
            page.index.toLong(),
            page.index,
            resource = page.format.resource,
            pageId = page.id,
            viewport = viewport,
        )
        bodyPosition = anchor
        progressState.value = pageReadingFraction(page, viewport, settings.value)
        positionSession?.record(anchor)
    }

    private val legacyExports = ReaderLegacyExports(viewModelScope, publications, localBooks, bookId) {
        messageState.value = it
    }
    fun exportPageOriginal(uri: String) = legacyExports.original(uri)
    fun recordBodyPosition(
        chapter: Int,
        index: Int,
        scroll: Int,
        viewport: PageViewport? = null,
        generation: Long? = null,
    ) {
        if (!canRecordProgress()) return
        if (generation != null && generation != bodyJumpState.value) return
        if (request.value?.fixedNavigation == true && request.value?.nonce != fixedTurns.displayedRequestNonce) return
        if (current?.chapter?.index != chapter || restoreState.value != null) return
        val anchor = imageReadingLocator(current ?: return, index, scroll, viewport)
        bodyPosition = anchor
        comicReadingFraction(current, chapters.value, index, viewport, settings.value)?.let { progressState.value = it }
        positionSession?.record(anchor)
    }
    fun downloadAsset(url: String, quality: Int = 0) {
        viewModelScope.launch {
            try {
                assetDownloads.enqueue(bookId, url, current?.chapter?.index, quality)
                messageState.value = "已加入下载管理，可暂停、继续或重试"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                messageState.value = "下载失败：${e.message ?: "请重试"}"
            }
        }
    }
    private var visibleOffset = 0
    private companion object {
        const val JUMP_HISTORY_LIMIT = 20
        const val DIRECTORY_REFRESH_DEBOUNCE_MS = 450L
        const val DIRECTORY_REFRESH_MIN_INTERVAL_MS = 1_500L
    }
    private var serial = 0L
    private var documentLength = 0L
    private val progressState = MutableStateFlow(0.0)
    val progress = progressState.asStateFlow()
    private val history = ArrayDeque<ReadingLocator>()
    private val historyState = MutableStateFlow(false)
    val canReturn = historyState.asStateFlow()
    private var jumpJob: Job? = null
    private var prefetchJob: Job? = null
    private val prefetchState = MutableStateFlow<ChapterContent?>(null)
    val prefetched = prefetchState.asStateFlow()
    private var lastReading: ReaderUiState.Reading? = null
    private var displayedRequest: Request? = null
    private val loadingState = MutableStateFlow(false)
    val isLoading = loadingState.asStateFlow()
    private val jumpBackoff = ReaderRetryBackoff()
    private var chapterRetry: Job? = null
    private val chapterJumpState = MutableStateFlow<Pair<Long, ChapterJumpStatus>?>(null)
    internal val chapterJump = combine(request, chapterJumpState) { target, status ->
        status?.second?.takeIf { status.first == target?.nonce }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    private val messageState = MutableStateFlow<String?>(null)
    val message = messageState.asStateFlow()
    private val highlightController = ReaderHighlightController(
        viewModelScope,
        bookId,
        localBooks,
        highlightRepository,
        context,
        ReaderHighlightCallbacks(
            current = { current },
            locator = { content, start, end -> locator(content, start, end) },
            onMessage = { messageState.value = it },
            onNextChapter = ::onRequestNextChapter,
        ),
    )
    val highlights = highlightController.highlights
    val allHighlights = highlightRepository.observeByBook(
        bookId,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val directoryState = MutableStateFlow<ReaderDirectoryState>(ReaderDirectoryState.Loading)
    val chapters = loadChapter.observeChapters(bookId).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val readerPreferences = ReaderPreferenceState(viewModelScope, settingsRepository, bookId)
    val settings = readerPreferences.settings
    val settingsResolved = readerPreferences.resolved
    val bookmarks = bookmarkRepository.observeByBook(
        bookId,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val readAloudState = ReadAloudStateHolder.state
    private val encoding = ReaderEncodingController(viewModelScope, localBooks, bookId, context) {
        messageState.value = it
    }
    val encodingPreview = encoding.preview
    val encodingBusy = encoding.busy
    val encodingChoice = encoding.choice
    private val localState = MutableStateFlow(false)
    val isLocal = localState.asStateFlow()
    private val tocPreviewController = ReaderTocPreview(
        viewModelScope,
        { rule -> localBooks.previewToc(bookId, rule) },
        { messageState.value = it },
    )
    val tocPreview = tocPreviewController.state
    fun previewToc(rule: String) = tocPreviewController.show(rule)
    fun dismissTocPreview() = tocPreviewController.dismiss()

    private val continuousReading = MutableStateFlow<ReaderUiState.Reading?>(null)
    private val loadedUiState: StateFlow<ReaderUiState> = combine(chapters, request, directoryState) {
            list,
            target,
            toc,
        ->
        Triple(list, target, toc)
    }
        .flatMapLatest { (list, target, toc) ->
            flow {
                if (list.isEmpty() && toc != ReaderDirectoryState.Loading) {
                    val message = (toc as? ReaderDirectoryState.Failed)?.message
                        ?: "暂无目录，请检查书源或重新导入本地书"
                    emit(ReaderUiState.Error(message))
                    return@flow
                }
                if (target == null || list.isEmpty()) {
                    emit(ReaderUiState.Loading)
                    return@flow
                }
                // Directory metadata can change while the user keeps reading this request.
                // Reapplying its initial offset would overwrite the live viewport.
                if (displayedRequest === target) {
                    lastReading?.let { emit(it) }
                    return@flow
                }
                val lastJump = chapterJumpState.value
                if (target.directoryJump && lastJump?.first == target.nonce &&
                    lastJump.second is ChapterJumpStatus.Failed
                ) {
                    return@flow
                }
                val index = readableChapterIndex(list, target.chapter, target.last)
                if (index == null) {
                    emit(ReaderUiState.Error("目录中没有可阅读章节，请检查书源"))
                    return@flow
                }
                val targetOffset = if (index ==
                    target.chapter
                ) {
                    target.offset
                } else if (target.last) {
                    Long.MAX_VALUE
                } else {
                    0L
                }
                if (lastReading == null) emit(ReaderUiState.Loading)
                prefetchJob?.cancel()
                prefetchState.value = null
                loadingState.value = true
                val jumpTitle = list.firstOrNull { it.index == index }?.title.orEmpty()
                if (target.directoryJump) chapterJumpState.value = target.nonce to ChapterJumpStatus.Loading(jumpTitle)
                val result = try {
                    if (target.directoryJump) {
                        runCatching {
                            withChapterLoadTimeout { loadChapter(bookId, index, targetOffset).getOrThrow() }
                        }.onFailure { if (it is CancellationException) throw it }
                    } else {
                        loadChapter(bookId, index, targetOffset).mapCatching { content ->
                            completeBookSearchWindow(content, target.searchHit) { offset ->
                                loadChapter(bookId, index, offset).getOrThrow()
                            }
                        }.onFailure { if (it is CancellationException) throw it }
                    }
                } finally {
                    loadingState.value = false
                }
                result.fold(onSuccess = { content ->
                    if (request.value !== target || (target.searchHit != null && target.nonce != serial)) return@fold
                    if (target.directoryJump) {
                        chapterJumpState.value = null
                        jumpBackoff.reset()
                    }
                    val hit = target.searchHit
                    if (!searchController.accepts(content, hit)) return@fold
                    displayedRequest = target
                    if (hit != null || target.fixedNavigation) fixedTurns.pendingTurn = null
                    current = content
                    fixedTurns.displayedRequestNonce = target.nonce
                    if (target.resetBodyPosition) bodyPosition = null
                    if (target.fixedNavigation) {
                        comicReading.clear()
                        comicPages.clear()
                        bodyJumpState.value++
                    }
                    fixedTurns.pendingTurn?.let { (page, viewport) ->
                        fixedTurns.pendingTurn = null
                        if (content.body.fixedPage() == page) recordPagePosition(page, viewport)
                    }
                    val displayed = searchController.displayOffset(content, targetOffset, hit)
                    visibleOffset = if (target.last) content.text.length else displayed
                    if (target.resolvedPosition && canRecordProgress()) {
                        val anchor = if (content.body is ChapterBody.Text) {
                            locator(content, visibleOffset)
                        } else {
                            bodyPosition(content.chapter.index)
                        }
                        anchor?.let { positionSession?.record(it) }
                    }
                    val reading = ReaderUiState.Reading(
                        content.chapter,
                        list.size,
                        content.text,
                        target.last,
                        if (target.last) null else displayed,
                        content,
                        navigationId = target.nonce,
                    )
                    lastReading = reading
                    emit(reading)
                    prefetchJob = viewModelScope.launch {
                        io.shenread.core.common.performance.readerStartupWork.awaitReady()
                        if (content.isLocal &&
                            settings.value.pageTurnEffect != io.shenread.core.model.settings.ReaderPageTurnEffect.SCROLL
                        ) {
                            val end = content.windowOffset + content.originalText.length
                            if (end < content.chapterLength) {
                                prefetchState.value = loadChapter(bookId, index, end).getOrNull()
                            } else {
                                adjacentReadableChapterIndex(list, index, previous = false)?.let { next ->
                                    prefetchState.value = loadChapter(bookId, next).getOrNull()
                                }
                            }
                        }
                    }
                    refreshHighlights()
                }, onFailure = { error ->
                    if (request.value !== target || (target.searchHit != null && target.nonce != serial)) return@fold
                    fixedTurns.displayedRequestNonce = target.nonce
                    if (lastReading == null) {
                        emit(ReaderUiState.Error(error.message ?: "正文加载失败"))
                    } else if (target.directoryJump) {
                        jumpBackoff.failed()
                        chapterJumpState.value = target.nonce to
                            ChapterJumpStatus.Failed(jumpTitle, error.message ?: "章节加载失败")
                    } else {
                        messageState.value = error.message ?: "正文加载失败，请重试"
                    }
                })
            }
        }.catch { e ->
            if (e is CancellationException) throw e
            emit(ReaderUiState.Error(e.message ?: "阅读器初始化失败"))
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ReaderUiState.Loading)

    val uiState: StateFlow<ReaderUiState> = combine(loadedUiState, continuousReading, chapters) {
            loaded,
            scrolled,
            list,
        ->
        if (loaded !is ReaderUiState.Reading) return@combine loaded
        val reading = scrolled?.takeIf { it.navigationId == loaded.navigationId } ?: loaded
        val chapter = list.firstOrNull { it.index == reading.chapter.index && it.url == reading.chapter.url }
        reading.copy(chapter = chapter ?: reading.chapter, chapterCount = list.size)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ReaderUiState.Loading)

    internal suspend fun loadContinuousWindow(index: Int, offset: Long): ChapterContent {
        val target = readableChapterIndex(chapters.value, index, previous = offset == Long.MAX_VALUE)
            ?: error("目录中没有可阅读章节，请检查书源")
        return loadChapter(bookId, target, offset).getOrThrow()
    }

    internal fun adjacentContinuousWindow(content: ChapterContent, previous: Boolean): Pair<Int, Long>? =
        adjacentReadableTextWindow(content, previous, chapters.value)

    /** A list crossing a chapter boundary changes the active document without issuing navigation. */
    internal fun recordContinuousPosition(content: ChapterContent, offset: Int, navigationId: Long) {
        if ((loadedUiState.value as? ReaderUiState.Reading)?.navigationId != navigationId) return
        if (!canRecordProgress()) return
        val changed = current !== content
        current = content
        if (changed || continuousReading.value?.navigationId != navigationId) {
            val reading = ReaderUiState.Reading(
                content.chapter,
                chapters.value.size,
                content.text,
                startAtOffset = offset,
                document = content,
                navigationId = navigationId,
            )
            lastReading = reading
            continuousReading.value = reading
            refreshHighlights()
        }
        onPageChanged(offset)
    }

    init {
        io.shenread.core.common.performance.ReaderPerformanceTrace.mark("reader.text.init")
        viewModelScope.launch {
            readingSessionId = readingSessions?.start(bookId, android.os.Build.MODEL)?.id
        }
        viewModelScope.launch {
            books.observeBook(bookId).filterNotNull()
                .map { it.origin to it.sourceBookUrl }.distinctUntilChanged().drop(1)
                .collectLatest { restoreAfterSourceChange() }
        }
        viewModelScope.launch {
            var listening = false
            readAloudState.collect { speech ->
                val anchor = speech.locator
                val content = current
                val following = (speech.isPlaying || speech.isPaused) && !speech.isPreview
                val ownsProgress = following && speech.bookId == bookId.value
                if (readerActive && !ownsProgress && (listening || positionSession == null)) {
                    positionSession = localBooks.openPositionSession(bookId)
                }
                listening = ownsProgress
                if (following &&
                    speech.bookId == bookId.value && anchor != null && content != null
                ) {
                    val start = content.canonicalStart + content.windowOffset
                    if (anchor.chapterIndex != content.chapter.index ||
                        anchor.offset !in start until start + content.originalText.length
                    ) {
                        val next = Request(anchor.chapterIndex, anchor.offsetInChapter ?: anchor.offset)
                        if (request.value?.let { it.chapter == next.chapter && it.offset == next.offset } != true) {
                            request.value = next.copy(nonce = ++serial)
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            var first = true
            books.observeBook(bookId).filterNotNull().map { !it.isLocal }.distinctUntilChanged()
                .flatMapLatest { sourceBook -> if (sourceBook) rules.observeAll() else emptyFlow() }.collect {
                    if (first) {
                        first = false
                    } else {
                        searchController.invalidate()
                        current?.let { content ->
                            request.value =
                                Request(
                                    content.chapter.index,
                                    content.windowOffset + content.offsetMap.toOriginal(visibleOffset),
                                    nonce = ++serial,
                                )
                        }
                    }
                }
        }
        viewModelScope.launch {
            val restoring = serial
            val book = books.getBook(bookId)
            localState.value = book?.isLocal == true
            if (book?.origin in setOf("loc_book:epub", "loc_book:mobi")) return@launch
            try {
                if (book?.type == BookType.IMAGE &&
                    !book.isLocal
                ) {
                    assetHeadersState.value = assetDownloads.headers(bookId)
                }
                loadInitialDirectory()
            } catch (
                e: CancellationException,
            ) {
                throw e
            } catch (e: Exception) {
                directoryState.value = ReaderDirectoryState.failure(e)
            }
            documentLength = localBooks.length(bookId) ?: 0
            val saved = if (route.chapterIndex < 0) {
                liveMediaPosition(book) ?: localBooks.position(bookId) ?: syncedPositions.resumeIfUnread(bookId)
            } else {
                null
            }
            if (serial != restoring) return@launch
            if (saved != null) {
                jump(saved, titleHint = book?.lastReadChapterTitle, initial = true)
            } else {
                val list = chapters.first { it.isNotEmpty() }
                if (serial != restoring) return@launch
                val legacyIndex = list.firstOrNull { !it.isVolume && it.title == book?.lastReadChapterTitle }?.index
                    ?: readableChapterIndex(list, 0) ?: 0
                request.value = Request(if (route.chapterIndex < 0) legacyIndex else route.chapterIndex)
            }
        }
    }

    private suspend fun restoreAfterSourceChange() {
        if (localState.value) return
        reloadDirectory(force = false)
    }

    private suspend fun loadInitialDirectory() {
        syncChapters(bookId)
        directoryState.value = ReaderDirectoryState.Ready
    }

    private suspend fun liveMediaPosition(book: Book?): ReadingLocator? {
        if (book == null || book.type !in setOf(BookType.AUDIO, BookType.VIDEO)) return null
        val live = io.shenread.feature.reader.media.BookMediaService.playback.value
        if (live.bookId != bookId.value ||
            live.sourceKey != ReadingSource.key(book.origin, book.sourceBookUrl)
        ) {
            return null
        }
        val chapter = chapters.first().find { it.index == live.chapter } ?: return null
        return MediaIdentity.of(book, chapter).locator(chapter, live.player?.currentPosition ?: 0L)
    }

    private suspend fun reloadDirectory(force: Boolean) {
        searchController.resetNavigation()
        val saved = current?.let {
            if (it.body is ChapterBody.Text) locator(it, visibleOffset) else bodyPosition(it.chapter.index)
        } ?: restoreState.value?.original ?: localBooks.position(bookId)
        val speech = readAloudState.value
        if (speech.bookId == bookId.value && !speech.isPreview) ReadAloudService.stop(context)
        val ticket = ++serial
        jumpJob?.cancel()
        prefetchJob?.cancel()
        request.value = null
        current = null
        bodyPosition = null
        lastReading = null
        restoreState.value = null
        directoryState.value = ReaderDirectoryState.Loading
        try {
            check(syncChapters(bookId, force) > 0) { "没有获取到有效目录，请检查书源" }
            if (ticket != serial) return
            directoryState.value = ReaderDirectoryState.Ready
            if (saved != null) {
                jump(saved, ticket, titleHint = books.getBook(bookId)?.lastReadChapterTitle, initial = true)
            } else {
                request.value = Request(0, nonce = ++serial)
            }
            if (force) messageState.value = "目录已刷新"
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (ticket != serial) return
            directoryState.value = ReaderDirectoryState.failure(error)
            saved?.let {
                restoreState.value = PendingReadingRestore(
                    it,
                    ReadingAnchorMatch(
                        AnchorMatchKind.MISSING,
                        candidates = chapters.value.filterNot { c ->
                            c.isVolume
                        },
                    ),
                    true,
                )
            }
            messageState.value = (if (force) "目录刷新失败：" else "新书源目录未能载入：") +
                (error.message ?: "请重试，原位置已保留")
        }
    }

    private suspend fun jump(
        locator: ReadingLocator,
        ticket: Long = ++serial,
        titleHint: String? = null,
        initial: Boolean = false,
        bookmarkId: Long? = null,
    ) {
        if (locator.resource in setOf("page-v1", "pdf-page-v1")) {
            restoreController.fixed(locator, ticket, initial)
            return
        }
        val match = positionResolver(bookId, locator, titleHint)
        if (ticket != serial) return
        val pending = PendingReadingRestore(locator, match, initial, bookmarkId)
        if (match.kind != AnchorMatchKind.EXACT || match.locator == null) {
            restoreState.value = pending
            return
        }
        restoreController.finish(pending, requireNotNull(match.locator), ticket)
    }

    fun applySyncedProgress(locator: ReadingLocator) {
        positionSession = localBooks.openPositionSession(bookId)
        searchController.clearHighlight()
        viewModelScope.launch { jump(locator) }
    }

    fun onJumpToBookmark(bookmark: Bookmark) {
        searchController.clearHighlight()
        rememberOrigin()
        highlightController.clearSelection()
        restoreController.open(bookmark)
    }
    fun onJumpToChapter(index: Int) {
        if (current?.body?.fixedPage() != null) {
            fixedTurns.pendingTurn = null
        }
        searchController.clearHighlight()
        restoreState.value = null
        rememberOrigin()
        highlightController.clearSelection()
        val target = readableChapterIndex(chapters.value, index)
        if (target != null) {
            val continuous =
                current?.body is ChapterBody.Text && settings.value.pageTurnEffect == ReaderPageTurnEffect.SCROLL
            val previous = request.value
            val attempt = chapterJumpState.value?.takeIf { it.first == previous?.nonce }?.second
            if (continuous && previous?.directoryJump == true && previous.chapter == target && attempt != null) {
                if (attempt is ChapterJumpStatus.Failed) retryChapterJump()
                return
            }
            chapterRetry?.cancel()
            jumpBackoff.reset()
            request.value = Request(
                target,
                nonce = ++serial,
                fixedNavigation = current?.body?.fixedPage() != null || current?.body is ChapterBody.Images,
                resetBodyPosition = true,
                directoryJump = continuous,
            )
        }
    }

    internal fun retryChapterJump() {
        val target = request.value ?: return
        val status = chapterJumpState.value
        if (status?.first != target.nonce || status.second !is ChapterJumpStatus.Failed) return
        if (chapterRetry?.isActive == true) return
        val wait = jumpBackoff.remainingMillis()
        chapterRetry = viewModelScope.launch {
            delay(wait)
            if (request.value === target) request.value = target.copy(nonce = ++serial)
        }
    }

    fun confirmRestorePosition() = restoreController.confirm()

    fun chooseRestoreChapter(index: Int) = restoreController.choose(index)
    fun dismissRestorePosition() {
        val pending = restoreState.value ?: return
        jumpJob?.cancel()
        ++serial
        restoreState.value = null
        if (pending.initial) request.value = Request(0, nonce = ++serial)
    }

    fun onRequestNextChapter() = requestAdjacentChapter(previous = false)
    fun onRequestPreviousChapter() = requestAdjacentChapter(previous = true)

    private fun requestAdjacentChapter(previous: Boolean) {
        if (request.value?.nonce != fixedTurns.displayedRequestNonce) return
        val content = current ?: return
        if (navigateFixedChapter(content, chapters.value, previous, ::onJumpToChapter)) return
        val next = adjacentWindowRequest(content, chapters.value, previous, serial + 1) ?: return
        serial++
        request.value = next
    }

    fun flushPosition() {
        if (!canFlushProgress()) return
        if (current == null) return
        flushSession()
    }

    fun pauseReadingSession() {
        val id = readingSessionId ?: return
        readingSessionId = null
        viewModelScope.launch {
            runCatching {
                readingSessions?.finish(
                    id,
                    System.currentTimeMillis(),
                    current?.let { locator(it, visibleOffset) },
                    "INTERRUPTED",
                )
            }
        }
    }

    fun resumeReadingSession() {
        if (readingSessionId != null) return
        viewModelScope.launch {
            readingSessionId = readingSessions?.start(
                bookId,
                android.os.Build.MODEL,
                current?.let { locator(it, visibleOffset) },
            )?.id
        }
    }

    /** A recreated text view must resume the retained reading action, not the initial window request. */
    fun resumeDisplayOffset(state: ReaderUiState.Reading): Int = when {
        current === state.document && lastReading?.navigationId == state.navigationId -> visibleOffset
        state.startAtLastPage -> state.content.length
        else -> state.startAtOffset ?: 0
    }

    internal fun currentTextPresentation(state: ReaderUiState.Reading): ReaderUiState.Reading =
        lastReading?.takeIf { it.navigationId == state.navigationId && it.document !== state.document }
            ?.copy(chapterCount = state.chapterCount) ?: state

    internal fun resumeNovelReading(content: ChapterContent, offset: Int) {
        if (!readerActive || sourceMutation || restoreState.value != null || correction.busy.value) return
        if (current === content && visibleOffset == offset) return
        positionSession?.record(locator(content, offset))
        flushSession()
        request.value = Request(
            content.chapter.index,
            content.windowOffset + content.offsetMap.toOriginal(offset),
            nonce = ++serial,
        )
    }

    internal fun recordTextPage(content: ChapterContent?, navigationId: Long, offset: Int) {
        if (content === current && lastReading?.navigationId == navigationId) onPageChanged(offset)
    }

    internal fun onPageChanged(displayOffset: Int) {
        if (!canRecordProgress()) return
        val content = current ?: return
        visibleOffset = displayOffset
        if (documentLength > 0) {
            progressState.value =
                (
                    (
                        content.canonicalStart + content.windowOffset + content.offsetMap.toOriginal(
                            displayOffset,
                        )
                        ).toDouble() /
                        documentLength
                    ).coerceIn(0.0, 1.0)
        }
        val speech = readAloudState.value
        // Page follow/reflow must not replace the engine's exact original-text position with a page start.
        val listening = (speech.isPlaying || speech.isPaused) && !speech.isPreview
        if (listening && speech.bookId == bookId.value) return
        val locator = locator(content, displayOffset)
        positionSession?.record(locator)
    }

    private fun flushSession() {
        val session = positionSession ?: return
        applicationScope.launch {
            try {
                session.flush()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                messageState.value = "阅读进度暂未保存，请稍后重试"
            }
        }
    }

    private fun locator(content: ChapterContent, display: Int, end: Int? = null): ReadingLocator {
        if (content.body is ChapterBody.Images && content.body.fixedPage() == null) {
            return bodyPosition(content.chapter.index) ?: imageReadingLocator(content)
        }
        if (content.body is ChapterBody.Media) {
            val playback = io.shenread.feature.reader.media.BookMediaService.playback.value
            val position = if (playback.bookId == bookId.value && playback.chapter == content.chapter.index) {
                playback.player?.currentPosition ?: 0L
            } else {
                bodyPosition(content.chapter.index)?.offset ?: 0L
            }
            return MediaIdentity(requireNotNull(content.sourceKey), requireNotNull(content.chapter.url))
                .locator(content.chapter, position)
        }
        val page = content.body.fixedPage() ?: return content.locatorAt(display, end)
        return bodyPosition(content.chapter.index) ?: ReadingLocator(
            page.revision,
            page.index.toLong(),
            page.index,
            resource = page.format.resource,
            pageId = page.id,
            viewport = PageViewport(),
        )
    }

    private fun rememberOrigin() {
        val anchor = current?.let {
            if (it.body is ChapterBody.Text) locator(it, visibleOffset) else bodyPosition(it.chapter.index)
        } ?: return
        if (history.lastOrNull() != anchor) history.addLast(anchor)
        while (history.size > JUMP_HISTORY_LIMIT) history.removeFirst()
        historyState.value = history.isNotEmpty()
    }

    fun returnFromJump() {
        searchController.clearHighlight()
        val anchor = history.removeLastOrNull() ?: return
        historyState.value = history.isNotEmpty()
        val ticket = ++serial
        jumpJob?.cancel()
        jumpJob = viewModelScope.launch { jump(anchor, ticket) }
    }

    fun jumpToFraction(fraction: Double) {
        if (!fraction.isFinite()) return
        rememberOrigin()
        val ticket = ++serial
        jumpJob?.cancel()
        jumpJob = viewModelScope.launch {
            val anchor = resolveFractionPosition(
                current,
                chapters.value,
                settings.value,
                fraction,
                load = { loadChapter(bookId, it).getOrThrow() },
                fallback = { localBooks.locateFraction(bookId, fraction) },
                failure = { if (ticket == serial) messageState.value = "进度跳转失败：${it.message ?: "请重试"}" },
            ) ?: return@launch
            if (ticket == serial) jump(anchor, ticket)
        }
    }

    fun refreshHighlights() = highlightController.refresh()

    fun addHighlight(range: IntRange, colorIndex: Int = 0, note: String? = null, saved: (Boolean) -> Unit = {}) =
        highlightController.add(range, colorIndex, note, saved)

    fun updateHighlightNote(id: Long, note: String?, saved: (Boolean) -> Unit) =
        highlightController.updateNote(id, note, saved)

    fun extendSelection(range: IntRange) = highlightController.extendSelection(range)
    fun cancelSelection() = highlightController.clearSelection()
    fun copySelection(range: IntRange) = highlightController.copySelection(range)
    fun removeHighlight(id: Long) = highlightController.remove(id)
    fun onJumpToHighlight(highlight: Highlight) {
        val target = highlight.locator ?: run {
            messageState.value = "此标注没有可用的阅读位置"
            return
        }
        searchController.clearHighlight()
        rememberOrigin()
        highlightController.clearSelection()
        viewModelScope.launch { jump(target) }
    }
    val readingBookId: String get() = bookId.value

    fun currentBookmarkLocator(): ReadingLocator? = current?.let { locator(it, visibleOffset) }

    fun addBookmark(charOffset: Int = visibleOffset) {
        val content = current ?: return
        val speech = readAloudState.value
        val spoken = speech.locator?.takeIf {
            speech.bookId == bookId.value && (speech.isPlaying || speech.isPaused) && !speech.isPreview
        }
        val pageAnchor = content.body.fixedPage()?.let { page ->
            bodyPosition(page.index) ?: ReadingLocator(
                page.revision,
                page.index.toLong(),
                page.index,
                resource = page.format.resource,
                pageId = page.id,
                viewport = PageViewport(),
            )
        }
        val anchor = pageAnchor ?: spoken ?: locator(content, charOffset)
        viewModelScope.launch {
            bookmarkRepository.add(
                bookId,
                anchor.chapterIndex,
                if (spoken != null) speech.chapterTitle else content.chapter.title,
                (anchor.offsetInChapter ?: (anchor.offset - content.canonicalStart))
                    .coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                locator = anchor,
            )
        }
    }
    fun removeBookmark(id: Long) {
        viewModelScope.launch { bookmarkRepository.remove(id) }
    }
    fun updateBookmarkNote(id: Long, note: String?, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                bookmarkRepository.updateNote(bookId, id, note)
                messageState.value = "书签备注已保存"
                onComplete(true)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                messageState.value = error.message ?: "备注保存失败，请重试"
                onComplete(false)
            }
        }
    }
    fun updateSettings(updated: ReaderSettings) {
        viewModelScope.launch { settingsRepository.updateFor(bookId, updated) }
    }

    fun updateAutoTurnInterval(seconds: Int) {
        viewModelScope.launch { settingsRepository.updateAutoTurnInterval(seconds) }
    }
    fun onRetry() {
        request.value = request.value?.copy(nonce = ++serial)
        if (chapters.value.isEmpty() && directoryState.value != ReaderDirectoryState.Loading) {
            directoryState.value = ReaderDirectoryState.Loading
            viewModelScope.launch {
                try {
                    loadInitialDirectory()
                } catch (
                    e: CancellationException,
                ) {
                    throw e
                } catch (e: Exception) {
                    directoryState.value = ReaderDirectoryState.failure(e)
                }
            }
        }
    }
    fun clearMessage() {
        messageState.value = null
    }

    fun openEncoding() = encoding.open()
    fun selectEncoding(choice: String?) = encoding.select(choice)
    fun confirmEncoding() {
        val saved = current?.let { locator(it, visibleOffset) }
        encoding.confirm(saved) { position ->
            if (position != null) jump(position) else onRetry()
        }
    }
    fun cancelEncoding() = encoding.cancel()
    fun toggleReadAloud() {
        if (readAloudState.value.isPreview && readAloudState.value.bookId == bookId.value) {
            ReadAloudService.pause(context)
            ReadAloudService.resume(context)
            return
        }
        if (readAloudState.value.isPlaying && readAloudState.value.bookId == bookId.value) {
            ReadAloudService.pause(context)
            return
        }
        if (readAloudState.value.isPaused && readAloudState.value.bookId == bookId.value) {
            ReadAloudService.resume(context)
            return
        }
        val content = current ?: return
        val offset = content.windowOffset + content.offsetMap.toOriginal(visibleOffset)
        ReadAloudService.start(context, bookId.value, content.chapter.index, offset)
    }

    fun readAloudFromSelection(range: IntRange) {
        val content = current ?: return
        if (content.body !is ChapterBody.Text) return
        val offset = content.windowOffset + content.offsetMap.toOriginal(range.first.coerceIn(0, content.text.length))
        cancelSelection()
        ReadAloudService.start(context, bookId.value, content.chapter.index, offset)
    }

    fun replaceOriginal(uri: String) = encoding.replaceOriginal(uri)

    fun exportBackup(uri: String) = legacyExports.backup(uri)

    fun rebuildToc(rule: String) {
        dismissTocPreview()
        val saved = current?.let { locator(it, visibleOffset) }
        viewModelScope.launch {
            try {
                ReadAloudService.stop(context)
                request.value = null
                localBooks.rebuildToc(bookId, rule)
                if (saved != null) jump(saved) else request.value = Request(0)
                messageState.value = "目录已重新生成，阅读位置与标注保留"
            } catch (
                e: CancellationException,
            ) {
                throw e
            } catch (
                e: Exception,
            ) {
                messageState.value = "生成目录失败：${e.message}"
                if (saved != null) jump(saved)
            }
        }
    }

    override fun onCleared() {
        flushPosition()
        readerActive = false
        val session = readingSessionId
        val locator = current?.let { locator(it, visibleOffset) }
        if (session != null) {
            applicationScope.launch {
                runCatching {
                    readingSessions?.finish(session, System.currentTimeMillis(), locator, "COMPLETED")
                }
            }
        }
        super.onCleared()
    }
}

private data class Request(
    val chapter: Int,
    val offset: Long = 0,
    val last: Boolean = false,
    val nonce: Long = 0,
    val searchHit: BookSearchHit? = null,
    val fixedNavigation: Boolean = false,
    val resetBodyPosition: Boolean = false,
    val directoryJump: Boolean = false,
    val resolvedPosition: Boolean = false,
)

internal sealed interface ChapterJumpStatus {
    data class Loading(val title: String) : ChapterJumpStatus
    data class Failed(val title: String, val message: String) : ChapterJumpStatus
}

private fun adjacentChapterRequest(content: ChapterContent, chapter: Int, nonce: Long, last: Boolean = false) = Request(
    chapter,
    offset = if (last) Long.MAX_VALUE else 0L,
    last = last,
    nonce = nonce,
    fixedNavigation = content.body is ChapterBody.Images,
    resetBodyPosition = content.body is ChapterBody.Images,
)

private fun navigateFixedChapter(
    content: ChapterContent,
    chapters: List<BookChapter>,
    previous: Boolean,
    navigate: (Int) -> Unit,
): Boolean {
    if (content.body.fixedPage() == null) return false
    adjacentReadableChapterIndex(chapters, content.chapter.index, previous = previous)?.let(navigate)
    return true
}

private fun adjacentWindowRequest(
    content: ChapterContent,
    chapters: List<BookChapter>,
    previous: Boolean,
    nonce: Long,
): Request? {
    if (previous && content.windowOffset > 0) {
        return Request(content.chapter.index, content.windowOffset - 1, true, nonce)
    }
    val end = content.windowOffset + content.originalText.length
    if (!previous && end < content.chapterLength) return Request(content.chapter.index, end, nonce = nonce)
    val target = adjacentReadableChapterIndex(chapters, content.chapter.index, previous = previous) ?: return null
    return adjacentChapterRequest(content, target, nonce, last = previous)
}
