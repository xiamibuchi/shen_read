package io.shenread.feature.reader

import io.shenread.core.contracts.source.SourceHttpException
import io.shenread.core.model.book.BookChapter

/**
 * 阅读器 UI 状态。
 *
 * 注意页码**不在**状态里：页码是自绘控件的内部状态，由控件回调上报，
 * ViewModel 只负责据此持久化进度。
 * 把页码放进 UiState 会导致每次翻页都触发 Compose 重组，
 * 而翻页是 60fps 敏感路径，必须避免。
 */
sealed interface ReaderUiState {

    data object Loading : ReaderUiState

    data class Reading(
        val chapter: BookChapter,
        val chapterCount: Int,
        val content: String,
        /** 由「上一章」进入时停在末页，由「下一章」进入时停在首页。 */
        val startAtLastPage: Boolean = false,
        /** 书签跳转：进入后定位到该页（0 基）；null 表示从头开始。 */
        val startAtOffset: Int? = null,
        val document: io.shenread.core.model.book.ChapterContent? = null,
        /** A successful navigation must be applied even when its text and requested offset are unchanged. */
        val navigationId: Long = 0,
    ) : ReaderUiState

    data class Error(val message: String, val canRetry: Boolean = true) : ReaderUiState
}

internal sealed interface ReaderDirectoryState {
    data object Loading : ReaderDirectoryState
    data object Ready : ReaderDirectoryState
    data class Failed(val message: String) : ReaderDirectoryState

    companion object {
        fun failure(error: Throwable): Failed = Failed(
            if ((error as? SourceHttpException)?.statusCode == HTTP_FORBIDDEN) {
                "目录请求被书源站点拒绝（HTTP 403），请重试或换源。"
            } else {
                error.message?.takeIf { it.isNotBlank() }?.let { "目录加载失败：$it" } ?: "目录加载失败，请重试"
            },
        )

        private const val HTTP_FORBIDDEN = 403
    }
}
