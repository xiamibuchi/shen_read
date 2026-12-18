package io.shenread.core.data.localbook

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.data.repository.ManagedLocalBookRepository
import io.shenread.core.data.repository.RoomBookmarkRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.locatorAt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class ReadingPositionPersistenceTest {
    private lateinit var root: File
    private lateinit var context: Context
    private lateinit var database: ShenReadDatabase

    @Before fun setup() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        root = File(base.cacheDir, "position-test-${UUID.randomUUID()}").apply { mkdirs() }
        context = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        }
        database = openDatabase()
    }

    private fun openDatabase() = Room.databaseBuilder(
        context,
        ShenReadDatabase::class.java,
        File(root, "positions.db").absolutePath,
    ).build()

    private fun repository(dispatcher: CoroutineDispatcher = Dispatchers.IO) =
        ManagedLocalBookRepository(context, database, LocalTextFiles(context), dispatcher)

    private suspend fun import(): BookId {
        val source = File(root, "source.txt").apply { writeText("第一章 开始\n" + "可检索的正文和阅读位置。".repeat(20)) }
        val repository = repository()
        return repository.commit(repository.prepare(Uri.fromFile(source).toString()).token, null).bookId
    }

    @After fun cleanup() {
        database.close()
        root.deleteRecursively()
    }

    @Test fun pendingPositionFlushesAndSurvivesDatabaseAndRepositoryRecreation() = runTest {
        val id = import()
        val anchor = repository().content(id, 0, 0)!!.locatorAt(60)
        val positions = repository(StandardTestDispatcher(testScheduler))
        val session = positions.openPositionSession(id)
        session.record(anchor)
        assertEquals(anchor, positions.position(id))
        // No suspension before this SQL read: the background dispatcher has not run yet.
        database.openHelper.readableDatabase.query(
            "SELECT COUNT(*) FROM reading_positions WHERE bookUrl = ?",
            arrayOf(id.value),
        ).use { cursor ->
            cursor.moveToFirst()
            assertEquals(0, cursor.getInt(0))
        }
        session.flush()
        assertNotNull(database.bookDao().getByUrl(id.value)!!.lastReadAt)
        database.close()
        database = openDatabase()
        assertEquals(anchor, repository().position(id))
        assertEquals(anchor, repository().resolve(id, anchor))
    }

    @Test fun oldSessionCannotRollBackProgressAndBookmarkEditingKeepsItsOwnAnchor() = runTest {
        val id = import()
        val content = repository().content(id, 0, 0)!!
        val original = content.locatorAt(20)
        val latest = content.locatorAt(100)
        val positions = repository(StandardTestDispatcher(testScheduler))
        val old = positions.openPositionSession(id)
        old.record(original)
        val current = positions.openPositionSession(id)
        current.record(latest)
        current.flush()
        old.record(original)
        old.flush()
        positions.savePosition(id, original)
        assertEquals(latest, repository().position(id))
        val bookmarks = RoomBookmarkRepository(database.bookmarkDao(), Dispatchers.IO, database)
        val mark = bookmarks.add(id, 0, content.chapter.title, 20, "原备注", original)
        bookmarks.updateNote(id, mark, "修改后的备注")
        database.close()
        database = openDatabase()
        val restored = RoomBookmarkRepository(database.bookmarkDao(), Dispatchers.IO, database)
            .observeByBook(id).first().single()
        assertEquals(original, restored.locator)
        assertEquals("修改后的备注", restored.note)
        assertEquals(latest, repository().position(id))
    }

    @Test fun failedRoomWriteKeepsPendingUntilSuccessfulRetry() = runTest {
        val id = import()
        val anchor = repository().content(id, 0, 0)!!.locatorAt(60)
        val positions = repository(StandardTestDispatcher(testScheduler))
        val session = positions.openPositionSession(id)
        session.record(anchor)
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_progress BEFORE INSERT ON reading_positions " +
                "BEGIN SELECT RAISE(ABORT, 'test write failure'); END",
        )
        assertTrue(runCatching { session.flush() }.isFailure)
        assertEquals(anchor, positions.position(id))
        database.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_progress")
        session.flush()
        assertEquals(anchor, repository().position(id))
    }
}
