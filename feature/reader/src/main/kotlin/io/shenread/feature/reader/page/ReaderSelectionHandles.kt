package io.shenread.feature.reader.page

import android.content.Context
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.hypot

/** Draw the same themed Android selection handles that Chromium uses for EPUB. */
internal class ReaderSelectionHandles(context: Context) {
    private val density = context.resources.displayMetrics.density
    private val drawables = context.obtainStyledAttributes(
        intArrayOf(
            android.R.attr.textSelectHandleLeft,
            android.R.attr.textSelectHandleRight,
        ),
    ).let { values ->
        try {
            listOf(requireNotNull(values.getDrawable(0)).mutate(), requireNotNull(values.getDrawable(1)).mutate())
        } finally {
            values.recycle()
        }
    }.onEach { it.setTint(0xff36594c.toInt()) }
    data class Handle(val anchor: PointF, val center: PointF, val start: Boolean, val bounds: RectF)
    fun handle(x: Float, y: Float, start: Boolean, width: Int): Handle {
        val drawable = drawables[if (start) 0 else 1]
        val w = drawable.intrinsicWidth.coerceAtLeast(1).toFloat()
        val h = drawable.intrinsicHeight.coerceAtLeast(1).toFloat()
        val hotspot = if (start) .75f else .25f
        val left = (x - w * hotspot).coerceIn(0f, (width - w).coerceAtLeast(0f))
        val bounds = RectF(left, y, left + w, y + h)
        return Handle(PointF(x, y), PointF(bounds.centerX(), bounds.centerY()), start, bounds)
    }
    fun draw(canvas: Canvas, handles: List<Handle>) {
        handles.forEach { handle ->
            val b = handle.bounds
            drawables[if (handle.start) 0 else 1].apply {
                setBounds(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())
                draw(canvas)
            }
        }
    }
    fun hit(x: Float, y: Float, handles: List<Handle>): Handle? = handles.minByOrNull {
        hypot(x - it.center.x, y - it.center.y)
    }?.takeIf { hypot(x - it.center.x, y - it.center.y) <= HANDLE_HIT_RADIUS_DP * density }
}

private const val HANDLE_HIT_RADIUS_DP = 24f
