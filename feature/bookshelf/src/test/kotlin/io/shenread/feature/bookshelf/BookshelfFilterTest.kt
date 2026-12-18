package io.shenread.feature.bookshelf

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import org.junit.Test

class BookshelfFilterTest {
    private val base = BookSummary(BookId("a"), "Alpha", "作者", null, null)

    @Test fun `unshelved reading stays in history without leaking into normal shelf`() {
        val book = BookSummary(BookId("trial"), "试读", "作者", null, "第一章", onShelf = false, lastReadAt = 123)
        assertThat(filterBooks(listOf(book), "", BookshelfFilter.ALL)).isEmpty()
        assertThat(filterBooks(listOf(book), "", BookshelfFilter.ALL, readingHistory = true)).containsExactly(book)
        val removed = book.copy(archived = true)
        assertThat(
            filterBooks(listOf(removed), "", BookshelfFilter.ALL, readingHistory = true),
        ).containsExactly(removed)
    }

    @Test fun searchMatchesNameAuthorAndTagsAndHidesArchived() {
        val tagged = base.copy(id = BookId("b"), name = "其他", tags = "科幻, 喜欢")
        val archived = tagged.copy(id = BookId("c"), archived = true)
        assertThat(filterBooks(listOf(base, tagged, archived), " alpha ", BookshelfFilter.ALL)).containsExactly(base)
        assertThat(filterBooks(listOf(base, tagged, archived), "科幻", BookshelfFilter.ALL)).containsExactly(tagged)
        assertThat(
            filterBooks(listOf(base, tagged, archived), "作者", BookshelfFilter.ARCHIVED),
        ).containsExactly(archived)
    }

    @Test fun readStatesAreExclusiveAndUnknownPositionDoesNotInventUnreadCount() {
        val reading = base.copy(
            id = BookId("b"),
            lastReadAt = 1L,
            lastReadChapterTitle = "第二章",
            totalChapterCount = 10,
            readIndex = 1,
        )
        val finished = reading.copy(id = BookId("c"), finished = true)
        val books = listOf(base, reading, finished)
        assertThat(filterBooks(books, "", BookshelfFilter.UNREAD)).containsExactly(base)
        assertThat(filterBooks(books, "", BookshelfFilter.READING)).containsExactly(reading)
        assertThat(filterBooks(books, "", BookshelfFilter.FINISHED)).containsExactly(finished)
        assertThat(filterBooks(books, "", BookshelfFilter.UPDATES)).containsExactly(reading)
        assertThat(reading.unreadChapters).isEqualTo(8)
        assertThat(reading.copy(readIndex = null).unreadChapters).isNull()
        assertThat(finished.unreadChapters).isEqualTo(0)
    }
}
