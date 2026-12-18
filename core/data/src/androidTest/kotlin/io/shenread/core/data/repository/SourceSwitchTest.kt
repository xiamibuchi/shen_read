package io.shenread.core.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.data.mapper.toBook
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.dao.BookDao
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.BookmarkEntity
import io.shenread.core.database.entity.ChapterContentEntity
import io.shenread.core.database.entity.HighlightEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceSwitchTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        ShenReadDatabase::class.java,
    ).build()

    @After
    fun close() = database.close()

    private suspend fun seed(): BookEntity {
        val book = BookEntity("stable", "书", "作者", "old-source", null, null, 0, 1, "第一章", 1, 1)
        database.bookDao().upsert(book)
        database.chapterDao().upsertChapters(listOf(BookChapterEntity("stable", 0, "第一章")))
        database.chapterDao().upsertContent(ChapterContentEntity("stable#0", "stable", 0, "旧正文", 1))
        database.bookmarkDao().insert(
            BookmarkEntity(bookUrl = "stable", chapterIndex = 0, chapterTitle = "第一章", note = "书签"),
        )
        database.highlightDao().upsert(
            HighlightEntity(bookUrl = "stable", chapterIndex = 0, startOffset = 1, endOffset = 3, colorIndex = 1),
        )
        return book
    }

    @Test
    fun switchingKeepsIdentityAndAnnotationsAndRemovesOldCache() = runBlocking {
        val book = seed().toBook()
        val repository =
            OfflineFirstBookRepository(
                database.bookDao(),
                Dispatchers.IO,
                database,
                javax.inject.Provider {
                    error("unused")
                },
                javax.inject.Provider { error("unused") },
            )
        repository.changeSource(book.copy(origin = "new-source", sourceBookUrl = "https://new/book"))
        val saved = database.bookDao().getByUrl("stable")!!
        assertEquals("https://new/book", saved.sourceBookUrl)
        assertEquals("new-source", saved.origin)
        assertEquals(1, database.bookmarkDao().observeByBook("stable").first().size)
        assertEquals(1, database.highlightDao().getByChapter("stable", 0).size)
        assertTrue(database.chapterDao().getChapters("stable").isEmpty())
        assertEquals(null, database.chapterDao().getContent("stable#0"))
        // 切换前发出的请求即使稍后完成，也不得重新填入旧目录或正文。
        assertEquals(
            false,
            database.chapterDao().cacheIfSourceCurrent(
                ChapterContentEntity("stable#0", "stable", 0, "过期正文", 2),
                "old-source",
                "stable",
            ),
        )
        assertEquals(
            0,
            database.chapterDao().syncIfSourceCurrent(
                "stable",
                "old-source",
                "stable",
                listOf(BookChapterEntity("stable", 0, "旧目录")),
            ),
        )
        assertTrue(database.chapterDao().getChapters("stable").isEmpty())
        assertEquals(null, database.chapterDao().getContent("stable#0"))
    }

    @Test
    fun failedSwitchRollsBackBookAndCache() = runBlocking {
        val book = seed().toBook()
        val failingDao = object : BookDao by database.bookDao() {
            override suspend fun upsert(book: BookEntity) = error("simulated write failure")
        }
        val repository =
            OfflineFirstBookRepository(
                failingDao,
                Dispatchers.IO,
                database,
                javax.inject.Provider { error("unused") },
                javax.inject.Provider { error("unused") },
            )
        try {
            repository.changeSource(book.copy(origin = "new-source", sourceBookUrl = "https://new/book"))
            error("Expected failure")
        } catch (failure: IllegalStateException) {
            assertEquals("simulated write failure", failure.message)
        }
        assertEquals("old-source", database.bookDao().getByUrl("stable")!!.origin)
        assertEquals(1, database.chapterDao().getChapters("stable").size)
        assertNotNull(database.chapterDao().getContent("stable#0"))
        assertEquals(1, database.bookmarkDao().observeByBook("stable").first().size)
    }
}
