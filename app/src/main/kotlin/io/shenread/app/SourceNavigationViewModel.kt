package io.shenread.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.BookSourcePurpose
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.data.source.SourceNavigationCommand
import io.shenread.core.data.source.SourceNavigationRequests
import io.shenread.core.domain.usecase.AddSearchHitToShelfUseCase
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SearchHit
import io.shenread.core.model.source.SearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

internal data class SourceBookPreview(
    val sources: List<BookSource> = emptyList(),
    val selected: String? = null,
    val book: SearchResult? = null,
    val busy: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
internal class SourceNavigationViewModel @Inject constructor(
    private val sources: BookSourceRepository,
    private val parser: SourceParser,
    private val add: AddSearchHitToShelfUseCase,
    private val requests: SourceNavigationRequests,
    private val browser: io.shenread.core.data.source.SourceBrowserRequests,
    private val findByUrl: io.shenread.core.domain.usecase.FindBookByUrlUseCase,
) : ViewModel() {
    private val mutable = MutableStateFlow(SourceBookPreview())
    val state = mutable.asStateFlow()
    private var task: Job? = null
    private var requestId: String? = null
    fun prepare(id: String, command: SourceNavigationCommand.AddBook) {
        requestId = id
        task?.cancel()
        mutable.value = SourceBookPreview(busy = true)
        task = viewModelScope.launch {
            attempt {
                val available = sources.observeAll().first()
                val preferred = findByUrl.candidates(command.url, command.sourceKey).firstOrNull()
                mutable.value = SourceBookPreview(available, preferred?.url)
                if (preferred == null) error("请先导入可读取此图书的书源")
                load(command, preferred)
            }
        }
    }
    fun select(command: SourceNavigationCommand.AddBook, source: BookSource) {
        task?.cancel()
        task = viewModelScope.launch { attempt { load(command, source) } }
    }
    private suspend fun load(command: SourceNavigationCommand.AddBook, source: BookSource) {
        mutable.value = mutable.value.copy(selected = source.url, busy = true, book = null, error = null)
        val rules = sources.resolveSource(source, BookSourcePurpose.BOOK_INFO)
        val book = requireNotNull(parser.bookInfo(rules, command.url)) { "书源未能识别此图书，请更换书源" }
        require(book.name.isNotBlank()) { "书源未提取到书名，请更换书源" }
        mutable.value = mutable.value.copy(book = book, busy = false)
    }
    fun confirm(read: Boolean) {
        val snapshot = mutable.value
        val book = snapshot.book ?: return
        val source = snapshot.sources.find { it.url == snapshot.selected } ?: return
        val id = requestId ?: return
        task = viewModelScope.launch {
            attempt {
                mutable.value = snapshot.copy(busy = true, error = null)
                val bookId = add(SearchHit(book, source.url, source.name, source.type))
                browser.page.value?.let { browser.finish(it.id, null) }
                requests.finish(id)
                requests.navigate(bookId.value, read)
            }
        }
    }
    fun cancel(id: String) {
        task?.cancel()
        requests.finish(id)
    }

    @Suppress("TooGenericExceptionCaught") // Source parsing errors are shown in the native preview.
    private suspend fun attempt(block: suspend () -> Unit) {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            mutable.value = mutable.value.copy(busy = false, error = error.message ?: "书源操作失败")
        }
    }
}
