package io.shenread.core.comic

import io.shenread.core.model.settings.ComicReadingAxis
import org.junit.Assert.*
import org.junit.Test

class ComicContinuousGeometryTest {
    @Test fun renderWindowsStayStableAndCoverEveryVisiblePositionIncludingTheTail() {
        val first = comicRenderWindow(ComicPageWindow(0, 800, 24_000, 0, 300, 1200))
        assertEquals(first, comicRenderWindow(ComicPageWindow(799, 800, 24_000, 100, 300, 1200)))
        for (offset in 0..23_200 step 97) {
            val visible = ComicPageWindow(offset, 800, 24_000, 900, 300, 1200)
            val render = comicRenderWindow(visible)
            assertTrue(render.topPx <= visible.topPx)
            assertTrue(render.topPx + render.heightPx >= visible.topPx + visible.heightPx)
            assertTrue(render.leftPx <= visible.leftPx)
            assertTrue(render.leftPx + render.widthPx >= visible.leftPx + visible.widthPx)
            assertTrue(render.heightPx <= 2400)
            assertTrue(render.topPx + render.heightPx <= render.pageHeightPx)
        }
    }

    @Test fun horizontalFitsHeightButLongStripsRetainReadableWidth() {
        assertEquals(ComicPageSize(200, 400), comicContinuousPageSize(300, 400, .5f, 1f, ComicReadingAxis.HORIZONTAL))
        val tall = comicContinuousPageSize(300, 400, .03f, 1f, ComicReadingAxis.HORIZONTAL)
        assertEquals(300, tall.width)
        assertEquals(10_000, tall.height)
    }

    @Test fun rtlScrollSelectsTheRightSideWithoutMirroringTheImage() {
        val size = ComicPageSize(400, 200)
        val viewport = ComicPageSize(100, 200)
        val first = comicContinuousWindow(size, viewport, 0, ComicReadingAxis.HORIZONTAL, true, .5f)
        assertEquals(300, first.leftPx)
        assertEquals(.875f, first.centreX, .001f)
        val moved = comicContinuousWindow(size, viewport, -120, ComicReadingAxis.HORIZONTAL, true, .5f)
        assertEquals(180, moved.leftPx)
        assertEquals(.575f, comicVisibleMainCentre(ComicScrollItem(0, -120, 400), 100, true), .001f)
    }

    @Test fun currentPageDoesNotAlternateAtSmallBoundaryMovementsOrGaps() {
        val items = listOf(ComicScrollItem(0, -490, 1000), ComicScrollItem(1, 510, 1000))
        assertEquals(0, comicActivePage(items, 1000, 0))
        assertEquals(1, comicActivePage(items.map { it.copy(offset = it.offset - 100) }, 1000, 0))
        assertEquals(1, comicActivePage(items, 1000, 1))
    }

    @Test fun sameSourceHalvesKeepSeparateCropMappings() {
        val right = ComicViewportMapping(ComicImageRegion(200, 20, 380, 180), 400, 200)
        val left = ComicViewportMapping(ComicImageRegion(20, 20, 200, 180), 400, 200)
        assertEquals(.725f, right.toSource(io.shenread.core.model.book.PageViewport()).x, .001f)
        assertEquals(.275f, left.toSource(io.shenread.core.model.book.PageViewport()).x, .001f)
    }
}
