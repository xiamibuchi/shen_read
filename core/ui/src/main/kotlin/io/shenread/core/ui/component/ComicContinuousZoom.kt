@file:Suppress("MagicNumber")

package io.shenread.core.ui.component

import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import io.shenread.core.comic.ComicZoomPolicy
import io.shenread.core.comic.comicZoomPan
import io.shenread.core.comic.comicZoomScrollOffset
import io.shenread.core.comic.comicZoomedMainOffset
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.ComicReadingAxis
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class ComicZoomAnchor(val index: Int, val offset: Int, val serial: Long)

/** One scale for the strip; magnified panning is bounded to the selected original page. */
@Stable
internal class ComicContinuousZoom(
    initial: PageViewport?,
    val axis: ComicReadingAxis = ComicReadingAxis.VERTICAL,
    private val reverse: Boolean = false,
    private val initialPage: Int = 0,
) {
    var scale by mutableFloatStateOf(
        initial?.zoom?.takeIf {
            it.isFinite()
        }?.coerceIn(ComicZoomPolicy.MIN, ComicZoomPolicy.MAX) ?: 1f,
    )
        private set
    var offsetX by mutableFloatStateOf(0f)
        private set
    var anchor by mutableStateOf<ComicZoomAnchor?>(null)
    private var serial = 0L
    private var baseExtent = 0f
    private var viewportExtent = 0f
    private var page by mutableIntStateOf(-1)
    private val centres = mutableStateMapOf<Int, Float>()
    private val savedCentre = if (axis == ComicReadingAxis.HORIZONTAL) initial?.y else initial?.x
    val canPanCross: Boolean get() = baseExtent * scale > viewportExtent + 1f

    fun initialize(width: Float, saved: PageViewport?, baseWidth: Float = width, pageIndex: Int = initialPage) {
        if (width <= 0 || (baseExtent == baseWidth && viewportExtent == width && pageIndex == page)) return
        if (page >= 0) centres[page] = centreX(viewportExtent)
        val coordinate = when {
            pageIndex != page -> centres[pageIndex] ?: initialCentre(pageIndex)
            baseExtent <= viewportExtent && baseWidth > width -> initialCentre(pageIndex)
            else -> initialCrossCentre(saved, baseWidth)
        }
        page = pageIndex
        baseExtent = baseWidth
        viewportExtent = width
        val limit = ((baseWidth * scale - width) / 2f).coerceAtLeast(0f)
        offsetX = ((.5f - coordinate) * baseWidth * scale).coerceIn(-limit, limit)
    }

    private fun initialCentre(index: Int): Float = if (index == initialPage &&
        savedCentre != null
    ) {
        savedCentre
    } else if (axis == ComicReadingAxis.HORIZONTAL) {
        0f
    } else {
        .5f
    }

    fun centreForPage(index: Int, width: Float): Float =
        if (page == index) centreX(width) else centres[index] ?: initialCentre(index)

    private fun initialCrossCentre(saved: PageViewport?, nextBase: Float): Float = when {
        baseExtent == 0f && axis == ComicReadingAxis.HORIZONTAL -> saved?.y ?: 0f
        baseExtent == 0f -> saved?.x ?: .5f
        axis == ComicReadingAxis.HORIZONTAL && baseExtent <= viewportExtent && nextBase > viewportExtent * 2f -> 0f
        else -> centreX(viewportExtent)
    }

    fun centreX(width: Float): Float = if (width > 0f && baseExtent > 0f) .5f - offsetX / (baseExtent * scale) else .5f

    fun crossLength(width: Float, height: Float): Float = if (axis == ComicReadingAxis.HORIZONTAL) height else width

    fun point(value: Offset, width: Float): Offset = if (axis == ComicReadingAxis.HORIZONTAL) {
        Offset(value.y, if (reverse) width - value.x else value.x)
    } else {
        value
    }

    fun delta(value: Offset): Offset = if (axis == ComicReadingAxis.HORIZONTAL) {
        Offset(value.y, if (reverse) -value.x else value.x)
    } else {
        value
    }

    fun transform(
        factor: Float,
        focus: Offset,
        panX: Float,
        width: Float,
        list: LazyListState,
        panY: Float = 0f,
        anchorIndex: Int? = null,
    ) {
        if (!factor.isFinite() || factor <= 0f) return
        val next = (scale * factor).coerceIn(ComicZoomPolicy.MIN, ComicZoomPolicy.MAX)
        val base = baseExtent.takeIf { it > 0f } ?: width
        val limit = ((base * next - width) / 2f).coerceAtLeast(0f)
        offsetX = (comicZoomPan(offsetX, focus.x, width, scale, next, base) + panX).coerceIn(-limit, limit)
        if (next != scale || panY != 0f) {
            val current = anchor?.takeIf { anchorIndex == null || it.index == anchorIndex }
            val index = anchorIndex ?: current?.index ?: list.firstVisibleItemIndex
            val offset = current?.offset ?: if (anchorIndex == null) {
                list.firstVisibleItemScrollOffset
            } else {
                -(list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.offset ?: 0)
            }
            anchor = ComicZoomAnchor(
                index,
                comicZoomScrollOffset(offset, focus.y, scale, next) -
                    panY.roundToInt(),
                ++serial,
            )
            scale = next
        }
    }
}

internal fun Modifier.comicScrollGestures(
    session: ComicContinuousSession,
    geometry: ComicContinuousGeometry,
): Modifier = pointerInput(session, geometry.viewport) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val gesture = ComicScrollGesture(down, viewConfiguration.touchSlop)
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (session.restored) gesture.update(event, session, geometry)
        } while (event.changes.any { it.pressed })
    }
}

internal fun ComicContinuousSession.focusAt(main: Float, geometry: ComicContinuousGeometry) {
    val item = list.layoutInfo.visibleItemsInfo.firstOrNull { main >= it.offset && main < it.offset + it.size }
    if (item != null && item.index != focused) {
        focused = item.index
        zoom.initialize(geometry.viewportCross, null, geometry.baseCross(focused), focused)
    }
}

internal fun ComicContinuousSession.doubleTap(point: Offset, geometry: ComicContinuousGeometry) {
    val focus = zoom.point(point, geometry.viewport.width.toFloat())
    if (!ComicZoomPolicy.isZoomed(zoom.scale)) focusAt(focus.y, geometry)
    zoom.transform(
        ComicZoomPolicy.doubleTapTarget(zoom.scale) / zoom.scale,
        focus,
        0f,
        geometry.viewportCross,
        list,
        anchorIndex = focused,
    )
}

/** Accessibility scrolls the same bounded source image as a finger drag while magnified. */
internal fun Modifier.comicZoomPanSemantics(
    session: ComicContinuousSession,
    geometry: ComicContinuousGeometry,
    active: Boolean,
): Modifier = if (active && ComicZoomPolicy.isZoomed(session.zoom.scale)) {
    semantics {
        scrollBy { x, y ->
            session.panBy(session.zoom.delta(Offset(-x, -y)), geometry)
            true
        }
    }
} else {
    this
}

internal fun ComicContinuousSession.panBy(pan: Offset, geometry: ComicContinuousGeometry) {
    if (zoom.anchor != null) {
        zoom.transform(1f, Offset.Zero, pan.x, geometry.viewportCross, list, pan.y, focused)
        return
    }
    zoom.transform(1f, Offset.Zero, pan.x, geometry.viewportCross, list)
    val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focused } ?: return
    val offset = -item.offset
    val target = comicZoomedMainOffset((offset - pan.y).roundToInt(), item.size, geometry.viewportMain)
    list.dispatchRawDelta((target - offset).toFloat())
}

private class ComicScrollGesture(val down: PointerInputChange, val slop: Float) {
    private var up = down
    private var transforming = false
    private var pinching = false
    private var crossDrag: Boolean? = null
    private var pinchSpan = 0f
    private var pinchScale = 1f
    private var pinchCentre = Offset.Zero

    fun update(event: PointerEvent, session: ComicContinuousSession, geometry: ComicContinuousGeometry) {
        val zoom = session.zoom
        event.changes.firstOrNull { it.id == down.id }?.let { up = it }
        val delta = zoom.delta(up.position - down.position)
        val fingers = event.changes.count { it.pressed }
        if (fingers < 2) pinching = false
        val pan = zoom.delta(event.calculatePan())
        if (crossDrag == null && delta.getDistance() > slop) {
            crossDrag = zoom.canPanCross && abs(delta.x) > abs(delta.y)
        }
        when {
            fingers >= 2 -> {
                pinch(event, session, geometry)
                event.changes.forEach { it.consume() }
            }

            ComicZoomPolicy.isZoomed(zoom.scale) && fingers == 1 -> {
                session.panBy(pan, geometry)
                event.changes.forEach { it.consume() }
            }

            transforming -> event.changes.forEach { it.consume() }

            crossDrag == true && fingers == 1 -> {
                zoom.transform(1f, Offset.Zero, pan.x, geometry.viewportCross, session.list)
                event.changes.forEach { it.consume() }
            }
        }
    }

    private fun pinch(event: PointerEvent, session: ComicContinuousSession, geometry: ComicContinuousGeometry) {
        val zoom = session.zoom
        val points = event.changes.filter { it.pressed }.take(2)
        val span = (points[0].position - points[1].position).getDistance().coerceAtLeast(1f)
        val centre = zoom.point((points[0].position + points[1].position) / 2f, geometry.viewport.width.toFloat())
        if (!pinching) {
            if (!ComicZoomPolicy.isZoomed(zoom.scale)) session.focusAt(centre.y, geometry)
            transforming = true
            pinching = true
            pinchSpan = span
            pinchScale = zoom.scale
            pinchCentre = centre
        }
        val pan = centre - pinchCentre
        zoom.transform(
            pinchScale * span / pinchSpan / zoom.scale,
            pinchCentre,
            pan.x,
            geometry.viewportCross,
            session.list,
            pan.y,
            session.focused,
        )
        pinchCentre = centre
    }
}
