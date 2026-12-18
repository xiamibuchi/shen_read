@file:OptIn(org.readium.r2.shared.InternalReadiumApi::class)

package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.readium.r2.shared.publication.*
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

/** Readium URLs use Android's Uri parser. */
class EpubChunkPlanTest {
    @get:Rule val temporary = TemporaryFolder()
    private val manifest = Manifest(
        metadata = Metadata(),
        readingOrder = listOf(
            Link(href = Href(requireNotNull(Url("chapter.xhtml"))), mediaType = MediaType.XHTML),
        ),
    )

    private fun source(large: Boolean): File = temporary.newFile().apply {
        ZipOutputStream(outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("chapter.xhtml"))
            val body = if (large) {
                (1..2000).joinToString("") {
                    "<p id='p$it'>第 $it 段" + "正文".repeat(100) + "</p>"
                }
            } else {
                "<p>短章节</p>"
            }
            zip.write(("<html><head><title>正文</title></head><body>$body</body></html>").toByteArray())
            zip.closeEntry()
        }
    }

    @Test fun smallBooksPersistAnEmptyPlanAndReopenWithoutRescanningZip() {
        val root = temporary.newFolder()
        val source = source(false)
        EpubChunkBook(root, source) {}.let { book ->
            assertEquals(manifest.readingOrder, book.transform(manifest).readingOrder)
            book.release()
        }
        val events = CopyOnWriteArrayList<Perf.Event>()
        Perf.sink = events::add
        try {
            val book = EpubChunkBook(root, source) {}
            assertEquals(manifest.readingOrder, book.transform(manifest).readingOrder)
            assertFalse(book.active)
            book.release()
            assertTrue(events.any { it.name == "epub.chunks.plan.hit" })
        } finally {
            Perf.sink = null
        }
    }

    @Test fun largePlansPreserveAnchorsAndMissingPartsOrBrokenPlanFallBackToRebuilding() {
        val root = temporary.newFolder()
        val source = source(true)
        val location = EpubLocation("chapter.xhtml", fragments = listOf("p1990"))
        val first = EpubChunkBook(root, source) {}
        val order = first.transform(manifest).readingOrder
        val target = first.render(location)
        assertTrue(order.size > 1)
        first.release()
        val second = EpubChunkBook(root, source) {}
        assertEquals(order, second.transform(manifest).readingOrder)
        assertEquals(target, second.render(location))
        second.release()
        val plan = root.walkTopDown().single { it.name == "plan.bin" }
        plan.writeBytes(byteArrayOf(1, 2, 3))
        val third = EpubChunkBook(root, source) {}
        assertEquals(order, third.transform(manifest).readingOrder)
        third.release()
        root.walkTopDown().first { it.extension == "xhtml" }.delete()
        val fourth = EpubChunkBook(root, source) {}
        assertEquals(order, fourth.transform(manifest).readingOrder)
        assertEquals(target, fourth.render(location))
        fourth.release()
    }
}
