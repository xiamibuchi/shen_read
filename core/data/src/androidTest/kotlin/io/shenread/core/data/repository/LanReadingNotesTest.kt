package io.shenread.core.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.contracts.repository.LanNoteCreate
import io.shenread.core.contracts.repository.LanNoteEdit
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.data.localbook.LocalTextFiles
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.ChapterContentEntity
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SearchResult
import io.shenread.core.model.source.TocChapter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class LanReadingNotesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
    private val local = ManagedLocalBookRepository(context, database, LocalTextFiles(context), Dispatchers.IO)
    private val source = ChapterSourceRepository(
        database,
        RoomBookSourceRepository(database.bookSourceDao(), Dispatchers.IO),
        NoNetwork(),
        Dispatchers.IO,
    )
    private val repository = DeviceLanReadingNotesRepository(context, database, local, source, Dispatchers.IO)
    private val book = BookEntity("notes-book", "书", "作者", "source", null, null, 0, 1, null, null, 0)

    @After fun close() = database.close()

    @Test fun phoneEditPreventsStaleWebUpdateAndDeleteWithoutLosingNewText() = runBlocking {
        val create = seed("BOOKMARK")
        val note = repository.create(create, ReadingLocator("", 0, 0))
        val stale = edit(create, note.id, note.version)
        val phone = RoomBookmarkRepository(database.bookmarkDao(), Dispatchers.IO, database)
        phone.updateNote(BookId(book.bookUrl), note.id, "手机的新备注")
        assertTrue(runCatching { repository.update(stale.copy(note = "旧网页覆盖")) }.isFailure)
        assertTrue(runCatching { repository.delete(stale) }.isFailure)
        assertEquals("手机的新备注", database.bookmarkDao().getById(book.bookUrl, note.id)!!.note)
        val latest = repository.list(book.bookUrl, 0, create.revision).items.single()
        repository.update(stale.copy(version = latest.version, note = "刷新后的修改"))
        assertEquals("刷新后的修改", database.bookmarkDao().getById(book.bookUrl, note.id)!!.note)
        assertNull(database.localDocumentDao().position(book.bookUrl))
    }

    @Test fun concurrentWebEditsHaveExactlyOneWinnerAndPreserveNativeHighlightCoordinates() = runBlocking {
        val create = seed("HIGHLIGHT")
        val note = repository.create(create, ReadingLocator("", 0, 0))
        val before = database.highlightDao().getById(note.id)!!
        val gate = CompletableDeferred<Unit>()
        val pending = (1..2).map { number ->
            async(Dispatchers.IO) {
                gate.await()
                runCatching {
                    repository.update(edit(create, note.id, note.version).copy(note = "编辑$number", colorIndex = number))
                }
            }
        }
        gate.complete(Unit)
        val results = pending.map { it.await() }
        assertEquals(1, results.count { it.isSuccess })
        val after = database.highlightDao().getById(note.id)!!
        assertEquals(before.copy(note = after.note, colorIndex = after.colorIndex), after)
        assertEquals(0, after.startOffset)
        assertEquals(2, after.endOffset)
    }

    @Test fun changedSourceBodyOrBookOwnerRejectsOldRequests() = runBlocking {
        val create = seed("BOOKMARK")
        val note = repository.create(create, ReadingLocator("", 0, 0))
        val edit = edit(create, note.id, note.version)
        database.chapterDao().upsertContent(ChapterContentEntity("${book.bookUrl}#0", book.bookUrl, 0, "新的正文", 2))
        assertTrue(runCatching { repository.update(edit.copy(note = "错误正文")) }.isFailure)
        assertTrue(runCatching { repository.create(create.copy(offset = 1), ReadingLocator("", 1, 0)) }.isFailure)
        database.chapterDao().upsertContent(ChapterContentEntity("${book.bookUrl}#0", book.bookUrl, 0, "测试正文", 3))
        database.bookDao().upsert(book.copy(sourceBookUrl = "another-detail"))
        assertTrue(runCatching { repository.delete(edit) }.isFailure)
        database.bookDao().upsert(book)
        database.bookDao().upsert(book.copy(bookUrl = "other-book"))
        assertTrue(runCatching { repository.delete(edit.copy(bookId = "other-book")) }.isFailure)
        assertNotNull(database.bookmarkDao().getById(book.bookUrl, note.id))
    }

    private suspend fun seed(kind: String): LanNoteCreate {
        database.bookDao().upsert(book)
        database.chapterDao().upsertChapters(listOf(BookChapterEntity(book.bookUrl, 0, "第一章", url = "chapter/0")))
        database.chapterDao().upsertContent(ChapterContentEntity("${book.bookUrl}#0", book.bookUrl, 0, "测试正文", 1))
        val cached = source.cached(BookId(book.bookUrl), 0)!!
        val revision = hash(listOf(cached.revision, cached.sourceKey, cached.chapter.url).joinToString("\u0000"))
        val snapshot = repository.list(book.bookUrl, 0, revision)
        return LanNoteCreate(book.bookUrl, revision, snapshot.bookVersion, kind, 0, 0, 2, "测试", "原备注")
    }

    private fun edit(create: LanNoteCreate, id: Long, version: String) = LanNoteEdit(
        create.bookId,
        create.revision,
        create.bookVersion,
        create.chapter,
        id,
        create.kind,
        version,
    )
    private fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private class NoNetwork : SourceParser {
        override suspend fun search(source: BookSource, keyword: String, page: Int): List<SearchResult> =
            error("不应发起网络请求")
        override suspend fun toc(source: BookSource, bookUrl: String): List<TocChapter> = error("不应发起网络请求")
        override suspend fun content(source: BookSource, chapterUrl: String): String = error("不应发起网络请求")
    }
}
