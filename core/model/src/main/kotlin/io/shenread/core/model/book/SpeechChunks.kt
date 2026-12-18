package io.shenread.core.model.book

data class SpeechChunk(val text: String, val start: Int, val end: Int)

/** Sentence-sized utterances with a strict engine limit; never split a UTF-16 surrogate pair. */
object SpeechChunks {
    fun split(text: String, start: Int = 0, maxLength: Int = 2000): List<SpeechChunk> {
        require(maxLength >= 2)
        val result = mutableListOf<SpeechChunk>()
        var cursor = start.coerceIn(0, text.length)
        while (cursor < text.length) {
            val begin = cursor
            val limit = minOf(text.length, begin + maxLength)
            var end = begin
            while (end < limit) {
                val c = text[end++]
                if (c in "。！？!?；;\n") break
            }
            if (end < text.length && end > begin && Character.isHighSurrogate(text[end - 1]) &&
                Character.isLowSurrogate(text[end])
            ) {
                end--
            }
            if (end == begin) end = minOf(text.length, begin + 2)
            val chunk = text.substring(begin, end)
            if (chunk.isNotBlank()) result += SpeechChunk(chunk, begin, end)
            cursor = end
        }
        return result
    }
}

private const val QUOTE_LENGTH = 64
private const val CONTEXT_LENGTH = 24

fun ChapterContent.locatorAt(display: Int, end: Int? = null): ReadingLocator {
    val start = offsetMap.toOriginal(display).coerceIn(0, originalText.length)
    val base = canonicalStart + windowOffset
    val quoteEnd = minOf(originalText.length, start + QUOTE_LENGTH)
    val originalEnd = end?.let { offsetMap.toOriginal(it, true).coerceIn(0, originalText.length) }
    return ReadingLocator(
        revision, base + start, chapter.index,
        resource = if (isLocal) "txt" else "chapter:${chapter.index}",
        endOffset = end?.let { base + offsetMap.toOriginal(it, true) },
        quote = originalText.substring(start, quoteEnd),
        before = originalText.substring(maxOf(0, start - CONTEXT_LENGTH), start),
        after = originalText.substring(quoteEnd, minOf(originalText.length, quoteEnd + CONTEXT_LENGTH)),
        offsetInChapter = windowOffset + start,
        endQuote = originalEnd?.let {
            originalText.substring(it, minOf(originalText.length, it + QUOTE_LENGTH))
        }.orEmpty(),
        endBefore = originalEnd?.let { originalText.substring(maxOf(0, it - CONTEXT_LENGTH), it) }.orEmpty(),
        endAfter = originalEnd?.let {
            originalText.substring(
                minOf(originalText.length, it + QUOTE_LENGTH),
                minOf(
                    originalText.length,
                    it + QUOTE_LENGTH + CONTEXT_LENGTH,
                ),
            )
        }.orEmpty(),
        chapterTitle = chapter.title,
        chapterUrl = chapter.url,
        sourceKey = sourceKey,
    )
}
