@file:Suppress("MagicNumber")

package io.shenread.core.data.repository

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.LanCatalogRequest
import io.shenread.core.contracts.repository.LanCatalogSelection
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SearchResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class DeviceLanCatalogRepositoryTest {
    private val sources = mockk<BookSourceRepository> {
        coEvery { resolveSource(any(), any()) } coAnswers { firstArg() }
    }
    private val parser = mockk<SourceParser>()
    private val books = mockk<BookRepository>()
    private val database = mockk<ShenReadDatabase>()
    private val first = BookSource("https://a.invalid", "书源 A")
    private val second = BookSource("https://b.invalid", "书源 B")
    private val result = SearchResult("图书", "作者", "https://a.invalid/book/1", intro = "搜索摘要")

    @Test fun resultsAreBoundedPerSourceIsolatedToTheirPeerAndNeverAutomaticallyAdded() = runTest {
        every { sources.observeAll() } returns flowOf(listOf(first, second))
        coEvery { parser.search(first, "图书", 1) } returns
            (0..70).map { result.copy(bookUrl = "https://a.invalid/book/$it") }
        coEvery { parser.search(second, "图书", 1) } throws IOException("site offline")
        val catalog = DeviceLanCatalogRepository(
            sources,
            parser,
            books,
            database,
            StandardTestDispatcher(testScheduler),
        )
        try {
            val task = catalog.start("alice", LanCatalogRequest(" 图书 "))
            runCurrent()
            val ready = catalog.task("alice", task.id)
            assertThat(ready.state).isEqualTo("completed")
            assertThat(ready.totalSources).isEqualTo(2)
            assertThat(ready.completedSources).isEqualTo(2)
            assertThat(ready.failedSources).isEqualTo(1)
            assertThat(ready.results).hasSize(50)
            val selection = LanCatalogSelection(task.id, ready.results.first().id)
            rejected { catalog.task("bob", task.id) }
            rejected { catalog.detail("bob", selection) }
            rejected { catalog.cancel("bob", task.id) }
            coVerify(exactly = 0) { books.upsert(any()) }
            coVerify(exactly = 0) { parser.bookInfo(any(), any()) }
        } finally {
            catalog.cancelAll()
        }
    }

    @Test fun detailsUseStoredResultAndRejectChangedOrDisabledSources() = runTest {
        every { sources.observeAll() } returns flowOf(listOf(first))
        coEvery { parser.search(first, "图书", 1) } returns listOf(result)
        coEvery { parser.bookInfo(first, result.bookUrl) } returns result.copy(name = "详情书名", intro = "详情简介")
        coEvery { sources.getSource(first.url) } returns first
        val catalog = DeviceLanCatalogRepository(
            sources,
            parser,
            books,
            database,
            StandardTestDispatcher(testScheduler),
        )
        try {
            val task = catalog.start("alice", LanCatalogRequest("图书"))
            runCurrent()
            val selection = LanCatalogSelection(task.id, catalog.task("alice", task.id).results.single().id)
            val detail = catalog.detail("alice", selection)
            assertThat(detail.name).isEqualTo("详情书名")
            assertThat(detail.intro).isEqualTo("详情简介")
            assertThat(detail.bookUrl).isEqualTo(result.bookUrl)
            coEvery { sources.getSource(first.url) } returns first.copy(enabled = false)
            rejected { catalog.detail("alice", selection) }
            coEvery { sources.getSource(first.url) } returns first.copy(rawJson = "changed source rules")
            rejected { catalog.detail("alice", selection) }
            rejected { catalog.detail("alice", LanCatalogSelection(task.id, "arbitrary-url")) }
            coVerify(exactly = 1) { parser.bookInfo(any(), any()) }
        } finally {
            catalog.cancelAll()
        }
    }

    @Test fun revocationStopsTheRealSourceOperationAndPreventsLateRequestsUntilReauthorized() = runTest {
        every { sources.observeAll() } returns flowOf(listOf(first))
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        coEvery { parser.search(first, "图书", 1) } coAnswers {
            entered.complete(Unit)
            try {
                CompletableDeferred<List<SearchResult>>().await()
            } finally {
                cancelled.complete(Unit)
            }
        }
        val catalog = DeviceLanCatalogRepository(
            sources,
            parser,
            books,
            database,
            StandardTestDispatcher(testScheduler),
        )
        try {
            val task = catalog.start("alice", LanCatalogRequest("图书"))
            runCurrent()
            assertThat(entered.isCompleted).isTrue()
            catalog.cancelAll("alice")
            runCurrent()
            assertThat(cancelled.isCompleted).isTrue()
            assertThat(catalog.task("alice", task.id).state).isEqualTo("cancelled")
            rejected { catalog.start("alice", LanCatalogRequest("图书")) }
            catalog.activate("alice")
            assertThat(catalog.start("alice", LanCatalogRequest("图书")).state).isEqualTo("running")
            catalog.cancelAll()
            rejected { catalog.start("bob", LanCatalogRequest("图书")) }
        } finally {
            catalog.cancelAll()
            runCurrent()
        }
    }

    @Test fun searchFiltersUnselectedDisabledAndUnsafeResultsAndEnforcesOneSearchPerPeer() = runTest {
        every { sources.observeAll() } returns
            flowOf(listOf(first, second, first.copy(url = "disabled", enabled = false)))
        val gate = CompletableDeferred<List<SearchResult>>()
        coEvery { parser.search(first, "图书", 1) } coAnswers { gate.await() }
        val catalog = DeviceLanCatalogRepository(
            sources,
            parser,
            books,
            database,
            StandardTestDispatcher(testScheduler),
        )
        try {
            val task = catalog.start("alice", LanCatalogRequest("图书", setOf(first.url)))
            rejected { catalog.start("alice", LanCatalogRequest("第二次")) }
            runCurrent()
            gate.complete(listOf(result, result, result.copy(bookUrl = "javascript:alert(1)")))
            runCurrent()
            assertThat(catalog.task("alice", task.id).results).hasSize(1)
            assertThat(catalog.task("alice", task.id).totalSources).isEqualTo(1)
            coVerify(exactly = 0) { parser.search(second, any(), any()) }
        } finally {
            catalog.cancelAll()
        }
    }

    private suspend fun rejected(block: suspend () -> Unit) {
        val error = runCatching { block() }.exceptionOrNull()
        assertThat(error is IllegalArgumentException || error is IllegalStateException).isTrue()
    }
}
