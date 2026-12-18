@file:Suppress("MagicNumber")

package io.shenread.core.comic

import io.shenread.core.model.settings.ComicReadingAxis
import kotlin.math.abs
import kotlin.math.roundToInt

data class ComicPageSize(val width: Int, val height: Int)

data class ComicScrollItem(val index: Int, val offset: Int, val extent: Int)

fun comicContinuousPageSize(
    width: Int,
    height: Int,
    ratio: Float,
    scale: Float,
    axis: ComicReadingAxis,
): ComicPageSize {
    val safe = ratio.coerceAtLeast(.001f)
    val pageWidth = if (axis == ComicReadingAxis.VERTICAL) {
        width.toFloat()
    } else {
        val fitted = height * safe
        if (safe < ComicZoomPolicy.LONG_PAGE_RATIO) maxOf(width.toFloat(), fitted) else fitted
    }
    return ComicPageSize(
        (pageWidth * scale).roundToInt().coerceAtLeast(1),
        (pageWidth / safe * scale).roundToInt().coerceAtLeast(1),
    )
}

fun comicContinuousWindow(
    size: ComicPageSize,
    viewport: ComicPageSize,
    offset: Int,
    axis: ComicReadingAxis,
    reverse: Boolean,
    crossCentre: Float,
): ComicPageWindow {
    val width = minOf(size.width, viewport.width).coerceAtLeast(1)
    val height = minOf(size.height, viewport.height).coerceAtLeast(1)
    val leading = (-offset).coerceAtLeast(0)
    val left = if (axis == ComicReadingAxis.HORIZONTAL) {
        if (reverse) size.width - leading - width else leading
    } else {
        (size.width * crossCentre - width / 2f).roundToInt()
    }
    val top = if (axis == ComicReadingAxis.VERTICAL) leading else (size.height * crossCentre - height / 2f).roundToInt()
    return ComicPageWindow(
        top.coerceIn(0, size.height - height),
        height,
        size.height,
        left.coerceIn(0, size.width - width),
        width,
        size.width,
    )
}

/** Retain the focused page across small boundary movement and gaps; switch only with a clear visible winner. */
fun comicActivePage(items: List<ComicScrollItem>, viewport: Int, previous: Int): Int? {
    val visible = items.filter { it.offset < viewport && it.offset + it.extent > 0 }
    val candidate = visible.firstOrNull { viewport / 2 in it.offset until it.offset + it.extent }
        ?: visible.minByOrNull { abs(it.offset + it.extent / 2 - viewport / 2) } ?: return null
    val old = visible.firstOrNull { it.index == previous } ?: return candidate.index
    val oldCoverage = comicPageCoverage(old, viewport)
    return if (oldCoverage >= .2f &&
        comicPageCoverage(candidate, viewport) <= oldCoverage + .1f
    ) {
        old.index
    } else {
        candidate.index
    }
}

private fun comicPageCoverage(item: ComicScrollItem, viewport: Int): Float {
    val extent = (minOf(item.offset + item.extent, viewport) - maxOf(item.offset, 0)).coerceAtLeast(0)
    return extent.toFloat() / minOf(item.extent, viewport).coerceAtLeast(1)
}

fun comicVisibleMainCentre(item: ComicScrollItem, viewport: Int, reverse: Boolean): Float {
    val centre = (maxOf(item.offset, 0) + minOf(item.offset + item.extent, viewport)) / 2f
    val fraction = ((centre - item.offset) / item.extent.coerceAtLeast(1)).coerceIn(0f, 1f)
    return if (reverse) 1f - fraction else fraction
}
