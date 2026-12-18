// Shading and opacity are visual tuning parameters.
@file:Suppress("MagicNumber")

package io.shenread.feature.reader.page

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import io.shenread.core.common.animation.ReaderFrameAnimator
import io.shenread.core.common.animation.ReaderTurnLimiter
import io.shenread.core.model.settings.ReaderPageTurnEffect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Owns only the two visible pages. Navigation is committed after the presentation settles. */
internal class TextPageTurn(
    private val invalidate: () -> Unit,
    private val commit: (Int) -> Unit,
    private val limiter: ReaderTurnLimiter = ReaderTurnLimiter(),
) {
    private var permit: ReaderTurnLimiter.Permit? = null
    var onFailure: (() -> Unit)? = null
    var target: Int? = null
        private set
    var progress = 0f
        private set
    internal var direction = 1
        private set
    private var startProgress = 0f
    private val prepared = mutableMapOf<Int, Bitmap>()
    private var preparationFailed = false
    private var effect = ReaderPageTurnEffect.SLIDE
    private var source: Bitmap? = null
    private var destination: Bitmap? = null
    private var animator: ReaderFrameAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun prepare(
        current: Int,
        index: Int,
        direction: Int,
        effect: ReaderPageTurnEffect,
        width: Int,
        height: Int,
        draw: (Canvas, Int) -> Unit,
    ) {
        cancel()
        if (width <= 0 || height <= 0) return
        permit = limiter.acquire() ?: return
        startProgress = 0f
        this.direction = direction
        this.effect = effect
        try {
            source = prepared[current] ?: capturePage(current, width, height, draw)
            destination = prepared[index] ?: capturePage(index, width, height, draw)
            target = index
        } catch (_: OutOfMemoryError) {
            cancel()
            onFailure?.invoke()
        }
    }

    fun warm(indices: List<Int>, width: Int, height: Int, draw: (Canvas, Int) -> Unit) {
        if (target != null || preparationFailed || width <= 0 || height <= 0) return
        val stale = prepared.keys - indices.toSet()
        stale.forEach { prepared.remove(it)?.recycle() }
        try {
            indices.forEach { page ->
                if (page !in prepared) prepared[page] = capturePage(page, width, height, draw)
            }
        } catch (_: OutOfMemoryError) {
            clearPrepared()
            preparationFailed = true
        }
    }

    fun clearPrepared() {
        cancel()
        preparationFailed = false
        prepared.values.forEach(Bitmap::recycle)
        prepared.clear()
    }

    private fun capturePage(page: Int, width: Int, height: Int, draw: (Canvas, Int) -> Unit): Bitmap {
        val scale = minOf(1.0, sqrt(MAX_PIXELS.toDouble() / (width.toDouble() * height))).toFloat()
        val bitmap = Bitmap.createBitmap(
            max(1, (width * scale).toInt()),
            max(1, (height * scale).toInt()),
            Bitmap.Config.ARGB_8888,
        )
        try {
            Canvas(bitmap).apply {
                scale(scale, scale)
                draw(this, page)
            }
            bitmap.prepareToDraw()
            return bitmap
        } catch (error: OutOfMemoryError) {
            bitmap.recycle()
            throw error
        }
    }

    fun grab(): Boolean {
        if (target == null) return false
        animator?.cancel()
        animator = null
        startProgress = progress
        return true
    }

    fun drag(distance: Float, width: Int) {
        if (target == null || width <= 0) return
        progress = (startProgress + distance * direction / width).coerceIn(0f, 1f)
        invalidate()
    }

    fun settle(complete: Boolean, durationMs: Int, animated: Boolean) {
        val page = target ?: return
        val end = if (complete) 1f else 0f
        if (!animated || abs(end - progress) < 0.001f) {
            if (complete) permit = null
            cancel()
            if (complete) commit(page)
            return
        }
        animator?.cancel()
        val from = progress
        animator = ReaderFrameAnimator(
            (durationMs * abs(end - from)).toLong().coerceAtLeast(1),
            update = { fraction ->
                val eased = 1f - (1f - fraction) * (1f - fraction)
                progress = from + (end - from) * eased
                invalidate()
            },
            complete = {
                if (complete) permit = null
                cancel()
                if (complete) commit(page)
            },
        ).also { it.start() }
    }

    fun cancel() {
        permit?.cancel()
        permit = null
        animator?.let {
            animator = null
            it.cancel()
        }
        target = null
        progress = 0f
        source?.takeUnless { it in prepared.values }?.recycle()
        destination?.takeUnless { it in prepared.values }?.recycle()
        source = null
        destination = null
        invalidate()
    }

    fun draw(canvas: Canvas, width: Int, height: Int): Boolean {
        val old = source ?: return false
        val next = destination ?: return false
        val w = width.toFloat()
        val h = height.toFloat()
        val bounds = RectF(0f, 0f, w, h)
        fun page(bitmap: Bitmap, x: Float = 0f, alpha: Int = 255) {
            canvas.save()
            canvas.translate(x, 0f)
            paint.color = Color.WHITE
            paint.alpha = alpha
            canvas.drawBitmap(bitmap, null, bounds, paint)
            canvas.restore()
        }
        when (effect) {
            ReaderPageTurnEffect.FADE -> {
                page(next)
                page(old, alpha = ((1f - progress) * 255).toInt())
            }

            ReaderPageTurnEffect.COVER -> {
                if (direction > 0) {
                    page(old)
                    page(next, w * (1f - progress))
                } else {
                    page(next)
                    page(old, w * progress)
                }
                val edge = w * (if (direction > 0) 1f - progress else progress)
                paint.color = Color.argb(45, 0, 0, 0)
                canvas.drawRect(edge, 0f, edge + w * 0.018f, h, paint)
            }

            else -> {
                page(old, -direction * w * progress)
                page(next, direction * w * (1f - progress))
            }
        }
        return true
    }

    private companion object {
        const val MAX_PIXELS = 2_000_000
    }
}
