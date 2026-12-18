package io.shenread.feature.explore

import androidx.lifecycle.SavedStateHandle
import io.mockk.*
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.domain.usecase.AddSearchHitToShelfUseCase
import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ExploreBooksViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val repository = mockk<BookSourceRepository>()
    private val parser = mockk<SourceParser>()
    private val addToShelf = mockk<AddSearchHitToShelfUseCase>()
    private val source = BookSource("https://source.example", "书源", ruleSearch = BookSource.SearchRule(bookList = "li"))

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        coEvery { repository.getSource(source.url) } returns source
        coEvery { parser.explore(any(), any(), any()) } answers { listOf(book(thirdArg())) }
        coEvery { addToShelf(any()) } returns BookId("book")
    }

    @After fun cleanup() {
        Dispatchers.resetMain()
    }

    @Test fun failedNextPageRetainsBooksAndRetriesExactlyThatPage() = runTest(dispatcher) {
        val model = model()
        advanceUntilIdle()
        coEvery { parser.explore(source, any(), 2) } throws IOException("网络连接失败")
        model.loadMore()
        advanceUntilIdle()
        assertEquals(1, model.uiState.value.page)
        assertEquals(listOf(book(1)), model.uiState.value.items)
        assertEquals("网络连接失败", model.uiState.value.loadMoreError)
        coEvery { parser.explore(source, any(), 2) } returns listOf(book(1), book(2))
        model.retry()
        advanceUntilIdle()
        assertEquals(listOf(book(1), book(2)), model.uiState.value.items)
        assertEquals(2, model.uiState.value.page)
        assertNull(model.uiState.value.loadMoreError)
    }

    @Test fun anEmptyPageOrEntirelyRepeatedPageEndsPagination() = runTest(dispatcher) {
        coEvery { parser.explore(source, any(), 2) } returns listOf(book(1))
        val model = model()
        advanceUntilIdle()
        model.loadMore()
        advanceUntilIdle()
        assertFalse(model.uiState.value.hasMore)
        model.loadMore()
        coVerify(exactly = 0) { parser.explore(source, any(), 3) }
        coEvery { parser.explore(source, any(), 1) } returns emptyList()
        model.refresh()
        advanceUntilIdle()
        assertFalse(model.uiState.value.hasMore)
        assertTrue(model.uiState.value.items.isEmpty())
    }

    @Test fun failedRefreshKeepsTheExistingListAndRetriesFromPageOne() = runTest(dispatcher) {
        val model = model()
        advanceUntilIdle()
        coEvery { parser.explore(source, any(), 1) } throws IOException()
        model.refresh()
        advanceUntilIdle()
        assertEquals(listOf(book(1)), model.uiState.value.items)
        assertFalse(model.uiState.value.error.isNullOrBlank())
        coEvery { parser.explore(source, any(), 1) } returns listOf(book(9))
        model.retry()
        advanceUntilIdle()
        assertEquals(listOf(book(9)), model.uiState.value.items)
        assertEquals(1, model.uiState.value.page)
    }

    @Test fun leavingDuringLoadDoesNotPublishItsLateFailureAndReenteringResumes() = runTest(dispatcher) {
        coEvery { parser.explore(source, any(), 1) } coAnswers {
            withContext(NonCancellable) {
                delay(1000)
                throw IOException("旧请求失败")
            }
        }
        val model = model()
        runCurrent()
        model.setActive(false)
        advanceUntilIdle()
        assertNull(model.uiState.value.error)
        assertFalse(model.uiState.value.isLoading)
        coEvery { parser.explore(source, any(), 1) } returns listOf(book(1))
        model.setActive(true)
        advanceUntilIdle()
        assertEquals(listOf(book(1)), model.uiState.value.items)
    }

    @Test fun repeatedLoadMoreEventsShareOneRequest() = runTest(dispatcher) {
        val model = model()
        advanceUntilIdle()
        coEvery { parser.explore(source, any(), 2) } coAnswers {
            delay(100)
            listOf(book(2))
        }
        repeat(10) { model.loadMore() }
        advanceUntilIdle()
        coVerify(exactly = 1) { parser.explore(source, any(), 2) }
    }

    @Test fun addingABookCannotRestoreAnOldPaginationSnapshot() = runTest(dispatcher) {
        val model = model()
        advanceUntilIdle()
        coEvery { addToShelf(any()) } coAnswers {
            delay(100)
            BookId("book")
        }
        model.addBook(book(1))
        model.loadMore()
        advanceUntilIdle()
        assertEquals(2, model.uiState.value.page)
        assertEquals(2, model.uiState.value.items.size)
        assertTrue(book(1).bookUrl in model.uiState.value.addedBooks)
    }

    @Test fun requestTimeoutIsShownAsRetryableError() = runTest(dispatcher) {
        coEvery { parser.explore(source, any(), 1) } coAnswers {
            delay(40_000)
            emptyList()
        }
        val model = model()
        advanceUntilIdle()
        assertEquals("加载超时，请重试", model.uiState.value.error)
        assertFalse(model.uiState.value.isLoading)
    }

    private fun model() = ExploreBooksViewModel(
        repository,
        parser,
        addToShelf,
        SavedStateHandle(
            mapOf(
                "sourceUrl" to source.url,
                "title" to "分类",
                "groupUrl" to "/list/{{page}}",
            ),
        ),
        dispatcher,
        io.mockk.mockk(),
        io.mockk.mockk<io.shenread.core.contracts.repository.PrivacyRepository> {
            io.mockk.every { hiddenSources } returns kotlinx.coroutines.flow.flowOf(emptySet())
        },
    )
    private fun book(number: Int) = SearchResult("图书$number", "作者", "https://source.example/book/$number")
}
