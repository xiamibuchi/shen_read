package io.shenread.core.comic

/**
 * A portable comic locator. For normal pages, [itemIndex] is the page index and [offsetPx]
 * is the legacy scroll position inside that source page. [viewport] holds portable image
 * coordinates and an optional explicit split half; layout screen and strip-band indices are never persisted.
 */
data class ComicProgress(
    val chapterIndex: Int,
    val itemIndex: Int,
    val offsetPx: Int = 0,
    val documentOffsetPx: Long? = null,
    val sourceRevision: String? = null,
    val viewport: io.shenread.core.model.book.PageViewport? = null,
) {
    init {
        require(chapterIndex >= 0) { "chapterIndex must not be negative" }
        require(itemIndex >= 0) { "itemIndex must not be negative" }
        require(offsetPx >= 0) { "offsetPx must not be negative" }
        require(documentOffsetPx == null || documentOffsetPx >= 0) {
            "documentOffsetPx must not be negative"
        }
    }
}

fun ComicProgress.bounded(pageCount: Int): ComicProgress {
    require(pageCount > 0)
    val index = itemIndex.coerceIn(0, pageCount - 1)
    return if (index == itemIndex) this else copy(itemIndex = index, offsetPx = 0, viewport = null)
}
