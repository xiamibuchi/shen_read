package io.shenread.core.epub

import io.shenread.core.model.book.BookSearchQuery
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Literal UTF-16 search over SDK text elements; never retains a chapter-sized concatenation. */
internal class BoundedEpubMatcher(private val query: BookSearchQuery) {
    private var tail = ""
    private var anchors = emptyList<Anchor>()
    private val seen = mutableSetOf<List<String?>>()
    private var sequence = 0L

    suspend fun accept(
        text: String,
        location: EpubLocation,
        separateFromPrevious: Boolean = true,
        sourcePart: Int? = null,
        onMatch: suspend (Match) -> Boolean,
    ): Boolean {
        var offset = 0
        do {
            currentCoroutineContext().ensureActive()
            val end = minOf(text.length, offset + WINDOW_SIZE)
            val separator = if (separateFromPrevious && offset == 0 && tail.isNotEmpty()) "\n" else ""
            val prefixLength = tail.length
            val window = tail + separator + text.substring(offset, end)
            val windowAnchors = anchors + Anchor(prefixLength + separator.length, location, sourcePart)
            if (!scan(window, prefixLength, windowAnchors, onMatch)) return false
            rememberTail(window, windowAnchors)
            offset = end
        } while (offset < text.length)
        return true
    }

    private suspend fun scan(
        window: String,
        prefixLength: Int,
        windowAnchors: List<Anchor>,
        onMatch: suspend (Match) -> Boolean,
    ): Boolean {
        var cursor = 0
        while (cursor <= window.length - query.text.length) {
            currentCoroutineContext().ensureActive()
            val start = window.indexOf(query.text, cursor, ignoreCase = !query.matchCase)
            if (start < 0) return true
            val end = start + query.text.length
            cursor = end
            if (end <= prefixLength) continue
            val anchor = windowAnchors.lastOrNull { it.offset <= start } ?: windowAnchors.first()
            val endAnchor = windowAnchors.lastOrNull { it.offset < end } ?: anchor
            val crossesElements = anchor.location.cssSelector != endAnchor.location.cssSelector
            val crossesParts = anchor.sourcePart != null && endAnchor.sourcePart != anchor.sourcePart
            val before = window.substring(maxOf(0, start - CONTEXT_LENGTH), start)
            val quote = window.substring(start, end)
            val after = window.substring(end, minOf(window.length, end + CONTEXT_LENGTH))
            val navigationQuote = if (crossesParts) {
                val boundary = windowAnchors.first { it.offset > start && it.sourcePart != anchor.sourcePart }.offset
                window.substring(start, minOf(end, boundary)).trimEnd().ifEmpty { quote }
            } else {
                quote
            }
            val target = anchor.location.copy(
                cssSelector = if (crossesElements && !crossesParts) "body" else anchor.location.cssSelector,
                before = before,
                highlight = navigationQuote,
                after = if (crossesParts) null else after,
            )
            // Identical bounded anchors cannot distinguish repeated text in the same DOM element.
            val key = listOf(target.href, target.cssSelector, before, quote, after)
            if (seen.add(key) && !onMatch(Match(sequence++, before + quote + after, before.length, target, quote))) {
                return false
            }
        }
        return true
    }

    private fun rememberTail(window: String, windowAnchors: List<Anchor>) {
        val start = maxOf(0, window.length - CONTEXT_LENGTH - query.text.length + 1)
        tail = window.substring(start)
        val first = windowAnchors.lastOrNull { it.offset <= start } ?: windowAnchors.first()
        anchors = listOf(first.copy(offset = 0)) + windowAnchors
            .filter { it.offset > start }
            .map { it.copy(offset = it.offset - start) }
    }

    data class Match(
        val sequence: Long,
        val excerpt: String,
        val matchStart: Int,
        val location: EpubLocation,
        val quote: String = location.highlight.orEmpty(),
    )
    private data class Anchor(val offset: Int, val location: EpubLocation, val sourcePart: Int?)

    companion object {
        const val CONTEXT_LENGTH = 48
        private const val WINDOW_SIZE = 4096
    }
}
