package io.shenread.core.common.animation

import android.view.Choreographer
import org.junit.Assert.*
import org.junit.Test

class ReaderFrameAnimatorTest {
    @Test fun elapsedFrameTimeSkipsMissedFramesAndEndsExactlyOnce() {
        val frames = TestFrames()
        val values = mutableListOf<Float>()
        var ended = 0
        ReaderFrameAnimator(300, values::add, { ended++ }, frames).start()
        frames.tick(1000)
        frames.tick(1050)
        frames.tick(1250)
        frames.tick(1300)
        assertEquals(listOf(0f, 1f / 6, 5f / 6, 1f), values)
        assertEquals(1, ended)
        assertNull(frames.pending)
    }

    @Test fun pauseDoesNotCountSuspendedTimeAndCancelNeverCommits() {
        val frames = TestFrames()
        val values = mutableListOf<Float>()
        var ended = 0
        val animator = ReaderFrameAnimator(300, values::add, { ended++ }, frames)
        animator.start()
        frames.tick(1000)
        frames.tick(1100)
        animator.pause()
        assertNull(frames.pending)
        animator.resume()
        frames.tick(5000)
        frames.tick(5100)
        assertEquals(2f / 3, values.last())
        animator.cancel()
        assertNull(frames.pending)
        assertEquals(0, ended)
    }

    private class TestFrames : ReaderFrameAnimator.Frames {
        var pending: Choreographer.FrameCallback? = null
        override fun post(callback: Choreographer.FrameCallback) {
            pending = callback
        }
        override fun remove(callback: Choreographer.FrameCallback) {
            if (pending === callback) pending = null
        }
        fun tick(millis: Long) {
            val callback = requireNotNull(pending)
            pending = null
            callback.doFrame(millis * 1_000_000)
        }
    }
}
