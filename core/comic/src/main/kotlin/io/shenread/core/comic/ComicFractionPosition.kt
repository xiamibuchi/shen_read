@file:Suppress("MagicNumber")

package io.shenread.core.comic

import io.shenread.core.model.book.PageViewport
import kotlin.math.ceil

/** Inverse of sourceFraction: seeking a saved percentage returns the same source page and half. */
fun comicFractionPosition(
    chapterIndex: Int,
    pageCount: Int,
    fraction: Double,
    direction: ComicReadingDirection,
    split: Boolean,
): ComicProgress {
    require(pageCount > 0 && fraction.isFinite())
    val scaled = fraction.coerceIn(0.0, 1.0) * pageCount
    val index = (ceil(scaled - 1e-9).toInt() - 1).coerceIn(0, pageCount - 1)
    val first = if (direction == ComicReadingDirection.RIGHT_TO_LEFT) ComicPagePart.RIGHT else ComicPagePart.LEFT
    val part = when {
        !split -> ComicPagePart.WHOLE
        scaled - index <= .5 + 1e-9 -> first
        first == ComicPagePart.LEFT -> ComicPagePart.RIGHT
        else -> ComicPagePart.LEFT
    }
    return ComicProgress(chapterIndex, index, viewport = ComicPanel(index, part).sourceViewport(PageViewport()))
}
