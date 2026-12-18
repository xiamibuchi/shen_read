package io.shenread.core.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.contracts.repository.LanEventBatch
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.BookSourceEntity
import io.shenread.core.database.entity.ProgressSyncEntity
import io.shenread.core.database.entity.ReadingPositionEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class LanEventsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
    private val applicationJob = SupervisorJob()
    private val repository = DeviceLanEventsRepository(
        context,
        database,
        CoroutineScope(applicationJob + Dispatchers.IO),
        Dispatchers.IO,
    )
    private val book = BookEntity("current-book", "书名", "作者", "source", null, null, 0, 1, null, null, 0)

    @Before fun start() {
        repository.activate()
    }

    @After fun close() = runBlocking {
        repository.deactivate()
        applicationJob.cancelAndJoin()
        database.close()
    }

    @Test fun ordinaryPhoneProgressDoesNotInvalidateShelfOrderButMetadataDoes() = runBlocking {
        database.bookDao().upsert(book)
        val before = stable(setOf("books"))
        database.bookDao().upsert(book.copy(lastReadAt = 42, lastReadChapterTitle = "正在读的章节"))
        val progressOnly = repository.poll(before.cursor, setOf("books"), waitMillis = 500)
        assertFalse(progressOnly.reset)
        assertTrue(progressOnly.changes.isEmpty())
        val waiting = async(Dispatchers.IO) { repository.poll(progressOnly.cursor, setOf("books"), waitMillis = 1500) }
        val started = System.nanoTime()
        database.bookDao().upsert(book.copy(name = "手机已改书名"))
        val changed = waiting.await()
        assertTrue(changed.changes.any { it.topic == "books" })
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2000)
    }

    @Test fun subscribedReaderIgnoresOtherBooksAndIdenticalJournalWrites() = runBlocking {
        database.bookDao().upsert(book)
        database.bookDao().upsert(book.copy(bookUrl = "other-book"))
        val row =
            ProgressSyncEntity("lan-browser-progress-v1", book.bookUrl, "{}", "same journal", "[]", false, 0, "[]")
        database.progressSyncDao().put(row)
        val before = stable(setOf("progress"), book.bookUrl)
        database.localDocumentDao().savePosition(ReadingPositionEntity("other-book", "other position"))
        database.progressSyncDao().put(row)
        val unchanged = repository.poll(before.cursor, setOf("progress"), book.bookUrl, waitMillis = 500)
        assertTrue(unchanged.changes.isEmpty())
        val waiting =
            async(Dispatchers.IO) {
                repository.poll(unchanged.cursor, setOf("progress"), book.bookUrl, waitMillis = 1500)
            }
        database.localDocumentDao().savePosition(ReadingPositionEntity(book.bookUrl, "current position"))
        val changed = waiting.await()
        assertTrue(changed.changes.any { it.topic == "progress" && it.bookIds == setOf(book.bookUrl) })
    }

    @Test fun sourceChangesContainNoRulesAndCancellationReleasesLongPoll() = runBlocking {
        val before = stable(setOf("sources"))
        val waiting = async(Dispatchers.IO) { repository.poll(before.cursor, setOf("sources"), waitMillis = 1500) }
        database.bookSourceDao().upsert(BookSourceEntity("source", "书源", rawJson = "秘密规则不会进入通知"))
        val changed = waiting.await()
        assertEquals(listOf("sources"), changed.changes.map { it.topic })
        assertTrue(changed.changes.all { it.bookIds.isEmpty() })
        val cancelled = async(Dispatchers.IO) { repository.poll(changed.cursor, setOf("sources")) }
        cancelled.cancelAndJoin()
        assertTrue(cancelled.isCancelled)
    }

    @Test fun anOldPollCannotRestartTheWatcherAfterHostShutdown() = runBlocking {
        val before = stable(setOf("books"))
        repository.deactivate()
        assertTrue(runCatching { repository.poll(before.cursor, setOf("books"), waitMillis = 0) }.isFailure)
        assertTrue(runCatching { repository.poll(null, setOf("books"), waitMillis = 0) }.isFailure)
        repository.activate()
        assertTrue(repository.poll(before.cursor, setOf("books"), waitMillis = 0).reset)
    }

    private suspend fun stable(topics: Set<String>, id: String? = null): LanEventBatch {
        var result = repository.poll(null, topics, id, waitMillis = 0)
        repeat(5) {
            result = repository.poll(result.cursor, topics, id, waitMillis = 300)
            if (result.changes.isEmpty()) return result
        }
        error("变化通知未稳定")
    }
}
