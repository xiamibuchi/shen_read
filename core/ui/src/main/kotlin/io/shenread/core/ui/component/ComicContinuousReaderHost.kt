@file:Suppress("MagicNumber")

package io.shenread.core.ui.component

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.shenread.core.comic.*
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.ComicReadingAxis
import io.shenread.core.model.settings.axis
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

internal data class ComicContinuousEntry(
    val key: Any,
    val request: Long,
    val index: Int,
    val viewport: PageViewport?,
    val mapping: Any?,
)

/** A single axis-aware lazy strip: source-page coordinates are independent of list offsets and direction. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ComicContinuousReaderHost(
    count: Int,
    entry: ComicContinuousEntry,
    settings: ComicReaderSettings,
    onPosition: (Int, PageViewport) -> Unit,
    modifier: Modifier,
    content: @Composable (Int, Boolean, FixedPageCallbacks) -> Unit,
) = key(entry.key, entry.request, entry.mapping) {
    val cacheWindow = remember(settings.preloadAhead, settings.preloadBehind) {
        LazyLayoutCacheWindow(
            aheadFraction = settings.preloadAhead.coerceAtMost(1) * 1.5f,
            behindFraction = settings.preloadBehind.coerceAtMost(1).toFloat(),
        )
    }
    val list = rememberLazyListState(entry.index)
    val loadQueue = remember(settings.maxConcurrentLoads) { ComicLoadQueue(settings.maxConcurrentLoads, entry.index) }
    val positions = remember { mutableStateMapOf<Int, PageViewport>() }
    val ratios = remember { mutableStateMapOf<Int, Float>() }
    val axis = settings.layout.axis
    val reverse = axis == ComicReadingAxis.HORIZONTAL && settings.direction == ComicReadingDirection.RIGHT_TO_LEFT
    val zoom = remember { ComicContinuousZoom(entry.viewport, axis, reverse, entry.index) }
    val session = remember { ComicContinuousSession(entry.index, axis, reverse, list, positions, ratios, zoom) }
    val scope = rememberCoroutineScope()
    val active = fixedPageLifecycle { scope.launch { list.stopScroll(MutatePriority.PreventUserInput) } }
    val density = LocalDensity.current
    BoxWithConstraints(
        modifier.clipToBounds().semantics { stateDescription = "缩放 ${zoom.scale}" },
    ) {
        val viewport = with(density) { IntSize(maxWidth.roundToPx(), maxHeight.roundToPx()) }
        val geometry = session.geometry(viewport)
        LaunchedEffect(session.focused, geometry.baseCross, geometry.viewportCross) {
            zoom.initialize(geometry.viewportCross, entry.viewport, geometry.baseCross, session.focused)
        }
        ComicContinuousRestore(session, geometry, entry, count)
        ComicContinuousPositionObserver(session, geometry, active.value, onPosition)
        LaunchedEffect(ComicZoomPolicy.isZoomed(zoom.scale)) {
            if (ComicZoomPolicy.isZoomed(zoom.scale)) list.stopScroll(MutatePriority.PreventUserInput)
        }
        val listModifier = Modifier.fillMaxSize().comicScrollGestures(session, geometry)
            .comicDoubleTapZoom(zoom) { point ->
                if (session.restored && active.value) {
                    session.doubleTap(point, geometry)
                }
            }.then(
                if (session.restored && active.value) Modifier.testTag("fixed-continuous-ready") else Modifier,
            )
        ObserveComicLoadWindow(loadQueue, list, geometry, count, settings, active.value)
        val draw: LazyListScope.() -> Unit = {
            items(count, key = { it }) { index ->
                val pageLoad = remember(index, loadQueue) { ComicPageLoad(loadQueue, index) }
                CompositionLocalProvider(LocalComicPageLoad provides pageLoad) {
                    ComicContinuousItem(index, session, geometry, content)
                }
            }
        }
        val padding = geometry.tailPadding(count - 1, density)
        Box(listModifier.comicZoomPanSemantics(session, geometry, active.value)) {
            if (axis == ComicReadingAxis.HORIZONTAL) {
                LazyRow(
                    state = list,
                    cacheWindow = cacheWindow,
                    reverseLayout = reverse,
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(settings.pageSpacingDp.dp),
                    contentPadding = PaddingValues(end = padding),
                    userScrollEnabled = session.restored && active.value && !ComicZoomPolicy.isZoomed(zoom.scale),
                    content = draw,
                )
            } else {
                LazyColumn(
                    state = list,
                    cacheWindow = cacheWindow,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(settings.pageSpacingDp.dp),
                    contentPadding = PaddingValues(bottom = padding),
                    userScrollEnabled = session.restored && active.value && !ComicZoomPolicy.isZoomed(zoom.scale),
                    content = draw,
                )
            }
        }
    }
}

@Composable
private fun ObserveComicLoadWindow(
    queue: ComicLoadQueue,
    list: LazyListState,
    geometry: ComicContinuousGeometry,
    count: Int,
    settings: ComicReaderSettings,
    active: Boolean,
) {
    val spacing = with(LocalDensity.current) { settings.pageSpacingDp.dp.roundToPx() }
    val aheadPx = if (settings.preloadAhead > 0) (geometry.viewportMain * 1.5f).toInt() else 0
    val behindPx = if (settings.preloadBehind > 0) geometry.viewportMain else 0
    LaunchedEffect(queue, list, geometry.viewport, count, spacing, aheadPx, behindPx, active) {
        if (!active) {
            queue.update(ComicLoadWindow(IntRange.EMPTY, IntRange.EMPTY))
            return@LaunchedEffect
        }
        snapshotFlow {
            comicLoadWindow(list.layoutInfo, count, list.lastScrolledBackward, aheadPx, behindPx) {
                geometry.main(geometry.size(it)) + spacing
            }
        }.collect { if (it != null) queue.update(it) }
    }
}

@Stable
internal class ComicContinuousSession(
    initial: Int,
    val axis: ComicReadingAxis,
    val reverse: Boolean,
    val list: LazyListState,
    val positions: MutableMap<Int, PageViewport>,
    val ratios: MutableMap<Int, Float>,
    val zoom: ComicContinuousZoom,
) {
    var focused by mutableIntStateOf(initial)
    var restored by mutableStateOf(false)

    fun geometry(viewport: IntSize) = ComicContinuousGeometry(this, viewport)

    fun callbacks(index: Int): FixedPageCallbacks {
        var alive = true
        return FixedPageCallbacks(
            onPosition = { if (alive) positions[index] = it },
            onAspectRatio = { if (alive && it.isFinite() && it > 0f) ratios[index] = it },
            onDisposed = {
                alive = false
                positions.remove(index)
            },
        )
    }
}

@Composable
private fun ComicContinuousRestore(
    session: ComicContinuousSession,
    geometry: ComicContinuousGeometry,
    entry: ComicContinuousEntry,
    count: Int,
) {
    val zoom = session.zoom
    LaunchedEffect(zoom.anchor) {
        val anchor = zoom.anchor ?: return@LaunchedEffect
        withFrameNanos { /* Apply new page extents before keeping the content under the fingers stationary. */ }
        val extent = geometry.main(geometry.size(anchor.index))
        val offset = comicZoomedMainOffset(anchor.offset, extent, geometry.viewportMain)
        session.list.scrollToItem(anchor.index, offset)
        if (zoom.anchor == anchor) zoom.anchor = null
    }
    LaunchedEffect(session.ratios[entry.index], session.positions[entry.index] != null, geometry.viewport) {
        if (!session.restored && session.ratios[entry.index] != null && session.positions[entry.index] != null) {
            withFrameNanos { }
            session.list.scrollToItem(entry.index, geometry.entryOffset(entry, count))
            session.restored = true
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun ComicContinuousPositionObserver(
    session: ComicContinuousSession,
    geometry: ComicContinuousGeometry,
    active: Boolean,
    onPosition: (Int, PageViewport) -> Unit,
) {
    val callback by rememberUpdatedState(onPosition)
    fun report(located: Pair<Int, PageViewport>) {
        val (index, position) = located
        session.focused = index
        callback(index, position)
    }
    ReadingViewportCapture {
        geometry.position(active = true, allowMoving = true)?.let(::report)
    }
    LaunchedEffect(session, geometry.viewport, active) {
        snapshotFlow { geometry.position(active) }.distinctUntilChanged().debounce(180).collect { located ->
            if (located != null && located == geometry.position(active)) report(located)
        }
    }
}
