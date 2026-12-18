package io.shenread.core.comic

/** A bounded slice of a page used by Webtoon rendering. */
data class ComicWebtoonBand(
    val index: Int,
    val pageIndex: Int,
    val pageOffsetPx: Int,
    val documentOffsetPx: Long,
    val heightPx: Int,
) {
    init {
        require(index >= 0) { "index must not be negative" }
        require(pageIndex >= 0) { "pageIndex must not be negative" }
        require(pageOffsetPx >= 0) { "pageOffsetPx must not be negative" }
        require(documentOffsetPx >= 0) { "documentOffsetPx must not be negative" }
        require(heightPx > 0) { "heightPx must be positive" }
    }
}

/**
 * Stable index for a Webtoon chapter. Only geometry is stored here; bitmap data remains lazy.
 */
class ComicWebtoonIndex private constructor(val bands: List<ComicWebtoonBand>) {
    init {
        require(bands.isNotEmpty()) { "a Webtoon index must contain at least one band" }
    }

    fun bandAt(documentOffsetPx: Long): ComicWebtoonBand {
        require(documentOffsetPx >= 0) { "documentOffsetPx must not be negative" }
        return bands.lastOrNull { it.documentOffsetPx <= documentOffsetPx } ?: bands.first()
    }

    companion object {
        /** Splits known page heights without ever concatenating the whole chapter bitmap. */
        fun fromPageHeights(pageHeights: List<Int>, bandHeightPx: Int = 2048): ComicWebtoonIndex {
            require(pageHeights.isNotEmpty()) { "pageHeights must not be empty" }
            require(pageHeights.all { it > 0 }) { "page heights must be positive" }
            require(bandHeightPx > 0) { "bandHeightPx must be positive" }
            val bands = buildList {
                var index = 0
                var documentOffset = 0L
                pageHeights.forEachIndexed { pageIndex, pageHeight ->
                    var pageOffset = 0
                    while (pageOffset < pageHeight) {
                        val height = minOf(bandHeightPx, pageHeight - pageOffset)
                        add(ComicWebtoonBand(index++, pageIndex, pageOffset, documentOffset, height))
                        pageOffset += height
                        documentOffset += height
                    }
                }
            }
            return ComicWebtoonIndex(bands)
        }
    }
}
