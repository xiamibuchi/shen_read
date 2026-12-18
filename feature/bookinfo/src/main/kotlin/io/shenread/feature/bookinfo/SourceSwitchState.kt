package io.shenread.feature.bookinfo

import io.shenread.core.model.source.SearchHit

/** 换源面板状态。 */
sealed interface SourceSwitchState {
    data object Idle : SourceSwitchState

    data object Loading : SourceSwitchState

    data class Ready(val alternatives: List<SearchHit>) : SourceSwitchState

    /** 其它源里没找到同一本书 —— 与「搜索失败」要分开提示。 */
    data object Empty : SourceSwitchState

    data class Error(val message: String) : SourceSwitchState
}
