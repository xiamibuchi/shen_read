package io.shenread.feature.explore

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.datastore.ExploreFavorite
import io.shenread.core.datastore.ExploreFavoritesStore
import io.shenread.core.domain.usecase.AddSearchHitToShelfUseCase
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.ExploreKinds
import io.shenread.core.model.source.SearchHit
import io.shenread.core.model.source.SearchResult
import io.shenread.feature.explore.navigation.ExploreBooksRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

/** A successful page advances the cursor; failed, duplicate and cancelled pages never skip content. */
@HiltViewModel
class ExploreBooksViewModel @Inject constructor(
    private val repository: BookSourceRepository,
    private val parser: SourceParser,
    private val addToShelf: AddSearchHitToShelfUseCase,
    savedState: SavedStateHandle,
    @IoDispatcher private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val prepareReading: io.shenread.core.domain.usecase.PrepareSearchHitForReadingUseCase,
    private val privacy: PrivacyRepository,
    private val favoritesStore: ExploreFavoritesStore? = null,
) : ViewModel() {
    private val route = ExploreBooksRoute(
        requireNotNull(savedState["sourceUrl"]),
        requireNotNull(savedState["title"]),
        requireNotNull(savedState["groupUrl"]),
    )
    val sourceUrl get() = route.sourceUrl
    private val favorite = ExploreFavorite(route.sourceUrl, route.title, route.groupUrl)
    val isFavorite = (favoritesStore?.favorites ?: flowOf(emptyList())).map { items ->
        items.any { it.sourceUrl == route.sourceUrl && it.groupUrl == route.groupUrl }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private val _uiState = MutableStateFlow(ExploreBooksUiState("", route.groupUrl))
    val uiState = _uiState.asStateFlow()
    private var loadJob: Job? = null
    private var active = true
    private var opening: Job? = null

    @Suppress("TooGenericExceptionCaught")
    fun setFavorite(enabled: Boolean) {
        if (_uiState.value.isPrivate || _uiState.value.source == null) return
        viewModelScope.launch {
            try {
                favoritesStore?.setFavorite(favorite, enabled)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update { it.copy(message = error.message ?: "保存常用分类失败，请重试") }
            }
        }
    }

    init {
        viewModelScope.launch {
            privacy.hiddenSources.collect { hidden ->
                if (route.sourceUrl in hidden) {
                    loadJob?.cancel()
                    opening?.cancel()
                    hideContent()
                } else if (_uiState.value.isPrivate && active) {
                    refresh()
                }
            }
        }
        refresh()
    }

    private fun hideContent() {
        _uiState.value = ExploreBooksUiState("", route.groupUrl, isLoading = false, isPrivate = true)
    }

    @Suppress("TooGenericExceptionCaught") // Operation boundary; cancellation propagates.
    fun filter(kind: io.shenread.core.model.source.ExploreKind, value: String? = null) {
        val source = _uiState.value.source ?: return
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
                val values = _uiState.value.filters.values + (kind.title to value.orEmpty())
                parser.storeExploreValues(source, values)
                if (!kind.action.isNullOrBlank()) parser.exploreAction(source, kind, value, values)
                val filters = parser.exploreFilters(source, route.groupUrl)
                _uiState.update { it.copy(filters = filters, filteredUrl = kind.url ?: it.filteredUrl) }
                refresh()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failed(true, error.message ?: "筛选失败，请重试")
            }
        }
    }

    fun refresh() {
        requestPage(true)
    }

    fun consumeMessage(message: String) {
        _uiState.update { if (it.message == message) it.copy(message = null) else it }
    }
    fun loadMore() {
        val state = _uiState.value
        if (state.hasMore && !state.isLoading && state.loadMoreError == null && state.error == null) requestPage(false)
    }
    fun retry() {
        requestPage(_uiState.value.error != null || _uiState.value.page == 0)
    }

    fun setActive(value: Boolean) {
        active = value
        if (!value) {
            loadJob?.cancel()
            _uiState.update { it.copy(isLoading = false, isRefreshing = false) }
        } else if (_uiState.value.page == 0 && _uiState.value.error == null && loadJob?.isActive != true) {
            refresh()
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException") // Timeouts become a retryable UI message.
    private fun requestPage(refresh: Boolean) {
        if (!active || (!refresh && loadJob?.isActive == true)) return
        loadJob?.cancel()
        val before = _uiState.value
        val page = if (refresh) 1 else before.page + 1
        _uiState.value = before.copy(isLoading = true, isRefreshing = refresh, error = null, loadMoreError = null)
        loadJob = viewModelScope.launch {
            try {
                if (route.sourceUrl in privacy.hiddenSources.first()) {
                    hideContent()
                    return@launch
                }
                _uiState.update { it.copy(title = route.title, isPrivate = false) }
                val (source, books) = withTimeout(TIMEOUT_MS) {
                    withContext(dispatcher) {
                        val source = resolvePageSource(before.source.takeUnless { refresh })
                        source to parser.explore(source, before.filteredUrl, page)
                    }
                }
                currentCoroutineContext().ensureActive()
                val existing = if (refresh) emptyList() else _uiState.value.items
                val merged = (existing + books.filter { it.bookUrl.isNotBlank() }).distinctBy { it.bookUrl }
                _uiState.update {
                    it.copy(
                        source = source,
                        items = merged,
                        page = page,
                        hasMore = merged.size > existing.size,
                        isLoading = false,
                        isRefreshing = false,
                    )
                }
            } catch (error: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                failed(refresh, "加载超时，请重试")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                failed(refresh, error.message?.takeIf { it.isNotBlank() } ?: "加载失败，请重试或选择其他分类")
            }
        }
    }

    private suspend fun resolvePageSource(cached: BookSource?): BookSource {
        val source = cached ?: repository.getSource(route.sourceUrl)
            ?: error("书源已删除，请返回发现页选择其他书源")
        check(source.enabled && source.enabledExplore) { "书源已停用，请返回发现页选择其他书源" }
        check(!source.ruleExplore?.bookList.isNullOrBlank() || !source.ruleSearch?.bookList.isNullOrBlank()) {
            "该书源缺少可用的书单规则，请更新书源"
        }
        val filters = if (source.exploreScreen.isNullOrBlank()) {
            ExploreKinds()
        } else {
            parser.exploreFilters(source, route.groupUrl)
        }
        currentCoroutineContext().ensureActive()
        _uiState.update { if (it.isPrivate) it else it.copy(filters = filters) }
        return source
    }

    private fun failed(refresh: Boolean, message: String) {
        _uiState.update {
            it.copy(
                isLoading = false,
                isRefreshing = false,
                error = message.takeIf { refresh },
                loadMoreError = message.takeUnless { refresh },
            )
        }
    }

    private val _opened = kotlinx.coroutines.channels.Channel<io.shenread.core.model.book.BookId>(
        kotlinx.coroutines.channels.Channel.BUFFERED,
    )
    val opened = _opened.receiveAsFlow()

    @Suppress("TooGenericExceptionCaught") // Repository failures vary; cancellation still propagates.
    fun openDetails(book: SearchResult) {
        val source = _uiState.value.source ?: return
        if (opening?.isActive == true) return
        opening = viewModelScope.launch {
            try {
                _opened.send(prepareReading(SearchHit(book, source.url, source.name, source.type)))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _uiState.update { it.copy(message = error.message ?: "打开详情失败，请重试") }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun addBook(book: SearchResult) {
        val state = _uiState.value
        val source = state.source ?: return
        if (book.bookUrl in state.addingBooks || book.bookUrl in state.addedBooks) return
        _uiState.update { it.copy(addingBooks = it.addingBooks + book.bookUrl, message = null) }
        viewModelScope.launch {
            try {
                withContext(dispatcher) { addToShelf(SearchHit(book, source.url, source.name, source.type)) }
                _uiState.update { it.copy(addedBooks = it.addedBooks + book.bookUrl) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _uiState.update { it.copy(message = error.message ?: "加入书架失败，请重试") }
            } finally {
                _uiState.update { it.copy(addingBooks = it.addingBooks - book.bookUrl) }
            }
        }
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L
    }
}
