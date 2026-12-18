package io.shenread.core.comic

/** The bounded loading window around the currently visible page or strip band. */
data class ComicPrefetchPolicy(val ahead: Int = 2, val behind: Int = 1, val maxConcurrent: Int = 2) {
    init {
        require(ahead >= 0) { "ahead must not be negative" }
        require(behind >= 0) { "behind must not be negative" }
        require(maxConcurrent > 0) { "maxConcurrent must be positive" }
    }

    fun window(centerIndex: Int, itemCount: Int): IntRange {
        require(itemCount > 0) { "itemCount must be positive" }
        require(centerIndex in 0 until itemCount) { "centerIndex is outside the item range" }
        return (centerIndex - behind).coerceAtLeast(0)..(centerIndex + ahead).coerceAtMost(itemCount - 1)
    }
}
