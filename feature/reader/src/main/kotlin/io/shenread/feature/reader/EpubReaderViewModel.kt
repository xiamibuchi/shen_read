package io.shenread.feature.reader

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.ApplicationScope
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.data.repository.BookmarkRepository
import io.shenread.core.data.repository.ReaderSettingsRepository
import io.shenread.core.epub.EpubEngines
import io.shenread.core.epub.EpubSession
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.feature.reader.aloud.ReadAloudService
import io.shenread.feature.reader.aloud.ReadAloudStateHolder
import io.shenread.feature.reader.navigation.ReaderRoute
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import javax.inject.Inject
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

internal sealed interface EpubReaderState {
    data object Loading : EpubReaderState
    data class Error(val message: String) : EpubReaderState
    data class Ready(val session: EpubSession, val original: LocalEpub, val initial: EpubLocation?) : EpubReaderState
}

@HiltViewModel
@Suppress("TooGenericExceptionCaught", "TooManyFunctions")
class EpubReaderViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val publications: LocalPublicationRepository,
    private val positions: LocalBookRepository,
    private val syncedPositions: io.shenread.core.contracts.repository.ProgressSyncRepository,
    private val marks: BookmarkRepository,
    private val highlightRepository: io.shenread.core.data.repository.HighlightRepository,
    private val preferences: ReaderSettingsRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope,
    private val corrections: io.shenread.core.data.repository.BookCorrectionRepository? = null,
    val exports: io.shenread.core.contracts.repository.BookExportRepository? = null,
) : ViewModel() {
    private val route = savedStateHandle.toRoute<ReaderRoute>()
    private val id = BookId(route.bookId)
    val readingBookId get() = id.value
    val readAloudState = ReadAloudStateHolder.state
    val highlights = highlightRepository.observeByBook(
        id,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private fun speechOwnsProgress() = readAloudState.value.let {
        it.bookId == id.value && (it.isPlaying || it.isPaused) && !it.isPreview
    }

    internal val correction = CorrectionController(viewModelScope, { requireNotNull(corrections) }, {
        ReadAloudService.stop(context)
        positionSession?.flush()
    }, { resume ->
        positionSession = positions.openPositionSession(id)
        positionSession?.record(resume)
        positionSession?.flush()
        reopen(resume)
    }, { messageValue.value = it })

    fun editChapter() {
        val resume = locationValue.value ?: return
        correction.open(id, resume, prepare = { editingPosition(resume) })
    }

    fun editSelection(location: EpubLocation) {
        val resume = locationValue.value ?: return
        correction.open(id, resume, resume.copy(epub = location), prepare = { editingPosition(resume) })
    }

    fun undoCorrection() {
        val resume = locationValue.value ?: return
        correction.undo(id, resume)
    }

    fun exportCorrected(uri: String) = correction.export(id, uri)

    private suspend fun editingPosition(resume: ReadingLocator): ReadingLocator {
        val ready = stateValue.value as? EpubReaderState.Ready ?: return resume
        val location = ready.session.editingLocation() ?: return resume
        return resume.copy(
            epub = location.copy(
                title = location.title ?: resume.epub?.title,
                progression = resume.epub?.progression,
            ),
        )
    }
    private var positionSession: io.shenread.core.contracts.repository.ReadingPositionSession? =
        if (speechOwnsProgress()) null else positions.openPositionSession(id)
    private var active = true
    private val stateValue = MutableStateFlow<EpubReaderState>(EpubReaderState.Loading)
    internal val state = stateValue.asStateFlow()
    private val locationValue = MutableStateFlow<ReadingLocator?>(null)
    val location = locationValue.asStateFlow()
    private val messageValue = MutableStateFlow<String?>(null)
    val message = messageValue.asStateFlow()
    private val pendingRestoreValue = MutableStateFlow(false)
    private val searchController = BookSearchController(viewModelScope) { query ->
        flow {
            val ready = stateValue.value as? EpubReaderState.Ready ?: error("图书尚未打开，请稍后重试")
            check(!restoreBlocked && ready.session.searchable) { "此图书暂不支持文字搜索" }
            ready.session.search(query).collect { result ->
                emit(
                    result.copy(
                        hits = result.hits.map { hit ->
                            hit.copy(locator = hit.locator.copy(revision = ready.original.revision))
                        },
                    ),
                )
            }
        }
    }
    internal val bookSearchState = searchController.state
    internal val bookSearchVisible = searchController.visible
    private var searchOrigin: ReadingLocator? = null
    private var searchNavigation: Job? = null
    private val searchReturnState = MutableStateFlow(false)
    val canReturnFromSearch = searchReturnState.asStateFlow()
    fun openBookSearch() {
        if (!restoreBlocked && (stateValue.value as? EpubReaderState.Ready)?.session?.searchable == true) {
            (stateValue.value as EpubReaderState.Ready).session.cancelPageTurn()
            val query = bookSearchState.value.query
            val chapter = locationValue.value?.chapterIndex
            if (query.chapterIndex != null && chapter != null && query.chapterIndex != chapter) {
                searchController.update(query.copy(chapterIndex = chapter))
            }
            searchController.open()
        }
    }
    fun updateBookSearch(query: BookSearchQuery) {
        searchNavigation?.cancel()
        searchController.update(query)
    }
    fun cancelBookSearch() = searchController.cancel()
    fun nextSearchPage() = searchController.nextPage()
    fun nextSearchHit() = searchController.step(true, ::openSearchHit)
    fun previousSearchHit() = searchController.step(false, ::openSearchHit)
    fun closeBookSearch() {
        searchNavigation?.cancel()
        searchController.close()
    }
    fun openSearchHit(hit: BookSearchHit) {
        val ready = stateValue.value as? EpubReaderState.Ready ?: return
        if (ready.session.note.value != null) return
        if (restoreBlocked || !active) return
        searchNavigation?.cancel()
        searchNavigation = viewModelScope.launch {
            try {
                val original = publications.epub(id)
                val target = hit.locator.epub
                if (original?.revision != hit.locator.revision || ready.original.revision != hit.locator.revision ||
                    target == null || stateValue.value != ready || !active
                ) {
                    searchController.invalidate()
                    messageValue.value = "此搜索结果已过期，请重新搜索"
                } else {
                    val origin = locationValue.value ?: initialSearchOrigin(ready)
                    if (ready.session.showSearchHit(target)) {
                        searchController.select(hit)
                        if (searchOrigin == null) {
                            searchOrigin = origin
                            searchReturnState.value = searchOrigin != null
                        }
                        searchController.close()
                    } else {
                        messageValue.value = "无法打开搜索位置，请稍后重试"
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                messageValue.value = error.message ?: "无法打开搜索结果，请重试"
            }
        }
    }
    private fun initialSearchOrigin(ready: EpubReaderState.Ready): ReadingLocator? {
        val target = ready.initial ?: ready.session.metadata.readingOrder.firstOrNull() ?: return null
        val index = ready.session.metadata.readingOrder.indexOfFirst {
            it.href.substringBefore('#') == target.href.substringBefore('#')
        }
        return ReadingLocator(ready.original.revision, 0, index.coerceAtLeast(0), resource = "epub-v1", epub = target)
    }
    fun returnFromSearch() {
        val ready = stateValue.value as? EpubReaderState.Ready ?: return
        val origin = searchOrigin ?: return
        val target = origin.epub ?: return
        if (!restoreBlocked && ready.original.revision == origin.revision && ready.session.go(target)) {
            ready.session.clearSearchHighlight()
            searchOrigin = null
            searchReturnState.value = false
        }
    }
    val pendingRestore = pendingRestoreValue.asStateFlow()
    private var restoreBlocked = true
    private var rawSaved: ReadingLocator? = null
    val openTocOnStart = route.openToc
    val bookmarks = marks.observeByBook(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val readerPreferences = ReaderPreferenceState(viewModelScope, preferences, id)
    val settings = readerPreferences.settings
    val settingsResolved = readerPreferences.resolved
    private var opening: Job? = null

    init {
        Perf.mark("reader.epub.init")
        open()
        viewModelScope.launch {
            highlights.combine(stateValue) { values, state ->
                values to (state as? EpubReaderState.Ready)
            }.collect { (values, ready) ->
                ready?.session?.showHighlights(values.filter { it.locator?.revision == ready.original.revision })
            }
        }
        viewModelScope.launch {
            var owned = speechOwnsProgress()
            var lastFollowed: Pair<Int, Int>? = null
            readAloudState.combine(stateValue) { speech, current -> speech to current }.collect { (speech, current) ->
                val following = speechOwnsProgress()
                val ready = current as? EpubReaderState.Ready
                val anchor = speech.locator?.takeIf {
                    speech.bookId == id.value && it.epub != null &&
                        it.revision == ready?.original?.revision
                }
                ready?.session?.highlightReadAloud(
                    speech.spokenParagraph.takeIf {
                        anchor != null && following && active &&
                            !speech.isPreview
                    },
                )
                if (following) {
                    positionSession = null
                    anchor?.let {
                        locationValue.value = it
                        val key = it.chapterIndex to speech.paragraphIndex
                        if (active && !speech.isLoading && key != lastFollowed) {
                            ready?.session?.go(requireNotNull(it.epub))
                            lastFollowed = key
                        }
                    }
                } else if (owned) {
                    positionSession = positions.openPositionSession(id)
                    if (anchor != null) {
                        locationValue.value = anchor
                        positionSession?.record(anchor)
                        if (active) ready?.session?.go(requireNotNull(anchor.epub))
                    }
                    lastFollowed = null
                }
                owned = following
            }
        }
    }

    fun toggleReadAloud() {
        val speech = readAloudState.value
        if (speech.bookId == id.value && (speech.isPlaying || speech.isPaused)) {
            if (speech.isPreview) {
                ReadAloudService.pause(context)
                ReadAloudService.resume(context)
            } else if (speech.isPlaying) {
                ReadAloudService.pause(context)
            } else {
                ReadAloudService.resume(context)
            }
        } else {
            startReadAloud(null)
        }
    }

    fun startReadAloud(selection: EpubLocation?) {
        if (restoreBlocked || !active) return
        viewModelScope.launch {
            try {
                val ready = stateValue.value as? EpubReaderState.Ready ?: return@launch
                val target = selection ?: ready.session.editingLocation() ?: locationValue.value?.epub ?: ready.initial
                    ?: ready.session.metadata.readingOrder.firstOrNull() ?: return@launch
                val index = ready.session.metadata.readingOrder.indexOfFirst {
                    it.href.substringBefore('#') ==
                        target.href.substringBefore('#')
                }
                if (index < 0) {
                    messageValue.value = "未找到可朗读的章节，请重新选择"
                    return@launch
                }
                flush()
                ReadAloudService.startEpub(context, id.value, index, target)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                messageValue.value = error.message ?: "无法从这里开始听书，请重试"
            }
        }
    }

    fun open() = reopen(null)

    fun applySyncedProgress(locator: ReadingLocator) {
        positionSession = positions.openPositionSession(id)
        reopen(locator)
    }

    private fun reopen(restored: ReadingLocator?) {
        if (opening?.isActive == true) return
        searchController.invalidate()
        searchNavigation?.cancel()
        searchOrigin = null
        searchReturnState.value = false
        opening = viewModelScope.launch {
            Perf.mark("reader.open.request")
            (stateValue.value as? EpubReaderState.Ready)?.session?.close()
            restoreBlocked = true
            pendingRestoreValue.value = false
            locationValue.value = null
            stateValue.value = EpubReaderState.Loading
            var opened: EpubSession? = null
            try {
                val ready = withContext(io) {
                    val saved = async {
                        restored
                            ?: Perf.suspendSpan("reader.position.lookup") {
                                positions.position(id)
                                    ?: if (route.chapterIndex < 0) syncedPositions.resumeIfUnread(id) else null
                            }
                    }
                    val original = requireNotNull(
                        Perf.suspendSpan("reader.publication.lookup") {
                            publications.epub(id)
                        },
                    ) { "图书原件不存在，请重新导入" }
                    val session = EpubEngines.create(context).open(original.path, revision = original.revision).also {
                        opened =
                            it
                    }
                    rawSaved = saved.await()
                    val blocked = EpubResumePolicy.needsConfirmation(
                        rawSaved,
                        original.revision,
                        session.metadata.readingOrder,
                    )
                    val initial = if (blocked) {
                        session.metadata.readingOrder.firstOrNull()
                    } else if (restored == null && route.chapterIndex >= 0) {
                        session.metadata.readingOrder.getOrNull(route.chapterIndex)
                    } else {
                        rawSaved?.epub
                    }
                    restoreBlocked = blocked
                    pendingRestoreValue.value = blocked
                    EpubReaderState.Ready(session, original, initial)
                }
                stateValue.value = ready
                Perf.mark("reader.state.ready")
                opened = null
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                stateValue.value = EpubReaderState.Error(error.message ?: "图文图书打开失败，请重新导入")
            } finally {
                opened?.close()
            }
        }
    }

    fun record(location: EpubLocation) {
        if (!ReaderProgressWritePolicy.canRecord(
                active = active,
                restoreBlocked = restoreBlocked,
                sourceMutation = false,
                correctionBusy = correction.busy.value,
                speechOwnsProgress = speechOwnsProgress(),
            )
        ) {
            return
        }
        if ((stateValue.value as? EpubReaderState.Ready)?.session?.note?.value != null) return
        val ready = stateValue.value as? EpubReaderState.Ready ?: return
        val index = ready.session.metadata.readingOrder.indexOfFirst {
            it.href.substringBefore('#') == location.href.substringBefore('#')
        }
        if (index < 0) return
        val locator = ReadingLocator(
            ready.original.revision,
            0,
            index,
            resource = "epub-v1",
            epub = location,
            chapterTitle = location.title,
        )
        locationValue.value = locator
        positionSession?.record(locator)
    }

    fun flush() {
        if (!ReaderProgressWritePolicy.canFlush(
                restoreBlocked = restoreBlocked,
                sourceMutation = false,
                correctionBusy = correction.busy.value,
                speechOwnsProgress = speechOwnsProgress(),
            )
        ) {
            return
        }
        if (active) captureReadingPosition()
        val locator = locationValue.value ?: return
        val writer = positionSession ?: return
        writer.record(locator)
        applicationScope.launch {
            try {
                writer.flush()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                messageValue.value = "阅读进度暂未保存，请稍后重试"
            }
        }
    }

    internal fun captureReadingPosition() {
        if (!active || restoreBlocked || correction.busy.value || speechOwnsProgress()) return
        (stateValue.value as? EpubReaderState.Ready)?.session?.captureReadingLocation()?.let(::record)
    }

    fun onResume() {
        if (active) return
        if (!speechOwnsProgress()) positionSession = positions.openPositionSession(id)
        active = true
        val ready = stateValue.value as? EpubReaderState.Ready
        val speech = readAloudState.value
        ready?.session?.highlightReadAloud(
            speech.spokenParagraph.takeIf {
                speechOwnsProgress() && speech.locator?.revision == ready.original.revision
            },
        )
    }

    fun onPause() {
        captureReadingPosition()
        (stateValue.value as? EpubReaderState.Ready)?.session?.cancelPageTurn()
        (stateValue.value as? EpubReaderState.Ready)?.session?.highlightReadAloud(null)
        active = false
        searchController.cancel()
        flush()
    }

    fun continueFromBeginning() {
        if (!restoreBlocked) return
        val ready = stateValue.value as? EpubReaderState.Ready ?: return
        val first = ready.session.metadata.readingOrder.firstOrNull() ?: return
        val beginning = first.copy(
            href = first.href.substringBefore('#'),
            fragments = emptyList(),
            progression = 0.0,
            totalProgression = 0.0,
            cssSelector = null,
            before = null,
            highlight = null,
            after = null,
        )
        if (!ready.session.go(beginning)) {
            messageValue.value = "阅读器暂未准备好，请稍后重试，原进度已保留"
            return
        }
        restoreBlocked = false
        pendingRestoreValue.value = false
        rawSaved = null
        record(beginning)
    }

    fun keepSavedPosition() {
        restoreBlocked = true
        pendingRestoreValue.value = false
        (stateValue.value as? EpubReaderState.Ready)?.session?.close()
        stateValue.value = EpubReaderState.Error("历史阅读位置已保留，请返回书架重新选择图书")
    }

    internal fun resumeNovelReading(ready: EpubReaderState.Ready, target: EpubLocation) {
        if (stateValue.value !== ready || restoreBlocked || correction.busy.value) return
        if (target == (locationValue.value?.epub ?: ready.initial)) return
        jump(target)
    }

    fun jump(location: EpubLocation) {
        if (restoreBlocked) {
            messageValue.value = "请先确认如何恢复阅读，原进度已保留"
            return
        }
        val ready = stateValue.value as? EpubReaderState.Ready ?: return
        ready.session.clearSearchHighlight()
        if (!ready.session.go(location)) messageValue.value = "无法跳到此位置，请重新打开图书"
    }

    fun addBookmark() {
        val speech = ReadAloudStateHolder.state.value
        val locator =
            speech.locator?.takeIf {
                speech.bookId == id.value && (speech.isPlaying || speech.isPaused) &&
                    !speech.isPreview
            }
                ?: locationValue.value ?: return
        operation {
            marks.add(id, locator.chapterIndex, locator.epub?.title ?: "EPUB 书签", 0, locator = locator)
            messageValue.value = "书签已添加"
        }
    }

    fun addHighlight(location: EpubLocation, note: String? = null, saved: (Boolean) -> Unit = {}) {
        val ready = stateValue.value as? EpubReaderState.Ready ?: run {
            saved(false)
            return
        }
        val text = location.highlight?.takeIf { it.isNotBlank() } ?: run {
            saved(false)
            return
        }
        val index = ready.session.metadata.readingOrder.indexOfFirst {
            it.href.substringBefore('#') ==
                location.href.substringBefore('#')
        }
        if (index < 0) {
            saved(false)
            return
        }
        viewModelScope.launch {
            try {
                val anchor = ReadingLocator(
                    ready.original.revision,
                    0,
                    index,
                    resource = "epub-v1",
                    epub = location,
                    quote = text,
                    chapterTitle = ready.session.metadata.readingOrder[index].title,
                    chapterUrl = location.href,
                )
                highlightRepository.add(
                    id,
                    index,
                    TextRange(CharOffset(0), CharOffset(text.length)),
                    note = note,
                    locator = anchor,
                )
                messageValue.value = "标注已添加"
                saved(true)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                messageValue.value = "标注未保存，请重试"
                saved(false)
            }
        }
    }

    fun updateHighlightNote(markId: Long, note: String?, saved: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                highlightRepository.updateNote(markId, note)
                saved(true)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                saved(false)
            }
        }
    }

    fun jumpToHighlight(highlight: Highlight) {
        val ready = stateValue.value as? EpubReaderState.Ready ?: return
        val target = highlight.locator
        if (target?.revision == ready.original.revision && target.epub != null) {
            jump(requireNotNull(target.epub))
        } else {
            messageValue.value = "此标注属于其他图书版本，原标注已保留"
        }
    }

    fun removeHighlight(markId: Long) = operation { highlightRepository.remove(markId) }

    fun jumpToBookmark(bookmark: Bookmark) {
        val ready = stateValue.value as? EpubReaderState.Ready ?: return
        val locator = bookmark.locator
        val target = locator?.epub
        if (locator?.revision != ready.original.revision || target == null) {
            messageValue.value = "此书签属于其他图书版本，原书签和备注已保留"
        } else {
            jump(target)
        }
    }

    fun updateBookmarkNote(bookmarkId: Long, note: String?, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                marks.updateNote(id, bookmarkId, note)
                messageValue.value = "书签备注已保存"
                onComplete(true)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                messageValue.value = error.message ?: "备注暂未保存，请重试"
                onComplete(false)
            }
        }
    }

    fun removeBookmark(id: Long) = operation { marks.remove(id) }
    fun export(uri: String) = operation {
        publications.exportOriginal(id, uri)
        messageValue.value = "图书原件已导出（不含阅读位置和标注）"
    }
    fun updateSettings(value: ReaderSettings) = operation { preferences.updateFor(id, value) }

    fun updateAutoTurnInterval(seconds: Int) = operation { preferences.updateAutoTurnInterval(seconds) }
    fun clearMessage() {
        messageValue.value = null
    }
    private fun operation(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                messageValue.value = error.message ?: "操作失败，请重试"
            }
        }
    }
    override fun onCleared() {
        onPause()
        (stateValue.value as? EpubReaderState.Ready)?.session?.close()
        super.onCleared()
    }
}
