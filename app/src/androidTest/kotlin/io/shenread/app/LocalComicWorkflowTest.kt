// Image dimensions, gesture distances and timeouts describe the deterministic UI fixture.
@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Bitmap
import android.graphics.Color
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
import io.shenread.core.domain.localbook.ImportLocalBookUseCase
import io.shenread.core.model.book.BookId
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
interface LocalComicWorkflowDependencies {
    fun imports(): ImportLocalBookUseCase
    fun books(): BookRepository
    fun positions(): LocalBookRepository
    fun publications(): LocalPublicationRepository
}

/** Real archive, import dialog, Coil/ZoomImage pixels, navigation, zoom and Activity restoration. */
@HiltAndroidTest
class LocalComicWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun protectedAndTruncatedArchivesLeaveNoBookOrStagingDirectory() = runBlocking {
        hilt.inject()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val deps = EntryPointAccessors.fromApplication(context, LocalComicWorkflowDependencies::class.java)
        val baseline = deps.books().observeBookshelf().first().map { it.id }.toSet()
        val managed = File(context.filesDir, "local-publications")
        val staging = managed.listFiles().orEmpty().filter { it.name.startsWith("staging-") }.map { it.name }.toSet()
        for (fixture in listOf("pages-encrypted.7z", "pages-encrypted-header.7z", "pages.rar")) {
            val source = File(context.cacheDir, "rejected-${UUID.randomUUID()}.txt")
            try {
                val bytes = instrumentation.context.assets.open("archive-fixtures/$fixture").use { it.readBytes() }
                source.writeBytes(if (fixture == "pages.rar") bytes.copyOf(40) else bytes)
                assertNotNull(
                    runCatching {
                        deps.publications().prepare(Uri.fromFile(source).toString())
                    }.exceptionOrNull(),
                )
                assertEquals(baseline, deps.books().observeBookshelf().first().map { it.id }.toSet())
                val after = managed.listFiles().orEmpty().filter {
                    it.name.startsWith("staging-")
                }.map { it.name }.toSet()
                assertEquals(staging, after)
            } finally {
                source.delete()
            }
        }
    }

    @Test fun importReadZoomBookmarkAndRecreate() = comicWorkflow(null, "cbz")

    @Test fun rarComicReadZoomBookmarkRecreateExportAndDelete() = comicWorkflow("pages.rar", "cbr")

    @Test fun solidSevenZipReadZoomBookmarkRecreateExportAndDelete() = comicWorkflow("pages-solid.7z", "7z")

    @Test fun nonSolidSevenZipReadZoomBookmarkRecreateExportAndDelete() = comicWorkflow("pages-random.7z", "7z")

    private fun comicWorkflow(fixture: String?, extension: String) = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, LocalComicWorkflowDependencies::class.java)
        val name = "本地漫画验收-${UUID.randomUUID()}"
        val source = File(context.cacheDir, "$name.$extension")
        if (fixture != null) {
            InstrumentationRegistry.getInstrumentation().context.assets.open("archive-fixtures/$fixture").use { input ->
                source.outputStream().use { input.copyTo(it) }
            }
        } else {
            ZipOutputStream(source.outputStream()).use { zip ->
                val colours = listOf("10.png" to Color.BLUE, "2.png" to Color.GREEN, "1.png" to Color.MAGENTA)
                for ((file, colour) in colours) {
                    zip.putNextEntry(ZipEntry(file))
                    val bitmap = Bitmap.createBitmap(500, 1000, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(colour)
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
                    bitmap.recycle()
                    zip.closeEntry()
                }
            }
        }
        val original = source.readBytes()
        val exported = File(context.cacheDir, "$name-export.$extension")
        var id: BookId? = null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                deps.imports().start(Uri.fromFile(source).toString())
                waitText(name)
                id = deps.books().observeBookshelf().first().first { it.name == name }.id
                source.delete()
                compose.onNode(hasText(name) and hasClickAction()).performClick()
                waitPage(1, Color.MAGENTA)
                compose.onNodeWithContentDescription("第 1 页").performTouchInput {
                    pinch(
                        center - Offset(40f, 0f),
                        center + Offset(40f, 0f),
                        center - Offset(150f, 0f),
                        center + Offset(150f, 0f),
                        durationMillis = 500,
                    )
                }
                compose.waitUntil(10_000) {
                    runBlocking { deps.positions().position(id!!)?.viewport?.zoom?.let { it > 1.1f } == true }
                }
                val zoomed = deps.positions().position(id!!)!!
                assertEquals("1.png", zoomed.pageId)
                activity.recreate()
                waitPage(1, Color.MAGENTA)
                compose.waitUntil(10_000) {
                    runBlocking { deps.positions().position(id!!)?.viewport?.zoom?.let { it > 1.1f } == true }
                }
                compose.onNodeWithText("下一页").performClick()
                waitPage(2, Color.GREEN)
                compose.waitUntil(10_000) {
                    runBlocking { deps.positions().position(requireNotNull(id))?.chapterIndex == 1 }
                }
                compose.onNodeWithText("目录").performClick()
                compose.onNodeWithTag("reader-navigation-tab-1").performClick()
                compose.onNodeWithTag("reader-current-bookmark").performClick()
                val bookmarks = EntryPointAccessors.fromApplication(
                    context,
                    PdfWorkflowDependencies::class.java,
                ).bookmarks()
                compose.waitUntil(15_000) {
                    runBlocking { bookmarks.observeByBook(requireNotNull(id)).first().size == 1 }
                }
                compose.onNodeWithTag("reader-toc-overlay").performTouchInput {
                    click(Offset(width - 8f, centerY))
                }
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("reader-toc-panel").fetchSemanticsNodes().isEmpty()
                }
                activity.recreate()
                waitPage(2, Color.GREEN)
                compose.onNodeWithText("上一页").performClick()
                waitPage(1, Color.MAGENTA)
                if (compose.onAllNodesWithTag("reader-navigation-tab-1").fetchSemanticsNodes().isEmpty()) {
                    compose.onNodeWithText("目录").performClick()
                }
                compose.onNodeWithTag("reader-navigation-tab-1").performClick()
                val bookmark = bookmarks.observeByBook(requireNotNull(id)).first().single()
                assertEquals(1, bookmark.chapterIndex)
                val bookmarkTitle = bookmark.chapterTitle.ifBlank { "第 ${bookmark.chapterIndex + 1} 章" }
                compose.waitUntil(15_000) {
                    compose.onAllNodes(hasText(bookmarkTitle) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNode(hasText(bookmarkTitle) and hasClickAction()).performClick()
                waitPage(2, Color.GREEN)
            }
            val bookId = requireNotNull(id)
            val position = deps.positions().position(bookId)
            deps.publications().exportOriginal(bookId, Uri.fromFile(exported).toString())
            assertArrayEquals(original, exported.readBytes())
            val preview = deps.publications().prepare(Uri.fromFile(exported).toString())
            val duplicate = deps.publications().commit(preview, null)
            assertEquals(bookId, duplicate.bookId)
            assertEquals(position, deps.positions().position(bookId))
            val managed = File(context.filesDir, "local-publications/${bookId.value.substringAfterLast('/')}")
            assertTrue(managed.isDirectory)
            deps.books().remove(bookId)
            assertFalse(managed.exists())
            id = null
        } finally {
            deps.imports().cancel()
            id?.let { deps.books().remove(it) }
            source.delete()
            exported.delete()
        }
    }

    private fun waitText(text: String) = compose.waitUntil(15_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitPage(page: Int, expected: Int) = compose.waitUntil(15_000) {
        runCatching {
            val pixels = compose.onNodeWithContentDescription("第 $page 页").captureToImage().toPixelMap()
            pixels[pixels.width / 2, pixels.height / 2].toArgb() == expected
        }.getOrDefault(false)
    }
}
