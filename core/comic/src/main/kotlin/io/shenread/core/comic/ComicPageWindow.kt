package io.shenread.core.comic

import io.shenread.core.model.book.PageViewport
import kotlin.math.roundToInt

/** A bounded rendering window within one original page, never a persisted page number. */
data class ComicPageWindow(
    val topPx: Int,
    val heightPx: Int,
    val pageHeightPx: Int,
    val leftPx: Int = 0,
    val widthPx: Int = 0,
    val pageWidthPx: Int = 0,
) {
    val centreY: Float get() = (topPx + heightPx / 2f) / pageHeightPx
    val centreX: Float get() = if (pageWidthPx > 0) (leftPx + widthPx / 2f) / pageWidthPx else .5f
}

fun comicPageWindow(itemOffset: Int, itemHeight: Int, viewportHeight: Int): ComicPageWindow {
    val pageHeight = itemHeight.coerceAtLeast(1)
    val height = viewportHeight.coerceIn(1, pageHeight)
    return ComicPageWindow((-itemOffset).coerceIn(0, pageHeight - height), height, pageHeight)
}

/** Map a point in the rendered window back to the original page. */
fun ComicPageWindow.viewportAt(x: Float, y: Float): PageViewport {
    require(pageWidthPx > 0 && pageHeightPx > 0)
    return PageViewport(
        ((leftPx + x) / pageWidthPx).coerceIn(0f, 1f),
        ((topPx + y) / pageHeightPx).coerceIn(0f, 1f),
    )
}

/** Stable, bounded overscan: ordinary scrolling moves the list, not the image engine's viewport. */
fun comicRenderWindow(visible: ComicPageWindow): ComicPageWindow {
    fun buffered(offset: Int, extent: Int, page: Int): Pair<Int, Int> {
        if (extent <= 0 || page <= 0) return offset to extent
        val length = minOf(page.toLong(), extent.toLong() * RENDER_WINDOW_SCREENS).toInt()
        val start = ((offset / extent - 1) * extent).coerceIn(0, page - length)
        return start to length
    }
    val (top, height) = buffered(visible.topPx, visible.heightPx, visible.pageHeightPx)
    val (left, width) = buffered(visible.leftPx, visible.widthPx, visible.pageWidthPx)
    return visible.copy(topPx = top, heightPx = height, leftPx = left, widthPx = width)
}

private const val RENDER_WINDOW_SCREENS = 3

/** Keep the content under the fingers stationary when the lazy viewport changes scale. */
fun comicZoomScrollOffset(offset: Int, focusY: Float, oldScale: Float, newScale: Float): Int =
    ((offset + focusY) * newScale / oldScale - focusY).roundToInt()

fun comicZoomPan(
    offset: Float,
    focusX: Float,
    width: Float,
    oldScale: Float,
    newScale: Float,
    baseWidth: Float = width,
): Float {
    val limit = ((baseWidth * newScale - width) / 2f).coerceAtLeast(0f)
    return (focusX - width / 2f - (focusX - width / 2f - offset) * newScale / oldScale).coerceIn(-limit, limit)
}
