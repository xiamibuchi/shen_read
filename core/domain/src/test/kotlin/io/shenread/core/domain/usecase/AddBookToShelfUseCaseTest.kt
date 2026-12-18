package io.shenread.core.domain.usecase

import io.mockk.*
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AddBookToShelfUseCaseTest {
    private val books = mockk<BookRepository>(relaxed = true)
    private val change = mockk<ChangeBookSourceUseCase>()
    private val intake = BookIntakeCoordinator()
    private val useCase = AddBookToShelfUseCase(books, intake, change)
    private val input = Book(BookId("new"), "书", "作者", "new-source", null, null, 0, 0, null, null, 0)
    private val old = input.copy(id = BookId("old"), origin = "old-source", groupId = 8, lastReadAt = 123)

    private fun fixture() {
        coEvery { books.findBySource(any(), any()) } returns null
        every { books.observeReadingRecords() } returns flowOf(
            listOf(
                BookSummary(old.id, old.name, old.author, null, null, onShelf = false),
            ),
        )
        coEvery { books.getBook(input.id) } returns null
        coEvery { books.getBook(old.id) } returns old
        coEvery { books.saveForReading(input) } returns input.id
    }

    @Test fun coexistWaitsForChoiceAndCopiesNoProgressOrHistory() = runTest {
        fixture()
        val result = async { useCase(input) }
        runCurrent()
        coVerify(exactly = 0) { books.saveForReading(any()) }
        intake.select(requireNotNull(intake.request.value).token, BookIntakeChoice(BookIntakeAction.COEXIST))
        assertEquals(input.id, result.await())
        coVerify(exactly = 1) { books.restoreToShelf(input.id) }
        coVerify(exactly = 0) { books.updateProgress(any(), any(), any()) }
        coVerify(exactly = 0) { books.remove(any()) }
    }

    @Test fun invalidMigrationPreservesBothRecordsAndDoesNotPromoteShelf() = runTest {
        fixture()
        coEvery { change(old.id, any()) } throws IllegalStateException("目标来源没有可用章节")
        val result = async { runCatching { useCase(input) }.exceptionOrNull() }
        runCurrent()
        intake.select(requireNotNull(intake.request.value).token, BookIntakeChoice(BookIntakeAction.MIGRATE, old.id))
        assertTrue(result.await() is IllegalStateException)
        coVerify(exactly = 0) { books.saveForReading(any()) }
        coVerify(exactly = 0) { books.remove(any()) }
        coVerify(exactly = 0) { books.restoreToShelf(any()) }
    }

    @Test fun skipDoesNotSaveOrPromoteAnything() = runTest {
        fixture()
        val result = async { runCatching { useCase(input) }.exceptionOrNull() }
        runCurrent()
        intake.select(requireNotNull(intake.request.value).token, BookIntakeChoice(BookIntakeAction.SKIP))
        assertTrue(result.await() is BookIntakeDismissed)
        coVerify(exactly = 0) { books.saveForReading(any()) }
        coVerify(exactly = 0) { books.restoreToShelf(any()) }
    }

    @Test fun backgroundConflictReturnsToPersistentTaskWithoutWaitingForUi() = runTest {
        fixture()
        val error = runCatching { useCase(input, interactive = false) }.exceptionOrNull()
        assertTrue(error is io.shenread.core.contracts.repository.BookIntakeNeedsDecision)
        assertNull(intake.request.value)
        coVerify(exactly = 0) { books.saveForReading(any()) }
    }

    @Test fun renamedStableSourceInstanceIsReusedBeforeOtherTitleCandidatesAreConsidered() = runTest {
        val renamed = old.copy(name = "用户改过的书名", author = "自定义作者")
        coEvery { books.findBySource(input.origin, input.sourceBookUrl) } returns renamed
        assertEquals(renamed.id, useCase(input))
        assertNull(intake.request.value)
        coVerify(exactly = 0) { books.saveForReading(any()) }
        coVerify(exactly = 1) { books.restoreToShelf(renamed.id) }
    }
}
