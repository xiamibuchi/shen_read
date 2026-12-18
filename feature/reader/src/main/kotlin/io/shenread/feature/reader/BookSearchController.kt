package io.shenread.feature.reader

import io.shenread.core.model.book.BookSearchCursor
import io.shenread.core.model.book.BookSearchHit
import io.shenread.core.model.book.BookSearchQuery
import io.shenread.core.model.book.BookSearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Owns debounce and cancellation; a late result can never replace a newer query. */
@Suppress("TooGenericExceptionCaught") // UI task boundary: preserve cancellation and report provider failures.
internal class BookSearchController(
    private val scope: CoroutineScope,
    private val search: (BookSearchQuery) -> Flow<BookSearchResult>,
) {
    private val value = MutableStateFlow(BookSearchUiState())
    val state = value.asStateFlow()
    private val shown = MutableStateFlow(false)
    val visible = shown.asStateFlow()
    private var job: Job? = null
    private var serial = 0L
    private val requestedCursors = mutableSetOf<BookSearchCursor>()

    fun open() {
        shown.value = true
        if (value.value.query.text.isNotBlank() && (value.value.cancelled || value.value.result.error != null)) {
            update(value.value.query)
        }
    }

    fun close() {
        shown.value = false
        cancel()
    }

    fun update(query: BookSearchQuery) {
        val current = value.value
        requestedCursors.clear()
        val freshQuery = query.copy(continuation = null)
        if (canReuseEmptyResult(current, freshQuery)) {
            job?.cancel()
            value.value = BookSearchUiState(query = freshQuery, result = current.result, searchId = ++serial)
        } else {
            load(freshQuery)
        }
    }

    /** Extending a literal cannot match when its prefix was absent from every chapter. */
    private fun canReuseEmptyResult(current: BookSearchUiState, query: BookSearchQuery): Boolean {
        val previous = current.query
        val result = current.result
        val complete = !current.searching && !current.cancelled && result.finished && result.error == null &&
            !result.limited && result.nextCursor == null && result.skippedChapters == 0 &&
            result.totalChapters > 0 && result.scannedChapters >= result.totalChapters
        return complete && result.hits.isEmpty() && previous.text.isNotBlank() &&
            query.text.length in (previous.text.length + 1)..BookSearchQuery.MAX_LENGTH &&
            query.text.startsWith(previous.text) && query.matchCase == previous.matchCase &&
            query.chapterIndex == previous.chapterIndex
    }

    fun nextPage(onReady: ((BookSearchHit) -> Unit)? = null) {
        val current = value.value
        val cursor = current.result.nextCursor ?: return
        if (current.searching || current.cancelled || !current.result.finished || current.result.error != null ||
            !requestedCursors.add(cursor)
        ) {
            return
        }
        load(current.query.copy(continuation = cursor), current.result) {
            it.firstOrNull()?.let { hit -> onReady?.invoke(hit) }
        }
    }

    fun select(hit: BookSearchHit) {
        if (value.value.result.hits.any { it.id == hit.id }) value.value = value.value.copy(selectedHitId = hit.id)
    }

    fun step(forward: Boolean, open: (BookSearchHit) -> Unit) {
        val current = value.value
        val index = current.result.hits.indexOfFirst { it.id == current.selectedHitId }
        if (index < 0) return
        val adjacent = current.result.hits.getOrNull(index + if (forward) 1 else -1)
        if (adjacent != null) {
            open(adjacent)
        } else if (forward && current.result.nextCursor != null) {
            shown.value = true
            nextPage(open)
        }
    }

    private fun load(
        query: BookSearchQuery,
        previous: BookSearchResult? = null,
        onReady: ((List<BookSearchHit>) -> Unit)? = null,
    ) {
        job?.cancel()
        val ticket = ++serial
        val existing = previous?.hits.orEmpty()
        val existingIds = existing.mapTo(mutableSetOf()) { it.id }
        value.value = BookSearchUiState(
            query = query.copy(continuation = null),
            result = previous?.copy(finished = false, nextCursor = null) ?: BookSearchResult(),
            searching = query.text.isNotBlank(),
            selectedHitId = value.value.selectedHitId.takeIf { previous != null },
            searchId = if (previous == null) ticket else value.value.searchId,
        )
        if (query.text.isBlank()) return
        job = scope.launch {
            try {
                if (previous == null) delay(DEBOUNCE_MS)
                search(query).collect { result ->
                    if (ticket == serial) {
                        val fresh = result.hits.distinctBy { it.id }.filterNot { it.id in existingIds }
                        val repeatedCursor = result.nextCursor?.let { it in requestedCursors } == true
                        val combined = result.copy(
                            hits = existing + fresh,
                            scannedChapters = maxOf(previous?.scannedChapters ?: 0, result.scannedChapters),
                            nextCursor = result.nextCursor.takeUnless { repeatedCursor },
                            error = result.error ?: "搜索进度未更新，请重新搜索".takeIf { repeatedCursor },
                        )
                        value.value = value.value.copy(result = combined, searching = !result.finished)
                        if (result.finished && combined.error == null) onReady?.invoke(fresh)
                    }
                }
                if (ticket == serial) value.value = value.value.copy(searching = false)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (ticket == serial) {
                    value.value = value.value.copy(
                        searching = false,
                        result = value.value.result.copy(finished = true, error = error.message ?: "搜索失败，请重试"),
                    )
                }
            }
        }
    }

    fun cancel() {
        job?.cancel()
        serial++
        value.value = value.value.copy(searching = false, cancelled = value.value.cancelled || value.value.searching)
    }

    fun invalidate() {
        close()
        requestedCursors.clear()
        value.value = BookSearchUiState(
            query = value.value.query.copy(continuation = null),
            result = BookSearchResult(finished = true, error = "正文或规则已变化，请重新搜索"),
        )
    }

    private companion object {
        const val DEBOUNCE_MS = 300L
    }
}
