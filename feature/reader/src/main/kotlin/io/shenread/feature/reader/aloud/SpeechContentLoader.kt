package io.shenread.feature.reader.aloud

import android.content.Context
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.domain.usecase.LoadChapterUseCase
import io.shenread.core.epub.EpubEngines
import io.shenread.core.epub.EpubSpeechBook
import io.shenread.core.epub.EpubSpeechBooks
import io.shenread.core.model.book.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.Closeable

class SpeechDocument(
    val content: ChapterContent,
    val resumeOffset: Long? = null,
    val paragraphAt: (Int) -> EpubLocation? = { null },
    private val paragraphOffsets: List<Int>? = null,
    private val anchor: (Int, Int?) -> ReadingLocator = { start, end -> content.locatorAt(start, end) },
) {
    val chapter get() = content.chapter
    val text get() = content.text
    val originalText get() = content.originalText
    val windowOffset get() = content.windowOffset
    val offsetMap get() = content.offsetMap
    val chapterLength get() = content.chapterLength
    val paragraphStarts: List<Int> by lazy {
        paragraphOffsets ?: buildList {
            var start = 0
            while (start < text.length) {
                val end = text.indexOf('\n', start).takeIf { it >= 0 } ?: text.length
                (start until end).firstOrNull { !text[it].isWhitespace() }?.let(::add)
                start = end + 1
            }
        }
    }
    fun locatorAt(start: Int, end: Int? = null) = anchor(start, end)
}

interface SpeechContentLoader : Closeable {
    suspend fun load(id: BookId, chapter: Int, offset: Long, initial: EpubLocation?): SpeechDocument
    suspend fun chapterCount(id: BookId): Int
}

class TextSpeechContentLoader(private val chapters: LoadChapterUseCase) : SpeechContentLoader {
    override suspend fun load(id: BookId, chapter: Int, offset: Long, initial: EpubLocation?): SpeechDocument {
        val content = chapters(id, chapter, offset).getOrThrow()
        require(content.body is ChapterBody.Text) { "此章节没有可朗读的文字" }
        return SpeechDocument(content)
    }
    override suspend fun chapterCount(id: BookId): Int = chapters.observeChapters(id).first().size
    override fun close() = Unit
}

/** Retains the open EPUB container while audio owns it, without retaining its navigator or WebViews. */
class ReaderSpeechContentLoader(
    private val context: Context,
    chapters: LoadChapterUseCase,
    private val publications: LocalPublicationRepository,
) : SpeechContentLoader {
    private val text = TextSpeechContentLoader(chapters)
    private var bookId: BookId? = null
    private var revision = ""
    private var epub: EpubSpeechBook.Lease? = null

    private suspend fun source(id: BookId): EpubSpeechBook.Lease? {
        if (id == bookId) return epub
        val original = publications.epub(id)
        var pending: EpubSpeechBook.Lease? = null
        val opened = try {
            if (original != null) {
                withContext(Dispatchers.IO) {
                    pending = EpubSpeechBooks.acquire(original.path, original.revision) ?: run {
                        val session = EpubEngines.create(context).open(original.path, revision = original.revision)
                        try {
                            requireNotNull(EpubSpeechBooks.acquire(original.path, original.revision))
                        } finally {
                            session.close()
                        }
                    }
                }
            }
            pending.also { pending = null }
        } finally {
            pending?.close()
        }
        epub?.close()
        epub = opened
        revision = original?.revision.orEmpty()
        bookId = id
        return opened
    }

    override suspend fun load(id: BookId, chapter: Int, offset: Long, initial: EpubLocation?): SpeechDocument {
        val source = source(id) ?: return text.load(id, chapter, offset, initial)
        val spoken = source.chapter(chapter)
        val content =
            ChapterContent(
                BookChapter(id, chapter, spoken.title),
                spoken.text,
                revision = revision,
                applyReplacements = false,
            )
        val resume = initial?.let(spoken::offsetOf)?.toLong()
        return SpeechDocument(content, resume, spoken::paragraphAt, spoken.spans.map { it.start }) { start, end ->
            val location = spoken.locationAt(start, end)
            ReadingLocator(
                revision, start.toLong(), chapter, resource = "epub-v1", epub = location,
                offsetInChapter = start.toLong(),
                quote = spoken.text.substring(
                    start,
                    minOf(
                        spoken.text.length,
                        start + SPEECH_EXCERPT_CHARS,
                    ),
                ),
                chapterTitle = spoken.title, chapterUrl = location.href,
            )
        }
    }

    override suspend fun chapterCount(id: BookId): Int = source(id)?.chapterCount ?: text.chapterCount(id)
    override fun close() {
        epub?.close()
        epub = null
        bookId = null
        revision = ""
    }

    private companion object {
        const val SPEECH_EXCERPT_CHARS = 120
    }
}
