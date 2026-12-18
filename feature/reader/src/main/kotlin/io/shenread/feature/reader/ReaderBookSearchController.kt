package io.shenread.feature.reader

import android.content.Context
import io.shenread.core.domain.usecase.SearchBookUseCase
import io.shenread.core.model.book.*
import io.shenread.feature.reader.aloud.ReadAloudService
import io.shenread.feature.reader.aloud.ReadAloudStateHolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Reader navigation remains with the host, so search never writes a provisional position. */
internal interface ReaderBookSearchHost {
    val active: Boolean
    fun content(): ChapterContent?
    fun locator(): ReadingLocator?
    fun cancelNavigation()
    fun navigate(action: suspend (Long) -> Unit)
    fun isCurrent(ticket: Long): Boolean
    fun request(hit: BookSearchHit, ticket: Long)
    suspend fun restore(locator: ReadingLocator, ticket: Long)
    fun message(text: String)
}

/** Owns search UI, validation, return location and explicit downloads across one reader lifetime. */
internal class ReaderBookSearchController(
    scope: CoroutineScope,
    private val bookId: BookId,
    private val searchBook: SearchBookUseCase,
    private val context: Context,
    private val host: ReaderBookSearchHost,
    downloads: () -> BookSearchDownloads,
) {
    private val search = BookSearchController(scope) { query -> searchBook(bookId, query) }
    val state = search.state
    val visible = search.visible
    private val anchorState = MutableStateFlow<ReadingLocator?>(null)
    val anchor = anchorState.asStateFlow()
    private val hitState = MutableStateFlow<BookSearchHit?>(null)
    val hit = hitState.asStateFlow()
    private val returnState = MutableStateFlow(false)
    val canReturn = returnState.asStateFlow()
    private var origin: ReadingLocator? = null
    private val downloadState = MutableStateFlow(BookSearchDownloadState())
    val download = downloadState.asStateFlow()
    private var cacheChanged = false
    private val downloadSession = lazy {
        downloads().open(scope, bookId, { downloadState.value = it }) {
            if (visible.value && host.active) search.update(state.value.query) else cacheChanged = true
        }
    }

    fun open() {
        val content = host.content() ?: return
        if (content.body !is ChapterBody.Text) return
        val query = state.value.query
        val chapterChanged = query.chapterIndex != null && query.chapterIndex != content.chapter.index
        if (cacheChanged || chapterChanged) {
            cacheChanged = false
            search.update(if (chapterChanged) query.copy(chapterIndex = content.chapter.index) else query)
        }
        search.open()
    }

    fun update(query: BookSearchQuery) {
        host.cancelNavigation()
        search.update(query)
        if (downloadState.value.running) search.cancel()
    }

    fun cancel() {
        host.cancelNavigation()
        search.cancel()
    }

    fun close() {
        host.cancelNavigation()
        search.close()
    }

    fun nextPage() = search.nextPage()
    fun step(forward: Boolean) = search.step(forward, ::openHit)

    fun startDownload() {
        val content = host.content()
        if (content?.isLocal != false || content.body !is ChapterBody.Text ||
            state.value.query.text.isBlank() || downloadState.value.running
        ) {
            return
        }
        if (state.value.query.chapterIndex != null) {
            search.update(state.value.query.copy(chapterIndex = null))
        }
        search.cancel()
        downloadSession.value.start()
    }

    fun cancelDownload() {
        if (downloadSession.isInitialized()) downloadSession.value.cancel()
    }

    @Suppress("TooGenericExceptionCaught") // UI boundary; validation cancellation is never a search failure.
    fun openHit(selected: BookSearchHit) {
        if (!host.active) return
        host.navigate { ticket ->
            try {
                val valid = searchBook.validate(bookId, selected)
                if (!host.isCurrent(ticket) || !host.active) return@navigate
                if (!valid) {
                    host.message("此搜索结果已过期，请重新搜索")
                    search.invalidate()
                    return@navigate
                }
                if (origin == null) {
                    origin = host.locator()
                    returnState.value = origin != null
                }
                stopSpeech()
                anchorState.value = selected.locator
                hitState.value = selected
                host.request(selected, ticket)
                search.select(selected)
                search.close()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                host.message(error.message ?: "搜索结果暂时无法打开，请重试")
            }
        }
    }

    fun returnToReading() {
        val original = origin ?: return
        origin = null
        returnState.value = false
        clearHighlight()
        host.navigate { ticket -> host.restore(original, ticket) }
    }

    fun clearHighlight() {
        anchorState.value = null
    }

    fun invalidate() {
        search.invalidate()
        clearHighlight()
    }

    fun resetNavigation() {
        invalidate()
        cancelDownload()
        origin = null
        returnState.value = false
    }

    fun accepts(content: ChapterContent, selected: BookSearchHit?): Boolean {
        if (selected == null) return true
        val sourceMatches = content.revision == selected.locator.revision &&
            content.sourceKey == selected.locator.sourceKey &&
            selected.locator.chapterUrl?.let { it == content.chapter.url } != false
        if (sourceMatches) return true
        invalidate()
        host.message("正文已变化，请重新搜索")
        return false
    }

    fun displayOffset(content: ChapterContent, offset: Long, selected: BookSearchHit?): Int {
        val original = (offset - content.windowOffset).coerceIn(0, content.originalText.length.toLong()).toInt()
        return selected?.displayStartInChapter?.let {
            (it - content.windowOffset).coerceIn(0, content.text.length.toLong()).toInt()
        } ?: content.offsetMap.toDisplay(original)
    }

    private fun stopSpeech() {
        val speech = ReadAloudStateHolder.state.value
        if (speech.bookId == bookId.value && !speech.isPreview && (speech.isPlaying || speech.isPaused)) {
            ReadAloudService.stop(context)
        }
    }
}
