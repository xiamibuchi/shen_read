package io.shenread.core.database

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.BookmarkEntity
import io.shenread.core.database.entity.ChapterContentEntity
import io.shenread.core.database.entity.HighlightEntity
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class BookChangesTest {
    @Suppress("LongMethod") // Verify one uninterrupted subscription across unrelated writes, rollback and deletion.
    @Test
    fun otherBooksAndCacheWritesIssueNoReadingQueriesButOwnChangesAndDeletesDo() = runBlocking {
        val readingQueries = AtomicInteger()
        val dispatcherQueries = AtomicInteger()
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ShenReadDatabase::class.java,
        ).setQueryCallback({ sql, args ->
            if (sql.startsWith("SELECT * FROM") && args == listOf("reading")) readingQueries.incrementAndGet()
            if (sql.startsWith("SELECT * FROM book_changes")) dispatcherQueries.incrementAndGet()
        }, { it.run() }).build()
        val snapshots = Channel<Pair<BookChangeTopic, String>>(Channel.UNLIMITED)
        val other = Channel<String?>(Channel.UNLIMITED)
        val jobs = mutableListOf<kotlinx.coroutines.Job>()
        suspend fun snapshot(topic: BookChangeTopic): String = when (topic) {
            BookChangeTopic.BOOK -> db.bookDao().getByUrl("reading")?.name ?: "deleted"
            BookChangeTopic.CHAPTERS -> db.chapterDao().getChapters("reading").size.toString()
            BookChangeTopic.BOOKMARKS -> db.bookmarkDao().getByBook("reading").size.toString()
            BookChangeTopic.HIGHLIGHTS -> db.highlightDao().getByBook("reading").size.toString()
        }
        try {
            for (id in listOf("reading", "other")) {
                db.bookDao().upsert(BookEntity(id, id, "作者", "source", null, null, 0, 1, null, null, 0))
            }
            BookChangeTopic.entries.forEach { topic ->
                jobs +=
                    launch {
                        db.bookChanges.observe("reading", topic).collect { snapshots.send(topic to snapshot(topic)) }
                    }
            }
            jobs += launch {
                db.bookChanges.observe("other", BookChangeTopic.BOOK).collect {
                    other.send(db.bookDao().getByUrl("other")?.name)
                }
            }
            withTimeout(5_000) {
                repeat(4) { snapshots.receive() }
                other.receive()
            }
            delay(100)
            val initial = readingQueries.get()
            assertTrue(initial >= 4)
            db.withTransaction {
                db.bookDao().upsertEntity(db.bookDao().getByUrl("other")!!.copy(name = "changed"))
                db.chapterDao().upsertChapters(listOf(BookChapterEntity("other", 0, "章节")))
                db.bookmarkDao().insert(BookmarkEntity(bookUrl = "other", chapterIndex = 0, chapterTitle = "章节"))
                db.highlightDao().upsert(
                    HighlightEntity(bookUrl = "other", chapterIndex = 0, startOffset = 0, endOffset = 1),
                )
                db.chapterDao().upsertContent(ChapterContentEntity("reading:0", "reading", 0, "正文", 0))
            }
            assertEquals("changed", withTimeout(5_000) { other.receive() })
            delay(100)
            assertEquals(initial, readingQueries.get())
            check(snapshots.tryReceive().isFailure)
            db.withTransaction {
                db.openHelper.writableDatabase.execSQL(
                    "UPDATE books SET origin='new-source', name='own' WHERE book_url='reading'",
                )
                db.chapterDao().upsertChapters(listOf(BookChapterEntity("reading", 0, "新目录")))
                db.bookmarkDao().insert(BookmarkEntity(bookUrl = "reading", chapterIndex = 0, chapterTitle = "章节"))
                db.highlightDao().upsert(
                    HighlightEntity(bookUrl = "reading", chapterIndex = 0, startOffset = 0, endOffset = 1),
                )
            }
            val updated = withTimeout(5_000) { List(4) { snapshots.receive() }.toMap() }
            assertEquals(
                mapOf(
                    BookChangeTopic.BOOK to "own",
                    BookChangeTopic.CHAPTERS to "1",
                    BookChangeTopic.BOOKMARKS to "1",
                    BookChangeTopic.HIGHLIGHTS to "1",
                ),
                updated,
            )
            assertTrue(readingQueries.get() >= initial + 4)
            val beforeRollback = readingQueries.get()
            runCatching {
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE books SET name='rollback' WHERE book_url='reading'")
                    error("rollback")
                }
            }
            db.bookDao().updateProgress("other", "进度", 1)
            withTimeout(5_000) { other.receive() }
            delay(100)
            assertEquals(beforeRollback, readingQueries.get())
            check(snapshots.tryReceive().isFailure)
            db.bookDao().deleteByUrl("reading")
            val deleted = withTimeout(5_000) { List(4) { snapshots.receive() }.toMap() }
            assertEquals(
                mapOf(
                    BookChangeTopic.BOOK to "deleted",
                    BookChangeTopic.CHAPTERS to "0",
                    BookChangeTopic.BOOKMARKS to "0",
                    BookChangeTopic.HIGHLIGHTS to "0",
                ),
                deleted,
            )
            jobs.forEach { it.cancelAndJoin() }
            delay(100)
            val stopped = dispatcherQueries.get()
            db.bookDao().updateProgress("other", "停止后", 2)
            delay(100)
            assertEquals(stopped, dispatcherQueries.get())
            // No polling: no dispatcher query remains after the last subscriber leaves.
        } finally {
            jobs.forEach { it.cancelAndJoin() }
            db.close()
            snapshots.close()
            other.close()
        }
    }

    @Test fun firstReadAfterUnsubscribingAndReinsertingSeesLatestData() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ShenReadDatabase::class.java,
        ).build()
        suspend fun current() = withTimeout(5_000) {
            db.bookChanges.observe("book", BookChangeTopic.BOOK).map { db.bookDao().getByUrl("book")?.name }.first()
        }
        try {
            assertEquals(null, current())
            val book = BookEntity("book", "第一本", "作者", "source", null, null, 0, 1, null, null, 0)
            db.bookDao().upsert(book)
            assertEquals("第一本", current())
            db.bookDao().deleteByUrl("book")
            assertEquals(null, current())
            db.bookDao().upsert(book.copy(name = "重新加入"))
            assertEquals("重新加入", current())
            assertTrue(db.bookChangeDao().after(0).size <= 4)
        } finally {
            db.close()
        }
    }
}
