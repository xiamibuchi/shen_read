package io.shenread.core.ui.component

import android.graphics.Bitmap
import io.shenread.core.comic.*

data class ComicPreparedPage(
    val bitmap: Bitmap,
    val region: ComicImageRegion,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val backgroundArgb: Int?,
) {
    internal var tiles: ComicRegionTiles? = null
}

/** Keep stored coordinates in the original image even when the visible bitmap has been cropped. */
fun ComicPreparedPage.croppedCallbacks(part: ComicPagePart, callbacks: FixedPageCallbacks): FixedPageCallbacks {
    val panel = ComicPanel(0, part)
    return FixedPageCallbacks(
        onPosition = { viewport ->
            val original = region.sourceViewport(viewport, sourceWidth, sourceHeight)
            callbacks.onPosition(requireNotNull(panel.panelViewport(original)))
        },
        onAspectRatio = callbacks.onAspectRatio,
        onSourceAspectRatio = callbacks.onSourceAspectRatio,
        onZoom = callbacks.onZoom,
        onPanLock = callbacks.onPanLock,
    ).also { result ->
        result.initialViewport = callbacks.initialViewport?.let {
            region.croppedViewport(panel.sourceViewport(it), sourceWidth, sourceHeight)
        }
    }
}
