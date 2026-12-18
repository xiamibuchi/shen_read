package io.shenread.feature.bookinfo

import io.shenread.core.model.book.Book

/**
 * 书籍详情 UI 状态。
 *
 * `Deleted` 是独立状态而非 `Error`：书被删除不是错误，UI 应该返回书架而不是显示错误页。
 */
sealed interface BookInfoUiState {
    data object Loading : BookInfoUiState

    data class Success(val book: Book) : BookInfoUiState

    /** 书不在库里（被删除或从未加入书架）。 */
    data object Deleted : BookInfoUiState

    data class Error(val message: String, val cause: Throwable? = null) : BookInfoUiState
}
