package io.shenread.core.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.data.mapper.toBook
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.BookmarkEntity
import io.shenread.core.database.entity.BookshelfEntryEntity
import io.shenread.core.database.entity.ChapterContentEntity
import io.shenread.core.database.entity.HighlightEntity
import io.shenread.core.database.entity.ReadingPositionEntity
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookshelfManagementTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
    private val publications = ManagedLocalPublicationRepository(
        context,
        db,
        ManagedLocalBookRepository(
            context,
            db,
            io.shenread.core.data.localbook.LocalTextFiles(context),
            Dispatchers.IO,
        ),
        Dispatchers.IO,
    )
    private val book = BookEntity("a", "书", "作者", "source", null, null, 0, 0, "第一章", 1L, 0L)

    @After fun close() {
        db.close()
    }

    @Test fun unshelvedReadingPromotesSameRecordAndRemovalRetainsProgressNotesAndCache() = runBlocking {
        val books = OfflineFirstBookRepository(
            db.bookDao(),
            Dispatchers.IO,
            db,
            javax.inject.Provider { EmptyChapters() },
            javax.inject.Provider { publications },
        )
        val id = io.shenread.core.model.book.BookId(book.bookUrl)
        val metadata = book.toBook()
        books.saveForReading(metadata)
        assertFalse(books.observeShelfMembership(id).first())
        assertTrue(books.observeBookshelf().first().isEmpty())
        books.updateProgress(id, "第三章", 123L)
        db.chapterDao().upsertChapters(listOf(BookChapterEntity(id.value, 0, "第一章")))
        db.chapterDao().upsertContent(ChapterContentEntity("${id.value}#0", id.value, 0, "保留正文", 1))
        db.localDocumentDao().savePosition(ReadingPositionEntity(id.value, "保存的阅读位置"))
        db.bookmarkDao().insert(BookmarkEntity(bookUrl = id.value, chapterIndex = 0, chapterTitle = "第一章", note = "标注"))
        assertEquals(123L, books.observeReadingRecords().first().single().lastReadAt)
        books.saveForReading(metadata.copy(name = "旧搜索结果", lastReadAt = null))
        assertEquals("第三章", books.getBook(id)?.lastReadChapterTitle)
        assertFalse(books.observeShelfMembership(id).first())
        books.restoreToShelf(id)
        assertTrue(books.observeShelfMembership(id).first())
        assertEquals(id, books.observeBookshelf().first().single().id)
        books.setShelfMembership(id, false)
        assertFalse(books.observeShelfMembership(id).first())
        assertEquals("保存的阅读位置", db.localDocumentDao().position(id.value)?.locatorJson)
        assertEquals(1, db.bookmarkDao().getByBook(id.value).size)
        assertNotNull(db.chapterDao().getContent("${id.value}#0"))
        // Refreshing metadata must not add the book back.
        books.upsert(requireNotNull(books.getBook(id)).copy(intro = "新简介"))
        assertFalse(books.observeShelfMembership(id).first())
        books.restoreToShelf(id)
        assertEquals(1, db.bookDao().observeAll().first().size)
        assertEquals(123L, books.getBook(id)?.lastReadAt)
        val management = BookshelfManagementRepository(db, books, EmptyChapters(), Dispatchers.IO, publications)
        assertEquals(1, management.removeFromReadingHistory(listOf(id), clearLocalCache = false))
        assertTrue(books.observeReadingRecords().first().isEmpty())
        assertEquals(123L, books.observeBookshelf().first().single().lastReadAt)
        assertEquals("保存的阅读位置", db.localDocumentDao().position(id.value)?.locatorJson)
        assertEquals(1, db.bookmarkDao().getByBook(id.value).size)
        assertEquals(1, db.chapterDao().getChapters(id.value).size)
        assertNotNull(db.chapterDao().getContent("${id.value}#0"))
        books.updateProgress(id, "第四章", 124L)
        assertEquals(id, books.observeReadingRecords().first().single().id)
    }

    @Test fun managementPersistsFlagsAndFailedRefreshWithoutInventingContentUpdate() = runBlocking {
        db.bookDao().upsert(book)
        val books =
            OfflineFirstBookRepository(
                db.bookDao(),
                Dispatchers.IO,
                db,
                javax.inject.Provider {
                    EmptyChapters()
                },
                javax.inject.Provider { publications },
            )
        val management = BookshelfManagementRepository(db, books, EmptyChapters(), Dispatchers.IO, publications)
        val id = BookId("a")
        management.setPinned(listOf(id), true)
        management.setFinished(listOf(id), true)
        management.setTags(listOf(id), " 科幻，科幻, 收藏 ")
        management.setArchived(listOf(id), true)
        val entry = db.bookshelfDao().get("a")!!
        assertEquals("科幻, 收藏", entry.tags)
        assertTrue(entry.pinned && entry.finished && entry.archived)
        assertNotNull(management.refresh(id))
        assertNotNull(db.bookshelfDao().get("a")!!.refreshError)
        assertEquals(0L, db.bookshelfDao().get("a")!!.contentUpdatedAt)
        management.setArchived(listOf(id), false)
        assertFalse(books.observeBookshelf().first().single().archived)
        assertEquals(book.lastReadAt, books.getBook(id)?.lastReadAt)
    }

    @Test fun shelfBackupMergesWithoutOverwritingExistingReadingProgress() = runBlocking {
        db.bookDao().upsert(book)
        db.bookshelfDao().put(BookshelfEntryEntity("a", pinned = true, tags = "收藏"))
        val file = java.io.File.createTempFile("shelf-", ".json", context.cacheDir)
        try {
            val backup = BookshelfBackupRepository(context, db, Dispatchers.IO)
            val uri = android.net.Uri.fromFile(file).toString()
            assertEquals(1, backup.export(uri))
            db.bookDao().updateProgress("a", "第三章", 456L)
            db.bookshelfDao().put(BookshelfEntryEntity("a"))
            val plan = backup.prepareRestore(uri)
            backup.commitRestore(
                plan.token,
                listOf(
                    io.shenread.core.model.book.ShelfRestoreChoice(
                        BookId(book.bookUrl),
                        io.shenread.core.model.book.ShelfRestoreAction.RESTORE_ORGANIZATION,
                        restoreShelfState = true,
                    ),
                ),
            )
            assertEquals(456L, db.bookDao().getByUrl("a")?.lastReadAt)
            assertTrue(db.bookshelfDao().get("a")!!.pinned)
            assertEquals("收藏", db.bookshelfDao().get("a")!!.tags)
            file.writeText("{}")
            assertTrue(runCatching { backup.restore(uri) }.isFailure)
            assertEquals(1, db.bookDao().observeAll().first().size)
        } finally {
            file.delete()
        }
    }

    @Test fun archiveAndRestoreRetainBookProgressAndBookmarks() = runBlocking {
        db.bookDao().upsert(book)
        db.bookmarkDao().insert(BookmarkEntity(bookUrl = "a", chapterIndex = 0, chapterTitle = "第一章", note = "保留"))
        val entry = BookshelfEntryEntity("a", pinned = true, archived = true, tags = "科幻")
        db.bookshelfDao().put(entry)
        assertTrue(db.bookshelfDao().get(0L).single().archived)
        db.bookshelfDao().put(entry.copy(archived = false))
        val row = db.bookshelfDao().get(0L).single()
        assertFalse(row.archived)
        assertTrue(row.pinned)
        assertEquals("科幻", row.tags)
        assertEquals("第一章", row.book.lastReadChapterTitle)
        assertEquals(1, db.bookmarkDao().observeByBook("a").first().size)
    }

    @Test fun directorySyncOnlyChangesContentTimeForRealChangesAndRemovesStaleChapters() = runBlocking {
        db.bookDao().upsert(book)
        val chapters = (0..2).map { BookChapterEntity("a", it, "第${it + 1}章", url = "chapter/$it") }
        db.chapterDao().syncIfSourceCurrent("a", "source", "a", chapters)
        val firstTime = db.bookshelfDao().get("a")!!.contentUpdatedAt
        assertTrue(firstTime > 0L)
        db.bookshelfDao().put(db.bookshelfDao().get("a")!!.copy(contentUpdatedAt = 123L, pinned = true))
        db.chapterDao().syncIfSourceCurrent("a", "source", "a", chapters)
        assertEquals(123L, db.bookshelfDao().get("a")!!.contentUpdatedAt)
        db.chapterDao().syncIfSourceCurrent("a", "source", "a", chapters.take(1))
        assertEquals(1, db.chapterDao().getChapters("a").size)
        assertTrue(db.bookshelfDao().get("a")!!.pinned)
        assertTrue(db.bookshelfDao().get("a")!!.contentUpdatedAt != 123L)
        assertEquals(0, db.chapterDao().syncIfSourceCurrent("a", "old-source", "a", chapters))
        assertEquals(1, db.chapterDao().getChapters("a").size)
    }

    @Test fun deleteRemovesAllSelectedRecordsAndCacheWithoutTouchingOtherBooks() = runBlocking {
        db.bookDao().upsert(book)
        db.bookDao().upsert(book.copy(bookUrl = "b"))
        for (id in listOf("a", "b")) {
            db.chapterDao().upsertChapters(listOf(BookChapterEntity(id, 0, "第一章")))
            db.chapterDao().upsertContent(ChapterContentEntity("$id#0", id, 0, "正文", 1))
            db.bookmarkDao().insert(BookmarkEntity(bookUrl = id, chapterIndex = 0, chapterTitle = "第一章"))
            db.highlightDao().upsert(HighlightEntity(bookUrl = id, chapterIndex = 0, startOffset = 0, endOffset = 1))
            db.localDocumentDao().savePosition(ReadingPositionEntity(id, "{}"))
            db.bookshelfDao().put(BookshelfEntryEntity(id, pinned = true))
        }
        val books =
            OfflineFirstBookRepository(
                db.bookDao(),
                Dispatchers.IO,
                db,
                javax.inject.Provider {
                    EmptyChapters()
                },
                javax.inject.Provider { publications },
            )
        val management = BookshelfManagementRepository(db, books, EmptyChapters(), Dispatchers.IO, publications)
        assertEquals(1, management.deleteBooks(listOf(BookId("a"), BookId("a"), BookId("missing"))))
        assertNull(db.bookDao().getByUrl("a"))
        assertTrue(db.chapterDao().getChapters("a").isEmpty())
        assertNull(db.chapterDao().getContent("a#0"))
        assertTrue(db.bookmarkDao().observeByBook("a").first().isEmpty())
        assertTrue(db.highlightDao().getByChapter("a", 0).isEmpty())
        assertNull(db.localDocumentDao().position("a"))
        assertNull(db.bookshelfDao().get("a"))
        assertNotNull(db.bookDao().getByUrl("b"))
        assertNotNull(db.chapterDao().getContent("b#0"))
        assertEquals(1, db.bookmarkDao().observeByBook("b").first().size)
    }

    @Test fun clearingDownloadsSkipsLocalBooksAndRetainsDirectoryProgressAndNotes() = runBlocking {
        db.bookDao().upsert(book)
        db.bookDao().upsert(book.copy(bookUrl = "local", origin = "loc_book"))
        for (id in listOf("a", "local")) {
            db.chapterDao().upsertChapters(listOf(BookChapterEntity(id, 0, "第一章")))
            db.chapterDao().upsertContent(ChapterContentEntity("$id#0", id, 0, "正文", 1))
            db.bookmarkDao().insert(BookmarkEntity(bookUrl = id, chapterIndex = 0, chapterTitle = "第一章"))
            db.localDocumentDao().savePosition(ReadingPositionEntity(id, "保留位置"))
        }
        val books =
            OfflineFirstBookRepository(
                db.bookDao(),
                Dispatchers.IO,
                db,
                javax.inject.Provider {
                    EmptyChapters()
                },
                javax.inject.Provider { publications },
            )
        val management = BookshelfManagementRepository(db, books, EmptyChapters(), Dispatchers.IO, publications)
        assertEquals(1, management.clearDownloads(listOf(BookId("a"), BookId("local"))))
        assertNull(db.chapterDao().getContent("a#0"))
        assertNotNull(db.chapterDao().getContent("local#0"))
        assertEquals(1, db.chapterDao().getChapters("a").size)
        assertEquals(1, db.bookmarkDao().observeByBook("a").first().size)
        assertEquals("保留位置", db.localDocumentDao().position("a")?.locatorJson)
        assertEquals(book.lastReadAt, db.bookDao().getByUrl("a")?.lastReadAt)
    }

    @Test fun shelfProjectionRetainsOriginalFileNamesAndFormatsForFallbackCovers() = runBlocking {
        db.bookDao().upsert(book.copy(bookUrl = "txt", name = "", origin = "loc_book"))
        db.bookDao().upsert(book.copy(bookUrl = "pdf", name = "", origin = "loc_book:pdf", type = 2))
        db.localDocumentDao().put(
            io.shenread.core.database.entity.LocalDocumentEntity(
                "txt",
                "rev",
                "txt-hash",
                "原文件.txt",
                "UTF-8",
                null,
                null,
            ),
        )
        db.localPublicationDao().insert(
            io.shenread.core.database.entity.LocalPublicationEntity("pdf", "pdf-hash", "pdf", "原文件.pdf", 1),
        )
        val rows = db.bookshelfDao().get(0L).associateBy { it.book.bookUrl }
        assertEquals("原文件.txt", rows.getValue("txt").fileName)
        assertEquals("loc_book", rows.getValue("txt").book.origin)
        assertEquals("原文件.pdf", rows.getValue("pdf").fileName)
        assertEquals("loc_book:pdf", rows.getValue("pdf").book.origin)
    }

    private class EmptyChapters : ChapterRepository {
        override fun observeChapters(bookId: BookId): Flow<List<BookChapter>> = flowOf(emptyList())
        override suspend fun getContent(bookId: BookId, chapterIndex: Int): ChapterContent? = null
        override suspend fun cacheChapters(bookId: BookId, chapters: List<BookChapter>) = Unit
        override suspend fun syncChapters(bookId: BookId) = 0
        override suspend fun cacheContent(bookId: BookId, chapterIndex: Int, text: String) = Unit
        override suspend fun clearChapters(bookId: BookId) = Unit
    }
}
