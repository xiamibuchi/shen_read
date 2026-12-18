package io.shenread.core.ui.component

import com.github.panpf.zoomimage.util.IntSizeCompat
import com.github.panpf.zoomimage.zoom.ContentScaleCompat
import com.github.panpf.zoomimage.zoom.ScalesCalculator
import io.shenread.core.comic.ComicZoomPolicy

internal object ComicScalesCalculator : ScalesCalculator {
    override fun calculate(
        containerSize: IntSizeCompat,
        contentSize: IntSizeCompat,
        contentOriginSize: IntSizeCompat,
        contentScale: ContentScaleCompat,
        minScale: Float,
        initialScale: Float,
    ) = ScalesCalculator.Result(minScale, minScale * ComicZoomPolicy.DOUBLE_TAP, minScale * ComicZoomPolicy.MAX)
}
