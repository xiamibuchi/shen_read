package io.shenread.core.common.animation

import android.view.Choreographer

/** Reader-owned frame timing. Android's animator duration scale must not change page turns. */
class ReaderFrameAnimator(
    private val durationMs: Long,
    private val update: (Float) -> Unit,
    private val complete: () -> Unit,
    private val frames: Frames = DisplayFrames(),
) {
    interface Frames {
        fun post(callback: Choreographer.FrameCallback)
        fun remove(callback: Choreographer.FrameCallback)
    }

    private var running = false
    private var paused = false
    private var origin: Long? = null
    private var elapsed = 0L
    private var carried = 0L
    private val callback = Choreographer.FrameCallback(::frame)

    fun start() {
        cancel()
        running = true
        elapsed = 0L
        carried = 0L
        origin = null
        frames.post(callback)
    }

    fun cancel() {
        running = false
        paused = false
        frames.remove(callback)
    }

    fun pause() {
        if (!running || paused) return
        paused = true
        frames.remove(callback)
    }

    fun resume() {
        if (!running || !paused) return
        paused = false
        origin = null
        carried = elapsed
        frames.post(callback)
    }

    private fun frame(timeNanos: Long) {
        if (!running || paused) return
        val start = origin ?: timeNanos.also { origin = it }
        elapsed = carried + (timeNanos - start).coerceAtLeast(0L)
        val fraction = if (durationMs <= 0) {
            1f
        } else {
            (elapsed.toDouble() / (durationMs * NANOS_PER_MS)).toFloat().coerceIn(0f, 1f)
        }
        update(fraction)
        if (!running || paused) return
        if (fraction >= 1f) {
            running = false
            complete()
        } else {
            frames.post(callback)
        }
    }

    private class DisplayFrames : Frames {
        private val choreographer = Choreographer.getInstance()
        override fun post(callback: Choreographer.FrameCallback) = choreographer.postFrameCallback(callback)
        override fun remove(callback: Choreographer.FrameCallback) = choreographer.removeFrameCallback(callback)
    }

    private companion object {
        const val NANOS_PER_MS = 1_000_000.0
    }
}
