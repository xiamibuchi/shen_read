package io.shenread.core.comic

/** Multipliers are relative to the readable fit: long strips fit width, ordinary pages fit inside. */
object ComicZoomPolicy {
    const val MIN = 1f
    const val MAX = 4f
    const val DOUBLE_TAP = 2.5f
    const val FIT_TOLERANCE = 1.01f
    const val LONG_PAGE_RATIO = .35f

    fun isZoomed(scale: Float): Boolean = scale > FIT_TOLERANCE
    fun doubleTapTarget(scale: Float): Float = if (isZoomed(scale)) MIN else DOUBLE_TAP
    fun fitWidth(width: Int, height: Int): Boolean =
        width > 0 && height > 0 && width.toFloat() / height < LONG_PAGE_RATIO
}

/** The zoomed page owns the entire gesture, including movement that reaches its edge. */
fun comicZoomedMainOffset(offset: Int, extent: Int, viewport: Int): Int =
    offset.coerceIn(0, (extent - viewport).coerceAtLeast(0))
