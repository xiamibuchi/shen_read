@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.LocalPublicationPreview
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID

@HiltAndroidTest
class Azw4WorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun importReplicaReadBookmarkReopenAndExportOriginal() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, PdfWorkflowDependencies::class.java)
        val title = "AZW4 验收-" + UUID.randomUUID()
        val expectedPdf = replicaPdf()
        val source = replicaFixture(File(context.cacheDir, title + ".azw4"), pdfBytes = expectedPdf)
        val raw = source.readBytes()
        val exported = File(context.cacheDir, "export-" + UUID.randomUUID() + ".azw4")
        var id: BookId? = null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                deps.imports().start(Uri.fromFile(source).toString())
                waitText(title)
                val book = deps.books().observeBookshelf().first().first { it.name == title }
                id = book.id
                assertEquals("loc_book:azw4", book.origin)
                assertEquals(3, book.totalChapterCount)
                compose.onNode(hasText(title) and hasClickAction()).performClick()
                waitPage(1, Color.MAGENTA)
                compose.onNodeWithText("下一页").performClick()
                waitPage(2, Color.GREEN)
                compose.onNodeWithText("目录").performClick()
                compose.onNodeWithTag("reader-navigation-tab-1").performClick()
                compose.onNodeWithTag("reader-current-bookmark").performClick()
                compose.waitUntil(15_000) { runBlocking { deps.bookmarks().observeByBook(book.id).first().size == 1 } }
                compose.onNodeWithTag("reader-toc-overlay").performTouchInput {
                    click(androidx.compose.ui.geometry.Offset(width - 8f, centerY))
                }
                activity.recreate()
                waitPage(2, Color.GREEN)
                compose.waitUntil(15_000) { runBlocking { deps.positions().position(book.id)?.chapterIndex == 1 } }
                val position = deps.positions().position(book.id)!!
                val duplicate = deps.publications().commit(
                    deps.publications().prepare(Uri.fromFile(source).toString()),
                    null,
                )
                assertEquals(book.id, duplicate.bookId)
                assertEquals(position, deps.positions().position(book.id))
                assertEquals("pdf-page-v1", position.resource)
                val directory = File(context.filesDir, "local-publications/" + book.id.value.substringAfterLast('/'))
                assertTrue(File(directory, "converted-v1.pdf").isFile)
                assertArrayEquals(expectedPdf, File(directory, "converted-v1.pdf").readBytes())
                assertTrue(File(directory, "mobi-conversion.json").isFile)
            }
            source.delete()
            ActivityScenario.launch(MainActivity::class.java).use {
                waitText(title)
                compose.onNode(hasText(title) and hasClickAction()).performClick()
                waitPage(2, Color.GREEN)
                deps.publications().exportOriginal(id!!, Uri.fromFile(exported).toString())
                assertArrayEquals(raw, exported.readBytes())
            }
            val directory = File(context.filesDir, "local-publications/" + id!!.value.substringAfterLast('/'))
            deps.books().remove(id!!)
            assertFalse(directory.exists())
            id = null
        } finally {
            deps.imports().cancel()
            id?.let { deps.books().remove(it) }
            source.delete()
            exported.delete()
        }
    }

    @Test fun compressedAndRenamedReplicaIsDetectedAndDrmOrDamagedIndexNeverPublishes() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context, PdfWorkflowDependencies::class.java)
        val source = File(context.cacheDir, "replica-" + UUID.randomUUID() + ".txt")
        val before = deps.books().observeBookshelf().first().map { it.id }.toSet()
        try {
            replicaFixture(source, compressed = true)
            val preview = deps.publications().prepare(Uri.fromFile(source).toString()) as LocalPublicationPreview.Pdf
            assertEquals("azw4", preview.format)
            assertEquals(3, preview.pageCount)
            deps.publications().discard(preview)
            for (mode in 1..3) {
                replicaFixture(source, protected = mode == 1, malformed = mode == 2, multiple = mode == 3)
                try {
                    deps.publications().prepare(Uri.fromFile(source).toString())
                    fail("Unsupported replica must be rejected")
                } catch (error: Exception) {
                    assertTrue(error.message.orEmpty().let { "DRM" in it || "索引" in it || "多个 PDF" in it })
                }
                assertEquals(before, deps.books().observeBookshelf().first().map { it.id }.toSet())
                assertTrue(
                    File(context.filesDir, "local-publications").listFiles().orEmpty().none {
                        it.name.startsWith("staging-")
                    },
                )
            }
        } finally {
            source.delete()
        }
    }

    private fun waitText(text: String) = compose.waitUntil(20_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitPage(page: Int, color: Int) = compose.waitUntil(20_000) {
        runCatching {
            val pixels = compose.onNodeWithContentDescription("第 " + page + " 页").captureToImage().toPixelMap()
            pixels[pixels.width / 2, pixels.height / 2].toArgb() == color
        }.getOrDefault(false)
    }
}

internal fun replicaFixture(
    file: File,
    compressed: Boolean = false,
    protected: Boolean = false,
    malformed: Boolean = false,
    multiple: Boolean = false,
    pdfBytes: ByteArray = replicaPdf(),
): File {
    // Force the embedded PDF to cross PalmDB records without changing any PDF bytes.
    val offset = 7001
    val body = ByteBuffer.allocate(offset + pdfBytes.size).apply {
        put("%MOP".toByteArray())
        putInt(if (multiple) 2 else 1)
        putInt(1)
        putInt(if (malformed) Int.MAX_VALUE else offset)
        putInt(pdfBytes.size)
        position(offset)
        put(pdfBytes)
    }.array()
    return mobiFixture(file, "Print Replica", compressed, protected, body)
}

private fun replicaPdf(): ByteArray {
    val pdf = PdfDocument()
    return try {
        for ((i, color) in listOf(Color.MAGENTA, Color.GREEN, Color.BLUE).withIndex()) {
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(400, 800, i + 1).create())
            page.canvas.drawColor(color)
            pdf.finishPage(page)
        }
        ByteArrayOutputStream().apply { pdf.writeTo(this) }.toByteArray()
    } finally {
        pdf.close()
    }
}
