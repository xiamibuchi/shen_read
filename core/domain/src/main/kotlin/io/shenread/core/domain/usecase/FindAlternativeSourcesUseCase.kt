package io.shenread.core.domain.usecase

import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookSourcePurpose
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookType
import io.shenread.core.model.source.SearchHit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

/**
 * 找同名的其它书源（换源用）。
 *
 * 匹配规则刻意保守：
 * - **排除当前书源**（否则列表里第一条永远是自己）
 * - 书名必须一致（去空白、忽略大小写）
 * - 作者已知时，作者也要规范化后相同才算同一本书 ——
 *   仅凭书名会把同名的不同作品混进来，换源换错书比不换更糟
 */
class FindAlternativeSourcesUseCase @Inject constructor(
    private val bookSourceRepository: BookSourceRepository,
    private val sourceParser: SourceParser,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    suspend fun reuse(book: Book, candidates: List<SearchHit>): List<SearchHit> {
        val sources = bookSourceRepository.observeVisible().first()
            .filter { it.enabled && it.url != book.origin }
            .associateBy { it.url }
        return candidates.mapNotNull { hit ->
            val source = sources[hit.sourceUrl]
            if (source == null || !hit.result.isSameBook(book) || !hit.result.matchesType(source.type, book.type)) {
                null
            } else {
                hit.copy(sourceName = source.name, sourceType = source.type)
            }
        }.distinctBy { it.sourceUrl to it.result.bookUrl }
    }

    suspend operator fun invoke(book: Book, sourceUrls: Set<String>? = null): List<SearchHit> =
        withContext(ioDispatcher) {
            val keyword = book.name.trim()
            if (keyword.isEmpty()) return@withContext emptyList()

            val sources = bookSourceRepository.observeVisible().first()
                .filter {
                    it.enabled && it.url != book.origin && (sourceUrls == null || it.url in sourceUrls) &&
                        it.type in supportedTypes
                }
            if (sources.isEmpty()) return@withContext emptyList()

            coroutineScope {
                val admission = Semaphore(MAX_SOURCE_SEARCHES)
                sources.map { source ->
                    async {
                        runCatching {
                            admission.withPermit {
                                withTimeout(SOURCE_TIMEOUT_MS) {
                                    val rules = bookSourceRepository.resolveSource(source, BookSourcePurpose.SEARCH)
                                    sourceParser.search(rules, keyword)
                                }
                            }
                        }
                            .getOrElse { error ->
                                currentCoroutineContext().ensureActive()
                                if (error is CancellationException &&
                                    error !is TimeoutCancellationException
                                ) {
                                    throw error
                                }
                                if (sourceUrls != null) throw error
                                emptyList()
                            }
                            .filter { it.matchesType(source.type, book.type) && it.isSameBook(book) }
                            .distinctBy { it.bookUrl }
                            .map { SearchHit(it, source.url, source.name, source.type) }
                    }
                }.awaitAll().flatten()
            }
        }

    private fun io.shenread.core.model.source.SearchResult.matchesType(sourceType: Int, expected: BookType): Boolean =
        (type?.sourceValue ?: sourceType) == expected.sourceValue

    private fun io.shenread.core.model.source.SearchResult.isSameBook(book: Book): Boolean {
        if (!name.sameAs(book.name)) return false
        val expectedAuthor = book.author.trim()
        if (expectedAuthor.isEmpty() || author.isBlank()) return true
        return normalizeAuthorIdentity(author) == normalizeAuthorIdentity(expectedAuthor)
    }

    private fun String.sameAs(other: String): Boolean = normalizeBookIdentity(this) == normalizeBookIdentity(other)

    private companion object {
        val supportedTypes = BookType.entries.map { it.sourceValue }.toSet()
        const val MAX_SOURCE_SEARCHES = 8
        const val SOURCE_TIMEOUT_MS = 30_000L
    }
}
