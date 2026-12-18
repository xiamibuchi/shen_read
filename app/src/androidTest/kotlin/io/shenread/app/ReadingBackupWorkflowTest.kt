@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Bitmap
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.BookImageRepository
import io.shenread.core.data.repository.ReaderAppearanceAssets
import io.shenread.core.datastore.ReaderSettingsStore
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.*
import io.shenread.core.model.source.BookImageRequest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReadingBackupDependencies {
    fun backupSettings(): ReaderSettingsStore
    fun backupAssets(): ReaderAppearanceAssets
    fun backupImages(): BookImageRepository
}

/** Real production graph, provider streams and private assets; no source is installed for these books. */
@HiltAndroidTest
class ReadingBackupWorkflowTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Test fun appearanceAssetsRoundTripWithGlobalAndOtherBooksUnchanged() = runBlocking {
        val (deps, appearance) = dependencies()
        val directory = temporaryDirectory()
        val id = seedText(deps)
        val other = seedText(deps)
        val oldGlobal = appearance.backupSettings().settings.first()
        var font: String? = null
        var image: String? = null
        try {
            font = appearance.backupAssets().importFont(uri(File("/system/fonts/Roboto-Regular.ttf")), "随书字体").id
            val source = File(directory, "background.png").apply { writeBytes(imageBytes()) }
            image = appearance.backupAssets().importImage(uri(source), "随书图片").id
            val profile = ReaderSettings(
                textSizeSp = 27f, lineSpacingMultiplier = 2f, fontId = font,
                columnMode = ReaderColumnMode.DOUBLE,
                paragraphSpacingEm = 13f, paragraphBeforeDp = 5f, horizontalMarginPercent = 31f,
                pageTurnEffect = ReaderPageTurnEffect.SCROLL, pageTurnDurationMs = 510,
                background = ReaderBackgroundPresets.yellow.copy(
                    id = "private-backup",
                    name = "私人背景",
                    imageId = image,
                    imageMode = ReaderImageMode.TILE,
                    opacity = .65f,
                    cropX = .2f,
                    cropY = .8f,
                    zoom = 2f,
                ),
            )
            appearance.backupSettings().updateBook(id, profile)
            appearance.backupSettings().updateBook(other, ReaderSettings(textSizeSp = 22f))
            val archive = File(directory, "reading.lgrb")
            deps.exports().export(id, BookExportKind.READING_BACKUP, uri(archive))
            ZipFile(archive).use { zip ->
                val metadata = JSONObject(zip.getInputStream(zip.getEntry("reading-backup.json")).reader().readText())
                assertEquals(4, metadata.getInt("format"))
                assertFalse(metadata.toString().contains("/data/"))
                assertNotNull(zip.getEntry("font-$font.font"))
                assertNotNull(zip.getEntry("background-$image.png"))
            }
            deps.books().remove(id)
            appearance.backupAssets().deleteFont(font)
            appearance.backupAssets().deleteImage(image)
            val targetGlobal = ReaderSettings(textSizeSp = 15f, pageTurnEffect = ReaderPageTurnEffect.FADE)
            appearance.backupSettings().update(targetGlobal)
            val preview = deps.exports().prepareReadingBackup(uri(archive))
            assertFalse(preview.conflict)
            assertFalse(preview.followedGlobal)
            assertEquals("随书字体", preview.fontName)
            assertEquals("私人背景", preview.backgroundName)
            assertEquals(id, deps.exports().restoreReadingBackup(preview.token))
            assertEquals(profile.normalized(), appearance.backupSettings().observe(id).first())
            assertTrue(appearance.backupSettings().isOverridden(id).first())
            assertEquals(targetGlobal, appearance.backupSettings().settings.first())
            assertEquals(22f, appearance.backupSettings().observe(other).first().textSizeSp)
            assertTrue(appearance.backupAssets().fontFile(font)!!.isFile)
            assertTrue(appearance.backupAssets().imageFile(image)!!.isFile)
        } finally {
            deps.books().remove(id)
            deps.books().remove(other)
            font?.let { appearance.backupAssets().deleteFont(it) }
            image?.let { appearance.backupAssets().deleteImage(it) }
            appearance.backupSettings().update(oldGlobal)
            directory.deleteRecursively()
        }
    }

    @Test fun followedGlobalSnapshotCanBeRestoredAsOverrideOrFollowTargetGlobal() = runBlocking {
        val (deps, appearance) = dependencies()
        val id = seedText(deps)
        val directory = temporaryDirectory()
        val old = appearance.backupSettings().settings.first()
        try {
            appearance.backupSettings().update(ReaderSettings(textSizeSp = 29f))
            appearance.backupSettings().followGlobal(id)
            val archive = File(directory, "reading.lgrb")
            deps.exports().export(id, BookExportKind.READING_BACKUP, uri(archive))
            deps.books().remove(id)
            appearance.backupSettings().update(ReaderSettings(textSizeSp = 16f))
            val preview = deps.exports().prepareReadingBackup(uri(archive))
            assertTrue(preview.followedGlobal)
            deps.exports().restoreReadingBackup(preview.token)
            assertEquals(29f, appearance.backupSettings().observe(id).first().textSizeSp)
            assertEquals(16f, appearance.backupSettings().settings.first().textSizeSp)
            deps.books().remove(id)
            val again = deps.exports().prepareReadingBackup(uri(archive))
            deps.exports().restoreReadingBackup(again.token, false)
            assertFalse(appearance.backupSettings().isOverridden(id).first())
            assertEquals(16f, appearance.backupSettings().observe(id).first().textSizeSp)
        } finally {
            deps.books().remove(id)
            appearance.backupSettings().update(old)
            directory.deleteRecursively()
        }
    }

    @Test fun comicBackupHasRealDeduplicatedBytesAndRestoresWithoutSourceOrNetwork() = runBlocking {
        val (deps, appearance) = dependencies()
        val id = BookId("backup-comic:" + UUID.randomUUID())
        val directory = temporaryDirectory()
        try {
            deps.books().upsert(
                Book(
                    id, "漫画备份", "作者", "https://not-installed.invalid", null, null, 0, 1, null, null, 0,
                    type = BookType.IMAGE,
                ),
            )
            deps.chapters().cacheChapters(id, listOf(BookChapter(id, 0, "漫画章")))
            val first = "https://not-installed.invalid/a.png"
            val second = "https://not-installed.invalid/b.png"
            val body = "shenread:body:v1:" + JSONObject().put("kind", "images")
                .put("urls", JSONArray(listOf(first, second)))
            deps.chapters().cacheContent(id, 0, body)
            val bytes = imageBytes()
            val prepared = appearance.backupImages().prepare(BookImageRequest(first, bookId = id, isCover = false))
            deps.offlineImages().write(prepared, bytes)
            deps.positions().savePosition(
                id,
                ReadingLocator("images-v1", 0, 0, resource = "images", offsetInChapter = 999),
            )
            val archive = File(directory, "comic.lgrb")
            try {
                deps.exports().export(id, BookExportKind.READING_BACKUP, uri(archive))
                fail("Incomplete images exported as a complete book")
            } catch (_: IllegalArgumentException) { }
            deps.exports().export(id, BookExportKind.READING_BACKUP, uri(archive), allowPartial = true)
            val preview = deps.exports().prepareReadingBackup(uri(archive))
            assertEquals(1, preview.imageCount)
            assertEquals(1, preview.missingImages)
            assertTrue(preview.conflict)
            deps.exports().discardReadingBackup(preview.token)
            deps.books().remove(id)
            deps.exports().restoreBackup(uri(archive))
            assertEquals(0L, deps.positions().position(id)!!.offsetInChapter)
            val restored = deps.chapters().getContent(id, 0)!!.body as ChapterBody.Images
            assertTrue(restored.urls.first().startsWith("shenread-offline-image:"))
            val portable = appearance.backupImages().prepare(
                BookImageRequest(restored.urls.first(), bookId = id, isCover = false),
            )
            assertNull(portable.source)
            assertArrayEquals(bytes, appearance.backupImages().load(portable))
            assertEquals(second, restored.urls[1])
            // A restored book can be backed up again, with the same decoded bytes.
            val secondArchive = File(directory, "again.lgrb")
            deps.exports().export(id, BookExportKind.READING_BACKUP, uri(secondArchive), allowPartial = true)
            ZipFile(secondArchive).use { zip ->
                assertEquals(1, zip.entries().asSequence().count { it.name.startsWith("image-") })
            }
        } finally {
            deps.books().remove(id)
            directory.deleteRecursively()
        }
    }

    @Test fun previewCancellationAndDuplicateProtectionKeepCurrentPosition() = runBlocking {
        val (deps, _) = dependencies()
        val id = seedText(deps)
        val directory = temporaryDirectory()
        try {
            val position = ReadingLocator("preserve", 7, 0, resource = "chapter")
            deps.positions().savePosition(id, position)
            val archive = File(directory, "reading.lgrb")
            deps.exports().export(id, BookExportKind.READING_BACKUP, uri(archive))
            val preview = deps.exports().prepareReadingBackup(uri(archive))
            assertTrue(preview.conflict)
            deps.exports().discardReadingBackup(preview.token)
            assertEquals(position, deps.positions().position(id))
            try {
                deps.exports().restoreReadingBackup(preview.token)
                fail("Discarded token still works")
            } catch (_: IllegalArgumentException) { }
            val conflict = deps.exports().prepareReadingBackup(uri(archive))
            try {
                deps.exports().restoreReadingBackup(conflict.token)
                fail("Existing book overwritten")
            } catch (_: IllegalArgumentException) { }
            assertEquals(position, deps.positions().position(id))
            assertEquals("离线正文", deps.chapters().getContent(id, 0)!!.text)
        } finally {
            deps.books().remove(id)
            directory.deleteRecursively()
        }
    }

    @Test fun sourceBookmarkMappingsRestoreWithNewDatabaseIdsAndOriginalAnchorUntouched() = runBlocking {
        val (deps, _) = dependencies()
        val id = seedText(deps)
        val directory = temporaryDirectory()
        try {
            val book = deps.books().getBook(id)!!
            val original = ReadingLocator("old", 45, 7, chapterTitle = "旧章节", sourceKey = "old-source")
            val mark = deps.bookmarks().add(id, 7, "旧章节", 45, "原备注", original)
            val mapped = ReadingLocator(
                "new",
                2,
                0,
                quote = "线正文",
                offsetInChapter = 2,
                chapterTitle = "第一章",
                sourceKey = ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { id.value }),
            )
            assertTrue(deps.bookmarks().saveMapping(id, mark, mapped))
            val archive = File(directory, "mapped-reading.lgrb")
            deps.exports().export(id, BookExportKind.READING_BACKUP, uri(archive))
            deps.books().remove(id)
            deps.exports().restoreBackup(uri(archive))
            val restored = deps.bookmarks().observeByBook(id).first().single()
            assertNotEquals(mark, restored.id)
            assertEquals(original, restored.locator)
            assertEquals("原备注", restored.note)
            assertEquals(mapped, deps.bookmarks().mappedLocator(id, restored.id))
        } finally {
            deps.books().remove(id)
            directory.deleteRecursively()
        }
    }

    private fun dependencies(): Pair<BookExportWorkflowDependencies, ReadingBackupDependencies> {
        hilt.inject()
        return EntryPointAccessors.fromApplication(context(), BookExportWorkflowDependencies::class.java) to
            EntryPointAccessors.fromApplication(context(), ReadingBackupDependencies::class.java)
    }
    private suspend fun seedText(deps: BookExportWorkflowDependencies): BookId {
        val id = BookId("reading-backup:" + UUID.randomUUID())
        deps.books().upsert(Book(id, "阅读备份", "作者", "https://not-installed.invalid", null, null, 0, 1, null, null, 0))
        deps.chapters().cacheChapters(id, listOf(BookChapter(id, 0, "第一章")))
        deps.chapters().cacheContent(id, 0, "离线正文")
        return id
    }
    private fun imageBytes(): ByteArray = java.io.ByteArrayOutputStream().use { output ->
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        try {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        } finally {
            bitmap.recycle()
        }
        output.toByteArray()
    }
    private fun context() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun uri(file: File) = Uri.fromFile(file).toString()
    private fun temporaryDirectory() =
        java.nio.file.Files.createTempDirectory(context().cacheDir.toPath(), "backup-v2-").toFile()
}
