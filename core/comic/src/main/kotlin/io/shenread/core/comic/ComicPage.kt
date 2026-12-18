package io.shenread.core.comic

/** Stable page identity plus optional dimensions discovered by the decoder. */
data class ComicPage(
    val id: String,
    val source: String,
    val widthPx: Int? = null,
    val heightPx: Int? = null,
    val byteSize: Long? = null,
    val part: ComicPagePart = ComicPagePart.WHOLE,
) {
    init {
        require(id.isNotBlank()) { "page id must not be blank" }
        require(source.isNotBlank()) { "page source must not be blank" }
        require(widthPx == null || widthPx > 0) { "widthPx must be positive" }
        require(heightPx == null || heightPx > 0) { "heightPx must be positive" }
        require(byteSize == null || byteSize >= 0) { "byteSize must not be negative" }
    }
}
