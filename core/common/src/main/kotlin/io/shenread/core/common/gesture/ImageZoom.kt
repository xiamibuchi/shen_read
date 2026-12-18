package io.shenread.core.common.gesture

/**
 * 单个图片在视口内的缩放与平移。
 *
 * 只保存几何量，不依赖 Compose：钳制规则可以脱离界面在 JVM 单测里验证，
 * UI 层只负责把结果读进 `graphicsLayer`。分页漫画与连续页漫画共用同一份实现，
 * 避免两处各自维护一份手写的坐标限制。
 */
data class ImageZoom(val scale: Float = MIN_SCALE, val offsetX: Float = 0f, val offsetY: Float = 0f) {
    val isZoomed: Boolean get() = scale > MIN_SCALE

    /**
     * 应用一次双指缩放与拖动。
     *
     * [zoomChange] 是乘性缩放系数；[panX]、[panY] 是本次手势的位移。
     * 尚未放大或视口未测量时对应方向直接归零，防止把图片拖出可恢复范围。
     */
    fun transformed(
        zoomChange: Float,
        panX: Float,
        panY: Float,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
    ): ImageZoom {
        val next = (scale * zoomChange).coerceIn(MIN_SCALE, MAX_SCALE)
        return ImageZoom(
            scale = next,
            offsetX = panIn(next, offsetX, panX, viewportWidthPx),
            offsetY = panIn(next, offsetY, panY, viewportHeightPx),
        )
    }

    /** 视口尺寸变化后重新钳制，避免旋转屏幕或分屏后残留越界偏移。 */
    fun clampedTo(viewportWidthPx: Float, viewportHeightPx: Float): ImageZoom = ImageZoom(
        scale = scale,
        offsetX = panIn(scale, offsetX, 0f, viewportWidthPx),
        offsetY = panIn(scale, offsetY, 0f, viewportHeightPx),
    )

    private fun panIn(scale: Float, offset: Float, pan: Float, viewportPx: Float): Float {
        val limit = panLimit(viewportPx, scale)
        return if (limit > 0f) (offset + pan).coerceIn(-limit, limit) else 0f
    }

    companion object {
        const val MIN_SCALE = 1f
        const val MAX_SCALE = 4f

        /** 放大后图片每侧允许移动的像素上限；视口未测量或未放大时没有可移动空间。 */
        fun panLimit(viewportSizePx: Float, scale: Float): Float {
            if (!viewportSizePx.isFinite() || viewportSizePx <= 0f) return 0f
            val bounded = scale.coerceIn(MIN_SCALE, MAX_SCALE)
            return (viewportSizePx * (bounded - MIN_SCALE) / 2f).coerceAtLeast(0f)
        }
    }
}
