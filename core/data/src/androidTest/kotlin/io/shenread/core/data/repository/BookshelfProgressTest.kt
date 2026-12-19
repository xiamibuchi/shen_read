package io.shenread.core.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.data.localbook.LocalTextFiles
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.LocalPublicationEntity
import io.shenread.core.database.entity.ReadingPositionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookshelfProgressTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = Room.inMemoryDatabaseBuilder(
        context,
        ShenReadDatabase::class.java,
    ).build()
    private val publications = ManagedLocalPublicationRepository(
        context,
        database,
        ManagedLocalBookRepository(context, database, LocalTextFiles(context), Dispatchers.IO),
        Dispatchers.IO,
    )
    private val books = OfflineFirstBookRepository(
        database.bookDao(),
        Dispatchers.IO,
        database,
        javax.inject.Provider { error("unused") },
        javax.inject.Provider { publications },
    )
    private val book = BookEntity("book", "书", "作者", "loc_book:pdf", null, null, 0, 3, "重复", 1L, 0L)

    @After fun close() = database.close()

    @Test fun persistedPositionFeedsShelfWithDuplicateTitlesAndRejectsStaleRevision() = runBlocking {
        database.bookDao().upsert(book)
        database.chapterDao().upsertChapters((0..2).map { BookChapterEntity("book", it, "重复") })
        database.localPublicationDao().insert(LocalPublicationEntity("book", "hash", "pdf", "书.pdf", 3))
        val locator = """{"revision":"hash","resource":"pdf-page-v1","chapterIndex":1}"""
        database.localDocumentDao().savePosition(ReadingPositionEntity("book", locator))
        assertEquals("第 2 / 3 页", books.observeBookshelf().first().single().resumeLabel)
        database.localDocumentDao().savePosition(ReadingPositionEntity("book", locator.replace("hash", "old")))
        assertNull(books.observeBookshelf().first().single().readIndex)
        assertEquals("重复", books.observeBookshelf().first().single().resumeLabel)
        database.localDocumentDao().savePosition(ReadingPositionEntity("book", "{broken"))
        assertNull(books.observeBookshelf().first().single().readIndex)
    }

    @Test fun remoteChapterProgressUsesCurrentUniqueTitleRatherThanStoredOldIndex() = runBlocking {
        database.bookDao().upsert(book.copy(origin = "new-source", lastReadChapterTitle = "已匹配章节"))
        database.chapterDao().upsertChapters(
            listOf(
                BookChapterEntity("book", 0, "开篇"),
                BookChapterEntity("book", 1, "中篇"),
                BookChapterEntity("book", 2, "已匹配章节"),
            ),
        )
        database.localDocumentDao().savePosition(
            ReadingPositionEntity(
                "book",
                """{"revision":"old","resource":"txt","chapterIndex":0}""",
            ),
        )
        assertEquals("第 3 / 3 章", books.observeBookshelf().first().single().resumeLabel)
    }
}
