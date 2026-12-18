@file:Suppress("MagicNumber")

package io.shenread.app

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.data.repository.ScopedReaderSettingsRepository
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Real page preparation, renderer and saved position across continuous/paged mode changes. */
@HiltAndroidTest
class FixedPageTurnWorkflowTest {
    @Test fun pdfSpreadsKeepDistinctPagesOddEndingAndPortraitNavigation() = spreadWorkflow("pdf")

    @Test fun comicSpreadsKeepDistinctPagesOddEndingAndPortraitNavigation() = spreadWorkflow("cbz")

    private fun spreadWorkflow(extension: String) = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue(context.resources.configuration.smallestScreenWidthDp >= 600)
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val appearance = EntryPointAccessors.fromApplication(context, EpubWorkflowDependencies::class.java)
        val scoped = appearance.settings() as ScopedReaderSettingsRepository
        val original = scoped.settings.first()
        val group = deps.groups().selectedGroup.first()
        val source = fixture(File(context.cacheDir, "spread-${UUID.randomUUID()}.$extension"), extension)
        var id: BookId? = null
        try {
            scoped.update(ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.NONE))
            deps.groups().selectGroup(0)
            id = deps.publications().commit(deps.publications().prepare(Uri.fromFile(source).toString()), null).bookId
            val book = requireNotNull(id)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                val tag = "shelf-book:" + book.value
                compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag(tag).performClick()
                compose.waitUntil(20_000) {
                    compose.onAllNodesWithTag("fixed-columns-2").fetchSemanticsNodes().isNotEmpty()
                }
                waitPixels(1, Color.MAGENTA)
                waitPixels(2, Color.GREEN)
                waitPosition(deps, book, 0)
                compose.onNodeWithText("下一页").performClick()
                waitPixels(3, Color.BLUE)
                waitPosition(deps, book, 2)
                compose.onNodeWithTag("fixed-spread-page-3").assertDoesNotExist()
                activity.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                if (android.os.Build.VERSION.SDK_INT < 36) {
                    compose.waitUntil(20_000) {
                        context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                    }
                    compose.waitUntil(20_000) {
                        compose.onAllNodesWithTag("fixed-columns-1").fetchSemanticsNodes().isNotEmpty()
                    }
                    waitPixels(3, Color.BLUE)
                    waitPosition(deps, book, 2)
                    compose.onNodeWithText("上一页").performClick()
                    waitPixels(2, Color.GREEN)
                    waitPosition(deps, book, 1)
                }
            }
        } finally {
            id?.let { deps.books().remove(it) }
            scoped.update(original)
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun pdfContinuousPositionSurvivesRecreationAndPagedModeChanges() = workflow("pdf")

    @Test fun comicContinuousPositionSurvivesRecreationAndPagedModeChanges() = workflow("cbz")

    private fun workflow(extension: String) = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val appearance = EntryPointAccessors.fromApplication(context, ReaderAppearanceWorkflowDependencies::class.java)
        val scoped = appearance.settings() as ScopedReaderSettingsRepository
        val original = scoped.settings.first()
        val group = deps.groups().selectedGroup.first()
        val source = fixture(File(context.cacheDir, "continuous-${UUID.randomUUID()}.$extension"), extension)
        var id: BookId? = null
        try {
            scoped.update(
                ReaderSettings(
                    pageTurnEffect = ReaderPageTurnEffect.SCROLL,
                    comicLayout = io.shenread.core.model.settings.ComicLayoutMode.CONTINUOUS_PAGES,
                ),
            )
            deps.groups().selectGroup(0)
            id = deps.publications().commit(deps.publications().prepare(Uri.fromFile(source).toString()), null).bookId
            val book = requireNotNull(id)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                val tag = "shelf-book:" + book.value
                compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag(tag).performClick()
                waitPosition(deps, book, 0)
                waitContinuousReady()
                compose.onNodeWithTag("fixed-continuous-ready").performScrollToIndex(1)
                waitPosition(deps, book, 1)
                val saved = requireNotNull(deps.positions().position(book))
                activity.recreate()
                waitContinuousReady()
                waitPosition(deps, book, 1)
                assertEquals(saved.pageId, deps.positions().position(book)?.pageId)
                assertEquals(saved.revision, deps.positions().position(book)?.revision)
                for (effect in listOf(ReaderPageTurnEffect.SLIDE, ReaderPageTurnEffect.NONE)) {
                    scoped.update(ReaderSettings(pageTurnEffect = effect))
                    compose.waitUntil(20_000) {
                        compose.onAllNodesWithTag("fixed-continuous-ready").fetchSemanticsNodes().isEmpty()
                    }
                    waitPixels(2, Color.GREEN)
                    waitPosition(deps, book, 1)
                }
                compose.onNodeWithText("下一页").performClick()
                waitPixels(3, Color.BLUE)
                waitPosition(deps, book, 2)
                scoped.update(
                    ReaderSettings(
                        pageTurnEffect = ReaderPageTurnEffect.SCROLL,
                        comicLayout = io.shenread.core.model.settings.ComicLayoutMode.CONTINUOUS_PAGES,
                    ),
                )
                waitContinuousReady()
                waitPosition(deps, book, 2)
                compose.onNodeWithTag("fixed-continuous-ready").performScrollToIndex(0)
                waitPosition(deps, book, 0)
                // A real vertical gesture must move the list and update the page-local reading anchor.
                val before = deps.positions().position(book)
                compose.onNodeWithTag("fixed-continuous-ready").performTouchInput { swipeUp(durationMillis = 650) }
                compose.waitUntil(20_000) {
                    runBlocking { deps.positions().position(book)?.let { it != before } == true }
                }
                verifyContinuousZoomAndBookmark(deps, book, activity, extension)
            }
        } finally {
            id?.let {
                scoped.followGlobal(it)
                deps.books().remove(it)
            }
            scoped.update(original)
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    private fun waitPosition(deps: BookSearchWorkflowDependencies, id: BookId, index: Int) {
        compose.waitUntil(20_000) { runBlocking { deps.positions().position(id)?.chapterIndex == index } }
    }

    private fun waitContinuousReady() {
        compose.waitUntil(20_000) {
            compose.onAllNodesWithTag("fixed-continuous-ready").fetchSemanticsNodes().size == 1
        }
    }

    private fun verifyContinuousZoomAndBookmark(
        deps: BookSearchWorkflowDependencies,
        book: BookId,
        activity: ActivityScenario<MainActivity>,
        extension: String,
    ) {
        compose.onNodeWithTag("fixed-continuous-ready").performScrollToIndex(0)
        waitPosition(deps, book, 0)
        waitPixels(1, Color.MAGENTA)
        compose.onNodeWithContentDescription("第 1 页").performTouchInput {
            pinch(
                center - Offset(40f, 0f),
                center + Offset(40f, 0f),
                center - Offset(150f, 0f),
                center + Offset(150f, 0f),
                500,
            )
        }
        waitZoom(deps, book, zoomed = true)
        compose.onNodeWithText("目录").performClick()
        compose.onNodeWithTag("reader-navigation-tab-1").performClick()
        compose.onNodeWithTag("reader-current-bookmark").performClick()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bookmarks = EntryPointAccessors.fromApplication(context, PdfWorkflowDependencies::class.java).bookmarks()
        compose.waitUntil(20_000) { runBlocking { bookmarks.observeByBook(book).first().size == 1 } }
        compose.onNodeWithTag("reader-toc-overlay").performTouchInput { click(Offset(width - 8f, centerY)) }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("reader-toc-panel").fetchSemanticsNodes().isEmpty() }
        activity.recreate()
        waitContinuousReady()
        waitZoom(deps, book, zoomed = true)
        resetZoom()
        waitZoom(deps, book, zoomed = false)
        compose.onNodeWithText("目录").performClick()
        compose.onNodeWithTag("reader-navigation-tab-1").performClick()
        val label = if (extension == "pdf") "第 1 页" else "1 / 3 · 1.png"
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText(label) and hasClickAction()).performClick()
        waitContinuousReady()
        waitZoom(deps, book, zoomed = true)
        // Verify the restored renderer responds as zoomed, rather than checking only the saved row.
        resetZoom()
        waitZoom(deps, book, zoomed = false)
    }

    private fun waitZoom(deps: BookSearchWorkflowDependencies, book: BookId, zoomed: Boolean) {
        compose.waitUntil(20_000) {
            runBlocking {
                deps.positions().position(book)?.viewport?.zoom?.let { if (zoomed) it > 1.5f else it < 1.1f } == true
            }
        }
    }

    private fun resetZoom() {
        compose.onNodeWithContentDescription("第 1 页").performTouchInput {
            click()
            advanceEventTime(80)
            click()
        }
    }

    private fun waitPixels(page: Int, color: Int) {
        compose.waitUntil(20_000) {
            runCatching {
                val pixels = compose.onNodeWithContentDescription("第 $page 页").captureToImage().toPixelMap()
                pixels[pixels.width / 2, pixels.height / 2].toArgb() == color
            }.getOrDefault(false)
        }
    }
}

internal fun fixedReadingFixture(file: File, extension: String): File = fixture(file, extension)

private fun fixture(file: File, extension: String): File {
    val colors = listOf(Color.MAGENTA, Color.GREEN, Color.BLUE)
    if (extension == "pdf") {
        val pdf = PdfDocument()
        try {
            colors.forEachIndexed { index, color ->
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(500, 1000, index + 1).create())
                page.canvas.drawColor(color)
                pdf.finishPage(page)
            }
            file.outputStream().use(pdf::writeTo)
        } finally {
            pdf.close()
        }
    } else {
        ZipOutputStream(file.outputStream()).use { zip ->
            colors.forEachIndexed { index, color ->
                zip.putNextEntry(ZipEntry("${index + 1}.png"))
                val image = Bitmap.createBitmap(500, 1000, Bitmap.Config.ARGB_8888)
                try {
                    image.eraseColor(color)
                    image.compress(Bitmap.CompressFormat.PNG, 100, zip)
                } finally {
                    image.recycle()
                }
                zip.closeEntry()
            }
        }
    }
    return file
}
