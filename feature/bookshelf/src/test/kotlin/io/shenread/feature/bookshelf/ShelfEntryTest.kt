package io.shenread.feature.bookshelf

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.BookGroup
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import org.junit.Test

class ShelfEntryTest {
    private fun book(id: String, read: Long = 0, added: Long = 1, pinned: Boolean = false) = BookSummary(
        BookId(id),
        id,
        "",
        null,
        null,
        lastReadAt = read.takeIf {
            it > 0
        },
        addedAt = added,
        pinned = pinned,
    )

    @Test fun manualOrderSurvivesUntilReadingOrAddingNewBooks() {
        val books = listOf(book("a", read = 10), book("b", read = 20), book("pin", pinned = true))
        val order = listOf("b", "a", "pin")
        assertThat(orderShelfBooks(books, order, 30).map { it.id.value }).containsExactly("pin", "b", "a").inOrder()
        val updated = books.map { if (it.id.value == "a") it.copy(lastReadAt = 40) else it } + book("new", added = 50)
        assertThat(orderShelfBooks(updated, order, 30).map { it.id.value })
            .containsExactly("pin", "new", "a", "b").inOrder()
    }

    @Test fun folderUsesLatestMemberActivityAndHasIndependentPin() {
        val folder =
            ShelfEntry(group = BookGroup(1, "组", 0), members = listOf(book("a", read = 40), book("b", added = 50)))
        val other = ShelfEntry(book = book("outside", read = 45))
        assertThat(orderShelfEntries(listOf(other, folder), emptyList(), 0).first()).isEqualTo(folder)
        assertThat(orderShelfEntries(listOf(other.copy(pinned = true), folder), emptyList(), 0).first().id)
            .isEqualTo(other.id)
        val order = listOf(other.id.value, folder.id.value)
        assertThat(orderShelfEntries(listOf(other, folder), order, 60).first()).isEqualTo(other)
        val readFolder = folder.copy(members = listOf(book("a", read = 70)))
        assertThat(orderShelfEntries(listOf(other, readFolder), order, 60).first()).isEqualTo(readFolder)
    }

    @Test fun filteredReorderPreservesHiddenAndPinnedSlots() {
        val entries = listOf(book("pin", pinned = true), book("a"), book("hidden"), book("b"))
            .map { ShelfEntry(book = it) }
        assertThat(mergeShelfEntryOrder(entries, listOf("b", "a", "pin", "b", "gone")))
            .containsExactly("pin", "b", "hidden", "a").inOrder()
    }
}
