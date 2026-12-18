package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation

/** Shared whitespace and bounded-window semantics for original and prepared-resource searches. */
internal class EpubSearchText(
    var location: EpubLocation,
    private val matcher: BoundedEpubMatcher,
    private val onMatch: suspend (BoundedEpubMatcher.Match) -> Boolean,
) {
    var selector = "body"
    var sourcePart: Int? = null
    private val text = StringBuilder(WINDOW_SIZE)
    private var separator = true
    private var whitespace = true

    suspend fun append(value: String): Boolean {
        for (character in value) {
            val space = character.isWhitespace()
            if (!space || !whitespace) text.append(if (space) ' ' else character)
            whitespace = space
            if (text.length >= WINDOW_SIZE && !flush(boundary = false)) return false
        }
        return true
    }

    suspend fun flush(boundary: Boolean): Boolean {
        if (text.isNotEmpty()) {
            val chunk = if (boundary) text.toString().trimEnd() else text.toString()
            val accepted = chunk.isEmpty() ||
                matcher.accept(chunk, location.copy(cssSelector = selector), separator, sourcePart, onMatch)
            text.clear()
            separator = false
            if (!accepted) return false
        }
        if (boundary) {
            separator = true
            whitespace = true
        }
        return true
    }

    private companion object {
        const val WINDOW_SIZE = 4096
    }
}
