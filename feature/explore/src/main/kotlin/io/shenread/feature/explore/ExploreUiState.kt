package io.shenread.feature.explore

import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.ExploreKinds
import io.shenread.core.model.source.SearchResult

sealed interface ExploreUiState {
    data object Loading : ExploreUiState
    data object NoSource : ExploreUiState
    data class Failed(val message: String) : ExploreUiState
    data class Ready(
        val sources: List<BookSource>,
        val expandedSource: String? = null,
        val kinds: ExploreKinds = ExploreKinds(),
        val isLoading: Boolean = false,
        val error: String? = null,
        val actionRunning: Boolean = false,
    ) : ExploreUiState {
        val source: BookSource? get() = sources.firstOrNull { it.url == expandedSource }
    }
}

data class ExploreBooksUiState(
    val title: String,
    val groupUrl: String,
    val filters: ExploreKinds = ExploreKinds(),
    val filteredUrl: String = groupUrl,
    val source: BookSource? = null,
    val items: List<SearchResult> = emptyList(),
    val page: Int = 0,
    val hasMore: Boolean = true,
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val error: String? = null,
    val loadMoreError: String? = null,
    val addedBooks: Set<String> = emptySet(),
    val addingBooks: Set<String> = emptySet(),
    val message: String? = null,
    val isPrivate: Boolean = false,
)
