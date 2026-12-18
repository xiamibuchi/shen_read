package io.shenread.core.domain.usecase

import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookSourcePurpose
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.source.AggregatedSearchHit
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SearchHit
import io.shenread.core.model.source.SourceSearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

data class SearchBooksProgress(
    val total: Int,
    val sources: List<SourceSearchResult> = emptyList(),
    val hits: List<AggregatedSearchHit> = emptyList(),
) {
    val completed: Int get() = sources.size
    val failed: Int get() = sources.count { !it.isSuccess }
}

/**
 * 跨多个书源并发搜索。
 *
 * 设计要点：
 * - **单源失败不影响整体**：每个源独立 `runCatching`，结果里带 error，
 *   由 UI 决定提示还是忽略 —— 一个书源挂了不该让整个搜索变成错误页。
 * - **并发有上限**：最多同时搜索 8 个源，完成一个就启动下一个，慢源不阻塞整批。
 * - **及时显示**：逐源发布结果和进度，不等待全部书源结束；单源搜索有时间上限。
 * - **取消必须透传**：`CancellationException` 重抛，否则用户退出搜索页后任务还在跑。
 */
class SearchBooksUseCase @Inject constructor(
    private val bookSourceRepository: BookSourceRepository,
    private val sourceParser: SourceParser,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    suspend operator fun invoke(
        keyword: String,
        onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> },
    ): List<SearchHit> {
        var latest = SearchBooksProgress(0)
        progressive(keyword).collect {
            latest = it
            onProgress(it.completed, it.total)
        }
        return latest.sources.flatMap { source ->
            source.hits.map { SearchHit(it, source.sourceUrl, source.sourceName, source.sourceType) }
        }
    }

    /** 同时返回每个源的结局，供 UI 展示「N 个源失败」。 */
    suspend fun detailed(keyword: String): List<SourceSearchResult> = progressive(keyword).last().sources

    suspend fun aggregated(keyword: String): Pair<List<AggregatedSearchHit>, List<SourceSearchResult>> {
        val result = progressive(keyword).last()
        return result.hits to result.sources
    }

    fun progressive(keyword: String): Flow<SearchBooksProgress> = channelFlow {
        val query = keyword.trim()
        val sources = if (query.isEmpty()) emptyList() else bookSourceRepository.observeVisible().first()
        send(SearchBooksProgress(sources.size))
        val permits = Semaphore(CONCURRENT_SOURCES)
        val publishing = Mutex()
        val completed = ArrayList<SourceSearchResult>()
        sources.forEach { source ->
            launch {
                val result = permits.withPermit { searchSource(source, query) }
                publishing.withLock {
                    completed += result
                    val snapshot = completed.toList()
                    val hits = snapshot.flatMap { row ->
                        row.hits.map { SearchHit(it, row.sourceUrl, row.sourceName, row.sourceType) }
                    }
                    send(SearchBooksProgress(sources.size, snapshot, aggregateSearchHits(hits)))
                }
            }
        }
    }.flowOn(ioDispatcher)

    private suspend fun searchSource(source: BookSource, keyword: String): SourceSearchResult = runCatching {
        withTimeout(SOURCE_TIMEOUT_MS) {
            val rules = bookSourceRepository.resolveSource(source, BookSourcePurpose.SEARCH)
            sourceParser.search(rules, keyword)
        }
    }.fold(
        onSuccess = { hits ->
            SourceSearchResult(source.url, source.name, hits.distinctBy { it.bookUrl }, sourceType = source.type)
        },
        onFailure = { error ->
            val message = when (error) {
                is TimeoutCancellationException -> "书源搜索超时，请稍后重试"
                is CancellationException -> throw error
                else -> error.message ?: "搜索失败"
            }
            SourceSearchResult(source.url, source.name, error = message, sourceType = source.type)
        },
    )

    private companion object {
        const val CONCURRENT_SOURCES = 8
        const val SOURCE_TIMEOUT_MS = 20_000L
    }
}
