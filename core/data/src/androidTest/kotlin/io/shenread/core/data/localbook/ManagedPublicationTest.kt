package io.shenread.core.data.localbook

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.data.repository.ManagedLocalBookRepository
import io.shenread.core.data.repository.ManagedLocalPublicationRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ManagedPublicationTest {
    private lateinit var root: File
    private lateinit var context: Context
    private lateinit var database: ShenReadDatabase
    private lateinit var text: ManagedLocalBookRepository
    private lateinit var repository: ManagedLocalPublicationRepository

    @Before fun setup() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        root = File(base.cacheDir, "publication-test-${UUID.randomUUID()}").apply { mkdirs() }
        context = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "no-backup").apply { mkdirs() }
        }
        database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        text = ManagedLocalBookRepository(context, database, LocalTextFiles(context), Dispatchers.IO)
        repository = newRepository()
    }

    @After fun cleanup() {
        database.close()
        root.deleteRecursively()
    }

    private fun newRepository() = ManagedLocalPublicationRepository(context, database, text, Dispatchers.IO)
    private fun image(): ByteArray = ByteArrayOutputStream().use { output ->
        val bitmap = Bitmap.createBitmap(64, 128, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.WHITE)
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        bitmap.recycle()
        output.toByteArray()
    }
    private fun archive(vararg names: String): File = File(root, "source-${UUID.randomUUID()}.cbz").apply {
        val png = image()
        ZipOutputStream(outputStream()).use { zip ->
            names.forEach { name ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(png)
                zip.closeEntry()
            }
        }
    }
    private fun File.uri() = Uri.fromFile(this).toString()

    @Test fun deletedPublicationDropsAllItsNavigationAndChunkCachesButKeepsAnotherBook() = runBlocking {
        val deleted = repository.commit(repository.prepare(archive("1.png").uri()), null).bookId
        val kept = repository.commit(repository.prepare(archive("1.png", "2.png").uri()), null).bookId
        val publicationRoot = File(context.filesDir, "local-publications")
        val cacheRoot = File(context.noBackupFilesDir, "epub-reading-cache").apply { mkdirs() }
        suspend fun owner(id: BookId): String =
            File(publicationRoot, requireNotNull(database.localPublicationDao().get(id.value)).rawHash).absolutePath
        fun prefix(path: String) = java.security.MessageDigest.getInstance("SHA-256").digest(path.toByteArray())
            .joinToString("") { "%02x".format(it) } + "-"
        val deletedPrefix = prefix(owner(deleted))
        val keptPrefix = prefix(owner(kept))
        val first = File(cacheRoot, deletedPrefix + "a".repeat(64) + ".cache").apply { writeText("old revision") }
        val edited = File(cacheRoot, deletedPrefix + "b".repeat(64) + ".cache").apply { writeText("new revision") }
        val other = File(cacheRoot, keptPrefix + "c".repeat(64) + ".cache").apply { writeText("keep") }
        val versions = listOf("epub-chunks-v2", "epub-chunks-v3")
        fun chunks(prefix: String) = versions.map { version ->
            File(context.cacheDir, "$version/" + prefix + "d".repeat(64)).apply { mkdirs() }.also {
                File(it, "index.bin").writeText("disposable chunks")
            }
        }
        val deletedChunks = chunks(deletedPrefix)
        val keptChunks = chunks(keptPrefix)
        database.bookDao().deleteByUrl(deleted.value)
        repository.removeOrphans()
        assertFalse(first.exists())
        assertFalse(edited.exists())
        assertTrue(deletedChunks.none { it.exists() })
        assertTrue(keptChunks.all { File(it, "index.bin").isFile })
        assertEquals("keep", other.readText())
        assertNotNull(database.localPublicationDao().get(kept.value))
        assertTrue(File(owner(kept)).isDirectory)
    }
    private suspend fun content(id: BookId, index: Int): ChapterContent {
        val chapter = database.chapterDao().getChapter(id.value, index)!!
        return repository.content(id, BookChapter(id, index, chapter.title, url = chapter.url))
    }

    @Test fun originalAndNormalizedPositionSurviveSourceDeletionCacheClearAndReopen() =
        originalLifecycle(archive("10.png", "2.png", "1.png"))

    @Test fun rarAndSevenZipSurviveCacheEvictionAndRepositoryRecreation() {
        for (name in listOf("pages.rar", "pages-solid.7z", "pages-random.7z")) {
            val source = File(root, "renamed-${UUID.randomUUID()}.txt")
            InstrumentationRegistry.getInstrumentation().context.assets.open("archive-fixtures/$name").use { input ->
                source.outputStream().use { input.copyTo(it) }
            }
            originalLifecycle(source)
        }
    }

    private fun originalLifecycle(source: File) = runBlocking {
        File(context.cacheDir, "local-pages").deleteRecursively()
        val before = database.bookDao().observeAll().first().size
        val originalBytes = source.readBytes()
        val preview = repository.prepare(source.uri()) as LocalPublicationPreview.Pages
        assertEquals(listOf("1.png", "2.png", "10.png"), preview.firstPages)
        val result = repository.commit(preview, null)
        assertEquals(BookType.IMAGE.sourceValue, database.bookDao().getByUrl(result.bookId.value)!!.type)
        val body = content(result.bookId, 1).body as ChapterBody.Images
        assertEquals(1, File(context.cacheDir, "local-pages").listFiles()!!.size)
        assertEquals("2.png", body.localPage!!.id)
        val anchor = ReadingLocator(
            body.localPage!!.revision,
            1,
            1,
            resource = "page-v1",
            pageId = "2.png",
            viewport = PageViewport(0.35f, 0.72f, 2.1f),
        )
        text.savePosition(result.bookId, anchor)
        val duplicate = repository.commit(repository.prepare(source.uri()), null)
        assertEquals(result.bookId, duplicate.bookId)
        assertEquals(before + 1, database.bookDao().observeAll().first().size)
        assertEquals(anchor, text.position(result.bookId))
        source.delete()
        File(context.cacheDir, "local-pages").deleteRecursively()
        repository = newRepository()
        val reread = content(result.bookId, anchor.chapterIndex).body as ChapterBody.Images
        assertTrue(File(Uri.parse(reread.urls.single()).path!!).isFile)
        assertEquals(anchor, text.position(result.bookId))
        val export = File(root, "export.cbz")
        repository.exportOriginal(result.bookId, export.uri())
        assertArrayEquals(originalBytes, export.readBytes())
        assertTrue(database.chapterDao().getContent("${result.bookId.value}#1") == null)
    }

    @Test fun unsupportedOrRenamedFormatsNeverBecomeTextOrCoverOnlyComics() = runBlocking {
        val epub = archive("cover.png", "META-INF/container.xml")
        val failure = runCatching { repository.prepare(epub.uri()) }.exceptionOrNull()
        assertNotNull("损坏的 EPUB 容器不能变成封面漫画", failure)
        val pdf = File(root, "renamed.txt").apply { writeText("%PDF-1.7") }
        assertTrue(runCatching { repository.prepare(pdf.uri()) }.isFailure)
        assertTrue(database.bookDao().observeAll().first().isEmpty())
        assertTrue(File(context.filesDir, "local-publications").listFiles().orEmpty().isEmpty())
    }

    @Test fun txtAndTxtBackupsStillUseTextPipeline() = runBlocking {
        val source = File(root, "小说.txt").apply { writeText("第一章 开始\n文字内容") }
        val preview = repository.prepare(source.uri())
        assertTrue(preview is LocalPublicationPreview.Text)
        val id = repository.commit(preview, null).bookId
        val backup = File(root, "小说.shenreadtxt")
        text.export(id, backup.uri())
        val restored = repository.prepare(backup.uri())
        assertTrue(restored is LocalPublicationPreview.Text && restored.value.isBackup)
        assertEquals(id, repository.commit(restored, null).bookId)
        assertEquals(0, database.localPublicationDao().all().size)
    }

    @Test fun cancelAndDatabaseFailureLeaveNoHalfImportedBooksAndAllowRetry() = runBlocking {
        val source = archive("1.png")
        val cancelled = runCatching {
            repository.prepare(source.uri()) { throw CancellationException() }
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        assertTrue(File(context.filesDir, "local-publications").listFiles().orEmpty().isEmpty())
        val preview = repository.prepare(source.uri())
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_publication BEFORE INSERT ON local_publications BEGIN SELECT RAISE(ABORT, 'test'); END",
        )
        assertTrue(runCatching { repository.commit(preview, null) }.isFailure)
        assertTrue(database.bookDao().observeAll().first().isEmpty())
        database.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_publication")
        val id = repository.commit(preview, null).bookId
        assertEquals(1, database.chapterDao().getChapters(id.value).size)
        content(id, 0)
        database.bookDao().deleteByUrl(id.value)
        assertNull(database.localPublicationDao().get(id.value))
        repository.removeOrphans()
        assertTrue(File(context.filesDir, "local-publications").listFiles().orEmpty().isEmpty())
        assertTrue(File(context.cacheDir, "local-pages").listFiles().orEmpty().isEmpty())
        // Reimport after deletion must work without restarting the process.
        assertEquals(id, repository.commit(repository.prepare(source.uri()), null).bookId)
    }
}
