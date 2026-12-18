package io.shenread.core.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.shenread.core.model.book.PageViewport

/** Position means a successfully rendered page, never a loading placeholder. */
class FixedPageCallbacks(
    val onPosition: (PageViewport) -> Unit,
    val onAspectRatio: (Float) -> Unit,
    internal val onDisposed: () -> Unit = {},
    val onSourceAspectRatio: ((Float) -> Unit)? = null,
    val onViewportMapping: (io.shenread.core.comic.ComicViewportMapping) -> Unit = {},
    val onZoom: (Float) -> Unit = {},
    val onPanLock: (Boolean) -> Unit = {},
) {
    internal var refreshViewport: (() -> Unit)? = null

    /** Continuous host translates its visible-centre coordinate to the page surface's centre. */
    var initialViewport: PageViewport? = null
        internal set
    var continuousWindow: io.shenread.core.comic.ComicPageWindow? by mutableStateOf(null)
        internal set
}

internal fun fixedPageCallbacks(
    index: Int,
    positions: MutableMap<Int, PageViewport>,
    ratios: MutableMap<Int, Float>,
    zooms: MutableMap<Int, Float>? = null,
    panLocks: MutableMap<Int, Boolean>? = null,
): FixedPageCallbacks {
    var active = true
    return FixedPageCallbacks(
        onPosition = { position ->
            if (active) positions[index] = position
        },
        onAspectRatio = { ratio ->
            if (active && ratio.isFinite() && ratio > 0) ratios[index] = ratio
        },
        onZoom = { if (active && it.isFinite()) zooms?.set(index, it) },
        onPanLock = { if (active) panLocks?.set(index, it) },
        onDisposed = {
            active = false
            positions.remove(index)
            ratios.remove(index)
            zooms?.remove(index)
            panLocks?.remove(index)
        },
    )
}

/** Bound readiness to actual lazy items, not the order in which look-ahead requests finish. */
@Composable
internal fun FixedPageCallbackLifetime(callbacks: FixedPageCallbacks) {
    DisposableEffect(callbacks) { onDispose { callbacks.onDisposed() } }
}

@Composable
internal fun FixedPageViewportRefresh(callbacks: FixedPageCallbacks?, refresh: () -> Unit) {
    if (callbacks == null) return
    val latest = androidx.compose.runtime.rememberUpdatedState(refresh)
    DisposableEffect(callbacks) {
        callbacks.refreshViewport = { latest.value() }
        onDispose { callbacks.refreshViewport = null }
    }
}
