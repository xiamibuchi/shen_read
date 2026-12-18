package io.shenread.core.model.source

/**
 * 一条搜索结果，带上它来自哪个书源。
 *
 * 书源是「哪里能读到这本书」的载体，所以结果必须携带 sourceUrl ——
 * 加入书架时 `Book.origin` 就取它，否则之后取正文找不到对应规则。
 */
data class SearchHit(val result: SearchResult, val sourceUrl: String, val sourceName: String, val sourceType: Int = 0) {
    val type get() = result.effectiveType(sourceType)
}

/** A visible work preserves every selectable source. */
data class AggregatedSearchHit(val key: String, val sources: List<SearchHit>) {
    val representative: SearchHit get() = sources.first()
}

/** 单个书源的搜索结局，用于 UI 展示「哪些源失败了」而不是整体失败。 */
data class SourceSearchResult(
    val sourceUrl: String,
    val sourceName: String,
    val hits: List<SearchResult> = emptyList(),
    val error: String? = null,
    val sourceType: Int = 0,
) {
    val isSuccess: Boolean get() = error == null
}
