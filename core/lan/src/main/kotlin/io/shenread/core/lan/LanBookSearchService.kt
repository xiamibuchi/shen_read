package io.shenread.core.lan

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.domain.usecase.SearchBookUseCase
import io.shenread.core.epub.EpubEngines
import io.shenread.core.epub.EpubSpeechBooks
import io.shenread.core.epub.EpubSpeechChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSearchHit
import io.shenread.core.model.book.BookSearchQuery
import io.shenread.core.model.book.BookSearchResult
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.book.LocalEpub
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** Request-owned, cached/local search. No navigation, progress writes or network chapter downloads. */
class LanBookSearchService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val searchBook: SearchBookUseCase,
    private val books: BookRepository,
    private val publications: LocalPublicationRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    @Suppress("TooGenericExceptionCaught") // HTTP result boundary; external cancellation is always propagated.
    suspend fun search(id: String, q: String, chapter: Int? = null): Map<String, Any?> = withContext(io) {
        try {
            // Complete the structured request before the browser's 30-second timeout. No detached jobs.
            withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                val query = BookSearchQuery(q.trim(), chapterIndex = chapter)
                require(query.text.isNotBlank() && query.text.length <= BookSearchQuery.MAX_LENGTH) {
                    "请输入 1 至 ${BookSearchQuery.MAX_LENGTH} 个字符"
                }
                require(chapter == null || chapter >= 0) { "请选择有效章节" }
                val bookId = BookId(id)
                val book = requireNotNull(books.getBook(bookId)) { "图书已不存在" }
                if (book.origin == "loc_book:epub") {
                    searchEpub(bookId, query)
                } else {
                    val result = searchBook(bookId, query).last()
                    response(
                        result,
                        result.hits.take(BookSearchQuery.MAX_HITS).map { hit ->
                            wireHit(hit, hit.locator.offsetInChapter?.takeIf { it >= 0 })
                        },
                    )
                }
            } ?: response(
                BookSearchResult(
                    finished = true,
                    limited = true,
                    error = "搜索超时，请缩小到当前章后重试",
                ),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            response(BookSearchResult(finished = true, error = error.message ?: "搜索失败，请重试"))
        }
    }

    private suspend fun searchEpub(id: BookId, query: BookSearchQuery): Map<String, Any?> {
        val epub = requireNotNull(publications.epub(id)) { "EPUB 原件暂时无法读取" }
        return EpubEngines.create(context).open(epub.path, prepareReading = false, revision = epub.revision)
            .use { session ->
                require(session.reflowable) { "固定版式 EPUB 暂不支持网页阅读与搜索" }
                require(session.searchable) { "此 EPUB 暂不支持搜索" }
                val order = session.metadata.readingOrder
                require(query.chapterIndex == null || query.chapterIndex in order.indices) { "请选择有效章节" }
                val result = session.search(query).last()
                val hits = result.hits.take(BookSearchQuery.MAX_HITS).map { hit ->
                    val index = hit.locator.epub?.href?.let { LanSearchCoordinates.chapterIndex(it, order) }
                    // An unresolvable original href must not become a plausible, wrong chapter jump.
                    hit.copy(locator = hit.locator.copy(revision = epub.revision, chapterIndex = index ?: -1))
                }
                val offsets = epubOffsets(epub, hits)
                require(publications.epub(id)?.revision == epub.revision) { "正文版本已变化，请重新搜索" }
                response(result, hits.map { wireHit(it, offsets[it.id]) })
            }
    }

    @Suppress("TooGenericExceptionCaught") // Coordinate extraction can fail while chapter-level hits remain usable.
    private suspend fun epubOffsets(epub: LocalEpub, hits: List<BookSearchHit>): Map<String, Long> {
        val offsets = mutableMapOf<String, Long>()
        val lease = EpubSpeechBooks.acquire(epub.path, epub.revision) ?: return offsets
        lease.use {
            // The lease caches at most one chapter. Never assemble full-book web text.
            for ((index, chapterHits) in hits.filter { it.locator.chapterIndex >= 0 }
                .groupBy { it.locator.chapterIndex }) {
                currentCoroutineContext().ensureActive()
                try {
                    val content = lease.chapter(index)
                    for (hit in chapterHits) {
                        val location = hit.locator.epub ?: continue
                        LanSearchCoordinates.exactOffset(content, location)?.let { offsets[hit.id] = it.toLong() }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // The search scanner may accept a chapter too large for the web text adapter.
                }
            }
        }
        return offsets
    }

    private fun wireHit(hit: BookSearchHit, offset: Long?): Map<String, Any?> = buildMap {
        put("id", hit.id)
        put("chapterTitle", hit.chapterTitle)
        put("excerpt", hit.excerpt)
        put("matchStart", hit.matchStart)
        put("matchEnd", hit.matchEnd)
        put("locator", hit.locator)
        if (offset != null) put("webOffset", offset)
    }

    private fun response(result: BookSearchResult, hits: List<Map<String, Any?>> = emptyList()): Map<String, Any?> =
        mapOf(
            "hits" to hits,
            "scannedChapters" to result.scannedChapters,
            "totalChapters" to result.totalChapters,
            "cachedChapters" to result.cachedChapters,
            "skippedChapters" to result.skippedChapters,
            "finished" to result.finished,
            "limited" to (result.limited || result.hits.size > BookSearchQuery.MAX_HITS),
            "error" to result.error,
            "searchableChapters" to result.searchableChapters,
        )

    private companion object {
        const val SEARCH_TIMEOUT_MS = 25_000L
    }
}

/** Conservative coordinates: no progression estimates, first-match fallbacks or clamping. */
internal object LanSearchCoordinates {
    fun chapterIndex(href: String, order: List<EpubLocation>): Int? {
        val path = href.substringBefore('#')
        return order.indices.singleOrNull { order[it].href.substringBefore('#') == path }
    }

    suspend fun exactOffset(chapter: EpubSpeechChapter, location: EpubLocation): Int? {
        currentCoroutineContext().ensureActive()
        val quote = location.highlight?.takeIf { it.isNotBlank() } ?: return null
        val selector = location.cssSelector?.let(::canonicalSelector)
        val spans = chapter.spans.filter { span ->
            selector != null && span.location.cssSelector?.let(::canonicalSelector) == selector
        }
        val text = chapter.text
        val relative = location.textOffset
        if (relative != null && spans.size == 1) {
            val span = spans.single()
            val valid = relative >= 0 && relative.toLong() + quote.length <= span.end.toLong() - span.start
            return if (valid) {
                val at = span.start + relative
                at.takeIf {
                    text.regionMatches(at, quote, 0, quote.length) && contextMatches(text, at, location, quote)
                }
            } else {
                null
            }
        }
        // Searching the whole chapter also covers a result spanning two DOM text elements.
        // When a selector matches blocks, constrain the candidate start to those blocks.
        var found: Int? = null
        var at = text.indexOf(quote)
        while (at >= 0) {
            currentCoroutineContext().ensureActive()
            val inBlock = spans.isEmpty() || spans.any { at >= it.start && at < it.end }
            if (inBlock && contextMatches(text, at, location, quote)) {
                if (found != null) return null // Identical bounded anchors cannot prove which occurrence was found.
                found = at
            }
            at = text.indexOf(quote, at + 1)
        }
        return found
    }

    private fun contextMatches(text: String, at: Int, location: EpubLocation, quote: String): Boolean {
        val before = location.before.orEmpty()
        val after = location.after.orEmpty()
        val end = at + quote.length
        val left = before.isEmpty() ||
            (at >= before.length && text.regionMatches(at - before.length, before, 0, before.length))
        val right = after.isEmpty() ||
            (end + after.length <= text.length && text.regionMatches(end, after, 0, after.length))
        return left && right
    }

    // Both adapters read original DOM resources here. Unrecognized CSS escapes are left intact;
    // if the selector cannot be proved equal, only unique verified text can supply an offset.
    private fun canonicalSelector(value: String): String = value.trim().replace(Regex("\\s*>\\s*"), ">")
}
