package io.shenread.feature.reader

import io.shenread.core.epub.EpubSpeechBooks
import io.shenread.core.model.book.ChapterContent
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun ReaderViewModel.novelReadingPage(content: ChapterContent, initialOffset: Int): NovelReadingPage {
    val paragraphs = withContext(Dispatchers.Default) { novelParagraphs(content.text) }
    fun adjacent(previous: Boolean): (suspend () -> NovelReadingPage)? {
        val (chapter, offset) = adjacentContinuousWindow(content, previous) ?: return null
        return {
            val loaded = loadContinuousWindow(chapter, offset)
            novelReadingPage(loaded, if (previous) loaded.text.lastIndex.coerceAtLeast(0) else 0)
        }
    }
    return NovelReadingPage(
        content.chapter.title,
        paragraphs,
        if (initialOffset >= content.text.lastIndex) paragraphs.lastOrNull()?.offset ?: 0 else initialOffset,
        { resumeNovelReading(content, it) },
        previous = adjacent(true),
        next = adjacent(false),
    )
}

internal suspend fun EpubReaderViewModel.novelReadingPage(
    ready: EpubReaderState.Ready,
    index: Int,
    entry: EpubLocation?,
    fromEnd: Boolean = false,
): NovelReadingPage {
    val lease = checkNotNull(EpubSpeechBooks.acquire(ready.original.path, ready.original.revision))
    val chapter = lease.use { it.chapter(index) }
    val paragraphs = withContext(Dispatchers.Default) {
        chapter.spans.mapNotNull { span ->
            val original = chapter.text.substring(span.start, span.end)
            original.takeIf(String::isNotBlank)?.let { NovelParagraph(span.start, it) }
        }
    }
    val initial = when {
        fromEnd -> paragraphs.lastOrNull()?.offset ?: 0

        entry == null -> 0

        else -> try {
            chapter.offsetOf(entry)
        } catch (_: IllegalArgumentException) {
            ((entry.progression ?: 0.0) * chapter.text.length).toInt().coerceIn(0, chapter.text.length)
        }
    }
    return NovelReadingPage(
        chapter.title,
        paragraphs,
        initial,
        resume = { offset ->
            if (chapter.spans.isNotEmpty()) {
                val location = entry?.takeIf { offset == initial } ?: chapter.locationAt(offset)
                resumeNovelReading(ready, location)
            }
        },
        previous = if (index > 0) {
            { novelReadingPage(ready, index - 1, null, fromEnd = true) }
        } else {
            null
        },
        next = if (index + 1 < ready.session.metadata.readingOrder.size) {
            { novelReadingPage(ready, index + 1, null) }
        } else {
            null
        },
    )
}
