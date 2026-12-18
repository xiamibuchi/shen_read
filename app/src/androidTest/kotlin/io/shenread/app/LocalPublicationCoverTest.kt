@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.data.repository.BookCoverRepository
import io.shenread.core.data.repository.BookReadingBackupRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

@EntryPoint
@InstallIn(SingletonComponent::class)
interface LocalCoverDependencies {
    fun publications(): LocalPublicationRepository
    fun books(): BookRepository
    fun database(): ShenReadDatabase
    fun covers(): BookCoverRepository
    fun backups(): BookReadingBackupRepository
}

@HiltAndroidTest
class LocalPublicationCoverTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val deps get() = EntryPointAccessors.fromApplication(context, LocalCoverDependencies::class.java)

    @Test fun importsEpub2Epub3PdfMobiAndAzw4WithPersistentOriginalCovers() = runBlocking {
        hilt.inject()
        for (format in listOf("epub2", "epub3", "pdf", "mobi", "azw4")) {
            val title = "原书封面-$format-${UUID.randomUUID()}"
            val source = File(context.cacheDir, "$title.${if (format.startsWith("epub")) "epub" else format}")
            when (format) {
                "epub2", "epub3" -> epubFixture(source, title, version = format.last().digitToInt(), withCover = true)

                "mobi" -> mobiFixture(source, title, withCover = true)

                "azw4" -> replicaFixture(source)

                else -> {
                    val pdf = PdfDocument()
                    try {
                        val page = pdf.startPage(PdfDocument.PageInfo.Builder(400, 600, 1).create())
                        page.canvas.drawColor(Color.MAGENTA)
                        pdf.finishPage(page)
                        source.outputStream().use { pdf.writeTo(it) }
                    } finally {
                        pdf.close()
                    }
                }
            }
            var id: BookId? = null
            try {
                id = deps.publications().commit(deps.publications().prepare(source.uri()), null).bookId
                val book = deps.books().getBook(id)!!
                assertNotNull("$format 应有原书封面", book.coverUrl)
                assertNull(book.customCoverUrl)
                val cover = File(Uri.parse(book.coverUrl).path!!)
                val bytes = cover.readBytes()
                assertArtwork(cover)
                source.delete()
                File(context.cacheDir, "local-pages").deleteRecursively()
                assertArrayEquals(bytes, cover.readBytes())
                deps.database().bookDao().setCustomCover(id.value, "file:/custom.jpg")
                assertEquals("file:/custom.jpg", deps.books().getBook(id)!!.effectiveCoverUrl)
                deps.covers().reset(id)
                assertEquals(book.coverUrl, deps.books().getBook(id)!!.effectiveCoverUrl)
                // Restore must use freshly extracted artwork, never an absolute URI from another installation.
                val backup = File(context.cacheDir, "$title.lgrb")
                try {
                    deps.backups().export(id, backup) {}
                    deps.books().remove(id)
                    deps.backups().restore(backup.uri())
                    assertArtwork(File(Uri.parse(deps.books().getBook(id)!!.coverUrl).path!!))
                } finally {
                    backup.delete()
                }
                deps.books().remove(id)
                id = null
                assertFalse(cover.exists())
            } finally {
                id?.let { deps.books().remove(it) }
                source.delete()
            }
        }
    }

    @Test fun shelfAndOpeningPublicationNeverExtractMissingCovers() = runBlocking {
        hilt.inject()
        val source = epubFixture(File(context.cacheDir, "${UUID.randomUUID()}.epub"), "阅读优先", withCover = true)
        val id = deps.publications().commit(deps.publications().prepare(source.uri()), null).bookId
        try {
            val book = deps.database().bookDao().getByUrl(id.value)!!
            val cover = File(Uri.parse(book.coverUrl).path!!)
            cover.delete()
            deps.database().bookDao().upsertEntity(book.copy(coverUrl = null, customCoverUrl = "file:/user.jpg"))
            // Keep the shelf subscribed so the former background extraction would have time to run.
            withTimeoutOrNull(250) { deps.books().observeBookshelf().collect {} }
            val publication = deps.publications().epub(id)!!
            assertTrue(File(publication.path).isFile)
            assertFalse(cover.exists())
            val after = deps.books().getBook(id)!!
            assertNull(after.coverUrl)
            assertEquals("file:/user.jpg", after.effectiveCoverUrl)
            deps.covers().reset(id)
            assertNull(deps.books().getBook(id)!!.effectiveCoverUrl)
        } finally {
            deps.books().remove(id)
            source.delete()
        }
    }

    @Test fun absentAndDamagedEpubCoversDoNotPreventImport() = runBlocking {
        hilt.inject()
        for (broken in listOf(false, true)) {
            val source = epubFixture(
                File(context.cacheDir, "${UUID.randomUUID()}.epub"),
                "无可用封面",
                withCover = broken,
                brokenCover = broken,
            )
            var id: BookId? = null
            try {
                id = deps.publications().commit(deps.publications().prepare(source.uri()), null).bookId
                assertNull(deps.books().getBook(id)!!.coverUrl)
                assertNotNull(deps.publications().epub(id))
            } finally {
                id?.let { deps.books().remove(it) }
                source.delete()
            }
        }
    }

    private fun File.uri() = Uri.fromFile(this).toString()
    private fun assertArtwork(file: File) {
        val bitmap = BitmapFactory.decodeFile(file.path)
        assertNotNull(bitmap)
        try {
            assertTrue(bitmap.width in 1..1024 && bitmap.height in 1..1024)
            val pixel = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
            assertTrue(Color.red(pixel) > 240 && Color.blue(pixel) > 240 && Color.green(pixel) < 15)
        } finally {
            bitmap.recycle()
        }
    }
}
