package io.shenread.feature.reader

import io.shenread.core.model.book.BookSearchQuery
import io.shenread.core.model.book.BookSearchResult

internal data class BookSearchUiState(
    val query: BookSearchQuery = BookSearchQuery(),
    val result: BookSearchResult = BookSearchResult(),
    val searching: Boolean = false,
    val cancelled: Boolean = false,
    val selectedHitId: String? = null,
    val searchId: Long = 0,
)
