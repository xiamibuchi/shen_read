package io.shenread.core.ui.component

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import io.shenread.core.model.book.PageViewport
import kotlin.math.roundToInt

private const val FIT_ZOOM_TOLERANCE = 1.01f
private const val PAGE_CENTRE = 0.5f

/** Actual visible coordinates; loading items cannot become reading positions. */
internal fun continuousPagePosition(
    info: LazyListLayoutInfo,
    positions: Map<Int, PageViewport>,
    ratios: Map<Int, Float>,
): Pair<Int, PageViewport>? {
    val item = info.visibleItemsInfo.firstOrNull { it.offset + it.size > info.viewportStartOffset } ?: return null
    val rendered = positions[item.index] ?: return null
    if (ratios[item.index] == null || item.size <= 0) return null
    val visibleTop = maxOf(item.offset, info.viewportStartOffset)
    val visibleBottom = minOf(item.offset + item.size, info.viewportEndOffset)
    val centre = (visibleTop + visibleBottom) / 2f
    if (rendered.zoom > FIT_ZOOM_TOLERANCE) {
        return item.index to continuousVisibleViewport(rendered, (centre - item.offset) / item.size)
    }
    return item.index to PageViewport(PAGE_CENTRE, ((centre - item.offset) / item.size).coerceIn(0f, 1f), 1f)
}

internal fun continuousVisibleViewport(rendered: PageViewport, visibleCentreFraction: Float): PageViewport =
    rendered.copy(
        y = (
            rendered.y +
                (visibleCentreFraction - PAGE_CENTRE) / rendered.zoom
            ).coerceIn(0f, 1f),
    )

/** Preserve a reachable list anchor first, then translate to the surface's own viewport centre. */
internal fun continuousSurfaceViewport(
    saved: PageViewport?,
    itemHeight: Float,
    viewportHeight: Float,
    lastPage: Boolean = false,
): PageViewport {
    if (saved == null || saved.zoom <= FIT_ZOOM_TOLERANCE || itemHeight <= 0) return PageViewport()
    val offset = continuousScrollOffset(saved, itemHeight, viewportHeight, lastPage)
    val visibleCentre = (offset + minOf(itemHeight, offset + viewportHeight)) / itemHeight / 2
    return saved.copy(y = (saved.y - (visibleCentre - PAGE_CENTRE) / saved.zoom).coerceIn(0f, 1f))
}

internal fun continuousScrollOffset(
    saved: PageViewport?,
    itemHeight: Float,
    viewportHeight: Float,
    lastPage: Boolean = false,
): Int {
    val y = saved?.y ?: 0f
    val offset = (
        if (y > 1f - viewportHeight / (2 * itemHeight)) {
            (2 * y - 1) * itemHeight
        } else {
            y * itemHeight - viewportHeight / 2
        }
        ).roundToInt().coerceAtLeast(0)
    return if (lastPage) offset.coerceAtMost((itemHeight - viewportHeight).toInt().coerceAtLeast(0)) else offset
}
