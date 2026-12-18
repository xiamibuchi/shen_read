@file:Suppress("MagicNumber")

package io.shenread.core.comic

import io.shenread.core.model.book.PageViewport

/** Pixel bounds are relative to the decoded original, before splitting or border removal. */
data class ComicImageRegion(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun sourceViewport(viewport: PageViewport, sourceWidth: Int, sourceHeight: Int): PageViewport = viewport.copy(
        x = (left + viewport.x * width) / sourceWidth,
        y = (top + viewport.y * height) / sourceHeight,
    )

    fun croppedViewport(viewport: PageViewport, sourceWidth: Int, sourceHeight: Int): PageViewport = viewport.copy(
        x = ((viewport.x * sourceWidth - left) / width).coerceIn(0f, 1f),
        y = ((viewport.y * sourceHeight - top) / height).coerceIn(0f, 1f),
    )
}

/** Removes only near-white outer lines; every pixel is checked so tiny captions are retained. */
fun comicImageRegion(
    width: Int,
    height: Int,
    part: ComicPagePart,
    cropBorders: Boolean,
    pixel: (Int, Int) -> Int,
): ComicImageRegion {
    require(width > 0 && height > 0)
    // The centre pixel belongs to exactly one half, including odd-width scans.
    val left = if (part == ComicPagePart.RIGHT) width / 2 else 0
    val right = if (part == ComicPagePart.LEFT) maxOf(1, width / 2) else width
    val original = ComicImageRegion(left, 0, right, height)
    if (!cropBorders) return original
    fun white(x: Int, y: Int): Boolean {
        val value = pixel(x, y)
        return (value ushr 24) == 0 ||
            ((value ushr 16 and 255) >= 245 && (value ushr 8 and 255) >= 245 && (value and 255) >= 245)
    }

    // Limit removal to 12% per edge; blank pages and unusually large margins remain untouched.
    fun inset(limit: Int, blank: (Int) -> Boolean): Int {
        val firstInk = (0 until limit).firstOrNull { !blank(it) } ?: return 0
        return (firstInk - 2).coerceAtLeast(0)
    }
    val top = inset(height * 12 / 100) { y -> (left until right).all { white(it, y) } }
    val bottom = height - inset(height * 12 / 100) { y -> (left until right).all { white(it, height - y - 1) } }
    // Never trim the inside seam of a split spread, even if it looks white.
    val cropLeft = if (part == ComicPagePart.RIGHT) {
        0
    } else {
        inset(original.width * 12 / 100) { x -> (top until bottom).all { white(left + x, it) } }
    }
    val cropRight = if (part == ComicPagePart.LEFT) {
        0
    } else {
        inset(original.width * 12 / 100) { x -> (top until bottom).all { white(right - x - 1, it) } }
    }
    return ComicImageRegion(left + cropLeft, top, right - cropRight, bottom)
}

/** A median resists black scan marks and isolated coloured panels along the page edge. */
fun comicEdgeColor(width: Int, height: Int, pixel: (Int, Int) -> Int): Int {
    require(width > 0 && height > 0)
    val samples = (0 until 16).flatMap { step ->
        val x = step * (width - 1) / 15
        val y = step * (height - 1) / 15
        listOf(pixel(x, 0), pixel(x, height - 1), pixel(0, y), pixel(width - 1, y))
    }
    fun channel(shift: Int) = samples.map { it ushr shift and 255 }.sorted()[samples.size / 2]
    return (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}
