@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.data.repository.BookCoverRepository
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.book.*
import io.shenread.core.ui.component.BOOK_COVER_ASPECT_RATIO
import io.shenread.core.ui.component.BookCover
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile

@EntryPoint
@InstallIn(SingletonComponent::class)
interface BookReadingBackupFormatDependencies {
    fun covers(): BookCoverRepository
}

/** Exercises both immutable EPUB originals and the nested legacy TXT backup through the real Hilt graph. */
@HiltAndroidTest
class BookReadingBackupFormatsTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun localTxtBackupRestoresNestedPayloadReadableTextPositionBookmarkAndCover() = runBlocking {
        val deps = dependencies()
        val directory = temporaryDirectory()
        val text = "第一章 备份验收\n本地TXT恢复后的正文。" + UUID.randomUUID()
        val source = File(directory, "本地文本.txt").apply { writeText(text, Charsets.UTF_8) }
        var id: BookId? = null
        try {
            val imported = import(deps, source)
            id = imported
            assertEquals("loc_book", deps.books().getBook(imported)!!.origin)
            val before = requireNotNull(deps.chapters().getContent(imported, 0))
            assertTrue(before.text.contains("本地TXT恢复后的正文"))
            val locator = ReadingLocator(
                revision = before.revision,
                offset = before.canonicalStart + 3,
                chapterIndex = 0,
                quote = before.text.drop(3).take(8),
                offsetInChapter = 3,
            )
            source.delete()
            roundTrip(deps, imported, directory, locator, "payload.zip")
            val restored = requireNotNull(deps.chapters().getContent(imported, 0))
            assertEquals(before.text, restored.text)
            assertEquals(before.revision, restored.revision)
            assertEquals(before.canonicalStart, restored.canonicalStart)
            assertEquals(locator.offset, deps.positions().resolve(imported, locator)?.offset)
            assertDisplayedCover(requireNotNull(deps.books().getBook(imported)))
        } finally {
            id?.let { deps.books().remove(it) }
            directory.deleteRecursively()
        }
    }

    @Test fun localEpubBackupRestoresIdenticalOriginalPositionBookmarkAndVisibleCover() = runBlocking {
        val deps = dependencies()
        val directory = temporaryDirectory()
        val title = "EPUB备份验收-" + UUID.randomUUID()
        val source = epubFixture(File(directory, "原件.epub"), title)
        val originalHash = hash(source)
        var id: BookId? = null
        try {
            val imported = import(deps, source)
            id = imported
            val publication = requireNotNull(deps.publications().epub(imported))
            val locator = ReadingLocator(
                revision = publication.revision,
                offset = 0,
                chapterIndex = 1,
                resource = "epub-v1",
                epub = EpubLocation("OEBPS/ch2.xhtml", fragments = listOf("p50"), progression = 0.5),
            )
            val exported = File(directory, "逐字节原件.epub")
            deps.exports().export(imported, BookExportKind.ORIGINAL, uri(exported))
            assertArrayEquals(originalHash, hash(exported))
            source.delete()
            roundTrip(deps, imported, directory, locator, "payload.epub")
            deps.exports().export(imported, BookExportKind.ORIGINAL, uri(exported))
            assertArrayEquals(originalHash, hash(exported))
            assertEpubReadable(deps, imported, exported, title)
            assertDisplayedCover(requireNotNull(deps.books().getBook(imported)))
        } finally {
            id?.let { deps.books().remove(it) }
            directory.deleteRecursively()
        }
    }

    private suspend fun roundTrip(
        deps: BookExportWorkflowDependencies,
        id: BookId,
        directory: File,
        locator: ReadingLocator,
        payload: String,
    ) {
        val covers = EntryPointAccessors.fromApplication(
            context(),
            BookReadingBackupFormatDependencies::class.java,
        ).covers()
        ByteArrayInputStream(coverImage()).use { covers.restore(id, it) }
        assertTrue(requireNotNull(covers.asset(id)).isFile)
        deps.positions().savePosition(id, locator)
        deps.bookmarks().add(id, locator.chapterIndex, "备份书签", 3, "恢复后保留备注", locator)
        val bookmark = deps.bookmarks().observeByBook(id).first().single()
        val backup = File(directory, "reading.lgrb")
        deps.exports().export(id, BookExportKind.READING_BACKUP, uri(backup))
        ZipFile(backup).use { zip ->
            assertNotNull(zip.getEntry(payload))
            assertNotNull(zip.getEntry("cover.jpg"))
        }
        deps.books().remove(id)
        assertNull(deps.books().getBook(id))
        assertNull(covers.asset(id))
        assertEquals(id, deps.exports().restoreBackup(uri(backup)))
        assertEquals(locator, deps.positions().position(id))
        val restored = deps.bookmarks().observeByBook(id).first().single()
        assertEquals(bookmark.chapterIndex, restored.chapterIndex)
        assertEquals(bookmark.chapterTitle, restored.chapterTitle)
        assertEquals(bookmark.charOffset, restored.charOffset)
        assertEquals(bookmark.note, restored.note)
        assertEquals(bookmark.locator, restored.locator)
        assertEquals(bookmark.createdAt, restored.createdAt)
        val asset = requireNotNull(covers.asset(id))
        assertTrue(asset.isFile)
        val book = requireNotNull(deps.books().getBook(id))
        val restoredCover = File(requireNotNull(Uri.parse(book.customCoverUrl).path))
        assertEquals(asset.canonicalFile, restoredCover.canonicalFile)
        assertEquals(book.customCoverUrl, book.effectiveCoverUrl)
    }

    private suspend fun assertEpubReadable(
        deps: BookExportWorkflowDependencies,
        id: BookId,
        exported: File,
        title: String,
    ) {
        val restored = requireNotNull(deps.publications().epub(id))
        assertTrue(File(restored.path).isFile)
        assertEquals(2, deps.chapters().observeChapters(id).first().size)
        ZipFile(restored.path).use { zip ->
            val chapter = zip.getInputStream(zip.getEntry("OEBPS/ch2.xhtml")).reader().use { it.readText() }
            assertTrue(chapter.contains("图文混排与阅读位置验收"))
        }
        // Preparing the exported file opens it with the production EPUB engine, beyond ZIP integrity checks.
        val preview = deps.publications().prepare(uri(exported))
        try {
            assertTrue(preview is LocalPublicationPreview.Epub)
            assertEquals(title, (preview as LocalPublicationPreview.Epub).title)
            assertEquals(2, preview.resourceCount)
        } finally {
            deps.publications().discard(preview)
        }
    }

    private fun assertDisplayedCover(book: Book) {
        initializeTestWorkManager(context())
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity {
                it.setContent {
                    ShenReadTheme {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            BookCover(
                                book.name,
                                book.effectiveCoverUrl,
                                Modifier.width(120.dp).aspectRatio(BOOK_COVER_ASPECT_RATIO).testTag("restored-cover"),
                                sourceUrl = book.origin,
                                bookId = book.id,
                                origin = book.origin,
                            )
                        }
                    }
                }
            }
            compose.waitUntil(15_000) {
                val pixels = compose.onNodeWithTag("restored-cover").captureToImage().toPixelMap()
                val center = pixels[pixels.width / 2, pixels.height / 2]
                center.red > 0.8f && center.green < 0.2f && center.blue > 0.8f
            }
            compose.onNodeWithTag("restored-cover").assertIsDisplayed()
            compose.onAllNodesWithContentDescription("重试封面").assertCountEquals(0)
        }
    }

    private suspend fun import(deps: BookExportWorkflowDependencies, source: File): BookId {
        val preview = deps.publications().prepare(uri(source))
        return try {
            deps.publications().commit(preview, null).bookId
        } finally {
            deps.publications().discard(preview)
        }
    }

    private fun dependencies(): BookExportWorkflowDependencies {
        hilt.inject()
        return EntryPointAccessors.fromApplication(context(), BookExportWorkflowDependencies::class.java)
    }

    private fun coverImage(): ByteArray = ByteArrayOutputStream().use { output ->
        val bitmap = Bitmap.createBitmap(144, 200, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.MAGENTA)
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            output.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
    private fun hash(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
    private fun uri(file: File) = Uri.fromFile(file).toString()
    private fun context() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun temporaryDirectory() =
        java.nio.file.Files.createTempDirectory(context().cacheDir.toPath(), "backup-formats-").toFile()
}
