package io.shenread.core.domain.usecase

import io.shenread.core.contracts.repository.BookSearchContentRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile

/** Per-request state. No result or text buffer survives a cancelled search. */
internal class BookSearchRun(
    private val contents: BookSearchContentRepository,
    private val replacements: ApplyReplaceRulesUseCase,
    private val snapshot: BookSearchSnapshot,
    private val query: BookSearchQuery,
    private val origin: String,
    private val rulesKey: String,
    private val bookName: String? = null,
    private val currentRules: suspend () -> String,
) {
    private val chapters = snapshot.chapters.filter { query.chapterIndex == null || it.index == query.chapterIndex }
    private val available = chapters.filter { it.index in snapshot.availableChapters }
    private val identity = snapshot.bookId.value + ":" + snapshot.revision + ":" + rulesKey
    private val hits = mutableListOf<BookSearchHit>()
    private var scanned = 0

    @Suppress("TooGenericExceptionCaught") // Report incomplete search while propagating cancellation unchanged.
    suspend fun run(emit: suspend (BookSearchResult) -> Unit) {
        emit(result())
        try {
            val cursor = query.resume(identity)
            val start = cursor?.let { next -> available.indexOfFirst { it.index == next.chapterIndex } } ?: 0
            require(start >= 0) { "续搜章节已变化，请重新搜索" }
            scanned = start
            for (chapter in available.drop(start)) {
                currentCoroutineContext().ensureActive()
                scanChapter(chapter.index, emit)
                scanned++
                emit(result())
                if (hits.size > BookSearchQuery.MAX_HITS) break
            }
            require(contents.isCurrent(snapshot) && currentRules() == rulesKey) { "正文或替换规则已变化，请重新搜索" }
            emit(result(finished = true))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            emit(result(finished = true, error = error.message ?: "搜索中断，请重试"))
        }
    }

    private suspend fun scanChapter(index: Int, emit: suspend (BookSearchResult) -> Unit) {
        val buffer = VisibleSearchBuffer()
        val cursor = query.continuation?.takeIf { it.chapterIndex == index }
        val resume = cursor?.offset ?: 0
        val offset = ((cursor?.readOffset ?: resume) - VALIDATE_CONTEXT).coerceAtLeast(0)
        contents.read(snapshot, index, offset).takeWhile { hits.size <= BookSearchQuery.MAX_HITS }.collect { raw ->
            val (content, prefix) = buffer.join(visible(raw))
            var cursor = content.text.indexOf(query.text, ignoreCase = !query.matchCase)
            while (cursor >= 0 && hits.size <= BookSearchQuery.MAX_HITS) {
                currentCoroutineContext().ensureActive()
                val end = cursor + query.text.length
                if (end > prefix && content.windowOffset + cursor >= resume) {
                    hits += VisibleSearchBuffer.hit(content, cursor, end, rulesKey)
                    if (hits.size == 1 || hits.size % BATCH_SIZE == 0) emit(result())
                }
                cursor = content.text.indexOf(query.text, cursor + 1, ignoreCase = !query.matchCase)
            }
        }
    }

    suspend fun validate(hit: BookSearchHit): Boolean {
        val buffer = VisibleSearchBuffer()
        val offset = maxOf(0, (hit.locator.offsetInChapter ?: hit.locator.offset) - VALIDATE_CONTEXT)
        val found = contents.read(snapshot, hit.locator.chapterIndex, offset).map { raw ->
            val (content, _) = buffer.join(visible(raw))
            val base = content.canonicalStart + content.windowOffset
            val end = maxOf(hit.locator.endOffset ?: hit.locator.offset, hit.locator.offset + hit.locator.quote.length)
            when {
                base > hit.locator.offset -> false
                base + content.originalText.length < end -> null
                else -> matches(content, hit)
            }
        }.filterNotNull().firstOrNull() ?: false
        return found && contents.isCurrent(snapshot) && currentRules() == rulesKey
    }

    private suspend fun visible(raw: ChapterContent): ChapterContent {
        require(raw.body is ChapterBody.Text) { "本章不是可检索文字" }
        if (snapshot.isLocal) return raw.copy(applyReplacements = false, offsetMap = TextOffsetMap())
        require(
            !raw.applyReplacements || raw.chapterLength <= raw.originalText.length ||
                !replacements.hasContentRules(origin, bookName),
        ) {
            "本章过长，整章替换规则无法在分块模式下保真执行；请在替换规则中关闭本书规则后重试"
        }
        require(currentRules() == rulesKey) { "替换规则已变化，请重新搜索" }
        val mapped = if (raw.applyReplacements) {
            replacements.withMapping(raw.text, origin, bookName)
        } else {
            raw.text to
                TextOffsetMap()
        }
        val title = replacements(raw.chapter.title, origin, ApplyReplaceRulesUseCase.Target.Title, bookName)
        require(currentRules() == rulesKey) { "替换规则已变化，请重新搜索" }
        return raw.copy(chapter = raw.chapter.copy(title = title), text = mapped.first, offsetMap = mapped.second)
    }

    private suspend fun matches(content: ChapterContent, hit: BookSearchHit): Boolean {
        val anchor = hit.locator
        var cursor = content.text.indexOf(query.text)
        while (cursor >= 0) {
            currentCoroutineContext().ensureActive()
            val current = content.locatorAt(cursor, cursor + query.text.length)
            val identityMatches = current.revision == anchor.revision && current.sourceKey == anchor.sourceKey &&
                current.resource == anchor.resource && current.chapterUrl == anchor.chapterUrl
            val rangeMatches = current.offset == anchor.offset && current.endOffset == anchor.endOffset
            val quoteMatches = current.quote.startsWith(anchor.quote) && (
                anchor.quote.isNotEmpty() ||
                    (anchor.before.isNotEmpty() && current.before.endsWith(anchor.before))
                )
            val displayMatches = (
                hit.displayStartInChapter == null ||
                    hit.displayStartInChapter == content.windowOffset + cursor
                ) &&
                (
                    hit.displayEndInChapter == null ||
                        hit.displayEndInChapter == content.windowOffset + cursor + query.text.length
                    )
            if (identityMatches && rangeMatches && quoteMatches && displayMatches) return true
            cursor = content.text.indexOf(query.text, cursor + 1)
        }
        return false
    }

    private fun result(finished: Boolean = false, error: String? = null) = BookSearchResult(
        hits.take(BookSearchQuery.MAX_HITS),
        scanned,
        chapters.size,
        available.size,
        chapters.size - available.size,
        finished,
        hits.size > BookSearchQuery.MAX_HITS,
        error,
        nextCursor = hits.getOrNull(BookSearchQuery.MAX_HITS - 1)?.takeIf {
            hits.size > BookSearchQuery.MAX_HITS
        }?.let {
            query.cursor(
                identity,
                it.locator.chapterIndex,
                requireNotNull(it.displayStartInChapter) + 1,
                it.locator.offsetInChapter ?: it.locator.offset,
            )
        },
    )

    private companion object {
        const val BATCH_SIZE = 25
        const val VALIDATE_CONTEXT = 255L
    }
}
