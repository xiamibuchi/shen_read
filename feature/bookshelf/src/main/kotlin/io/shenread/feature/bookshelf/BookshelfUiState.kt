package io.shenread.feature.bookshelf

import io.shenread.core.model.book.BookSummary

/**
 * 书架 UI 状态。
 *
 * 用密封接口而非 `data class(isLoading, books, error)`：
 * 后者可以表达出「loading=true 且 error!=null 且 books 非空」这类非法组合，
 * 而 Compose 里 when 分支无法穷举，最终表现为渲染出矛盾的界面。
 */
sealed interface BookshelfUiState {
    data object Loading : BookshelfUiState

    data class Success(val books: List<BookSummary>) : BookshelfUiState

    data object Empty : BookshelfUiState

    data class Error(val message: String, val cause: Throwable? = null) : BookshelfUiState
}
