@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.data.repository.BookmarkRepository
import io.shenread.core.domain.localbook.ImportLocalBookUseCase
import io.shenread.core.model.book.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

@EntryPoint
@InstallIn(SingletonComponent::class)
interface PdfWorkflowDependencies {
    fun imports(): ImportLocalBookUseCase
    fun books(): BookRepository
    fun positions(): LocalBookRepository
    fun publications(): LocalPublicationRepository
    fun bookmarks(): BookmarkRepository
}

@HiltAndroidTest
class PdfWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun importReadZoomBookmarkReopenAndExport() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, PdfWorkflowDependencies::class.java)
        val title = "PDF 验收-${UUID.randomUUID()}"
        val source = pdfFixture(File(context.cacheDir, "$title.pdf"))
        val bytes = source.readBytes()
        val exported = File(context.cacheDir, "export-${UUID.randomUUID()}.pdf")
        var id: BookId? = null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                deps.imports().start(Uri.fromFile(source).toString())
                waitText(title)
                id = deps.books().observeBookshelf().first().first { it.name == title }.id
                assertEquals("loc_book:pdf", deps.books().getBook(id!!)!!.origin)
                assertEquals(3, deps.books().getBook(id!!)!!.totalChapterCount)
                compose.onNode(hasText(title) and hasAnyAncestor(hasTestTag("shelf-books"))).performClick()
                waitPage(1, Color.MAGENTA)
                zoomAndRestoreBookmark(deps, id!!)
                activity.recreate()
                waitPage(1, Color.MAGENTA)
                waitPosition(deps, id!!) { (it.viewport?.zoom ?: 1f) > 1.5f }
                compose.onNodeWithText("下一页").performClick()
                waitPage(2, Color.GREEN)
                compose.onNodeWithText("目录").performClick()
                waitText("第 3 页")
                compose.onNodeWithText("第 3 页").performClick()
                waitPage(3, Color.BLUE)
                waitPosition(deps, id!!) { it.chapterIndex == 2 }
                verifyProgressAfterReturningFromBookDetails(deps, id!!)
                val saved = deps.positions().position(id!!)!!
                val duplicate = deps.publications().commit(
                    deps.publications().prepare(Uri.fromFile(source).toString()),
                    null,
                )
                assertEquals(id, duplicate.bookId)
                assertEquals(saved, deps.positions().position(id!!))
                assertEquals("pdf-page-v1", saved.resource)
                assertEquals("pdf-page:2", saved.pageId)
            }
            source.delete()
            ActivityScenario.launch(MainActivity::class.java).use {
                waitText(title)
                compose.onNode(hasText(title) and hasAnyAncestor(hasTestTag("shelf-books"))).performClick()
                waitPage(3, Color.BLUE)
                deps.publications().exportOriginal(id!!, Uri.fromFile(exported).toString())
                assertArrayEquals(bytes, exported.readBytes())
            }
            val directory = File(context.filesDir, "local-publications/${id!!.value.substringAfterLast('/')}")
            deps.books().remove(id!!)
            assertFalse(directory.exists())
            assertNull(deps.books().getBook(id!!))
            id = null
        } finally {
            deps.imports().cancel()
            id?.let { deps.books().remove(it) }
            source.delete()
            exported.delete()
        }
    }

    private fun verifyProgressAfterReturningFromBookDetails(deps: PdfWorkflowDependencies, id: BookId) {
        compose.onNodeWithText("更多").performClick()
        compose.onNodeWithText("书籍信息").performClick()
        waitText("阅读 PDF")
        compose.onNodeWithText("阅读 PDF").performClick()
        waitPage(3, Color.BLUE)
        compose.onNodeWithText("上一页").performClick()
        waitPage(2, Color.GREEN)
        waitPosition(deps, id) { it.chapterIndex == 1 }
        compose.onNodeWithText("更多").performClick()
        compose.onNodeWithText("书籍信息").performClick()
        waitText("阅读 PDF")
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitUntil(10_000) { compose.onAllNodesWithText("书籍详情").fetchSemanticsNodes().isEmpty() }
        waitPage(2, Color.GREEN)
        waitPosition(deps, id) { it.chapterIndex == 1 }
        compose.onNodeWithText("上一页").performClick()
        waitPage(1, Color.MAGENTA)
        waitPosition(deps, id) { it.chapterIndex == 0 }
        compose.onNodeWithText("目录").performClick()
        waitText("第 3 页")
        compose.onNodeWithText("第 3 页").performClick()
        waitPage(3, Color.BLUE)
        waitPosition(deps, id) { it.chapterIndex == 2 }
    }

    @Test fun recognisesRenamedPdfAndRejectsBrokenPdfWithoutPublishing() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context, PdfWorkflowDependencies::class.java)
        val source = pdfFixture(File(context.cacheDir, "renamed-${UUID.randomUUID()}.txt"))
        var id: BookId? = null
        try {
            val preview = deps.publications().prepare(Uri.fromFile(source).toString()) as LocalPublicationPreview.Pdf
            assertEquals(3, preview.pageCount)
            id = deps.publications().commit(preview, null).bookId
            val before = deps.books().observeBookshelf().first().size
            source.writeText("%PDF-1.7\ninvalid body")
            try {
                deps.publications().prepare(Uri.fromFile(source).toString())
                fail("Broken PDF should fail")
            } catch (_: java.io.IOException) {
                assertEquals(before, deps.books().observeBookshelf().first().size)
                val root = File(context.filesDir, "local-publications")
                assertTrue(root.listFiles().orEmpty().none { it.name.startsWith("staging-") })
            }
        } finally {
            id?.let { deps.books().remove(it) }
            source.delete()
        }
    }

    private fun zoomAndRestoreBookmark(deps: PdfWorkflowDependencies, id: BookId) {
        compose.onNodeWithContentDescription("第 1 页").performTouchInput {
            pinch(
                center - Offset(40f, 0f),
                center + Offset(40f, 0f),
                center - Offset(150f, 0f),
                center + Offset(150f, 0f),
                500,
            )
        }
        waitPosition(deps, id) { (it.viewport?.zoom ?: 1f) > 1.5f }
        compose.onNodeWithText("目录").performClick()
        compose.onNodeWithTag("reader-navigation-tab-1").performClick()
        compose.onNodeWithTag("reader-current-bookmark").performClick()
        compose.waitUntil(15_000) { runBlocking { deps.bookmarks().observeByBook(id).first().size == 1 } }
        compose.onNodeWithTag("reader-toc-overlay").performTouchInput { click(Offset(width - 8f, centerY)) }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("reader-toc-panel").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription("第 1 页").performTouchInput {
            click()
            advanceEventTime(80)
            click()
        }
        waitPosition(deps, id) { (it.viewport?.zoom ?: 1f) < 1.1f }
        compose.onNodeWithText("目录").performClick()
        compose.onNodeWithTag("reader-navigation-tab-1").performClick()
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasText("第 1 页") and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("第 1 页") and hasClickAction()).performClick()
        waitPosition(deps, id) { (it.viewport?.zoom ?: 1f) > 1.5f }
        // A real gesture after jumping proves the surface restored, rather than only the stored locator.
        compose.onNodeWithContentDescription("第 1 页").performTouchInput {
            click()
            advanceEventTime(80)
            click()
        }
        waitPosition(deps, id) { (it.viewport?.zoom ?: 1f) < 1.1f }
        compose.onNodeWithContentDescription("第 1 页").performTouchInput {
            pinch(
                center - Offset(40f, 0f),
                center + Offset(40f, 0f),
                center - Offset(150f, 0f),
                center + Offset(150f, 0f),
                500,
            )
        }
        waitPosition(deps, id) { (it.viewport?.zoom ?: 1f) > 1.5f }
    }

    private fun waitText(text: String) = compose.waitUntil(20_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun waitPosition(deps: PdfWorkflowDependencies, id: BookId, matches: (ReadingLocator) -> Boolean) {
        compose.waitUntil(20_000) { runBlocking { deps.positions().position(id)?.let(matches) == true } }
    }
    private fun waitPage(page: Int, colour: Int) = compose.waitUntil(20_000) {
        runCatching {
            val pixels = compose.onNodeWithContentDescription("第 $page 页").captureToImage().toPixelMap()
            pixels[pixels.width / 2, pixels.height / 2].toArgb() == colour
        }.getOrDefault(false)
    }
}

private fun pdfFixture(file: File): File {
    val pdf = PdfDocument()
    try {
        for ((index, colour) in listOf(Color.MAGENTA, Color.GREEN, Color.BLUE).withIndex()) {
            val width = if (index == 2) 800 else 400 + index * 200
            val height = if (index == 2) 400 else 800
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(width, height, index + 1).create())
            page.canvas.drawColor(colour)
            page.canvas.drawText(
                "PDF vector page ${index + 1}",
                20f,
                40f,
                Paint().apply {
                    color = Color.BLACK
                    textSize =
                        18f
                },
            )
            pdf.finishPage(page)
        }
        file.outputStream().use(pdf::writeTo)
    } finally {
        pdf.close()
    }
    return file
}
