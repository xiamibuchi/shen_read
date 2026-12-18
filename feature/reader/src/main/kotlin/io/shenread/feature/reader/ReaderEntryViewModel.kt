package io.shenread.feature.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.common.performance.readerStartupWork
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.data.repository.PlaybackCoordinator
import io.shenread.core.model.book.BookId
import io.shenread.feature.reader.navigation.ReaderRoute
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Resolve the renderer without constructing the text reader for an EPUB. */
@HiltViewModel
class ReaderEntryViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val books: BookRepository,
    private val sourceEvents: io.shenread.core.contracts.source.SourceEvents,
    private val addToShelf: io.shenread.core.domain.usecase.AddBookToShelfUseCase,
    private val playback: PlaybackCoordinator,
) : ViewModel() {
    internal fun pageTurnControls() = ReaderPageTurnControls(
        onStart = playback::beginAutoTurn,
        onStop = playback::endAutoTurn,
    )

    private val route = savedStateHandle.toRoute<ReaderRoute>()
    private val opening = readerStartupWork.begin()
    val book = books.observeBook(BookId(route.bookId))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val bookId = BookId(route.bookId)
    val onShelf = books.observeShelfMembership(bookId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val shelfError = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val changingShelf = kotlinx.coroutines.flow.MutableStateFlow(false)

    // Repository implementations may fail through database or storage APIs; the UI reports either failure.
    @Suppress("TooGenericExceptionCaught")
    fun toggleShelf() {
        val value = onShelf.value ?: return
        if (changingShelf.value) return
        changingShelf.value = true
        viewModelScope.launch {
            try {
                if (value) {
                    books.setShelfMembership(
                        bookId,
                        false,
                    )
                } else {
                    addToShelf(requireNotNull(books.getBook(bookId)))
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                shelfError.value = error.message ?: "书架操作失败，请重试"
            } finally {
                changingShelf.value = false
            }
        }
    }

    init {
        sourceEvents.enqueue(bookId, "startRead", route.chapterIndex.takeIf { it >= 0 })
    }

    val hasCustomButton = book.map { sourceEvents.hasCustomButton(bookId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    @Suppress("TooGenericExceptionCaught") // Operation boundary; cancellation propagates.
    fun customButton(longClick: Boolean = false) {
        viewModelScope.launch {
            try {
                sourceEvents.dispatch(bookId, if (longClick) "longClickCustomButton" else "clickCustomButton")
            } catch (
                error: kotlinx.coroutines.CancellationException,
            ) {
                throw error
            } catch (error: Exception) {
                shelfError.value = "书源按钮执行失败：${error.message}"
            }
        }
    }

    fun ready() = opening.close()

    @Suppress("TooGenericExceptionCaught") // Source errors are visible without closing the reader.
    fun sourceEvent(event: String, result: String) {
        viewModelScope.launch {
            try {
                sourceEvents.dispatch(bookId, event, result = result)
            } catch (
                error: kotlinx.coroutines.CancellationException,
            ) {
                throw error
            } catch (error: Exception) {
                shelfError.value = "书源事件执行失败：${error.message}"
            }
        }
    }

    override fun onCleared() {
        opening.close()
        sourceEvents.enqueue(bookId, "endRead")
        super.onCleared()
    }
}

internal data class ReaderShelfAction(val onShelf: Boolean?, val busy: Boolean, val toggle: () -> Unit)
internal val LocalReaderShelfAction = androidx.compose.runtime.staticCompositionLocalOf<ReaderShelfAction?> { null }

internal data class ReaderSourceAction(val click: () -> Unit, val longClick: () -> Unit)
internal val LocalReaderSourceAction = androidx.compose.runtime.staticCompositionLocalOf<ReaderSourceAction?> { null }
internal val LocalReaderSourceEvent = androidx.compose.runtime.staticCompositionLocalOf<
    (
        String,
        String,
    ) -> Unit,
    > { { _, _ -> } }

internal val LocalReaderReady = androidx.compose.runtime.staticCompositionLocalOf<() -> Unit> { {} }
