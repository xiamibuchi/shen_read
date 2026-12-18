package io.shenread.core.ui.component

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.round
import com.github.panpf.zoomimage.compose.zoom.ZoomableState
import com.github.panpf.zoomimage.zoom.FixedScalesCalculator
import com.github.panpf.zoomimage.zoom.GestureType
import io.shenread.core.comic.ComicZoomPolicy
import io.shenread.core.model.book.PageViewport
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

internal fun configureImageZoom(zoom: ZoomableState, viewport: PageViewport?, comic: Boolean, canPan: Boolean) {
    val disabled = when {
        viewport != null -> GestureType.values.fold(0) { all, type -> all or type }

        comic ->
            GestureType.DOUBLE_TAP_SCALE or GestureType.ONE_FINGER_SCALE or
                if (canPan) 0 else GestureType.ONE_FINGER_DRAG

        else -> 0
    }
    zoom.setDisabledGestureTypes(disabled)
    if (comic && viewport == null) {
        zoom.setScalesCalculator(ComicScalesCalculator)
        zoom.setRubberBandScale(false)
    } else {
        viewport?.let {
            zoom.setScalesCalculator(FixedScalesCalculator(maxOf(ComicZoomPolicy.MAX, it.zoom)))
        }
    }
}

internal fun initialImagePosition(controlled: PageViewport?, saved: PageViewport?, long: Boolean): PageViewport =
    controlled ?: saved ?: PageViewport(y = if (long) 0f else CENTRE)

@Composable
internal fun ImageZoomObserver(zoom: ZoomableState, loaded: Boolean, onZoom: (Float) -> Unit) {
    val callback by rememberUpdatedState(onZoom)
    LaunchedEffect(zoom, loaded) {
        snapshotFlow { if (loaded && zoom.minScale > 0f) zoom.transform.scaleX / zoom.minScale else null }
            .filterNotNull().distinctUntilChanged().collect { callback(it) }
    }
}

@Composable
internal fun imageZoomGestures(zoom: ZoomableState, enabled: Boolean, loaded: Boolean): Modifier {
    val scope = rememberCoroutineScope()
    return if (enabled) {
        Modifier.comicDoubleTapZoom(zoom) { point ->
            if (loaded && zoom.minScale > 0f) {
                scope.launch {
                    val target = ComicZoomPolicy.doubleTapTarget(zoom.transform.scaleX / zoom.minScale)
                    zoom.scale(zoom.minScale * target, point.round(), animated = false)
                }
            }
        }
    } else {
        Modifier
    }
}

private const val CENTRE = .5f
