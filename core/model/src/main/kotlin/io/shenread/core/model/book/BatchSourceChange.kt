package io.shenread.core.model.book

enum class BatchSourceStatus { MATCHED, NOT_FOUND, SKIPPED, FAILED }

data class BatchSourceCandidate(val hit: io.shenread.core.model.source.SearchHit)

data class BatchSourcePreviewItem(
    val book: BookSummary,
    val candidates: List<BatchSourceCandidate> = emptyList(),
    val selectedCandidate: Int = 0,
    val status: BatchSourceStatus = BatchSourceStatus.NOT_FOUND,
) {
    val selected: BatchSourceCandidate? get() = candidates.getOrNull(selectedCandidate)
}

data class BatchSourcePreview(val items: List<BatchSourcePreviewItem>, val pendingOnly: Boolean = false) {
    val matchedCount get() = items.count { it.status == BatchSourceStatus.MATCHED }
    val notFoundCount get() = items.count { it.status == BatchSourceStatus.NOT_FOUND }
    val skippedCount get() = items.count { it.status == BatchSourceStatus.SKIPPED }
}
