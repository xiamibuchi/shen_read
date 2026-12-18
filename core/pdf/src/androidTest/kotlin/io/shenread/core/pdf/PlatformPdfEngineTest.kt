@file:Suppress("MagicNumber")

package io.shenread.core.pdf

import android.graphics.Color
import android.graphics.pdf.PdfDocument
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

class PlatformPdfEngineTest {
    @Test fun rendersPagesAndSerializesNativeAccess() {
        val file = fixture()
        val executor = Executors.newFixedThreadPool(3)
        try {
            PdfEngines.create().open(file.path).use { session ->
                assertEquals(3, session.pageCount)
                assertEquals(PdfPageSize(400, 800), session.pageSize(0))
                assertEquals(PdfPageSize(800, 400), session.pageSize(2))
                assertThrows(IllegalArgumentException::class.java) { session.pageSize(3) }
                val colours = listOf(Color.MAGENTA, Color.GREEN, Color.BLUE)
                val tasks = (0..2).map { index ->
                    executor.submit<Int> {
                        val plan = PdfGeometry.bounded(
                            PdfGeometry.plan(
                                session.pageSize(index),
                                500,
                                900,
                                io.shenread.core.model.book.PageViewport(),
                            ),
                        )
                        val bitmap = session.render(index, plan)
                        try {
                            bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
                assertEquals(colours, tasks.map { it.get() })
                assertThrows(IllegalArgumentException::class.java) {
                    session.render(0, PdfRenderPlan(10000, 10000, 1f, 0f, 0f))
                }
                assertThrows(IllegalArgumentException::class.java) {
                    session.render(0, PdfRenderPlan(10000, 1, 1f, 0f, 0f))
                }
                // Failure must not leave an open native page.
                assertEquals(PdfPageSize(400, 800), session.pageSize(0))
                session.close()
                assertThrows(IllegalStateException::class.java) { session.pageSize(0) }
            }
        } finally {
            executor.shutdownNow()
            file.delete()
        }
    }

    @Test fun damagedPdfFailsWithoutPreventingLaterOpens() {
        val file = fixture()
        try {
            val bytes = file.readBytes()
            file.writeText("%PDF-1.7\nnot a PDF body")
            assertThrows(java.io.IOException::class.java) { PdfEngines.create().open(file.path).close() }
            file.writeBytes(bytes)
            PdfEngines.create().open(file.path).use { assertEquals(3, it.pageCount) }
        } finally {
            file.delete()
        }
    }

    private fun fixture(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "pdf-engine-${UUID.randomUUID()}.pdf")
        val pdf = PdfDocument()
        try {
            for ((index, colour) in listOf(Color.MAGENTA, Color.GREEN, Color.BLUE).withIndex()) {
                val width = if (index == 2) 800 else 400
                val height = if (index == 2) 400 else 800
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(width, height, index + 1).create())
                page.canvas.drawColor(colour)
                pdf.finishPage(page)
            }
            file.outputStream().use(pdf::writeTo)
        } finally {
            pdf.close()
        }
        return file
    }
}
