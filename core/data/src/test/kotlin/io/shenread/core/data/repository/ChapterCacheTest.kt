package io.shenread.core.data.repository

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.contracts.source.TransientNetworkException
import io.shenread.core.database.dao.BookDao
import io.shenread.core.database.dao.ChapterDao
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.ChapterContentEntity
import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.BookSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ChapterCacheTest {
    private val chapters = mockk<ChapterDao>(relaxed = true)
    private val books = mockk<BookDao>()
    private val sources = mockk<BookSourceRepository>()
    private val parser = mockk<SourceParser>()
    private val id = BookId("stable-book")
    private val source = BookSource("https://source", "source")
    private val book = BookEntity(
        id.value, "书", "作者", source.url, null, null, 0, 1, null, null, 0,
        sourceBookUrl = "https://new/book",
    )

    private fun prepare() {
        coEvery { chapters.getChapter(id.value, 0) } returns
            BookChapterEntity(id.value, 0, "第一章", url = "https://chapter")
        coEvery { chapters.getContent(any()) } returns null
        coEvery { books.getByUrl(id.value) } returns book
        coEvery { sources.getSource(source.url) } returns source
        coEvery { sources.getReadingSource(source.url) } returns source
        coEvery { chapters.cacheIfSourceCurrent(any(), any(), any(), any()) } returns true
        coEvery { parser.contentWithContext(any(), any(), any(), any()) } coAnswers {
            io.shenread.core.contracts.source.ParsedSourceContent(parser.contentBody(firstArg(), secondArg()))
        }
        coEvery { parser.toc(any(), any(), any()) } coAnswers { parser.toc(firstArg(), secondArg()) }
    }

    @Test
    fun missingContentIsNotCached() = runTest {
        prepare()
        coEvery { parser.contentBody(source, "https://chapter") } returns null
        val repository =
            OfflineFirstChapterRepository(
                chapters,
                books,
                sources,
                parser,
                StandardTestDispatcher(testScheduler),
                io.mockk.mockk(relaxed = true),
                io.mockk.mockk(relaxed = true),
                changes = mockk(),
            )
        assertThat(repository.getContent(id, 0)).isNull()
        coVerify(exactly = 0) { chapters.upsertContent(any()) }
        coVerify(exactly = 0) { chapters.cacheIfSourceCurrent(any(), any(), any(), any()) }
    }

    @Test
    fun blankContentIsNotCached() = runTest {
        prepare()
        coEvery { parser.contentBody(any(), any()) } returns io.shenread.core.model.book.ChapterBody.Text("   ")
        val repository =
            OfflineFirstChapterRepository(
                chapters,
                books,
                sources,
                parser,
                StandardTestDispatcher(testScheduler),
                io.mockk.mockk(relaxed = true),
                io.mockk.mockk(relaxed = true),
                changes = mockk(),
            )
        assertThat(repository.getContent(id, 0)).isNull()
        coVerify(exactly = 0) { chapters.cacheIfSourceCurrent(any(), any(), any(), any()) }
    }

    @Test
    fun tocUsesCurrentSourceAddressInsteadOfStableIdentity() = runTest {
        prepare()
        coEvery { parser.tocPageUrl(source, "https://new/book") } returns null
        coEvery { parser.toc(source, "https://new/book") } returns emptyList()
        val repository =
            OfflineFirstChapterRepository(
                chapters,
                books,
                sources,
                parser,
                StandardTestDispatcher(testScheduler),
                io.mockk.mockk(relaxed = true),
                io.mockk.mockk(relaxed = true),
                changes = mockk(),
            )
        assertThat(repository.syncChapters(id)).isEqualTo(0)
        coVerify { parser.toc(source, "https://new/book") }
    }

    @Test
    fun legacyDemoCacheIsReplacedByRealContent() = runTest {
        prepare()
        coEvery { chapters.getContent(any()) } returns ChapterContentEntity(
            "stable-book#0",
            id.value,
            0,
            "这是用于验证分页与翻页效果的占位正文第 1 段。",
            0,
        )
        coEvery { parser.contentBody(source, "https://chapter") } returns
            io.shenread.core.model.book.ChapterBody.Text("真实正文")
        val repository =
            OfflineFirstChapterRepository(
                chapters,
                books,
                sources,
                parser,
                StandardTestDispatcher(testScheduler),
                io.mockk.mockk(relaxed = true),
                io.mockk.mockk(relaxed = true),
                changes = mockk(),
            )
        assertThat(repository.getContent(id, 0)?.text).isEqualTo("真实正文")
        coVerify { chapters.cacheIfSourceCurrent(match { it.content == "真实正文" }, source.url, "https://new/book", 0) }
    }

    @Test
    fun cachedLocalContentWorksWithoutSource() = runTest {
        prepare()
        coEvery { chapters.getContent(any()) } returns ChapterContentEntity("stable-book#0", id.value, 0, "本地正文", 0)
        val repository =
            OfflineFirstChapterRepository(
                chapters,
                books,
                sources,
                parser,
                StandardTestDispatcher(testScheduler),
                io.mockk.mockk(relaxed = true),
                io.mockk.mockk(relaxed = true),
                changes = mockk(),
            )
        assertThat(repository.getContent(id, 0)?.text).isEqualTo("本地正文")
        coVerify(exactly = 0) { parser.content(any(), any()) }
    }

    @Test
    fun downloadPreservesTransientFailureWithoutCachingAnErrorPage() = runTest {
        prepare()
        val failure = TransientNetworkException("temporary outage", retryAfterMillis = 2000)
        coEvery { parser.contentBody(any(), any()) } throws failure
        val repository = OfflineFirstChapterRepository(
            chapters,
            books,
            sources,
            parser,
            StandardTestDispatcher(testScheduler),
            mockk(relaxed = true),
            mockk(relaxed = true),
            changes = mockk(),
        )
        assertThat(repository.getContent(id, 0)).isNull()
        try {
            repository.getContentForDownload(id, 0)
            error("Download lost the retryable network failure")
        } catch (error: TransientNetworkException) {
            assertThat(error).isSameInstanceAs(failure)
        }
        coVerify(exactly = 0) { chapters.cacheIfSourceCurrent(any(), any(), any(), any()) }
    }

    @Test
    fun cancellationIsRethrown() = runTest {
        prepare()
        coEvery { parser.contentBody(any(), any()) } throws CancellationException("cancel")
        val repository =
            OfflineFirstChapterRepository(
                chapters,
                books,
                sources,
                parser,
                StandardTestDispatcher(testScheduler),
                io.mockk.mockk(relaxed = true),
                io.mockk.mockk(relaxed = true),
                changes = mockk(),
            )
        try {
            repository.getContent(id, 0)
            error("Cancellation was swallowed")
        } catch (_: CancellationException) {
            coVerify(exactly = 0) { chapters.upsertContent(any()) }
        }
    }
}
