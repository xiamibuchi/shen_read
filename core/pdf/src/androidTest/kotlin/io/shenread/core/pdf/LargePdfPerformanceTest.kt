@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.core.pdf

import android.os.Debug
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.book.PageViewport
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/** Stream-written fixture avoids testing the PDF generator's memory instead of the reader's. */
class LargePdfPerformanceTest {
    @Test fun randomJumpsAndZoomInto1200PageLargeImageDocument() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("readerPerformance") == "true")
        val file = File(instrumentation.targetContext.cacheDir, "reader-stress-1200.pdf")
        try {
            largePdf(file, 1200)
            if (InstrumentationRegistry.getArguments().getString("keepStressFixture") == "true") {
                file.copyTo(
                    File(instrumentation.targetContext.getExternalFilesDir(null), "reader-large-source.pdf"),
                    true,
                )
            }
            val report = JSONObject().put("fileBytes", file.length()).put("pages", 1200)
            val times = JSONArray()
            val memories = JSONArray()
            val start = SystemClock.elapsedRealtime()
            PdfEngines.create().open(file.path).use { session ->
                report.put("openMs", SystemClock.elapsedRealtime() - start)
                assertEquals(1200, session.pageCount)
                repeat(36) { turn ->
                    val index = (turn * 997) % session.pageCount
                    val stamp = SystemClock.elapsedRealtime()
                    val position = PageViewport(.2f + turn % 4 * .2f, .3f, if (turn % 3 == 0) 8f else 1f)
                    val plan = PdfGeometry.bounded(PdfGeometry.plan(session.pageSize(index), 1600, 2400, position))
                    val bitmap = session.render(index, plan)
                    try {
                        assertTrue(bitmap.allocationByteCount <= 8_000_000)
                        assertEquals(plan.width, bitmap.width)
                        assertEquals(plan.height, bitmap.height)
                        assertFalse(bitmap.isRecycled)
                    } finally {
                        bitmap.recycle()
                    }
                    times.put(SystemClock.elapsedRealtime() - stamp)
                    memories.put(
                        JSONObject().put("turn", turn).put("appPssMiB", Debug.getPss() / 1024.0)
                            .put("nativeHeapMiB", Debug.getNativeHeapAllocatedSize() / 1048576.0),
                    )
                }
            }
            report.put("randomJumpRenderMs", times).put("memorySamples", memories)
            // Reopen after all native pages/document handles were released.
            PdfEngines.create().open(file.path).use { assertEquals(1200, it.pageCount) }
            report.put("appPssAfterCloseMiB", Debug.getPss() / 1024.0)
            File(instrumentation.targetContext.cacheDir, "reader-large-pdf.json").writeText(report.toString(2))
        } finally {
            file.delete()
        }
    }
}

private fun largePdf(file: File, pages: Int) {
    val image = 3 + pages * 2
    val offsets = LongArray(image + 1)
    var written = 0L
    file.outputStream().buffered().use { output ->
        fun bytes(value: ByteArray) {
            output.write(value)
            written += value.size
        }
        fun text(value: String) = bytes(value.toByteArray(Charsets.US_ASCII))
        fun obj(id: Int, value: String) {
            offsets[id] = written
            text("$id 0 obj\n$value\nendobj\n")
        }
        text("%PDF-1.4\n")
        obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        obj(
            2,
            "<< /Type /Pages /Count $pages /Kids [" + (0 until pages).joinToString(" ") { "${3 + it * 2} 0 R" } +
                " ] >>",
        )
        repeat(pages) { index ->
            val page = 3 + index * 2
            obj(
                page,
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 600 800] " +
                    "/Resources << /XObject << /Scan $image 0 R >> >> /Contents ${page + 1} 0 R >>",
            )
            val content = "q 600 0 0 800 0 0 cm /Scan Do Q\n"
            obj(page + 1, "<< /Length ${content.length} >>\nstream\n$content" + "endstream")
        }
        offsets[image] = written
        val length = 4000 * 4000 * 3
        text(
            "$image 0 obj\n<< /Type /XObject /Subtype /Image /Width 4000 /Height 4000 " +
                "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Length $length >>\nstream\n",
        )
        val block = ByteArray(48_000) { (it * 31 % 251).toByte() }
        repeat(length / block.size) { bytes(block) }
        text("\nendstream\nendobj\n")
        val xref = written
        text("xref\n0 ${offsets.size}\n0000000000 65535 f \n")
        for (id in 1 until offsets.size) text(String.format(Locale.ROOT, "%010d 00000 n \n", offsets[id]))
        text("trailer\n<< /Size ${offsets.size} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
    }
}
