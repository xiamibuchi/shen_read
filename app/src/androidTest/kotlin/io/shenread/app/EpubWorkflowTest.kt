@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Rect
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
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
import io.shenread.core.data.repository.ReaderSettingsRepository
import io.shenread.core.domain.localbook.ImportLocalBookUseCase
import io.shenread.core.model.book.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@EntryPoint
@InstallIn(SingletonComponent::class)
interface EpubWorkflowDependencies {
    fun imports(): ImportLocalBookUseCase
    fun books(): BookRepository
    fun positions(): LocalBookRepository
    fun publications(): LocalPublicationRepository
    fun bookmarks(): BookmarkRepository
    fun settings(): ReaderSettingsRepository
}

@HiltAndroidTest
class EpubWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun importReadTocBookmarkRecreateAndExport() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, EpubWorkflowDependencies::class.java)
        val originalSettings = deps.settings().settings.first()
        val title = "EPUB 验收-${UUID.randomUUID()}"
        val source = epubFixture(File(context.cacheDir, "$title.epub"), title)
        val bytes = source.readBytes()
        val exported = File(context.cacheDir, "export-${UUID.randomUUID()}.epub")
        var id: BookId? = null
        try {
            ActivityScenario.launch(MainActivity::class.java).let { activity ->
                try {
                    deps.imports().start(Uri.fromFile(source).toString())
                    waitText(title)
                    id = deps.books().observeBookshelf().first().first { it.name == title }.id
                    val book = deps.books().getBook(id!!)!!
                    assertEquals("EPUB 测试作者", book.author)
                    assertEquals("loc_book:epub", book.origin)
                    assertEquals(2, book.totalChapterCount)
                    compose.onNode(hasText(title) and hasClickAction()).performClick()
                    waitPosition(deps, id!!) { it.chapterIndex == 0 }
                    waitResource(activity, "ch1.xhtml")
                    waitIllustration(activity)
                    showReaderMenu()
                    compose.onNodeWithText("目录").performClick()
                    waitText("第一节中段")
                    compose.onNodeWithText("第二节锚点").performClick()
                    waitPosition(deps, id!!) { it.chapterIndex == 1 && (it.epub?.progression ?: 0.0) > 0.1 }
                    val anchor = deps.positions().position(id!!)!!
                    assertEquals("epub-v1", anchor.resource)
                    val duplicate = deps.publications().commit(
                        deps.publications().prepare(Uri.fromFile(source).toString()),
                        null,
                    )
                    assertEquals(id, duplicate.bookId)
                    val afterDuplicate = requireNotNull(deps.positions().position(id!!))
                    assertEquals(anchor.revision, afterDuplicate.revision)
                    assertEquals(anchor.chapterIndex, afterDuplicate.chapterIndex)
                    assertEquals(anchor.epub?.href, afterDuplicate.epub?.href)
                    assertEquals(anchor.epub?.fragments, afterDuplicate.epub?.fragments)
                    source.delete()
                    showReaderMenu()
                    compose.onNodeWithText("目录").performClick()
                    compose.onNodeWithTag("reader-navigation-tab-1").performClick()
                    compose.onNodeWithTag("reader-current-bookmark").performClick()
                    compose.waitUntil(15_000) { runBlocking { deps.bookmarks().observeByBook(id!!).first().size == 1 } }
                    val bookmark = deps.bookmarks().observeByBook(id!!).first().single()
                    closeReaderDrawer()
                    activity.recreate()
                    waitResource(activity, "ch2.xhtml")
                    waitPosition(deps, id!!) { it.chapterIndex == 1 && (it.epub?.progression ?: 0.0) > 0.1 }
                    showReaderMenu()
                    compose.onNodeWithText("外观").performClick()
                    compose.onNodeWithTag("reader-font-larger").performClick()
                    compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).onLast()
                        .performSemanticsAction(SemanticsActions.Dismiss) { it() }
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag("reader-appearance-sheet").fetchSemanticsNodes().isEmpty()
                    }
                    showReaderMenu()
                    compose.onNodeWithText("目录").performClick()
                    waitText("第一节")
                    compose.onNodeWithText("第一节").performClick()
                    waitPosition(deps, id!!) { it.chapterIndex == 0 }
                    showReaderMenu()
                    compose.onNodeWithText("目录").performClick()
                    compose.onNodeWithTag("reader-navigation-tab-1").performClick()
                    compose.onNode(
                        hasText(bookmark.chapterTitle) and hasAnyAncestor(hasTestTag("reader-bookmarks-list")),
                    ).performClick()
                    waitPosition(deps, id!!) { it.chapterIndex == 1 && (it.epub?.progression ?: 0.0) > 0.1 }
                    deps.publications().exportOriginal(id!!, Uri.fromFile(exported).toString())
                    assertArrayEquals(bytes, exported.readBytes())
                } finally {
                    activity.onActivity { it.finish() }
                }
            }
            deps.books().remove(id!!)
            assertNull(deps.publications().epub(id!!))
            id = null
        } finally {
            deps.imports().cancel()
            deps.settings().update(originalSettings)
            id?.let { deps.books().remove(it) }
            source.delete()
            exported.delete()
        }
    }

    @Test fun detectsRenamedEpub2AndRejectsBrokenPackageWithoutAddingBook() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context, EpubWorkflowDependencies::class.java)
        val title = "EPUB2-${UUID.randomUUID()}"
        val source = epubFixture(File(context.cacheDir, "$title.zip"), title, version = 2)
        var id: BookId? = null
        try {
            val preview = deps.publications().prepare(Uri.fromFile(source).toString()) as LocalPublicationPreview.Epub
            assertEquals(title, preview.title)
            id = deps.publications().commit(preview, null).bookId
            assertNotNull(deps.publications().epub(id!!))
            val before = deps.books().observeBookshelf().first().size
            ZipOutputStream(source.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("META-INF/container.xml"))
                zip.write("broken".toByteArray())
                zip.closeEntry()
            }
            try {
                deps.publications().prepare(Uri.fromFile(source).toString())
                fail("Broken EPUB should fail")
            } catch (_: IllegalStateException) {
                assertEquals(before, deps.books().observeBookshelf().first().size)
            }
        } finally {
            id?.let { deps.books().remove(it) }
            source.delete()
        }
    }

    private fun waitText(text: String) {
        try {
            compose.waitUntil(20_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        } catch (error: ComposeTimeoutException) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            File(instrumentation.targetContext.cacheDir, "epub-failure-tree.txt")
                .writeText(compose.onRoot().printToString())
            File(instrumentation.targetContext.cacheDir, "epub-failure.png").outputStream().use {
                instrumentation.uiAutomation.takeScreenshot().compress(
                    android.graphics.Bitmap.CompressFormat.PNG,
                    100,
                    it,
                )
            }
            throw error
        }
    }

    private fun showReaderMenu() {
        var lastTap = 0L
        compose.waitUntil(20_000) {
            val visible = compose.onAllNodesWithTag("reader-menu").fetchSemanticsNodes().isNotEmpty()
            val now = android.os.SystemClock.uptimeMillis()
            if (!visible && now - lastTap >= 1_000) {
                compose.onNodeWithTag("epub-reader-viewport").performTouchInput { click(center) }
                lastTap = now
            }
            visible
        }
    }

    private fun closeReaderDrawer() {
        compose.onNodeWithTag("reader-toc-overlay").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(width - 8f, centerY))
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("reader-toc-panel").fetchSemanticsNodes().isEmpty() }
    }
    private fun waitPosition(deps: EpubWorkflowDependencies, id: BookId, matches: (ReadingLocator) -> Boolean) {
        compose.waitUntil(30_000) { runBlocking { deps.positions().position(id)?.let(matches) == true } }
    }
    private fun waitResource(activity: ActivityScenario<MainActivity>, resource: String) {
        fun View.hasResource(): Boolean {
            if (this is WebView && url?.contains(resource) == true && getGlobalVisibleRect(Rect())) return true
            return this is ViewGroup && (0 until childCount).any { getChildAt(it).hasResource() }
        }
        compose.waitUntil(20_000) {
            var visible = false
            activity.onActivity { visible = it.window.decorView.hasResource() }
            visible
        }
    }
    private fun waitIllustration(activity: ActivityScenario<MainActivity>) {
        try {
            compose.waitUntil(20_000) {
                val pixels = compose.onRoot().captureToImage().toPixelMap()
                var magenta = 0
                for (y in 0 until pixels.height step 8) {
                    for (x in 0 until pixels.width step 8) {
                        val colour = pixels[x, y]
                        if (colour.red > 0.8f && colour.green < 0.2f && colour.blue > 0.8f) magenta++
                    }
                }
                magenta > 20
            }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("EPUB 插图像素等待超时：\n" + readerWorkflowFailureDiagnostics(activity, "epub-image"), error)
        }
    }
}
