package io.shenread.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SearchHit
import io.shenread.core.model.source.SearchResult
import io.shenread.core.model.source.TocChapter
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ChangeBookSourceUseCaseTest {
    @Test fun switchingKeepsReadingHistoryAndIdentityWithAValidatedDirectory() = runTest {
        val original = Book(BookId("stable"), "书", "作者", "old", null, null, 3, 20, "第十章", 123L, 1)
        val saved = slot<Book>()
        val books = mockk<BookRepository>()
        val sources = mockk<BookSourceRepository>()
        val parser = mockk<SourceParser>()
        coEvery { books.getBook(original.id) } returns original
        coEvery { sources.getSource("new") } returns BookSource("new", "新源")
        coEvery { parser.tocPageUrl(any(), any()) } returns null
        coEvery { parser.toc(any(), any(), any()) } returns listOf(TocChapter("第十章", "new/chapter"))
        coEvery { books.changeSource(capture(saved), original, any()) } returns Unit
        val hit = SearchHit(SearchResult("书", "作者", "new/book"), "new", "新源")
        assertThat(ChangeBookSourceUseCase(books, sources, parser)(original.id, hit)).isEqualTo(original.id)
        assertThat(saved.captured.id).isEqualTo(original.id)
        assertThat(saved.captured.groupId).isEqualTo(3)
        assertThat(saved.captured.lastReadAt).isEqualTo(123L)
        assertThat(saved.captured.lastReadChapterTitle).isEqualTo("第十章")
        assertThat(saved.captured.totalChapterCount).isEqualTo(1)
        assertThat(saved.captured.sourceBookUrl).isEqualTo("new/book")
        coVerify(exactly = 1) { books.changeSource(any(), original, any()) }
    }

    @Test fun anEmptyTargetDirectoryCannotReplaceTheCurrentlyReadableSource() = runTest {
        val original = Book(BookId("stable"), "书", "作者", "old", null, null, 0, 20, "第十章", 123L, 1)
        val books = mockk<BookRepository>()
        val sources = mockk<BookSourceRepository>()
        val parser = mockk<SourceParser>()
        coEvery { books.getBook(original.id) } returns original
        coEvery { sources.getSource("new") } returns BookSource("new", "新源")
        coEvery { parser.tocPageUrl(any(), any()) } returns null
        coEvery { parser.toc(any(), any(), any()) } returns emptyList()
        val hit = SearchHit(SearchResult("书", "作者", "new/book"), "new", "新源")
        assertThat(runCatching { ChangeBookSourceUseCase(books, sources, parser)(original.id, hit) }.isFailure).isTrue()
        coVerify(exactly = 0) { books.changeSource(any(), any(), any()) }
    }

    @Test fun audioCannotSwitchToAVideoSourceEvenWhenTheCandidateClaimsItIsAudio() = runTest {
        val original = Book(
            BookId("stable"), "节目", "作者", "old", null, null, 0, 1, null, null, 1,
            type = io.shenread.core.model.book.BookType.AUDIO,
        )
        val books = mockk<BookRepository>()
        val sources = mockk<BookSourceRepository>()
        val parser = mockk<SourceParser>()
        coEvery { books.getBook(original.id) } returns original
        coEvery { sources.getSource("new") } returns BookSource("new", "新源", type = 4)
        val hit = SearchHit(SearchResult("节目", "作者", "new/book"), "new", "新源", sourceType = 1)
        assertThat(runCatching { ChangeBookSourceUseCase(books, sources, parser)(original.id, hit) }.isFailure).isTrue()
        coVerify(exactly = 0) { parser.toc(any(), any(), any()) }
        coVerify(exactly = 0) { books.changeSource(any(), any(), any()) }
    }

    @Test fun aMediaSourceThatReturnsTextCannotReplaceTheWorkingAudioSource() = runTest {
        val original = Book(
            BookId("stable"), "节目", "作者", "old", null, null, 0, 1, null, null, 1,
            type = io.shenread.core.model.book.BookType.AUDIO,
        )
        val books = mockk<BookRepository>()
        val sources = mockk<BookSourceRepository>()
        val parser = mockk<SourceParser>()
        coEvery { books.getBook(original.id) } returns original
        coEvery { sources.getSource("new") } returns BookSource("new", "新源", type = 1)
        coEvery { parser.tocPageUrl(any(), any()) } returns null
        coEvery { parser.toc(any(), any(), any()) } returns listOf(TocChapter("第一集", "new/episode"))
        coEvery { parser.contentWithContext(any(), any(), any(), any()) } returns
            io.shenread.core.contracts.source.ParsedSourceContent(io.shenread.core.model.book.ChapterBody.Text("登录后观看"))
        val hit = SearchHit(SearchResult("节目", "作者", "new/book"), "new", "新源", sourceType = 1)
        assertThat(runCatching { ChangeBookSourceUseCase(books, sources, parser)(original.id, hit) }.isFailure).isTrue()
        coVerify(exactly = 0) { books.changeSource(any(), any(), any()) }
    }
}
