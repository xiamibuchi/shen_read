@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.*
import io.shenread.core.data.repository.BookExportComic
import io.shenread.core.data.repository.BookmarkRepository
import io.shenread.core.data.repository.OfflineImageFiles
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.*
import io.shenread.core.model.source.BookImageRequest
import io.shenread.core.model.source.PreparedBookImage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@EntryPoint
@InstallIn(SingletonComponent::class)
interface BookExportWorkflowDependencies {
    fun exports(): BookExportRepository
    fun books(): BookRepository
    fun positions(): LocalBookRepository
    fun publications(): LocalPublicationRepository
    fun chapters(): ChapterRepository
    fun bookmarks(): BookmarkRepository
    fun database(): ShenReadDatabase
    fun offlineImages(): OfflineImageFiles
}

/** Uses real Hilt repositories and Room; no network source is installed for these cached-only books. */
@HiltAndroidTest
class BookExportWorkflowTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Test fun partialTextRequiresConfirmationAndBackupRestoresReadableCacheAndNotes() = runBlocking {
        val deps = dependencies()
        val id = seedText(deps)
        val directory = temporaryDirectory()
        try {
            val info = deps.exports().inspect(id)
            assertEquals(1, info.cachedChapters)
            assertEquals(2, info.totalChapters)
            val output = File(directory, "text.txt").apply { writeText("untouched") }
            var rejected = false
            try {
                deps.exports().export(id, BookExportKind.TXT, uri(output))
            } catch (_: IllegalArgumentException) {
                rejected = true
            }
            assertTrue(rejected)
            assertEquals("untouched", output.readText())
            deps.exports().export(id, BookExportKind.TXT, uri(output), allowPartial = true)
            assertTrue(output.readText().contains("缓存节选"))
            assertTrue(output.readText().contains("可离线恢复的第一章正文"))
            assertGeneratedEpubCanOpen(deps, id, File(directory, "export.epub"))
            deps.bookmarks().add(id, 0, "第一章", 3, note = "保留的备注")
            deps.positions().savePosition(id, ReadingLocator("cached-revision", 3, 0, resource = "chapter"))
            val backup = File(directory, "reading.lgrb")
            deps.exports().export(id, BookExportKind.READING_BACKUP, uri(backup), allowPartial = true)
            deps.books().remove(id)
            assertEquals(id, deps.exports().restoreBackup(uri(backup)))
            assertEquals("可离线恢复的第一章正文", deps.chapters().getContent(id, 0)?.text)
            assertEquals(3L, deps.positions().position(id)?.offset)
            assertEquals("保留的备注", deps.bookmarks().observeByBook(id).first().single().note)
            var existingRejected = false
            try {
                deps.exports().restoreBackup(uri(backup))
            } catch (_: IllegalArgumentException) {
                existingRejected =
                    true
            }
            assertTrue(existingRejected)
            assertEquals("可离线恢复的第一章正文", deps.chapters().getContent(id, 0)?.text)
        } finally {
            deps.books().remove(id)
            directory.deleteRecursively()
        }
    }

    private suspend fun assertGeneratedEpubCanOpen(deps: BookExportWorkflowDependencies, id: BookId, file: File) {
        deps.exports().export(id, BookExportKind.EPUB, uri(file), allowPartial = true)
        val preview = deps.publications().prepare(uri(file))
        try {
            assertTrue(preview is LocalPublicationPreview.Epub)
            assertTrue((preview as LocalPublicationPreview.Epub).title.contains("缓存节选"))
            assertEquals(1, preview.resourceCount)
        } finally {
            deps.publications().discard(preview)
        }
    }

    @Test fun originalPdfExportIsByteIdenticalAndReadingBackupRestoresOriginal() = runBlocking {
        val deps = dependencies()
        val directory = temporaryDirectory()
        val source = File(directory, "identity.pdf")
        val pdf = PdfDocument()
        try {
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(300, 500, 1).create())
            page.canvas.drawText(UUID.randomUUID().toString(), 10f, 30f, android.graphics.Paint())
            pdf.finishPage(page)
            source.outputStream().use(pdf::writeTo)
        } finally {
            pdf.close()
        }
        var id: BookId? = null
        try {
            val preview = deps.publications().prepare(uri(source))
            val imported = try {
                deps.publications().commit(preview, null).bookId
            } finally {
                deps.publications().discard(preview)
            }
            id = imported
            val original = File(directory, "export.pdf")
            deps.exports().export(imported, BookExportKind.ORIGINAL, uri(original))
            assertEquals(hash(source.readBytes()), hash(original.readBytes()))
            val backup = File(directory, "reading.lgrb")
            deps.exports().export(imported, BookExportKind.READING_BACKUP, uri(backup))
            deps.books().remove(imported)
            assertEquals(imported, deps.exports().restoreBackup(uri(backup)))
            deps.exports().export(imported, BookExportKind.ORIGINAL, uri(original))
            assertEquals(hash(source.readBytes()), hash(original.readBytes()))
        } finally {
            id?.let { deps.books().remove(it) }
            directory.deleteRecursively()
        }
    }

    @Test fun invalidCoverAfterValidatedAssetsRollsBackNewBookAndReadingData() = runBlocking {
        val deps = dependencies()
        val id = seedText(deps)
        val directory = temporaryDirectory()
        try {
            val original = File(directory, "valid.lgrb")
            deps.exports().export(id, BookExportKind.READING_BACKUP, uri(original), allowPartial = true)
            val corrupt = File(directory, "invalid-cover.lgrb")
            val invalidImage = "not an image".toByteArray()
            rewriteArchive(original, corrupt, invalidImage)
            deps.books().remove(id)
            var rejected = false
            try {
                deps.exports().restoreBackup(uri(corrupt))
            } catch (_: Exception) {
                rejected = true
            }
            assertTrue(rejected)
            assertNull(deps.books().getBook(id))
            assertTrue(deps.chapters().observeChapters(id).first().isEmpty())
            assertTrue(deps.bookmarks().observeByBook(id).first().isEmpty())
            // Rollback leaves the identity importable, including its real offline chapter payload.
            assertEquals(id, deps.exports().restoreBackup(uri(original)))
            assertEquals("可离线恢复的第一章正文", deps.chapters().getContent(id, 0)?.text)
        } finally {
            deps.books().remove(id)
            directory.deleteRecursively()
        }
    }

    @Test fun cancelledExportDoesNotWriteDestinationOrClaimSuccess() = runBlocking {
        val deps = dependencies()
        val id = seedText(deps)
        val directory = temporaryDirectory()
        try {
            val output = File(directory, "cancelled.epub")
            var cancelled = false
            try {
                deps.exports().export(id, BookExportKind.EPUB, uri(output), allowPartial = true) {
                    throw kotlinx.coroutines.CancellationException("cancel export")
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                cancelled = true
            }
            assertTrue(cancelled)
            assertFalse(output.exists())
        } finally {
            deps.books().remove(id)
            directory.deleteRecursively()
        }
    }

    @Test fun comicCbzContainsActualDownloadedPageAndNeverLoadsNetworkImage() = runBlocking {
        val deps = dependencies()
        val id = BookId("export-comic:" + UUID.randomUUID())
        val directory = temporaryDirectory()
        var loads = 0
        val images = object : BookImageRepository {
            override suspend fun prepare(request: BookImageRequest) = PreparedBookImage(
                request,
                null,
                null,
                request.url,
                emptyMap(),
                request.url,
            )
            override suspend fun load(image: PreparedBookImage): ByteArray {
                loads++
                error("CBZ export must never download")
            }
        }
        try {
            deps.books().upsert(
                Book(
                    id, "离线漫画", "作者", "https://comic.invalid", null, null, 0, 1, null, null, 0,
                    type = BookType.IMAGE,
                ),
            )
            deps.chapters().cacheChapters(id, listOf(BookChapter(id, 0, "漫画第一章")))
            val downloaded = "https://comic.invalid/page.png"
            val missing = "https://comic.invalid/missing.png"
            val body = "shenread:body:v1:" + JSONObject().put("kind", "images")
                .put("urls", org.json.JSONArray(listOf(downloaded, missing)))
            deps.chapters().cacheContent(id, 0, body)
            val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
            val bytes = java.io.ByteArrayOutputStream().use { output ->
                try {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
                } finally {
                    bitmap.recycle()
                }
                output.toByteArray()
            }
            val prepared = images.prepare(BookImageRequest(downloaded, bookId = id, isCover = false))
            deps.offlineImages().write(prepared, bytes)
            val exporter = BookExportComic(deps.database(), images, deps.offlineImages())
            var rejected = false
            try {
                exporter.write(id, File(directory, "full.cbz"), false) {}
            } catch (
                _: IllegalArgumentException,
            ) {
                rejected = true
            }
            assertTrue(rejected)
            val output = File(directory, "partial.cbz")
            exporter.write(id, output, true) {}
            ZipFile(output).use { zip ->
                assertEquals(2, zip.size())
                val page = zip.getEntry("00000001.png")
                assertNotNull(page)
                assertArrayEquals(bytes, zip.getInputStream(page).readBytes())
                assertTrue(zip.getInputStream(zip.getEntry("READING-NOTE.txt")).reader().readText().contains("不是全本"))
            }
            assertEquals(0, loads)
            val info = deps.exports().inspect(id)
            assertTrue(info.options.any { it.kind == BookExportKind.READING_BACKUP })
            assertNull(info.backupUnavailableReason)
        } finally {
            deps.books().remove(id)
            directory.deleteRecursively()
        }
    }

    private fun dependencies(): BookExportWorkflowDependencies {
        hilt.inject()
        return EntryPointAccessors.fromApplication(context(), BookExportWorkflowDependencies::class.java)
    }

    private suspend fun seedText(deps: BookExportWorkflowDependencies): BookId {
        val id = BookId("export-cache:" + UUID.randomUUID())
        deps.books().upsert(Book(id, "缓存导出", "作者", "https://export.invalid", null, null, 0, 2, null, null, 0))
        deps.chapters().cacheChapters(id, listOf(BookChapter(id, 0, "第一章"), BookChapter(id, 1, "未缓存章")))
        deps.chapters().cacheContent(id, 0, "可离线恢复的第一章正文")
        return id
    }

    private fun rewriteArchive(original: File, target: File, cover: ByteArray) {
        ZipFile(original).use { input ->
            val metadata = JSONObject(input.getInputStream(input.getEntry("reading-backup.json")).reader().readText())
            metadata.getJSONObject("hashes").put("cover.jpg", hash(cover))
            ZipOutputStream(target.outputStream()).use { output ->
                input.entries().asSequence().forEach { entry ->
                    output.putNextEntry(ZipEntry(entry.name))
                    if (entry.name == "reading-backup.json") {
                        output.write(metadata.toString().toByteArray())
                    } else {
                        input.getInputStream(entry).use { it.copyTo(output) }
                    }
                    output.closeEntry()
                }
                output.putNextEntry(ZipEntry("cover.jpg"))
                output.write(cover)
                output.closeEntry()
            }
        }
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
    private fun uri(file: File) = Uri.fromFile(file).toString()
    private fun context() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun temporaryDirectory() =
        java.nio.file.Files.createTempDirectory(context().cacheDir.toPath(), "export-test").toFile()
}
