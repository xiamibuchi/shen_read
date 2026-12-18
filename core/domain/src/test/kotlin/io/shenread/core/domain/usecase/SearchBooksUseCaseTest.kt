package io.shenread.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.BookSourceState
import io.shenread.core.contracts.repository.ImportResult
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SearchResult
import io.shenread.core.model.source.TocChapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * 多源搜索的容错语义测试。
 *
 * 核心约束：**一个书源失败不能让整个搜索失败**。
 * 书源质量参差不齐，全源成功的场景反而少见。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchBooksUseCaseTest {

    private class FakeSources(private val sources: List<BookSource>) : BookSourceRepository {
        override fun observeAll(): Flow<List<BookSource>> = flowOf(sources)
        override suspend fun getSource(sourceUrl: String): BookSource? = sources.firstOrNull { it.url == sourceUrl }

        override suspend fun import(json: String): ImportResult = ImportResult(0, 0, emptyList())
        override suspend fun count(): Int = sources.size

        override fun observeAllIncludingDisabled(): Flow<List<BookSourceState>> = flowOf(
            sources.map {
                BookSourceState(it, true)
            },
        )

        override suspend fun setEnabled(sourceUrl: String, enabled: Boolean) = Unit

        override suspend fun delete(sourceUrl: String) = Unit

        override suspend fun exportAll(): String = "[]"
    }

    private class FakeParser(private val behaviour: Map<String, () -> List<SearchResult>>) : SourceParser {
        override suspend fun search(source: BookSource, keyword: String, page: Int): List<SearchResult> =
            behaviour[source.url]?.invoke() ?: emptyList()

        override suspend fun toc(source: BookSource, bookUrl: String): List<TocChapter> = emptyList()
        override suspend fun content(source: BookSource, chapterUrl: String): String? = null
    }

    private fun source(url: String) = BookSource(url = url, name = url)

    @Test
    fun `merges results from all healthy sources`() = runTest {
        val useCase = SearchBooksUseCase(
            FakeSources(listOf(source("a"), source("b"))),
            FakeParser(
                mapOf(
                    "a" to { listOf(SearchResult("书A", "作者", "https://a/1")) },
                    "b" to { listOf(SearchResult("书B", "作者", "https://b/1")) },
                ),
            ),
            Dispatchers.Unconfined,
        )

        val hits = useCase("关键词")
        assertThat(hits.map { it.result.name }).containsExactly("书A", "书B")
        // 结果必须带上来源，否则加入书架后找不到规则
        assertThat(hits.map { it.sourceUrl }).containsExactly("a", "b")
    }

    @Test
    fun `one failing source does not fail the whole search`() = runTest {
        val useCase = SearchBooksUseCase(
            FakeSources(listOf(source("ok"), source("bad"))),
            FakeParser(
                mapOf(
                    "ok" to { listOf(SearchResult("书", "作者", "https://ok/1")) },
                    "bad" to { throw IllegalStateException("站点挂了") },
                ),
            ),
            Dispatchers.Unconfined,
        )

        // 不抛异常，仍返回可用源的结果
        val hits = useCase("关键词")
        assertThat(hits).hasSize(1)
        assertThat(hits[0].result.name).isEqualTo("书")
    }

    @Test
    fun `detailed reports per-source failure`() = runTest {
        val useCase = SearchBooksUseCase(
            FakeSources(listOf(source("ok"), source("bad"))),
            FakeParser(mapOf("bad" to { throw IllegalStateException("站点挂了") })),
            Dispatchers.Unconfined,
        )

        val results = useCase.detailed("关键词")
        assertThat(results).hasSize(2)
        assertThat(results.count { it.isSuccess }).isEqualTo(1)
        assertThat(results.first { !it.isSuccess }.error).contains("站点挂了")
    }

    @Test
    fun `blank keyword yields nothing without touching sources`() = runTest {
        val useCase = SearchBooksUseCase(
            FakeSources(listOf(source("a"))),
            FakeParser(emptyMap()),
            Dispatchers.Unconfined,
        )
        assertThat(useCase("   ")).isEmpty()
    }

    @Test
    fun `no sources yields empty result`() = runTest {
        val useCase = SearchBooksUseCase(FakeSources(emptyList()), FakeParser(emptyMap()), Dispatchers.Unconfined)
        assertThat(useCase("关键词")).isEmpty()
    }

    private fun waitingParser(action: suspend (BookSource) -> List<SearchResult>): SourceParser =
        object : SourceParser by FakeParser(emptyMap()) {
            override suspend fun search(source: BookSource, keyword: String, page: Int) = action(source)
        }

    @Test fun `healthy results and later sources are published before a slow source finishes`() = runTest {
        val parser = waitingParser {
            if (it.url == "0") delay(10_000)
            listOf(SearchResult("绍宋", "作者", "https://${it.url}/book"))
        }
        val useCase = SearchBooksUseCase(
            FakeSources((0..8).map { source(it.toString()) }),
            parser,
            StandardTestDispatcher(testScheduler),
        )
        var ninthFinishedBeforeSlow = false
        var firstHitAt: Long? = null
        useCase.progressive("绍宋").collect { progress ->
            if (progress.hits.isNotEmpty() && firstHitAt == null) firstHitAt = testScheduler.currentTime
            if (progress.sources.any { it.sourceUrl == "8" } && progress.sources.none { it.sourceUrl == "0" }) {
                ninthFinishedBeforeSlow = true
            }
        }
        assertThat(firstHitAt).isEqualTo(0L)
        assertThat(ninthFinishedBeforeSlow).isTrue()
    }

    @Test fun `a timed out source is reported without cancelling healthy results`() = runTest {
        var requestCancelled = false
        val parser = waitingParser {
            if (it.url == "0") {
                try {
                    awaitCancellation()
                } finally {
                    requestCancelled = true
                }
            }
            listOf(SearchResult("绍宋", "作者", "https://${it.url}/book"))
        }
        val useCase = SearchBooksUseCase(
            FakeSources((0..8).map { source(it.toString()) }),
            parser,
            StandardTestDispatcher(testScheduler),
        )
        val results = useCase.detailed("绍宋")
        assertThat(results.count { it.isSuccess }).isEqualTo(8)
        assertThat(results.single { !it.isSuccess }.error).contains("超时")
        assertThat(requestCancelled).isTrue()
    }

    @Test fun `cancelling a search cancels every active request and concurrency stays bounded`() = runTest {
        var active = 0
        var maximum = 0
        var cancelled = 0
        val parser = waitingParser {
            active++
            maximum = maxOf(maximum, active)
            try {
                awaitCancellation()
            } finally {
                active--
                cancelled++
            }
        }
        val useCase = SearchBooksUseCase(
            FakeSources((0..20).map { source(it.toString()) }),
            parser,
            StandardTestDispatcher(testScheduler),
        )
        val job = launch { useCase.progressive("绍宋").collect() }
        runCurrent()
        assertThat(maximum).isEqualTo(8)
        job.cancelAndJoin()
        assertThat(active).isEqualTo(0)
        assertThat(cancelled).isEqualTo(8)
    }
}
