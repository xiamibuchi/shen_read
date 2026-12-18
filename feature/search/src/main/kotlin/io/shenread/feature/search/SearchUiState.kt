package io.shenread.feature.search

import io.shenread.core.model.source.AggregatedSearchHit
import io.shenread.core.model.source.SourceSearchResult

/**
 * 搜索页 UI 状态。
 *
 * `Results` 单独携带「失败源数量」：多源搜索里个别源挂掉是常态，
 * 用户需要看到「5 个源失败」而不是一个笼统的错误页。
 */
sealed interface SearchUiState {

    /** 还没搜过，显示引导。 */
    data object Idle : SearchUiState

    data class Searching(val completed: Int, val total: Int, val failed: Int = 0) : SearchUiState

    data class Results(
        val hits: List<AggregatedSearchHit>,
        val failedSources: Int,
        val totalSources: Int,
        val completedSources: Int = totalSources,
        val failures: List<SourceSearchResult> = emptyList(),
    ) : SearchUiState {
        val isPartial: Boolean get() = failedSources > 0
        val isSearching: Boolean get() = completedSources < totalSources
    }

    /** 没有可用书源 —— 与「搜不到」是两回事，提示要分开。 */
    data object NoSource : SearchUiState

    data class Empty(val failedSources: Int, val totalSources: Int, val failures: List<SourceSearchResult>) :
        SearchUiState

    data class Error(val message: String) : SearchUiState
}
