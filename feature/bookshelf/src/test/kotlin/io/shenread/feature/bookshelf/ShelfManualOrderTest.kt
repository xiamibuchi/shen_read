package io.shenread.feature.bookshelf

import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class ShelfManualOrderTest {
    private fun book(id: String, pinned: Boolean = false) =
        BookSummary(BookId(id), id, "作者", null, null, pinned = pinned)

    @Test fun filteredOrderPreservesHiddenBooksAndPinnedBoundary() {
        val books = listOf(book("p1", true), book("p2", true), book("a"), book("hidden"), book("b"))
        val result = mergeVisibleBookOrder(books, listOf("b", "p2", "a", "p1").map(::BookId))
        assertEquals(listOf("p2", "p1", "b", "hidden", "a").map(::BookId), result)
    }

    @Test fun staleAndDuplicateIdsDoNotRemoveOtherBooks() {
        val books = listOf(book("a"), book("b"), book("c"))
        val result = mergeVisibleBookOrder(books, listOf("c", "missing", "c", "a").map(::BookId))
        assertEquals(listOf("c", "b", "a").map(::BookId), result)
    }
}
