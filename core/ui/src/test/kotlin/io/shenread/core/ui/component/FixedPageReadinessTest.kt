package io.shenread.core.ui.component

import io.shenread.core.model.book.PageViewport
import org.junit.Assert.*
import org.junit.Test

class FixedPageReadinessTest {
    @Test fun zoomedContinuousPositionRoundTripsThroughItsVisibleCentre() {
        val saved = PageViewport(0.4f, 0.7f, 2f)
        val surface = continuousSurfaceViewport(saved, 2000f, 1000f)
        assertEquals(0.6f, surface.y, 0.0001f)
        val restored = continuousVisibleViewport(surface, 0.7f)
        assertEquals(saved.y, restored.y, 0.0001f)
        assertEquals(saved.x, restored.x, 0.0001f)
        assertEquals(saved.zoom, restored.zoom, 0.0001f)
        assertEquals(PageViewport(), continuousSurfaceViewport(saved.copy(zoom = 1f), 2000f, 1000f))
        val bottom = saved.copy(y = 0.9f)
        val bottomSurface = continuousSurfaceViewport(bottom, 2000f, 1000f)
        assertEquals(1600, continuousScrollOffset(bottom, 2000f, 1000f))
        assertEquals(0.7f, bottomSurface.y, 0.0001f)
        assertEquals(bottom.y, continuousVisibleViewport(bottomSurface, 0.9f).y, 0.0001f)
        assertEquals(600, continuousScrollOffset(saved, 1600f, 1000f, lastPage = true))
        val lastSurface = continuousSurfaceViewport(saved, 1600f, 1000f, lastPage = true)
        assertEquals(0.60625f, lastSurface.y, 0.0001f)
        assertEquals(saved.y, continuousVisibleViewport(lastSurface, 0.6875f).y, 0.0001f)
    }

    @Test fun lateLookAheadCompletionCannotEvictAStillVisibleReadyPage() {
        val positions = mutableMapOf<Int, PageViewport>()
        val ratios = mutableMapOf<Int, Float>()
        val visible = fixedPageCallbacks(24, positions, ratios)
        val lookAhead = fixedPageCallbacks(29, positions, ratios)
        visible.onAspectRatio(1f)
        visible.onPosition(PageViewport())
        lookAhead.onAspectRatio(1f)
        lookAhead.onPosition(PageViewport())
        assertTrue(positions.containsKey(24))
        assertTrue(ratios.containsKey(24))
        lookAhead.onDisposed()
        assertEquals(setOf(24), positions.keys)
        assertEquals(setOf(24), ratios.keys)
    }

    @Test fun disposedPagesIgnoreLateViewportCallbacksAndDoNotRetainBookSizedState() {
        val positions = mutableMapOf<Int, PageViewport>()
        val ratios = mutableMapOf<Int, Float>()
        repeat(1000) { index ->
            val callbacks = fixedPageCallbacks(index, positions, ratios)
            callbacks.onAspectRatio(1f)
            callbacks.onPosition(PageViewport())
            callbacks.onDisposed()
            callbacks.onPosition(PageViewport(zoom = 2f))
            callbacks.onAspectRatio(2f)
            assertTrue(positions.isEmpty())
            assertTrue(ratios.isEmpty())
        }
    }
}
