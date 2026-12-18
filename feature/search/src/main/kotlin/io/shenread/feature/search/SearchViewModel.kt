package io.shenread.feature.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.domain.usecase.AddSearchHitToShelfUseCase
import io.shenread.core.domain.usecase.FindBookByUrlUseCase
import io.shenread.core.domain.usecase.SearchBooksUseCase
import io.shenread.core.domain.usecase.SearchSourceCandidates
import io.shenread.core.domain.usecase.aggregateSearchHits
import io.shenread.core.model.source.SearchHit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val searchBooks: SearchBooksUseCase,
    private val addSearchHit: AddSearchHitToShelfUseCase,
    private val findByUrl: FindBookByUrlUseCase,
    private val prepareReading: io.shenread.core.domain.usecase.PrepareSearchHitForReadingUseCase,
    private val sourceCandidates: SearchSourceCandidates,
    privacy: PrivacyRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private val _keyword = MutableStateFlow("")
    val keyword: StateFlow<String> = _keyword.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    fun consumeMessage() {
        _message.value = null
    }

    /** 已加入书架的书（按 bookUrl），用于把按钮变成「已在书架」。 */
    private val _addedBooks = MutableStateFlow<Set<String>>(emptySet())
    val addedBooks: StateFlow<Set<String>> = _addedBooks.asStateFlow()

    /** 只保留最后一次搜索，避免旧结果覆盖新结果。 */
    private var searchJob: Job? = null
    private var opening: Job? = null

    init {
        viewModelScope.launch {
            var previous: Set<String>? = null
            privacy.hiddenSources.collect { hidden ->
                val old = previous
                previous = hidden
                if (old != null && hidden.any { it !in old }) {
                    searchJob?.cancel()
                    opening?.cancel()
                    _uiState.value = SearchUiState.Idle
                    _addedBooks.value = emptySet()
                    _message.value = null
                }
            }
        }
    }

    fun onKeywordChanged(value: String) {
        _keyword.value = value
    }

    fun search() {
        val query = _keyword.value.trim()
        if (query.isEmpty()) return

        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _uiState.value = SearchUiState.Searching(0, 0)
            try {
                if (query.startsWith("http://", true) || query.startsWith("https://", true)) {
                    val hits = aggregateSearchHits(findByUrl(query))
                    _uiState.value = SearchUiState.Results(hits, 0, hits.sumOf { it.sources.size })
                    return@launch
                }
                searchBooks.progressive(query).collect { progress ->
                    _uiState.value = when {
                        progress.total == 0 -> SearchUiState.NoSource

                        progress.hits.isNotEmpty() -> SearchUiState.Results(
                            progress.hits,
                            progress.failed,
                            progress.total,
                            progress.completed,
                            progress.sources.filterNot { it.isSuccess },
                        )

                        progress.completed < progress.total -> SearchUiState.Searching(
                            progress.completed,
                            progress.total,
                            progress.failed,
                        )

                        else -> SearchUiState.Empty(
                            progress.failed,
                            progress.total,
                            progress.sources.filterNot { it.isSuccess },
                        )
                    }
                }
            } catch (e: CancellationException) {
                // 取消必须透传：吞掉会让「退出页面后仍在搜索」
                throw e
            } catch (e: IllegalStateException) {
                // 书源链路是边界层，把底层可预期错误统一包成 IllegalStateException；
                // 这里接住并为 UI 提供可读信息，具体分类在 UseCase 里已经按源隔离开了
                _uiState.value = SearchUiState.Error(e.message ?: "搜索失败")
            }
        }
    }

    private val _opened = kotlinx.coroutines.channels.Channel<io.shenread.core.model.book.BookId>(
        kotlinx.coroutines.channels.Channel.BUFFERED,
    )
    val opened = _opened.receiveAsFlow()

    // Provider failures become a recoverable UI message at this boundary.
    @Suppress("TooGenericExceptionCaught")
    fun openDetails(hit: SearchHit) {
        if (opening?.isActive == true) return
        val candidates = (_uiState.value as? SearchUiState.Results)?.hits?.firstOrNull { group ->
            group.sources.any { it.sourceUrl == hit.sourceUrl && it.result.bookUrl == hit.result.bookUrl }
        }?.sources
        opening = viewModelScope.launch {
            try {
                val book = prepareReading(hit)
                if (candidates != null) sourceCandidates.put(book, candidates)
                _opened.send(book)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _message.value = "打开详情失败：${error.message ?: "请重试"}"
            }
        }
    }

    fun addToShelf(hit: SearchHit) {
        viewModelScope.launch {
            runCatching { addSearchHit(hit) }
                .onSuccess {
                    _addedBooks.value = _addedBooks.value + hit.result.bookUrl
                    _message.value = "已加入书架"
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    _message.value = "加入书架失败：${error.message ?: "请稍后重试"}"
                }
        }
    }
}
