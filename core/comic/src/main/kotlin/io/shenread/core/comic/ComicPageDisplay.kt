package io.shenread.core.comic

/** Source-page numbers remain stable when the number of reading screens changes. */
data class ComicPageDisplay(
    val progress: ComicProgress,
    val visiblePages: List<Int>,
    val sourcePageCount: Int,
    val stepIndex: Int,
    val stepCount: Int,
    val part: ComicPagePart,
) {
    val canPrevious: Boolean get() = stepIndex > 0
    val canNext: Boolean get() = stepIndex + 1 < stepCount
    val pageLabel: String get() {
        val first = visiblePages.min() + 1
        val last = visiblePages.max() + 1
        val range = if (first == last) "$first" else "$first–$last"
        val half = when (part) {
            ComicPagePart.LEFT -> " · 左半"
            ComicPagePart.RIGHT -> " · 右半"
            ComicPagePart.WHOLE -> ""
        }
        return "$range/$sourcePageCount 页$half"
    }
}
