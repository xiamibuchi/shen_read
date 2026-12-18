package io.shenread.core.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.model.book.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class BookmarkNotesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
    private val repository = RoomBookmarkRepository(database.bookmarkDao(), Dispatchers.IO, database)
    private val book = BookEntity("a", "书", "作者", "loc_book:epub", null, null, 0, 0, null, null, 0)

    @After fun close() {
        database.close()
    }

    @Test fun editingAndClearingPreserveBinaryCoordinatesAndCreationTime() = runBlocking {
        database.bookDao().upsert(book)
        val anchor =
            ReadingLocator("revision", 0, 2, resource = "epub-v1", epub = EpubLocation("3.xhtml", progression = .5))
        val id = repository.add(BookId("a"), 2, "第三节", 0, locator = anchor)
        val before = repository.observeByBook(BookId("a")).first().single()
        repository.updateNote(BookId("a"), id, "  我的备注  ")
        assertEquals(before.copy(note = "我的备注"), repository.observeByBook(BookId("a")).first().single())
        repository.updateNote(BookId("a"), id, "   ")
        assertEquals(before, repository.observeByBook(BookId("a")).first().single())
    }

    @Test fun cannotEditAnotherBooksBookmarkOrSilentlyTruncateANote() = runBlocking {
        database.bookDao().upsert(book)
        val id = repository.add(BookId("a"), 0, "第一节", 0, note = "保留")
        assertTrue(runCatching { repository.updateNote(BookId("b"), id, "错误") }.isFailure)
        assertTrue(
            runCatching {
                repository.updateNote(BookId("a"), id, "字".repeat(Bookmark.MAX_NOTE_LENGTH + 1))
            }.isFailure,
        )
        assertEquals("保留", repository.observeByBook(BookId("a")).first().single().note)
    }
}
