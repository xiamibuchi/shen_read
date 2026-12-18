package io.shenread.core.pdf

import io.shenread.core.model.book.PageViewport
import org.junit.Assert.*
import org.junit.Test

class PdfGeometryTest {
    @Test fun fitAndClampKeepThePageVisible() {
        val page = PdfPageSize(400, 800)
        val fit = PdfGeometry.plan(page, 600, 600, PageViewport())
        assertEquals(0.75f, fit.scale, 0.001f)
        assertEquals(150f, fit.x, 0.001f)
        assertEquals(0f, fit.y, 0.001f)
        val clamped = PdfGeometry.normalize(page, 600, 600, PageViewport(-10f, 10f, 4f))
        assertEquals(0.25f, clamped.x, 0.001f)
        assertEquals(0.875f, clamped.y, 0.001f)
        assertEquals(clamped, PdfGeometry.normalize(page, 600, 600, clamped))
    }

    @Test fun invalidSavedPositionFallsBackToFitAndZoomIsBounded() {
        val page = PdfPageSize(600, 800)
        assertEquals(
            PageViewport(),
            PdfGeometry.normalize(page, 600, 800, PageViewport(Float.NaN, Float.POSITIVE_INFINITY, Float.NaN)),
        )
        assertEquals(8f, PdfGeometry.normalize(page, 600, 800, PageViewport(0.5f, 0.5f, 100f)).zoom)
        assertEquals(1f, PdfGeometry.normalize(page, 600, 800, PageViewport(0.5f, 0.5f, -1f)).zoom)
    }

    @Test fun rasterBudgetDoesNotGrowWithPageSizeOrZoom() {
        for ((width, height) in listOf(320 to 600, 1440 to 3200, 8000 to 8000, 1 to 30000)) {
            for (zoom in listOf(1f, 2.5f, 8f)) {
                val original = PdfGeometry.plan(
                    PdfPageSize(1000, 100000),
                    width,
                    height,
                    PageViewport(0.5f, 0.5f, zoom),
                )
                val raster = PdfGeometry.bounded(original)
                assertTrue(raster.width > 0 && raster.height > 0)
                assertTrue(raster.width.toLong() * raster.height <= 2_000_000)
                assertTrue(maxOf(raster.width, raster.height) <= 2048)
                assertTrue(raster.scale > 0 && raster.scale <= original.scale)
                assertEquals(original.x / original.scale, raster.x / raster.scale, 0.1f)
                assertEquals(original.y / original.scale, raster.y / raster.scale, 0.1f)
            }
        }
    }

    @Test fun normalizedLocationSurvivesViewportResize() {
        val page = PdfPageSize(600, 800)
        val saved = PageViewport(0.6f, 0.7f, 4f)
        assertEquals(saved, PdfGeometry.normalize(page, 360, 640, saved))
        assertEquals(saved, PdfGeometry.normalize(page, 640, 360, saved))
    }
}
