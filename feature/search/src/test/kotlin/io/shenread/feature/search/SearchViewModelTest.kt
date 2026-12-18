package io.shenread.feature.search

import androidx.lifecycle.ViewModelStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.domain.usecase.AddSearchHitToShelfUseCase
import io.shenread.core.domain.usecase.PrepareSearchHitForReadingUseCase
import io.shenread.core.domain.usecase.SearchBooksProgress
import io.shenread.core.domain.usecase.SearchBooksUseCase
import io.shenread.core.domain.usecase.SearchSourceCandidates
import io.shenread.core.domain.usecase.aggregateSearchHits
import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.SearchHit
import io.shenread.core.model.source.SearchResult
import io.shenread.core.model.source.SourceSearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
    private val search = mockk<SearchBooksUseCase>()
    private val store = ViewModelStore()
    private val hidden = MutableStateFlow<Set<String>>(emptySet())
    private val privacy = mockk<PrivacyRepository> { every { hiddenSources } returns hidden }

    @Before fun setup() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After fun cleanup() {
        store.clear()
        Dispatchers.resetMain()
    }

    private fun viewModel(): SearchViewModel =
        SearchViewModel(search, mockk(), mockk(), mockk(), mockk(), privacy).also {
            store.put("search", it)
            it.onKeywordChanged("绍宋")
        }

    @Test fun `adding a result invokes the use case once and publishes success`() = runTest {
        val add = mockk<AddSearchHitToShelfUseCase>()
        val hit = SearchHit(SearchResult("测试书", "作者", "https://test/book/1"), "https://test", "书源")
        coEvery { add(hit) } returns BookId(hit.result.bookUrl)
        val vm = SearchViewModel(mockk(), add, mockk(), mockk(), mockk(), privacy)
        store.put("search", vm)
        vm.addToShelf(hit)
        advanceUntilIdle()
        coVerify(exactly = 1) { add(hit) }
        assertEquals(setOf(hit.result.bookUrl), vm.addedBooks.value)
        assertEquals("已加入书架", vm.message.value)
    }

    @Test fun `a healthy result becomes visible while other sources are still searching`() = runTest {
        val book = SearchResult("绍宋", "榴弹怕水", "https://source.invalid/book")
        val hits = aggregateSearchHits(listOf(SearchHit(book, "source", "书源")))
        every { search.progressive("绍宋") } returns flow {
            emit(SearchBooksProgress(2, listOf(SourceSearchResult("source", "书源", listOf(book))), hits))
            awaitCancellation()
        }
        val vm = viewModel()
        vm.search()
        runCurrent()
        val result = vm.uiState.value as SearchUiState.Results
        assertTrue(result.isSearching)
        assertEquals(1, result.completedSources)
        assertEquals("绍宋", result.hits.single().representative.result.name)
    }

    @Test fun `opening a search hit keeps the sibling sources under the prepared book id`() = runTest {
        val prepare = mockk<PrepareSearchHitForReadingUseCase>()
        val cache = SearchSourceCandidates()
        val id = BookId("prepared-book")
        val first = SearchHit(SearchResult("绍宋", "榴弹怕水", "https://a.invalid/book"), "a", "书源 A")
        val second = SearchHit(first.result.copy(bookUrl = "https://b.invalid/book"), "b", "书源 B")
        val hits = listOf(first, second)
        every { search.progressive("绍宋") } returns flowOf(SearchBooksProgress(2, hits = aggregateSearchHits(hits)))
        coEvery { prepare(second) } returns id
        val vm = SearchViewModel(search, mockk(), mockk(), prepare, cache, privacy)
        store.put("search", vm)
        vm.onKeywordChanged("绍宋")
        vm.search()
        runCurrent()
        vm.openDetails(second)
        advanceUntilIdle()
        assertEquals(hits.toSet(), cache.get(id)?.toSet())
    }

    @Test fun `failed requests are distinguishable from a successful search with no matching title`() = runTest {
        every { search.progressive("绍宋") } returns flowOf(
            SearchBooksProgress(
                2,
                listOf(
                    SourceSearchResult("a", "书源 A", error = "域名解析失败"),
                    SourceSearchResult("b", "书源 B", error = "HTTP 403"),
                ),
            ),
        )
        val vm = viewModel()
        vm.search()
        runCurrent()
        val result = vm.uiState.value as SearchUiState.Empty
        assertEquals(2, result.failedSources)
        assertEquals(2, result.failures.size)
    }

    @Test fun `successful empty results do not get reported as network failures`() = runTest {
        every { search.progressive("绍宋") } returns flowOf(
            SearchBooksProgress(1, listOf(SourceSearchResult("a", "书源 A"))),
        )
        val vm = viewModel()
        vm.search()
        runCurrent()
        val result = vm.uiState.value as SearchUiState.Empty
        assertEquals(0, result.failedSources)
        assertTrue(result.failures.isEmpty())
    }

    @Test fun `locking clears private results and cancels the running search`() = runTest {
        val book = SearchResult("私密图书", "", "https://private.invalid/book")
        val hits = aggregateSearchHits(listOf(SearchHit(book, "private", "私密书源")))
        var cancelled = false
        every { search.progressive("绍宋") } returns flow {
            emit(SearchBooksProgress(2, listOf(SourceSearchResult("private", "私密书源", listOf(book))), hits))
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        val vm = viewModel()
        vm.search()
        runCurrent()
        assertTrue(vm.uiState.value is SearchUiState.Results)
        hidden.value = setOf("private")
        runCurrent()
        assertEquals(SearchUiState.Idle, vm.uiState.value)
        assertTrue(cancelled)
    }
}
