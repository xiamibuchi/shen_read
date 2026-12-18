package io.shenread.core.pdf

import io.shenread.core.model.book.PageViewport
import kotlin.math.min
import kotlin.math.sqrt

/** PDF points and app-owned normalized positions. All raster allocation has a fixed upper bound. */
data class PdfPageSize(val width: Int, val height: Int) {
    init {
        require(width > 0 && height > 0) { "PDF 页面尺寸无效" }
    }
}

data class PdfRenderPlan(val width: Int, val height: Int, val scale: Float, val x: Float, val y: Float)

internal object PdfGeometry {
    const val MAX_ZOOM = 8f
    const val MAX_PIXELS = 2_000_000L
    const val MAX_EDGE = 2048
    private const val CENTRE = 0.5f

    fun normalize(page: PdfPageSize, width: Int, height: Int, position: PageViewport): PageViewport {
        val zoom = position.zoom.takeIf { it.isFinite() }?.coerceIn(1f, MAX_ZOOM) ?: 1f
        val scale = fit(page, width, height) * zoom
        fun centre(value: Float, halfVisible: Float): Float = when {
            halfVisible >= CENTRE -> CENTRE
            !value.isFinite() -> CENTRE
            else -> value.coerceIn(halfVisible, 1f - halfVisible)
        }
        return PageViewport(
            centre(position.x, width / (2f * scale * page.width)),
            centre(position.y, height / (2f * scale * page.height)),
            zoom,
        )
    }

    fun plan(page: PdfPageSize, width: Int, height: Int, position: PageViewport): PdfRenderPlan {
        require(width > 0 && height > 0)
        val value = normalize(page, width, height, position)
        val scale = fit(page, width, height) * value.zoom
        return PdfRenderPlan(
            width,
            height,
            scale,
            width / 2f - value.x * page.width * scale,
            height / 2f - value.y * page.height * scale,
        )
    }

    fun bounded(plan: PdfRenderPlan): PdfRenderPlan {
        val factor = min(
            1.0,
            min(
                sqrt(MAX_PIXELS.toDouble() / plan.width / plan.height),
                MAX_EDGE.toDouble() / maxOf(plan.width, plan.height),
            ),
        ).toFloat()
        return PdfRenderPlan(
            (plan.width * factor).toInt().coerceAtLeast(1),
            (plan.height * factor).toInt().coerceAtLeast(1),
            plan.scale * factor,
            plan.x * factor,
            plan.y * factor,
        )
    }

    private fun fit(page: PdfPageSize, width: Int, height: Int): Float =
        min(width.coerceAtLeast(1).toFloat() / page.width, height.coerceAtLeast(1).toFloat() / page.height)
}
