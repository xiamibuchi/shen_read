package io.shenread.core.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class BookCoverAssetsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
    private val covers = BookCoverRepository(context, database.bookDao(), Dispatchers.IO)
    private val id = BookId("cover-test-" + UUID.randomUUID())
    private val input = File(context.cacheDir, "cover-input-" + UUID.randomUUID() + ".png")
    private val book = BookEntity(id.value, "封面书", "作者", "source", "https://original", null, 0, 2, null, null, 0)

    @After fun close(): Unit = runBlocking {
        database.bookDao().deleteByUrl(id.value)
        covers.removeOrphans()
        database.close()
        input.delete()
    }

    @Test fun stagedSelectionCanBeCancelledWithoutChangingTheBook() = runBlocking {
        database.bookDao().upsert(book)
        image()
        val draft = covers.prepare(Uri.fromFile(input).toString())
        assertNull(database.bookDao().getByUrl(id.value)!!.customCoverUrl)
        assertTrue(File(draft.path).exists())
        covers.discard(draft.token)
        assertFalse(File(draft.path).exists())
        assertNull(covers.asset(id))
    }

    @Test fun savedCropIsManagedAndSourceRefreshCannotOverwriteItOrUndoReset() = runBlocking {
        database.bookDao().upsert(book)
        image()
        val draft = covers.prepare(Uri.fromFile(input).toString())
        covers.save(id, draft.token, CoverCrop(centerX = 1f))
        val asset = covers.asset(id)!!
        val saved = database.bookDao().getByUrl(id.value)!!
        assertNotEquals(Uri.fromFile(input).toString(), saved.customCoverUrl)
        val bitmap = BitmapFactory.decodeFile(asset.absolutePath)
        val pixel = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
        assertTrue(Color.blue(pixel) > 240 && Color.red(pixel) < 20)
        bitmap.recycle()
        input.delete()
        database.bookDao().upsert(book.copy(coverUrl = "https://new-source"))
        assertEquals(saved.customCoverUrl, database.bookDao().getByUrl(id.value)!!.customCoverUrl)
        covers.reset(id)
        assertFalse(asset.exists())
        database.bookDao().upsert(saved)
        assertNull(database.bookDao().getByUrl(id.value)!!.customCoverUrl)
        assertEquals("https://original", database.bookDao().getByUrl(id.value)!!.coverUrl)
    }

    @Test fun allFormatsKeepThePublisherCoverAndDeleteUnreferencedAssets() = runBlocking {
        image()
        val origins = listOf(
            "loc_book", "loc_book:epub", "loc_book:mobi", "loc_book:pdf", "loc_book:azw4",
            "loc_book:cbz", "loc_book:cbr", "loc_book:rar", "loc_book:7z", "online-source",
        )
        for (origin in origins) {
            database.bookDao().upsert(book.copy(origin = origin))
            val draft = covers.prepare(Uri.fromFile(input).toString())
            covers.save(id, draft.token)
            assertEquals("https://original", database.bookDao().getByUrl(id.value)!!.coverUrl)
            assertTrue(covers.asset(id)!!.isFile)
            covers.reset(id)
        }
        val draft = covers.prepare(Uri.fromFile(input).toString())
        covers.save(id, draft.token)
        val asset = covers.asset(id)!!
        database.bookDao().deleteByUrl(id.value)
        covers.removeOrphans()
        assertFalse(asset.exists())
    }

    @Test fun invalidImagesAndMissingBooksNeverReplaceAnExistingCover() = runBlocking {
        database.bookDao().upsert(book)
        image()
        val draft = covers.prepare(Uri.fromFile(input).toString())
        covers.save(id, draft.token)
        val before = covers.asset(id)!!
        input.writeText("not an image")
        assertTrue(runCatching { covers.prepare(Uri.fromFile(input).toString()) }.isFailure)
        assertEquals(before, covers.asset(id))
        image()
        val next = covers.prepare(Uri.fromFile(input).toString())
        assertTrue(runCatching { covers.save(BookId("missing"), next.token) }.isFailure)
        assertTrue(before.exists())
        covers.discard(next.token)
    }

    @Test fun hugeImagesAreSampledAndBackupRestoreUsesManagedBytes() = runBlocking {
        database.bookDao().upsert(book)
        val bitmap = Bitmap.createBitmap(2400, 1200, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GREEN)
        input.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val draft = covers.prepare(Uri.fromFile(input).toString())
        assertTrue(maxOf(draft.width, draft.height) <= 1600)
        covers.save(id, draft.token)
        val bytes = covers.asset(id)!!.readBytes()
        covers.reset(id)
        covers.restore(id, bytes.inputStream())
        assertNotNull(covers.asset(id))
    }

    private fun image() {
        val bitmap = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        for (x in 0 until bitmap.width) {
            for (y in 0 until bitmap.height) {
                bitmap.setPixel(x, y, if (x < 200) Color.RED else Color.BLUE)
            }
        }
        input.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
