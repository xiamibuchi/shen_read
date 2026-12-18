package io.shenread.core.data.source

import io.mockk.*
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.source.SourceEvents
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.BookSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class BookSourceActionsTest {
    private val id = BookId("stable-book-id")
    private val book = Book(
        id, "书名", "作者", "https://source.test", null, null, 0, 0, null, null, 0,
        sourceBookUrl = "https://source.test/current-book",
    )
    private val books = mockk<BookRepository>()
    private val events = mockk<SourceEvents>()
    private val sources = mockk<BookSourceRepository>()
    private val chapters = mockk<ChapterRepository>()
    private val parser = mockk<SourceParser>()
    private val actions = BookSourceActions(books, sources, chapters, parser, events, mockk())

    @Test fun purchaseRefreshesOnlyConfirmedChapterAndIgnoresConcurrentSubmission() = runTest {
        val current = book.copy(lastReadChapterTitle = "第二章")
        val source = BookSource(book.origin, "书源")
        val entry = BookChapter(id, 1, "第二章", url = "${book.origin}/chapter-2")
        coEvery { books.getBook(id) } returns current
        coEvery { sources.getSource(book.origin) } returns source
        every { chapters.observeChapters(id) } returns flowOf(listOf(entry))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { parser.payAction(source, current, entry) } coAnswers {
            entered.complete(Unit)
            release.await()
            true
        }
        coEvery { chapters.invalidateContent(id, entry.index) } just Runs
        coEvery { chapters.syncChapters(id) } returns 1
        val first = launch { actions.perform(id, "payAction", null) { fail("Unexpected fallback") } }
        entered.await()
        actions.perform(id, "payAction", null) { fail("Unexpected fallback") }
        release.complete(Unit)
        first.join()
        coVerify(exactly = 1) { parser.payAction(source, current, entry) }
        coVerifyOrder {
            parser.payAction(source, current, entry)
            chapters.invalidateContent(id, entry.index)
            chapters.syncChapters(id)
        }
        coVerify(exactly = 1) { chapters.invalidateContent(any(), any()) }
    }

    @Test fun purchaseCannotInvalidateContentAfterTheUserChangesSource() = runTest {
        val current = book.copy(lastReadChapterTitle = "第二章")
        val source = BookSource(book.origin, "书源")
        val entry = BookChapter(id, 1, "第二章")
        coEvery { books.getBook(id) } returnsMany listOf(current, current, current.copy(origin = "other"))
        coEvery { sources.getSource(book.origin) } returns source
        every { chapters.observeChapters(id) } returns flowOf(listOf(entry))
        coEvery { parser.payAction(source, current, entry) } returns true
        actions.perform(id, "payAction", null) { fail("Unexpected fallback") }
        coVerify(exactly = 0) { chapters.invalidateContent(any(), any()) }
        coVerify(exactly = 0) { chapters.syncChapters(any()) }
    }

    @Test fun consumedTocActionDoesNotFetchOrParseATocUrlBeforeTheCallback() = runTest {
        coEvery { books.getBook(id) } returns book
        coEvery { events.dispatch(id, "clickCopyTocUrl", null, null) } returns true
        var fallback = false
        actions.perform(id, "clickCopyTocUrl", null) { fallback = true }
        assertFalse(fallback)
        coVerify(exactly = 1) { events.dispatch(id, "clickCopyTocUrl", null, null) }
    }

    @Test fun callbackTrueConsumesShareAndFalseRunsNativeFallbackOnceWithCurrentSourceUrl() = runTest {
        coEvery { books.getBook(id) } returns book
        coEvery { events.dispatch(id, "clickShareBook", null, book.bookUrl) } returnsMany listOf(true, false)
        val values = mutableListOf<String>()
        actions.perform(id, "clickShareBook", null, values::add)
        assertTrue(values.isEmpty())
        actions.perform(id, "clickShareBook", null, values::add)
        assertEquals(listOf(book.bookUrl), values)
        coVerify(exactly = 2) { events.dispatch(id, "clickShareBook", null, book.bookUrl) }
    }

    @Test fun branchMetadataClickAndLongClickEventsRetainResult() = runTest {
        coEvery { books.getBook(id) } returns book
        val names = listOf(
            "clickBookName",
            "longClickBookName",
            "clickAuthor",
            "longClickAuthor",
            "clickBookLabel",
            "longClickBookLabel",
            "clickCopyBookUrl",
        )
        coEvery { events.dispatch(id, any(), null, "内容") } returns false
        val values = mutableListOf<String>()
        names.forEach { actions.perform(id, it, "内容", values::add) }
        assertEquals(names.size, values.size)
        names.forEach { event -> coVerify(exactly = 1) { events.dispatch(id, event, null, "内容") } }
    }
}
