package io.shenread.core.data.repository

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.data.localbook.LocalTextFiles
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.ChapterContentEntity
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID

class CachedBookSearchContentTest {
    private lateinit var root: File
    private lateinit var database: ShenReadDatabase
    private lateinit var local: ManagedLocalBookRepository
    private lateinit var contents: CachedBookSearchContentRepository

    @Before fun setup() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        root = File(base.cacheDir, "book-search-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        }
        database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        local = ManagedLocalBookRepository(context, database, LocalTextFiles(context), Dispatchers.IO)
        contents = CachedBookSearchContentRepository(database, local, Dispatchers.IO)
    }

    @After fun cleanup() {
        database.close()
        root.deleteRecursively()
    }

    @Test fun importedTxtIsReadThroughBoundedManagedWindowsAndSupportsSeeking() = runTest {
        val text = "第一章 开始\n" + "中文正文。".repeat(60_000)
        val source = File(root, "source.txt").apply { writeText(text) }
        val id = local.commit(local.prepare(Uri.fromFile(source).toString()).token, null).bookId
        val snapshot = contents.snapshot(id)
        assertTrue(snapshot.isLocal)
        assertEquals(snapshot.chapters.map { it.index }.toSet(), snapshot.availableChapters)
        val chapter = snapshot.chapters.first { it.index in snapshot.availableChapters }
        val windows = contents.read(snapshot, chapter.index).toList()
        assertTrue(windows.size > 1)
        assertTrue(windows.all { it.originalText.length <= 128 * 1024 })
        assertEquals(1, windows.map { it.revision }.distinct().size)
        windows.zipWithNext().forEach { (previous, next) ->
            assertEquals(previous.windowOffset + previous.originalText.length, next.windowOffset)
        }
        val offset = windows.last().windowOffset + 10
        val sought = contents.read(snapshot, chapter.index, offset).first()
        assertEquals(windows.last().windowOffset, sought.windowOffset)
        assertEquals(windows.last().originalText, sought.originalText)
        assertTrue(contents.isCurrent(snapshot))
    }

    @Test fun networkSnapshotOnlyExposesCachedChaptersAndReadNeverCreatesMissingCache() = runTest {
        val book = seedNetwork()
        val snapshot = contents.snapshot(BookId(book.bookUrl))
        assertFalse(snapshot.isLocal)
        assertEquals(setOf(0), snapshot.availableChapters)
        assertEquals(2, snapshot.chapters.size)
        assertEquals("缓存正文", contents.read(snapshot, 0).first().text)
        var failed = false
        try {
            contents.read(snapshot, 1).toList()
        } catch (_: IllegalArgumentException) {
            failed = true
        }
        assertTrue(failed)
        assertNull(database.chapterDao().getContent("network#1"))
        assertEquals(1, database.chapterDao().searchCacheMetadata(book.bookUrl).size)
    }

    @Test fun changedCacheOrSourceInvalidatesSnapshotAndDirtyHtmlIsNotSearched() = runTest {
        val book = seedNetwork()
        val id = BookId(book.bookUrl)
        val snapshot = contents.snapshot(id)
        database.chapterDao().upsertContent(ChapterContentEntity("network#0", "network", 0, "修改正文", 2))
        assertFalse(contents.isCurrent(snapshot))
        val current = contents.snapshot(id)
        database.bookDao().upsert(book.copy(origin = "another-source"))
        assertFalse(contents.isCurrent(current))
        var failed = false
        try {
            contents.read(current, 0).first()
        } catch (_: IllegalArgumentException) {
            failed = true
        }
        assertTrue(failed)
        database.chapterDao().upsertContent(ChapterContentEntity("network#0", "network", 0, "<p>脏缓存</p>", 3))
        val dirty = contents.snapshot(id)
        failed = false
        try {
            contents.read(dirty, 0).first()
        } catch (_: IllegalArgumentException) {
            failed = true
        }
        assertTrue(failed)
    }

    private suspend fun seedNetwork(): BookEntity {
        val book = BookEntity("network", "网络书", "作者", "source", null, null, 0, 2, null, null, 0)
        database.bookDao().upsert(book)
        database.chapterDao().upsertChapters(
            listOf(BookChapterEntity(book.bookUrl, 0, "第一章"), BookChapterEntity(book.bookUrl, 1, "第二章")),
        )
        database.chapterDao().upsertContent(ChapterContentEntity("network#0", "network", 0, "缓存正文", 1))
        return book
    }
}
