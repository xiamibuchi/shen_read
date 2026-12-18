package io.shenread.feature.source

import io.shenread.core.contracts.repository.BookSourceState

/** 书源管理页状态。 */
sealed interface SourceUiState {
    data object Loading : SourceUiState

    data class Failed(val message: String) : SourceUiState

    data class Ready(val sources: List<BookSourceState>) : SourceUiState {
        val enabledCount: Int get() = sources.count { it.enabled }
        val isEmpty: Boolean get() = sources.isEmpty()
    }
}

/** 一次性事件：导入结果、错误提示。 */
sealed interface SourceEvent {
    data class Imported(val imported: Int, val skipped: Int, val failures: List<String>) : SourceEvent

    data class Message(val text: String) : SourceEvent
}
