@file:Suppress("MagicNumber")

package io.shenread.core.data.repository

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.data.localbook.LocalTextFiles
import io.shenread.core.data.mapper.toChapter
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.ChapterContentEntity
import io.shenread.core.datastore.ReaderSettingsStore
import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Provider

/** Cancel while real SQLite publishing is in flight, rather than before restore has changed anything. */
class ReadingBackupCancellationTest {
    private lateinit var root: File
    private lateinit var context: Context
    private lateinit var database: ShenReadDatabase
    private lateinit var local: ManagedLocalBookRepository
    private lateinit var publications: ManagedLocalPublicationRepository
    private lateinit var books: OfflineFirstBookRepository
    private lateinit var backups: BookReadingBackupRepository
    private lateinit var appearanceStore: ReaderSettingsStore
    private val gate = AtomicReference<SqlGate?>()

    @Before fun setup() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        root = File(base.cacheDir, "reading-cancel-" + UUID.randomUUID()).apply { mkdirs() }
        context = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        }
        database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java)
            .setQueryCallback(
                object : RoomDatabase.QueryCallback {
                    override fun onQuery(sqlQuery: String, bindArgs: List<Any?>) {
                        val active = gate.get() ?: return
                        if (sqlQuery.startsWith("INSERT", true) && sqlQuery.contains(active.table) &&
                            gate.compareAndSet(active, null)
                        ) {
                            active.entered.countDown()
                            check(active.release.await(10, TimeUnit.SECONDS)) { "SQL cancellation gate timed out" }
                        }
                    }
                },
                Executor { it.run() },
            ).build()
        local = ManagedLocalBookRepository(context, database, LocalTextFiles(context), Dispatchers.IO)
        publications = ManagedLocalPublicationRepository(context, database, local, Dispatchers.IO)
        val covers = BookCoverRepository(context, database.bookDao(), Dispatchers.IO)
        books = OfflineFirstBookRepository(
            database.bookDao(),
            Dispatchers.IO,
            database,
            Provider<ChapterRepository> {
                error("Network chapters are not used")
            },
            Provider { publications },
            Provider { covers },
        )
        val sources =
            ChapterSourceRepository(
                database,
                RoomBookSourceRepository(database.bookSourceDao(), Dispatchers.IO),
                NoNetworkParser(),
                Dispatchers.IO,
            )
        val content = CachedBookSearchContentRepository(database, local, Dispatchers.IO, sources)
        val store = ReaderSettingsStore(context)
        appearanceStore = store
        val appearance = ReadingBackupAppearance(store, ReaderAppearanceAssets(context, store, Dispatchers.IO))
        val epubBackups = ReadingBackupEpub(context, database)
        backups = BookReadingBackupRepository(
            context, database, books, local, publications, covers, sources, content,
            appearance, ReadingBackupComics(OfflineImageFiles(context)),
            BookReadingDataBackups(context, database, local, epubBackups, appearance, sources),
            epubBackups, Dispatchers.IO,
        )
    }

    @After fun cleanup() {
        gate.getAndSet(null)?.release?.countDown()
        database.close()
        root.deleteRecursively()
    }

    @Test fun cancellationDuringTxtPublicationRollsBackEvenWhenCommitNeverDeliversItsResult() = runBlocking {
        val source = File(root, "owned.txt").apply { writeText("第一章\n可恢复正文".repeat(50)) }
        val id = local.commit(local.prepare(uri(source)).token, null).bookId
        val archive = File(root, "reading.lgrb")
        backups.export(id, archive) {}
        books.remove(id)
        cancelDuringRestore(archive, "local_documents")
        assertNull(database.bookDao().getByUrl(id.value))
        assertNull(database.localDocumentDao().get(id.value))
        assertTrue(database.chapterDao().getChapters(id.value).isEmpty())
        // A cancelled publication does not poison the same archive's next restore.
        assertEquals(id, backups.restore(uri(archive)))
        assertNotNull(local.content(id, 0, 0))
    }

    @Test fun shelfArchiveRestoresLocalBookAndKeepsExistingReadingData() = runBlocking {
        val source = File(root, "shelf.txt").apply { writeText("第一章\n书架备份正文".repeat(50)) }
        val id = local.commit(local.prepare(uri(source)).token, null).bookId
        database.bookshelfDao().put(io.shenread.core.database.entity.BookshelfEntryEntity(id.value, pinned = true))
        database.bookmarkDao().insert(
            io.shenread.core.database.entity.BookmarkEntity(
                bookUrl = id.value,
                chapterIndex = 0,
                chapterTitle = "第一章",
                note = "备份书签",
            ),
        )
        val shelf = BookshelfBackupRepository(context, database, backups, Dispatchers.IO)
        val archive = File(root, "shelf.zip")
        shelf.export(uri(archive), includeLocal = true)
        books.remove(id)
        shelf.restore(uri(archive))
        assertNotNull(local.content(id, 0, 0))
        assertTrue(database.bookshelfDao().get(id.value)!!.pinned)
        assertEquals("备份书签", database.bookmarkDao().getByBook(id.value).single().note)
        database.bookmarkDao().insert(
            io.shenread.core.database.entity.BookmarkEntity(
                bookUrl = id.value,
                chapterIndex = 0,
                chapterTitle = "第一章",
                note = "本机书签",
            ),
        )
        shelf.restore(uri(archive))
        assertEquals(2, database.bookmarkDao().getByBook(id.value).size)
    }

    @Test fun cancellationDuringOnlineBookCreationRollsBackCommittedInsert() = runBlocking {
        val id = BookId("cancel-online:" + UUID.randomUUID())
        database.bookDao().upsert(BookEntity(id.value, "在线缓存", "作者", "source", null, null, 0, 1, null, null, 0))
        database.chapterDao().upsertChapters(listOf(BookChapterEntity(id.value, 0, "第一章")))
        database.chapterDao().upsertContent(ChapterContentEntity(id.value + "#0", id.value, 0, "离线缓存正文", 1))
        val archive = File(root, "online.lgrb")
        backups.export(id, archive) {}
        books.remove(id)
        cancelDuringRestore(archive, "books")
        assertNull(database.bookDao().getByUrl(id.value))
        assertTrue(database.chapterDao().getChapters(id.value).isEmpty())
        assertEquals(id, backups.restore(uri(archive)))
        assertNotNull(database.chapterDao().getContent(id.value + "#0"))
    }

    @Test fun readingDataCanRestoreToExplicitCompatibleWorkCandidateWithDifferentStableId() = runBlocking {
        val original = BookEntity(
            "backup-original", "跨实例恢复", "作者", "source", null, null, 0, 1, "第一章", 10, 0,
            sourceBookUrl = "https://source/book",
        )
        val target = original.copy(bookUrl = "backup-target", lastReadAt = 20)
        val archive = File(root, "retarget.lgrb")
        database.bookDao().upsert(original)
        database.chapterDao().upsertChapters(listOf(BookChapterEntity(original.bookUrl, 0, "第一章", url = "chapter")))
        database.chapterDao().upsertContent(
            ChapterContentEntity(original.bookUrl + "#0", original.bookUrl, 0, "同版本正文", 1),
        )
        database.bookmarkDao().insert(
            io.shenread.core.database.entity.BookmarkEntity(
                bookUrl = original.bookUrl,
                chapterIndex = 0,
                chapterTitle = "第一章",
                note = "备份批注",
            ),
        )
        backups.exportReadingData(BookId(original.bookUrl), archive)
        books.remove(BookId(original.bookUrl))
        database.bookDao().upsert(target)
        database.chapterDao().upsertChapters(listOf(BookChapterEntity(target.bookUrl, 0, "第一章", url = "chapter")))
        database.chapterDao().upsertContent(ChapterContentEntity(target.bookUrl + "#0", target.bookUrl, 0, "同版本正文", 1))
        val preview = backups.prepare(uri(archive))
        assertFalse(preview.conflict)
        assertEquals(setOf(BookId(target.bookUrl)), preview.compatibleTargets)
        backups.restoreReadingDataTo(
            preview.token,
            BookId(target.bookUrl),
            io.shenread.core.model.book.BookBackupRestoreMode.MERGE_NOTES,
        )
        assertEquals("备份批注", database.bookmarkDao().getByBook(target.bookUrl).single().note)
        assertEquals(20L, database.bookDao().getByUrl(target.bookUrl)?.lastReadAt)
        assertNull(database.bookDao().getByUrl(original.bookUrl))
        assertEquals(1, backups.history().size)
    }

    @Test fun duplicateTxtDoesNotIssueReceiptOrAlterTheExistingBook() = runBlocking {
        val source = File(root, "duplicate.txt").apply { writeText("重复原件的既有正文") }
        val id = local.commit(local.prepare(uri(source)).token, null).bookId
        val before = database.bookDao().getByUrl(id.value)
        val preview = publications.prepare(uri(source))
        var receipt: BookId? = null
        try {
            var rejected = false
            try {
                publications.commitWithReceipt(preview, null) { receipt = it }
            } catch (
                _: IllegalArgumentException,
            ) {
                rejected = true
            }
            assertTrue(rejected)
            assertNull(receipt)
            assertEquals(before, database.bookDao().getByUrl(id.value))
            assertNotNull(local.content(id, 0, 0))
        } finally {
            publications.discard(preview)
        }
    }

    @Test fun damagedManagedTxtOriginalIsNotReportedAsSuccessfulDuplicateImport() = runBlocking {
        val source = File(root, "integrity.txt").apply { writeText("第一章\n这是应当保持可读的既有正文") }
        val id = local.commit(local.prepare(uri(source)).token, null).bookId
        val before = database.bookDao().getByUrl(id.value)
        val document = requireNotNull(database.localDocumentDao().get(id.value))
        val files = LocalTextFiles(context)
        files.original(files.directory(document.bookUrl, document.revision), document.rawHash).writeText("damaged")
        val preview = local.prepare(uri(source))
        try {
            assertTrue(runCatching { local.commit(preview.token, null) }.isFailure)
            assertEquals(before, database.bookDao().getByUrl(id.value))
            assertNotNull(local.content(id, 0, 0))
        } finally {
            local.discard(preview.token)
        }
    }

    @Test fun selectedHighlightReplacementPreservesBookmarksAndLatestProgress() = runBlocking {
        val id = BookId("selected-fields")
        database.bookDao().upsert(BookEntity(id.value, "选择恢复字段", "作者", "source", null, null, 0, 1, "第一章", 10, 0))
        database.chapterDao().upsertChapters(listOf(BookChapterEntity(id.value, 0, "第一章")))
        database.chapterDao().upsertContent(ChapterContentEntity(id.value + "#0", id.value, 0, "固定正文", 1))
        database.bookmarkDao().insert(
            io.shenread.core.database.entity.BookmarkEntity(
                bookUrl = id.value,
                chapterIndex = 0,
                chapterTitle = "第一章",
                note = "备份书签",
            ),
        )
        database.highlightDao().upsert(
            io.shenread.core.database.entity.HighlightEntity(
                bookUrl = id.value,
                chapterIndex = 0,
                startOffset = 0,
                endOffset = 1,
                note = "备份划线",
            ),
        )
        val archive = File(root, "selection.lgrb")
        backups.exportReadingData(id, archive)
        database.bookmarkDao().insert(
            io.shenread.core.database.entity.BookmarkEntity(
                bookUrl = id.value,
                chapterIndex = 0,
                chapterTitle = "第一章",
                note = "保留新书签",
            ),
        )
        database.highlightDao().upsert(
            io.shenread.core.database.entity.HighlightEntity(
                bookUrl = id.value,
                chapterIndex = 0,
                startOffset = 1,
                endOffset = 2,
                note = "待替换划线",
            ),
        )
        database.bookDao().updateProgress(id.value, "第一章", 20)
        val preview = backups.prepare(uri(archive))
        backups.restoreReadingDataSelected(
            preview.token,
            null,
            io.shenread.core.model.book.BookReadingRestoreOptions(
                mode = io.shenread.core.model.book.BookBackupRestoreMode.REPLACE_READING_DATA,
                bookmarks = false,
                highlights = true,
                progress = false,
            ),
        )
        assertEquals(2, database.bookmarkDao().getByBook(id.value).size)
        assertEquals("备份划线", database.highlightDao().getByBook(id.value).single().note)
        assertEquals(20L, database.bookDao().getByUrl(id.value)?.lastReadAt)
        assertEquals(1, backups.history().size)
    }

    @Test fun localAudioFullBackupRestoresCheckedOriginalAndSameTimelinePosition() = runBlocking {
        val bytes = java.nio.ByteBuffer.allocate(16044).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(16036)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(8000)
            putInt(16000)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(16000)
        }.array()
        val file = File(root, "本地音频.wav").apply { writeBytes(bytes) }
        val result = publications.commit(publications.prepare(uri(file)), null)
        val id = result.bookId
        val book = requireNotNull(books.getBook(id))
        val chapter = database.chapterDao().getChapters(id.value).single().toChapter()
        val identity = io.shenread.core.model.book.MediaIdentity.of(book, chapter)
        val locator = identity.locator(chapter, 250)
        local.savePosition(id, locator)
        val archive = File(root, "audio.lgrb")
        backups.export(id, archive) {}
        books.remove(id)
        assertEquals(id, backups.restore(uri(archive)))
        assertEquals(io.shenread.core.model.book.BookType.AUDIO, books.getBook(id)?.type)
        assertEquals(locator, local.position(id))
        assertTrue(identity.accepts(local.position(id)))
        assertNotNull(publications.details(id))
    }

    @Test fun recoveryKeepsCommittedBookAndClearsOnlyUncommittedBookProfile() = runBlocking {
        val id = BookId("recovery:" + UUID.randomUUID())
        val journal = File(context.filesDir, "reading-restore-pending")
        val profile = io.shenread.core.model.settings.ReaderSettings(textSizeSp = 26f)
        database.bookDao().upsert(BookEntity(id.value, "恢复事务", "作者", "source", null, null, 0, 1, null, null, 0))
        appearanceStore.updateBook(id, profile)
        journal.writeText(id.value)
        backups.recover()
        assertNotNull(database.bookDao().getByUrl(id.value))
        assertEquals(profile, appearanceStore.observe(id).first())
        assertFalse(journal.exists())
        database.bookDao().deleteByUrl(id.value)
        journal.writeText(id.value)
        backups.recover()
        assertFalse(appearanceStore.isOverridden(id).first())
        assertFalse(journal.exists())
    }

    private suspend fun cancelDuringRestore(archive: File, table: String) = coroutineScope {
        val active = SqlGate(table)
        gate.set(active)
        val operation = launch(Dispatchers.IO) { backups.restore(uri(archive)) }
        try {
            val entered = withContext(Dispatchers.IO) { active.entered.await(10, TimeUnit.SECONDS) }
            assertTrue("Restore never reached the real publishing SQL", entered)
            operation.cancel()
        } finally {
            active.release.countDown()
            operation.join()
            gate.compareAndSet(active, null)
        }
        assertTrue(operation.isCancelled)
    }

    private fun uri(file: File) = Uri.fromFile(file).toString()
    private class SqlGate(val table: String) {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
    }
    private class NoNetworkParser : SourceParser {
        override suspend fun search(source: BookSource, keyword: String, page: Int) = emptyList<SearchResult>()
        override suspend fun toc(source: BookSource, bookUrl: String) = emptyList<TocChapter>()
        override suspend fun content(source: BookSource, chapterUrl: String): String? = error("Unexpected network read")
    }
}
