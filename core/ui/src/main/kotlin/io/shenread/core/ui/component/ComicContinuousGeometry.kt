package io.shenread.core.ui.component

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import io.shenread.core.comic.*
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.ComicReadingAxis

internal class ComicContinuousGeometry(val session: ComicContinuousSession, val viewport: IntSize) {
    val horizontal: Boolean get() = session.axis == ComicReadingAxis.HORIZONTAL
    val viewportMain: Int get() = if (horizontal) viewport.width else viewport.height
    val viewportCross: Float get() = (if (horizontal) viewport.height else viewport.width).toFloat()
    val baseCross: Float get() = baseCross(session.focused)
    fun baseCross(index: Int): Float = cross(size(index, 1f)).toFloat()

    fun size(index: Int, scale: Float = session.zoom.scale): ComicPageSize = comicContinuousPageSize(
        viewport.width,
        viewport.height,
        session.ratios[index] ?: (viewport.width.toFloat() / viewport.height.coerceAtLeast(1)),
        scale,
        session.axis,
    )

    fun main(size: ComicPageSize): Int = if (horizontal) size.width else size.height
    private fun cross(size: ComicPageSize): Int = if (horizontal) size.height else size.width

    fun window(index: Int): ComicPageWindow {
        val offset = session.list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.offset ?: 0
        return comicContinuousWindow(
            size(index),
            ComicPageSize(viewport.width, viewport.height),
            offset,
            session.axis,
            session.reverse,
            session.zoom.centreForPage(index, viewportCross),
        )
    }

    fun entryOffset(entry: ComicContinuousEntry, count: Int): Int {
        var coordinate = if (horizontal) entry.viewport?.x else entry.viewport?.y
        if (coordinate != null && session.reverse) coordinate = 1f - coordinate
        return continuousScrollOffset(
            coordinate?.let { PageViewport(y = it) },
            main(size(entry.index)).toFloat(),
            viewportMain.toFloat(),
            entry.index == count - 1,
        )
    }

    fun tailPadding(last: Int, density: Density): Dp = with(density) {
        (viewportMain - main(size(last))).coerceAtLeast(0).toDp()
    }

    fun position(active: Boolean, allowMoving: Boolean = false): Pair<Int, PageViewport>? {
        if (!active || !session.restored || session.zoom.anchor != null) return null
        if (!allowMoving && session.list.isScrollInProgress) return null
        val items = session.list.layoutInfo.visibleItemsInfo.map { ComicScrollItem(it.index, it.offset, it.size) }
        val index = if (ComicZoomPolicy.isZoomed(session.zoom.scale)) {
            session.focused.takeIf { wanted -> items.any { it.index == wanted } }
        } else {
            comicActivePage(items, viewportMain, session.focused)
        }
        if (index == null) return null
        if (session.positions[index] == null || session.ratios[index] == null) return null
        val main = comicVisibleMainCentre(items.first { it.index == index }, viewportMain, session.reverse)
        val window = window(index)
        val viewport = if (horizontal) {
            PageViewport(main, window.centreY, session.zoom.scale)
        } else {
            PageViewport(window.centreX, main, session.zoom.scale)
        }
        return index to viewport
    }
}
