package io.shenread.core.domain.usecase

import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookSourcePurpose
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.source.SearchHit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.net.URI
import javax.inject.Inject

/** Only declared URL support or a matching source host can trigger a detail request. */
class FindBookByUrlUseCase @Inject constructor(
    private val sources: BookSourceRepository,
    private val parser: SourceParser,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    suspend fun candidates(input: String, preferred: String? = null): List<io.shenread.core.model.source.BookSource> {
        val url = input.trim()
        val uri = runCatching { URI(url) }.getOrNull()
        check(uri?.host != null && uri.scheme.lowercase() in listOf("http", "https")) {
            "请输入完整的 http 或 https 书籍网址"
        }
        return sources.observeVisible().first().filter { it.enabled || it.url == preferred }.mapNotNull { source ->
            if (source.url == preferred) return@mapNotNull source to -1
            if (source.bookUrlPattern?.trim().equals("NONE", true)) return@mapNotNull null
            val pattern = source.bookUrlPattern?.takeIf { it.isNotBlank() }?.let {
                runCatching { Regex(it).matches(url) }.getOrDefault(false)
            } ?: false
            val sameHost = runCatching { URI(source.url).host.equals(uri.host, true) }.getOrDefault(false)
            if (pattern || sameHost) source to if (pattern) 0 else 1 else null
        }.sortedBy { it.second }.map { it.first }
    }

    suspend operator fun invoke(input: String, preferred: String? = null): List<SearchHit> = withContext(ioDispatcher) {
        val url = input.trim()
        val candidates = candidates(url, preferred)
        check(candidates.isNotEmpty()) { "没有已启用的书源支持该网址，请先导入对应书源" }
        val hits = candidates.mapNotNull { source ->
            runCatching {
                val rules = sources.resolveSource(source, BookSourcePurpose.BOOK_INFO)
                parser.bookInfo(rules, url)?.let { SearchHit(it, source.url, source.name, source.type) }
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                null
            }
        }
        check(hits.isNotEmpty()) { "已找到对应书源，但未能解析书籍详情，请检查网址、登录状态或详情规则" }
        hits
    }
}
