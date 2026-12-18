package io.shenread.core.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.data.localbook.LocalTextFiles
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.ChapterContentEntity
import io.shenread.core.model.book.*
import io.shenread.core.model.source.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ChapterSourceTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        ShenReadDatabase::class.java,
    ).build()
    private val sources = RoomBookSourceRepository(database.bookSourceDao(), Dispatchers.IO)
    private val parser = Parser()
    private val repository = ChapterSourceRepository(database, sources, parser, Dispatchers.IO)
    private val id = BookId("logical-book")
    private val hit = SearchHit(SearchResult("书", "作者", "https://target/book"), "target", "目标源")

    @After fun close() = database.close()

    @Test fun previewDoesNotChangeCacheAndConfirmationChangesOnlyTheSelectedLogicalChapter() = runBlocking {
        seed()
        val before = repository.cached(id, 0)!!
        val preview = repository.preview(repository.directory(id, 0, hit), 1)
        assertEquals("目标正文1", preview.body)
        assertEquals("默认正文0", repository.cached(id, 0)!!.text)
        assertTrue(repository.backup(id).isEmpty())
        repository.commit(preview)
        val actual = repository.read(id, 0)!!
        assertEquals("目标正文1", actual.text)
        assertEquals("logical/0", actual.chapter.url)
        assertNotEquals(before.revision, actual.revision)
        assertEquals(before.sourceKey, actual.sourceKey)
        assertEquals("默认正文1", repository.read(id, 1)!!.text)
        assertEquals("main", database.bookDao().getByUrl(id.value)!!.origin)
    }

    @Test fun stalePreviewCannotOverwriteANewerSelectionAndClearRestoresDefault() = runBlocking {
        seed()
        val directory = repository.directory(id, 0, hit)
        val first = repository.preview(directory, 0)
        val stale = repository.preview(directory, 1)
        repository.commit(first)
        assertTrue(runCatching { repository.commit(stale) }.isFailure)
        assertEquals("目标正文0", repository.read(id, 0)!!.text)
        repository.clear(id, 0)
        assertFalse(repository.backup(id).single().active)
        assertEquals("默认网络正文", repository.read(id, 0)!!.text)
    }

    @Test fun oldMainSourceResponseCannotReplaceConfirmedAlternateBody() = runBlocking {
        seed()
        database.chapterDao().clearChapterContent(id.value, 0)
        parser.gate = CompletableDeferred()
        val old = async(Dispatchers.IO) { repository.read(id, 0) }
        parser.entered.await()
        repository.commit(repository.preview(repository.directory(id, 0, hit), 1))
        parser.gate!!.complete(Unit)
        assertNull(old.await())
        assertEquals("目标正文1", repository.read(id, 0)!!.text)
    }

    @Test fun changedDirectoryKeepsOverridePendingAndRejectsItsInflightGeneration() = runBlocking {
        seed()
        repository.commit(repository.preview(repository.directory(id, 0, hit), 1))
        val old = repository.backup(id).single()
        database.chapterDao().syncIfSourceCurrent(
            id.value,
            "main",
            "main-book",
            listOf(
                BookChapterEntity(id.value, 0, "新章节", url = "new/0"),
                BookChapterEntity(id.value, 1, "第二章", url = "logical/1"),
            ),
        )
        val pending = repository.backup(id).single()
        assertTrue(pending.pending)
        assertNotEquals(old.token, pending.token)
        assertNull(repository.cached(id, 0))
        assertEquals("默认正文1", repository.cached(id, 1)!!.text)
        assertFalse(
            database.chapterDao().cacheIfChapterSourceCurrent(
                ChapterContentEntity("logical-book#0", id.value, 0, "迟到正文", 9),
                "main",
                "main-book",
                "logical/0",
                old.token,
            ),
        )
        assertEquals("默认网络正文", repository.read(id, 0)!!.text)
    }

    @Test fun deletedSourceCanReadRetainedCacheAndAfterEvictionExplainsRecovery() = runBlocking {
        seed()
        repository.commit(repository.preview(repository.directory(id, 0, hit), 1))
        sources.delete("target")
        assertEquals("目标正文1", repository.read(id, 0)!!.text)
        database.chapterDao().clearChapterContent(id.value, 0)
        assertTrue(runCatching { repository.read(id, 0) }.exceptionOrNull()!!.message!!.contains("恢复默认"))
        repository.clear(id, 0)
        assertEquals("默认网络正文", repository.read(id, 0)!!.text)
    }

    @Test fun restoreWithMismatchedDirectoryMarksPendingAndMakesNoRequests() = runBlocking {
        seed()
        repository.commit(repository.preview(repository.directory(id, 0, hit), 1))
        val records = repository.backup(id)
        database.chapterDao().upsertChapters(listOf(BookChapterEntity(id.value, 0, "别章", url = "other")))
        val requests = parser.requests
        repository.restore(id, records)
        assertTrue(repository.observe(id).first().single().pending)
        assertNull(repository.cached(id, 0))
        assertEquals(requests, parser.requests)
    }

    @Test fun disabledOrEditedSourceCannotCommitOldPreview() = runBlocking {
        seed()
        val preview = repository.preview(repository.directory(id, 0, hit), 1)
        sources.setEnabled("target", false)
        assertTrue(runCatching { repository.commit(preview) }.isFailure)
        assertEquals("默认正文0", repository.cached(id, 0)!!.text)
        assertTrue(repository.backup(id).isEmpty())
    }

    @Test fun searchAndExportSnapshotTrackOverrideTokenEvenWithIdenticalBodyAndCacheMetadata() = runBlocking {
        seed()
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val local = ManagedLocalBookRepository(context, database, LocalTextFiles(context), Dispatchers.IO)
        val cached = CachedBookSearchContentRepository(database, local, Dispatchers.IO, repository)
        repository.commit(repository.preview(repository.directory(id, 0, hit), 1))
        val originalCache = database.chapterDao().getContent("logical-book#0")!!
        val first = cached.snapshot(id)
        val firstBody = cached.read(first, 0).first()
        repository.commit(repository.preview(repository.directory(id, 0, hit), 1))
        database.chapterDao().upsertContent(originalCache)
        val second = cached.snapshot(id)
        assertFalse(cached.isCurrent(first))
        assertNotEquals(first.revision, second.revision)
        val actual = cached.read(second, 0).first()
        assertEquals(repository.read(id, 0)!!.revision, actual.revision)
        assertEquals("目标正文1", actual.text)
        assertNotEquals(firstBody.revision, actual.revision)
    }

    @Test fun clearRequiresTheGenerationThatWasExplicitlyConfirmed() = runBlocking {
        seed()
        repository.commit(repository.preview(repository.directory(id, 0, hit), 0))
        val old = repository.backup(id).single()
        repository.commit(repository.preview(repository.directory(id, 0, hit), 1))
        assertTrue(runCatching { repository.clear(id, 0, old.token) }.isFailure)
        assertEquals("目标正文1", repository.read(id, 0)!!.text)
        assertTrue(repository.backup(id).single().active)
    }

    @Test fun restoringDefaultFetchesBeforeAtomicReplacementAndFailureKeepsOldReadableBody() = runBlocking {
        seed()
        repository.commit(repository.preview(repository.directory(id, 0, hit), 1))
        val original = repository.backup(id).single()
        parser.mainFailure = IllegalStateException("默认源暂时不可用")
        assertTrue(runCatching { repository.restoreDefault(id, 0, original.token) }.isFailure)
        assertEquals(original, repository.backup(id).single())
        assertEquals("目标正文1", repository.read(id, 0)!!.text)
        parser.mainFailure = null
        repository.restoreDefault(id, 0, original.token)
        assertFalse(repository.backup(id).single().active)
        assertEquals("默认网络正文", repository.read(id, 0)!!.text)
    }

    private suspend fun seed() {
        sources.import(
            """[
                {"bookSourceUrl":"main","bookSourceName":"主源"},
                {"bookSourceUrl":"target","bookSourceName":"目标源"}
            ]
            """.trimIndent(),
        )
        database.bookDao().upsert(
            BookEntity(
                id.value, "书", "作者", "main", null, null, 0, 2, null,
                null, 0, "main-book",
            ),
        )
        database.chapterDao().upsertChapters(
            (0..1).map {
                BookChapterEntity(id.value, it, if (it == 0) "第一章" else "第二章", url = "logical/" + it)
            },
        )
        for (index in 0..1) {
            database.chapterDao().upsertContent(
                ChapterContentEntity("logical-book#" + index, id.value, index, "默认正文" + index, 1),
            )
        }
    }

    private class Parser : SourceParser {
        var requests = 0
        var gate: CompletableDeferred<Unit>? = null
        var mainFailure: Exception? = null
        val entered = CompletableDeferred<Unit>()
        override suspend fun search(source: BookSource, keyword: String, page: Int) = emptyList<SearchResult>()
        override suspend fun toc(source: BookSource, bookUrl: String) = listOf(
            TocChapter("别章", "target/0"),
            TocChapter("第一章", "target/1"),
        )
        override suspend fun content(source: BookSource, chapterUrl: String): String {
            requests++
            if (chapterUrl.startsWith("target/")) return "目标正文" + chapterUrl.last()
            mainFailure?.let { throw it }
            entered.complete(Unit)
            gate?.await()
            return "默认网络正文"
        }
    }
}
