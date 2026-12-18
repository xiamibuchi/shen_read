package io.shenread.core.domain.usecase

import io.shenread.core.model.book.*
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class BookIntakeCoordinatorTest {
    private val book = Book(BookId("new"), "书", "作者", "source", null, null, 0, 0, null, null, 0)
    private val candidate = WorkCandidate(BookSummary(BookId("old"), "书", "作者", null, null), WorkMatch.SAME_WORK)

    @Test fun noConflictNeverPrompts() = runTest {
        val coordinator = BookIntakeCoordinator()
        assertEquals(BookIntakeAction.COEXIST, coordinator.choose(book, emptyList()).action)
        assertNull(coordinator.request.value)
    }

    @Test fun invalidTargetAndStaleRepliesCannotCompleteAnotherRequest() = runTest {
        val coordinator = BookIntakeCoordinator()
        val first = async { coordinator.choose(book, listOf(candidate)) }
        runCurrent()
        val prompt = requireNotNull(coordinator.request.value)
        assertFalse(coordinator.select(prompt.token, BookIntakeChoice(BookIntakeAction.MIGRATE, candidate.book.id)))
        assertFalse(coordinator.select(prompt.token + 1, BookIntakeChoice(BookIntakeAction.COEXIST)))
        assertTrue(coordinator.select(prompt.token, BookIntakeChoice(BookIntakeAction.COEXIST)))
        first.await()
        assertNull(coordinator.request.value)
    }

    @Test fun cancellationReleasesPromptAndQueueWithoutAcceptingAStaleDecision() = runTest {
        val coordinator = BookIntakeCoordinator()
        val first = async { coordinator.choose(book, listOf(candidate)) }
        val second = async { coordinator.choose(book.copy(id = BookId("second")), listOf(candidate)) }
        runCurrent()
        val old = requireNotNull(coordinator.request.value).token
        first.cancelAndJoin()
        runCurrent()
        val next = requireNotNull(coordinator.request.value).token
        assertNotEquals(old, next)
        assertFalse(coordinator.select(old, BookIntakeChoice(BookIntakeAction.SKIP)))
        assertTrue(coordinator.select(next, BookIntakeChoice(BookIntakeAction.COEXIST)))
        second.await()
        assertNull(coordinator.request.value)
    }

    @Test fun openingExistingIsANonMutatingCancellation() = runTest {
        val coordinator = BookIntakeCoordinator()
        val result = async { runCatching { coordinator.choose(book, listOf(candidate)) }.exceptionOrNull() }
        runCurrent()
        coordinator.select(
            requireNotNull(coordinator.request.value).token,
            BookIntakeChoice(BookIntakeAction.OPEN_EXISTING, candidate.book.id),
        )
        assertTrue(result.await() is BookIntakeDismissed)
        assertNull(coordinator.request.value)
    }
}
