package io.shenread.core.data.repository

import io.mockk.*
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LibraryIntakePolicyTest {
    private val publications = mockk<ManagedLocalPublicationRepository>()
    private val books = mockk<BookRepository>()
    private val policy = LibraryIntakePolicy(publications, books)
    private val preview = LocalPublicationPreview.Pages("token", "作品.cbz", 3, emptyList())
    private val input = Book(
        BookId("pending:token"), "作品", "", "loc_book:cbz", null, null, 0, 3, null, null, 0,
        type = BookType.IMAGE,
    )
    private val old = input.copy(id = BookId("old"), groupId = 8)

    private fun fixture() {
        coEvery { publications.inspectImport(preview) } returns input
        coEvery { books.getBook(input.id) } returns null
        coEvery { books.getBook(old.id) } returns old
        every { books.observeReadingRecords() } returns flowOf(
            listOf(
                BookSummary(old.id, old.name, old.author, null, null, type = BookType.IMAGE, isLocal = true),
            ),
        )
    }

    @Test fun backgroundSameWorkReturnsWaitingDecisionWithoutOpeningUiOrPublishing() = runTest {
        fixture()
        assertNull(policy.decide(preview, null))
        coVerify(exactly = 0) { publications.selectReplacement(any(), any(), any()) }
    }

    @Test fun foregroundMigrationUsesCheckedStageAndExpectedOldBook() = runTest {
        fixture()
        coEvery { publications.canReplace(preview, old.id) } returns true
        coEvery { publications.selectReplacement(preview, old.id, old) } returns preview
        val decision = policy.decide(preview) { _, _, targets ->
            assertEquals(setOf(old.id), targets)
            BookIntakeChoice(BookIntakeAction.MIGRATE, old.id)
        }
        assertNotNull(decision)
        coVerify(exactly = 1) { publications.selectReplacement(preview, old.id, old) }
    }

    @Test fun coexistRetainsChosenMetadataSnapshotForAtomicPublication() = runTest {
        fixture()
        coEvery { publications.canReplace(preview, old.id) } returns false
        val carry = BookCarryOptions(group = true)
        val decision = requireNotNull(
            policy.decide(preview) { _, _, _ ->
                BookIntakeChoice(BookIntakeAction.COEXIST, old.id, carry)
            },
        )
        assertEquals(old, decision.from)
        assertEquals(carry, decision.carry)
        coVerify(exactly = 0) { publications.selectReplacement(any(), any(), any()) }
    }
}
