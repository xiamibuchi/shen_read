package io.shenread.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.database.entity.BookEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BookAddedTimeTest {
    @Test fun metadataAndSourceChangesKeepOriginalAddedTime() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ShenReadDatabase::class.java,
        ).build()
        try {
            val dao = database.bookDao()
            val book = BookEntity("added-test", "书", "作者", "source", null, null, 0, 1, null, null, 0)
            val before = System.currentTimeMillis()
            dao.upsert(book)
            val addedAt = checkNotNull(dao.getByUrl(book.bookUrl)).addedAt
            assertTrue(addedAt in before..System.currentTimeMillis())
            dao.upsert(book.copy(origin = "other-source", updatedAt = addedAt + 1000, addedAt = addedAt + 2000))
            assertEquals(addedAt, checkNotNull(dao.getByUrl(book.bookUrl)).addedAt)
            dao.updateProgress(book.bookUrl, "第一章", addedAt + 3000)
            assertEquals(addedAt, checkNotNull(dao.getByUrl(book.bookUrl)).addedAt)
        } finally {
            database.close()
        }
    }
}
