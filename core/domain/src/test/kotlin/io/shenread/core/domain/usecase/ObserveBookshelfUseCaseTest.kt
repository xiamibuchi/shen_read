package io.shenread.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ObserveBookshelfUseCaseTest {
    @Test fun `recent reading merges new additions with reading times and keeps pins first`() = runTest {
        val books = listOf(
            book("old", 10, 20),
            book("new", 100, null),
            book("read", 5, 110),
            book("pinned", 1, 2).copy(pinned = true),
            book("refreshed", 3, 4).copy(updatedAt = 999),
        )
        val repository = mockk<BookRepository> {
            every { observeBookshelf(0) } returns flowOf(books)
        }
        assertThat(ObserveBookshelfUseCase(repository)().first().map { it.id.value })
            .containsExactly("pinned", "read", "new", "old", "refreshed").inOrder()
    }

    private fun book(id: String, added: Long, read: Long?) = BookSummary(
        BookId(id),
        id,
        "作者",
        null,
        null,
        addedAt = added,
        lastReadAt = read,
    )
}
