package io.shenread.core.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.ChapterContentEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class BookshelfObservationTest {
    @Test fun leavingShelfStopsQueriesAndReturnLoadsLatestCacheCount() = runBlocking {
        val queries = AtomicInteger()
        val database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ShenReadDatabase::class.java,
        ).setQueryCallback({ sql, _ ->
            if (sql.contains("AS cachedChapters")) queries.incrementAndGet()
        }, { it.run() }).build()
        try {
            database.bookDao().upsert(BookEntity("book", "书", "作者", "source", null, null, 0, 1, null, null, 0))
            val books = OfflineFirstBookRepository(
                database.bookDao(),
                Dispatchers.IO,
                database,
                javax.inject.Provider { error("unused") },
                javax.inject.Provider { error("unused") },
            )
            val counts = Channel<Int>(Channel.UNLIMITED)
            val observer = launch { books.observeBookshelf().collect { counts.send(it.single().cachedChapters) } }
            try {
                assertEquals(0, withTimeout(5_000) { counts.receive() })
                database.chapterDao().upsertContent(ChapterContentEntity("book:0", "book", 0, "正文", 0))
                assertEquals(1, withTimeout(5_000) { counts.receive() })
            } finally {
                observer.cancelAndJoin()
                counts.close()
            }
            val before = queries.get()
            database.chapterDao().upsertContent(ChapterContentEntity("book:1", "book", 1, "正文二", 1))
            delay(1_100)
            assertEquals(before, queries.get())
            assertEquals(2, books.observeBookshelf().first().single().cachedChapters)
        } finally {
            database.close()
        }
    }
}
