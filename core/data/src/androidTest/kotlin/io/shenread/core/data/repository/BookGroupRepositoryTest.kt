package io.shenread.core.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.BookmarkEntity
import io.shenread.core.datastore.BookGroupSelectionStore
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookGroupRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
    private val store = BookGroupSelectionStore(context)
    private val repository = RoomBookGroupRepository(database, store, Dispatchers.IO)

    @After fun close() = runBlocking {
        store.select(0)
        database.close()
    }

    @Test fun groupsFilterMoveRenameAndDeleteWithoutDeletingBooksOrBookmarks() = runBlocking {
        val a = repository.create("小说")
        val b = repository.create("漫画")
        for (id in listOf("one", "two")) {
            database.bookDao().upsert(BookEntity(id, id, "作者", "source", null, null, 0, 1, "第一章", 1, 1))
        }
        database.bookmarkDao().insert(
            BookmarkEntity(bookUrl = "one", chapterIndex = 0, chapterTitle = "第一章", note = "保留"),
        )
        repository.moveBooks(listOf(BookId("one"), BookId("two")), a)
        assertEquals(2, database.bookDao().observeAll(a).first().size)
        assertTrue(database.bookDao().observeAll(-1).first().isEmpty())
        repository.moveBooks(listOf(BookId("two")), b)
        assertEquals(listOf("one"), database.bookDao().observeAll(a).first().map { it.bookUrl })
        repository.rename(a, "我的小说")
        repository.selectGroup(a)
        val reopened = RoomBookGroupRepository(database, BookGroupSelectionStore(context), Dispatchers.IO)
        assertEquals(a, reopened.selectedGroup.first())
        assertEquals("我的小说", reopened.observeGroups().first().first().name)
        repository.delete(a)
        assertEquals(0L, repository.selectedGroup.first())
        assertEquals(listOf("one"), database.bookDao().observeAll(-1).first().map { it.bookUrl })
        assertEquals(2, database.bookDao().observeAll(0).first().size)
        assertEquals("第一章", database.bookDao().getByUrl("one")?.lastReadChapterTitle)
        assertEquals(1, database.bookmarkDao().observeByBook("one").first().size)
    }

    @Test fun movingLastMemberDeletesOnlyEmptiedSourceGroupAndResetsSelection() = runBlocking {
        val source = repository.create("来源")
        val unrelated = repository.create("保留的空组")
        for (id in listOf("one", "two")) {
            database.bookDao().upsert(BookEntity(id, id, "作者", "source", null, null, 0, 1, "第一章", 1, 1))
        }
        repository.moveBooks(listOf(BookId("one"), BookId("two")), source)
        repository.selectGroup(source)
        repository.moveBooks(listOf(BookId("one")), 0)
        assertTrue(repository.observeGroups().first().any { it.id == source })
        repository.moveBooks(listOf(BookId("two")), 0)
        assertEquals(listOf(unrelated), repository.observeGroups().first().map { it.id })
        assertEquals(0L, store.selectedGroup.first())
        assertEquals(2, database.bookDao().observeAll(-1).first().size)
    }

    @Test fun movingWithinSameGroupKeepsItAndMovingToAnotherDeletesEmptySource() = runBlocking {
        val source = repository.create("来源")
        val target = repository.create("目标")
        database.bookDao().upsert(BookEntity("one", "one", "", "source", null, null, 0, 1, null, 1, 1))
        repository.moveBooks(listOf(BookId("one")), source)
        repository.moveBooks(listOf(BookId("one")), source)
        assertEquals(2, repository.observeGroups().first().size)
        repository.moveBooks(listOf(BookId("one")), target)
        assertEquals(listOf(target), repository.observeGroups().first().map { it.id })
        assertEquals(target, database.bookDao().getByUrl("one")?.groupId)
    }

    @Test fun duplicateNamesInvalidTargetsAndOrderingAreValidated() = runBlocking {
        val a = repository.create("第一组")
        val b = repository.create("第二组")
        assertTrue(runCatching { repository.create(" 第一组 ") }.isFailure)
        assertTrue(runCatching { repository.rename(b, "第一组") }.isFailure)
        assertTrue(runCatching { repository.create("  ") }.isFailure)
        assertTrue(runCatching { repository.moveBooks(listOf(BookId("missing")), Long.MAX_VALUE) }.isFailure)
        repository.reorder(listOf(b, a))
        assertEquals(listOf(b, a), repository.observeGroups().first().map { it.id })
        assertTrue(runCatching { repository.reorder(listOf(a, a)) }.isFailure)
        assertTrue(runCatching { repository.delete(0) }.isFailure)
    }
}
