package io.shenread.feature.bookshelf

import io.shenread.core.model.book.BookId
import org.junit.Assert.*
import org.junit.Test

class ShelfSelectionRangeTest {
    private fun ids(vararg values: String) = values.map(::BookId).toSet()
    private fun book(id: String) = ShelfSelectionUnit(BookId(id), ids(id))
    private fun folder(id: Long, vararg books: String) = ShelfSelectionUnit(BookId("shelf-folder:$id"), ids(*books), id)

    @Test fun firstAndLastSelectedPositionsDetermineTheRangeRegardlessOfClickOrder() {
        val entries = listOf("a", "b", "c", "d").map(::book)
        assertEquals(ids("b"), shelfSelectionRange(entries, ids("d", "a", "c")).books)
        assertTrue(shelfSelectionRange(entries, ids("a", "b", "c", "d")).books.isEmpty())
    }

    @Test fun aFolderEndpointIncludesOnlyItsPrefixOrSuffix() {
        val entries = listOf(book("left"), folder(1, "a", "b", "c"), book("middle"), book("right"))
        assertEquals(ids("a"), shelfSelectionRange(entries, ids("left", "b")).books)
        assertEquals(ids("c", "middle"), shelfSelectionRange(entries, ids("b", "right")).books)
    }

    @Test fun endpointsInDifferentFoldersFillTheTailMiddleAndHeadIncludingEmptyFolders() {
        val entries = listOf(folder(1, "a", "b", "c"), book("middle"), folder(9), folder(2, "d", "e", "f"))
        val result = shelfSelectionRange(entries, ids("b", "e"))
        assertEquals(ids("c", "middle", "d"), result.books)
        assertEquals(setOf(9L), result.folders)
    }

    @Test fun folderLocalRangeIgnoresSelectedBooksOutsideItsScope() {
        val entries = listOf("a", "b", "c").map(::book)
        assertEquals(ids("b"), shelfSelectionRange(entries, ids("outside", "a", "c")).books)
        assertTrue(shelfSelectionRange(entries, ids("outside", "b")).books.isEmpty())
        assertTrue(shelfSelectionRange(entries, emptySet()).books.isEmpty())
    }

    @Test fun selectedEmptyFolderCanBeAnEndpoint() {
        val result = shelfSelectionRange(listOf(folder(8), book("a"), book("b")), ids("b"), setOf(8L))
        assertEquals(ids("a"), result.books)
        assertTrue(result.folders.isEmpty())
    }

    @Test fun largeRangesUseLinearMembershipChecksAndAddOnlyMissingBooks() {
        val count = 20_000
        val entries = (0 until count).map { book(it.toString()) }
        val backing = ids("0", (count - 1).toString())
        var lookups = 0
        val selected = object : AbstractSet<BookId>() {
            override val size get() = backing.size
            override fun iterator() = backing.iterator()
            override fun contains(element: BookId): Boolean {
                lookups++
                return element in backing
            }
        }
        val result = shelfSelectionRange(entries, selected)
        assertEquals(count - 2, result.books.size)
        assertTrue("Range calculation must stay linear", lookups <= count * 3)
        val complete = selected + result.books
        repeat(3) { shelfSelectionRange(entries, complete) }
        val timings = List(9) {
            kotlin.system.measureNanoTime { assertTrue(shelfSelectionRange(entries, complete).books.isEmpty()) }
        }.sorted()
        println("range_items=$count membership_lookups=$lookups repeat_median_ms=${timings[4] / 1_000_000.0}")
    }
}
