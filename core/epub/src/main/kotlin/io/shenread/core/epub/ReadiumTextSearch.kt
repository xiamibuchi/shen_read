@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package io.shenread.core.epub

import io.shenread.core.model.book.BookSearchCursor
import io.shenread.core.model.book.BookSearchHit
import io.shenread.core.model.book.BookSearchQuery
import io.shenread.core.model.book.BookSearchResult
import io.shenread.core.model.book.EpubMetadata
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.content.Content
import org.readium.r2.shared.publication.services.content.iterators.HtmlResourceContentIterator
import org.readium.r2.shared.util.getOrElse

/** Reuses prepared chunks; unprepared resources retain the original Readium/text-scanner path. */
internal class ReadiumTextSearch(
    private val publication: Publication,
    private val metadata: EpubMetadata,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val preparedResource: (String) -> EpubChunkIndex? = { null },
) {
    private val identity = "epub:" + java.util.UUID.randomUUID()

    // Search runs on IO. Building its resource index must not delay opening a book.
    private val resourceIndices by lazy {
        publication.readingOrder.mapIndexedNotNull { index, link ->
            publication.locatorFromLink(link)?.href?.let { it to index }
        }.toMap()
    }

    fun search(query: BookSearchQuery): Flow<BookSearchResult> = flow {
        val indices = query.chapterIndex?.let { listOf(it) } ?: metadata.readingOrder.indices.toList()
        val invalid = query.text.isBlank() || query.text.length > BookSearchQuery.MAX_LENGTH ||
            indices.any { it !in metadata.readingOrder.indices }
        if (invalid) {
            emit(BookSearchResult(finished = true, error = "请输入 1 至 128 个字符，并选择有效章节"))
            return@flow
        }
        val progress = SearchProgress(indices.size)
        emitAll(
            events(query, indices, progress).catch { failure ->
                if (failure is CancellationException) throw failure
                emit(progress.result(finished = true, error = "搜索中断，部分内容无法读取，请重试"))
            },
        )
    }.flowOn(dispatcher)

    private fun events(query: BookSearchQuery, indices: List<Int>, progress: SearchProgress) = flow {
        val cursor = query.resume(identity)
        val start = cursor?.let { next -> indices.indexOf(next.chapterIndex) } ?: 0
        require(start >= 0) { "续搜章节已变化，请重新搜索" }
        progress.scanned = start
        emit(progress.result())
        for (index in indices.drop(start)) {
            currentCoroutineContext().ensureActive()
            val read = readChapter(index, query) { match ->
                if (cursor?.chapterIndex == index && match.sequence < cursor.offset) return@readChapter true
                progress.hits += match.toHit(index, metadata)
                progress.limited = progress.hits.size > BookSearchQuery.MAX_HITS
                if (!progress.limited) progress.cursor = query.cursor(identity, index, match.sequence + 1)
                if (progress.hits.size == 1 || progress.hits.size % EMIT_BATCH_SIZE == 0) emit(progress.result())
                !progress.limited
            }
            if (!read) progress.skipped++
            progress.scanned++
            emit(progress.result())
            if (progress.limited) break
        }
        emit(progress.result(finished = true))
    }

    private suspend fun readChapter(
        index: Int,
        query: BookSearchQuery,
        onMatch: suspend (BoundedEpubMatcher.Match) -> Boolean,
    ): Boolean {
        val locator = metadata.readingOrder[index].toReadium() ?: return false
        val prepared = preparedResource(locator.href.toString())
        return if (prepared != null) {
            ChunkedEpubTextSearch.scan(prepared, locator.toApp(), query, onMatch)
            true
        } else {
            readOriginalChapter(locator, query, onMatch)
        }
    }

    private suspend fun readOriginalChapter(
        locator: Locator,
        query: BookSearchQuery,
        onMatch: suspend (BoundedEpubMatcher.Match) -> Boolean,
    ): Boolean {
        val resourceIndex = resourceIndices[locator.href] ?: return false
        val link = publication.readingOrder.getOrNull(resourceIndex) ?: return false
        val resource = publication.get(link) ?: return false
        try {
            if (resource.length().getOrElse { LARGE_RESOURCE_BYTES } >= LARGE_RESOURCE_BYTES) {
                val bytes = resource.read(0L..MAX_SEARCH_BYTES).getOrElse { return false }
                require(bytes.size <= MAX_SEARCH_BYTES) { "章节过大，暂时无法安全搜索" }
                LargeEpubTextSearch.scan(bytes, locator.toApp(), query, onMatch)
                return true
            }
            val iterator = HtmlResourceContentIterator.Factory().create(
                publication.manifest,
                publication,
                resourceIndex,
                resource,
                locator.mediaType,
                locator,
            ) ?: return false
            val matcher = BoundedEpubMatcher(query)
            while (iterator.hasNext()) {
                currentCoroutineContext().ensureActive()
                val element = iterator.next()
                if (element is Content.TextElement &&
                    !matcher.accept(element.text, element.locator.toApp(), onMatch = onMatch)
                ) {
                    break
                }
            }
            return true
        } finally {
            // Content.Iterator has no close API. The SDK closes reads; also close on setup/cancellation.
            resource.close()
        }
    }

    private fun BoundedEpubMatcher.Match.toHit(index: Int, metadata: EpubMetadata): BookSearchHit {
        val title = metadata.readingOrder[index].title ?: "第 ${index + 1} 节"
        val matchedQuote = quote
        return BookSearchHit(
            id = "$index:$sequence",
            chapterTitle = title,
            excerpt = excerpt,
            matchStart = matchStart,
            matchEnd = matchStart + matchedQuote.length,
            locator = ReadingLocator(
                revision = "", offset = 0, chapterIndex = index, resource = "epub-v1",
                quote = matchedQuote, before = location.before.orEmpty(), after = location.after.orEmpty(),
                epub = location, chapterTitle = title, chapterUrl = location.href,
            ),
        )
    }

    private class SearchProgress(private val total: Int) {
        val hits = mutableListOf<BookSearchHit>()
        var scanned = 0
        var skipped = 0
        var limited = false
        var cursor: BookSearchCursor? = null
        fun result(finished: Boolean = false, error: String? = null) = BookSearchResult(
            hits = hits.take(BookSearchQuery.MAX_HITS),
            scannedChapters = scanned,
            totalChapters = total,
            cachedChapters = total,
            skippedChapters = skipped,
            finished = finished,
            limited = limited,
            error = error,
            nextCursor = cursor.takeIf { limited },
        )
    }

    private companion object {
        const val LARGE_RESOURCE_BYTES = 256L * 1024
        const val MAX_SEARCH_BYTES = 16 * 1024 * 1024
        const val EMIT_BATCH_SIZE = 25
    }
}
