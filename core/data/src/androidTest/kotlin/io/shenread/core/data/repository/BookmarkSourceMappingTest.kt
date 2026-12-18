package io.shenread.core.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.book.ReadingSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.UUID

class BookmarkSourceMappingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "bookmark-mappings-" + UUID.randomUUID() + ".db"
    private val id = BookId("stable-book")
    private lateinit var database: ShenReadDatabase
    private val book = BookEntity(id.value, "书", "作者", "a", null, null, 0, 1, null, null, 0)

    private fun open() = Room.databaseBuilder(context, ShenReadDatabase::class.java, name).build()
    private fun repository() = RoomBookmarkRepository(database.bookmarkDao(), Dispatchers.IO, database)

    @Before fun setup() {
        database = open()
    }

    @After fun close() {
        database.close()
        context.deleteDatabase(name)
    }

    private suspend fun selectSource(source: String) {
        database.bookDao().upsert(book.copy(origin = source, sourceBookUrl = source + "/book"))
        database.chapterDao().upsertChapters(
            listOf(BookChapterEntity(id.value, 2, source + "章", url = source + "/chapter")),
        )
    }

    private fun anchor(source: String) = ReadingLocator(
        source + "-revision", 12, 2, resource = "remote", offsetInChapter = 12,
        quote = "原文摘录", before = "前文", after = "后文", chapterTitle = source + "章",
        chapterUrl = source + "/chapter", sourceKey = ReadingSource.key(source, source + "/book"),
    )

    @Test fun mappingsSurviveReopenAndSwitchBackWithoutReplacingOriginalOrNote() = runBlocking {
        selectSource("a")
        val original = anchor("a")
        val mark = repository().add(id, 2, "a章", 12, "我的备注", original)
        val before = repository().observeByBook(id).first().single()
        assertTrue(repository().saveMapping(id, mark, original))
        selectSource("b")
        assertNull(repository().mappedLocator(id, mark))
        val mapped = anchor("b").copy(offset = 70, offsetInChapter = 70)
        assertTrue(repository().saveMapping(id, mark, mapped))
        repository().updateNote(id, mark, "新备注")
        database.close()
        database = open()
        assertEquals(mapped, repository().mappedLocator(id, mark))
        assertEquals(before.copy(note = "新备注"), repository().observeByBook(id).first().single())
        selectSource("a")
        assertEquals(original, repository().mappedLocator(id, mark))
        selectSource("b")
        assertEquals(mapped, repository().mappedLocator(id, mark))
    }

    @Test fun staleSourceDirectoryAndWrongOwnerCannotOverwriteMappingOrResurrectDeletedBookmark() = runBlocking {
        selectSource("a")
        val mark = repository().add(id, 2, "a章", 12, locator = anchor("a"))
        assertTrue(repository().saveMapping(id, mark, anchor("a")))
        assertFalse(repository().saveMapping(BookId("other-book"), mark, anchor("a")))
        selectSource("b")
        assertFalse(repository().saveMapping(id, mark, anchor("a")))
        assertNull(repository().mappedLocator(id, mark))
        assertFalse(repository().saveMapping(id, mark, anchor("b").copy(chapterUrl = "outdated")))
        assertNull(repository().mappedLocator(id, mark))
        selectSource("a")
        assertEquals(anchor("a"), repository().mappedLocator(id, mark))
        repository().remove(mark)
        assertFalse(repository().saveMapping(id, mark, anchor("a")))
        assertNull(repository().mappedLocator(id, mark))
        assertTrue(repository().observeByBook(id).first().isEmpty())
    }

    @Test fun deletingBookAlsoDeletesItsMappings() = runBlocking {
        selectSource("a")
        val mark = repository().add(id, 2, "a章", 12, locator = anchor("a"))
        assertTrue(repository().saveMapping(id, mark, anchor("a")))
        database.bookDao().deleteByUrl(id.value)
        assertNull(repository().mappedLocator(id, mark))
        database.bookDao().upsert(book)
        assertTrue(repository().observeByBook(id).first().isEmpty())
    }
}
