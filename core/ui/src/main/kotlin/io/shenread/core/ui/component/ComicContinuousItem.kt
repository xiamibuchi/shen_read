package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import io.shenread.core.model.book.PageViewport

@Composable
internal fun ComicContinuousItem(
    index: Int,
    session: ComicContinuousSession,
    geometry: ComicContinuousGeometry,
    content: @Composable (Int, Boolean, FixedPageCallbacks) -> Unit,
) {
    val density = LocalDensity.current
    val size = geometry.size(index)
    val window by remember(index, geometry.viewport, size, session) {
        derivedStateOf { geometry.window(index) }
    }
    val events = remember(index, session) { session.callbacks(index) }
    events.initialViewport = PageViewport()
    events.continuousWindow = window
    FixedPageCallbackLifetime(events)
    val outerWidth = if (geometry.horizontal) size.width else geometry.viewport.width
    val outerHeight = if (geometry.horizontal) geometry.viewport.height else size.height
    Box(Modifier.size(with(density) { outerWidth.toDp() }, with(density) { outerHeight.toDp() }).clipToBounds()) {
        Box(
            Modifier.offset {
                if (geometry.horizontal) IntOffset(0, -window.topPx) else IntOffset(-window.leftPx, 0)
            }.wrapContentSize(Alignment.TopStart, unbounded = true)
                .requiredSize(with(density) { size.width.toDp() }, with(density) { size.height.toDp() }),
        ) {
            content(index, true, events)
        }
    }
}
