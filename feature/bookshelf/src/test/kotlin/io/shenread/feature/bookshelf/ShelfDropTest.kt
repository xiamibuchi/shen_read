package io.shenread.feature.bookshelf

import io.shenread.core.model.book.BookGroup
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import org.junit.Assert.*
import org.junit.Test

class ShelfDropTest {
    private fun book(id: String, pinned: Boolean = false) = ShelfEntry(
        book = BookSummary(BookId(id), id, "", null, null).copy(pinned = pinned),
    )

    @Test fun selectedBooksKeepTheirRelativeOrderAsABlockAndDoNotMovePinnedEntries() {
        val entries = listOf(book("pin", true), book("a"), book("b"), book("c"), book("d"))
        val moved = moveShelfBlock(entries, setOf(BookId("a"), BookId("c")), BookId("d"))
        assertEquals(listOf("pin", "b", "d", "a", "c"), moved.map { it.id.value })
        assertEquals(entries, moveShelfBlock(entries, setOf(BookId("a")), BookId("pin")))
        assertEquals(entries, moveShelfBlock(entries, setOf(BookId("a"), BookId("c")), BookId("c")))
    }

    @Test fun folderDragNeverIncludesBooksFromSelectedFoldersAsNestedEntries() {
        val a = book("a")
        val folder = ShelfEntry(group = BookGroup(1, "分组", 0), members = listOf(a.book!!))
        assertEquals(listOf(folder), shelfDragPayload(listOf(a, folder), folder, setOf(a.id)))
    }

    @Test fun anExplicitOutsideInsertionSideDoesNotFlipWhenTheBlockAlreadyMovedDuringHover() {
        val ids = setOf(BookId("a"), BookId("b"))
        val before = listOf(book("c"), book("a"), book("b"), book("d"))
        assertEquals(before, moveShelfBlock(before, ids, BookId("d"), after = false))
        assertEquals(
            listOf("c", "d", "a", "b"),
            moveShelfBlock(before, ids, BookId("d"), after = true).map { it.id.value },
        )
    }

    @Test fun outgoingBooksAppearInTheRootOnlyAsAPreviewAndRemoveAnExhaustedFolder() {
        val a = book("a").let { it.copy(book = it.book!!.copy(groupId = 1)) }
        val folder = ShelfEntry(group = BookGroup(1, "分组", 0), members = listOf(a.book!!))
        val original = listOf(folder, book("pin", true), book("b"))
        val preview = projectShelfTransfer(original, listOf(a), 1)
        assertEquals(listOf("pin", "b", "a"), preview.map { it.id.value })
        assertEquals(0L, preview.last().book!!.groupId)
        assertEquals(1L, original.first().members.single().groupId)
    }

    @Test fun aPartlyEmptiedFolderRemainsAndPinnedOutgoingBooksStayBeforeNormalBooks() {
        val a = book("a", true)
        val b = book("b")
        val folder = ShelfEntry(group = BookGroup(1, "分组", 0), members = listOf(a.book!!, b.book!!))
        val preview = projectShelfTransfer(listOf(folder, book("c")), listOf(a), 1)
        assertEquals(a.id, preview.first().id)
        assertEquals(listOf(b.book), preview.first { it.group != null }.members)
    }

    @Test fun reversedRangeIncludesBothEndsAndDoesNotExtendOutsideVisibleEntries() {
        val units = listOf("a", "b", "c", "d").map { shelfSelectionUnit(book(it)) }
        assertEquals(setOf(BookId("c")), shelfSelectionRange(units, setOf(BookId("d"), BookId("b"))).books)
        assertTrue(shelfSelectionRange(units, setOf(BookId("hidden"), BookId("b"))).books.isEmpty())
    }

    @Test fun hiddenOutgoingBooksDoNotKeepAnOptimisticPreviewAliveAfterTheVisibleBooksArePublished() {
        val a = book("a")
        val hidden = book("hidden")
        val drop = ShelfTransferDrop(listOf(a, hidden), 1, null, listOf("a", "hidden"), setOf(a.id))
        assertTrue(shelfDropPublished(listOf(a), drop))
        assertFalse(shelfDropPublished(emptyList(), drop))
    }
}
