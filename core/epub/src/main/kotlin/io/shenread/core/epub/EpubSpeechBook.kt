@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.content.Content
import org.readium.r2.shared.publication.services.content.iterators.HtmlResourceContentIterator
import org.readium.r2.shared.util.getOrElse
import java.io.Closeable

private const val SPEECH_QUOTE_CHARS = 64
private const val SPEECH_CONTEXT_CHARS = 32

/** Closures capture only publication data, never the reading session or its UI. */
internal fun createEpubSpeechBook(
    publication: Publication,
    original: Publication,
    chunks: EpubChunkBook?,
    metadata: io.shenread.core.model.book.EpubMetadata,
): EpubSpeechBook = EpubSpeechBook(publication, metadata, { chunks?.original(it) ?: it }) {
    publication.close()
    if (original !== publication) original.close()
    chunks?.let { CoroutineScope(Dispatchers.IO).launch { it.release() } }
}

data class EpubSpeechSpan(val start: Int, val end: Int, val location: EpubLocation)

/** Plain speech text keeps its original DOM anchors; it is never written back as TXT progress. */
data class EpubSpeechChapter(val title: String, val text: String, val spans: List<EpubSpeechSpan>) {
    /** Full text range for decoration; independent of the moving word used to save progress. */
    fun paragraphAt(offset: Int): EpubLocation? =
        (spans.lastOrNull { it.start <= offset } ?: spans.firstOrNull())?.location

    fun locationAt(offset: Int, end: Int? = null): EpubLocation {
        val at = offset.coerceIn(0, text.length)
        val span = spans.lastOrNull { it.start <= at } ?: spans.first()
        val quoteEnd = minOf(span.end, end ?: (at + SPEECH_QUOTE_CHARS)).coerceAtLeast(at.coerceAtMost(span.end))
        val start = at.coerceIn(span.start, span.end)
        return span.location.copy(
            highlight = text.substring(start, quoteEnd),
            before = text.substring(maxOf(span.start, start - SPEECH_CONTEXT_CHARS), start),
            after = text.substring(quoteEnd, minOf(span.end, quoteEnd + SPEECH_CONTEXT_CHARS)),
            textOffset = start - span.start,
        )
    }

    fun offsetOf(location: EpubLocation): Int {
        if (spans.isEmpty()) return 0
        val selector = location.cssSelector?.let(::speechSelector)
        val matched = spans.filter { span ->
            selector != null && span.location.cssSelector?.let(::speechSelector)
                ?.let { selector == it || selector.startsWith("$it>") } == true
        }
        if (matched.size == 1 && location.textOffset != null) {
            val span = matched.single()
            return span.start + location.textOffset!!.coerceIn(0, span.end - span.start)
        }
        require(location.textOffset == null || matched.isNotEmpty()) { "无法准确定位选中文字，请重新选择后朗读" }
        val candidates = matched.ifEmpty { spans }
        val quote = location.highlight?.takeIf { it.isNotBlank() }
        if (quote != null) {
            val hits = mutableListOf<Int>()
            for (span in candidates) {
                var at = text.indexOf(quote, span.start)
                while (at >= span.start && at + quote.length <= span.end) {
                    hits += at
                    at = text.indexOf(quote, at + 1)
                }
            }
            hits.maxByOrNull { at ->
                val before = location.before.orEmpty()
                val after = location.after.orEmpty()
                val left = text.substring(maxOf(0, at - before.length), at)
                val right = text.substring(at + quote.length, minOf(text.length, at + quote.length + after.length))
                left.reversed().commonPrefixWith(before.reversed()).length + right.commonPrefixWith(after).length
            }?.let { return it }
        }
        if (matched.isNotEmpty()) return matched.first().start
        require(location.textOffset == null) { "无法准确定位选中文字，请重新选择后朗读" }
        return ((location.progression ?: 0.0) * text.length).toInt().coerceIn(0, text.length)
    }
}

/** A leased publication, with only the most recently spoken chapter retained. No Android views. */
class EpubSpeechBook internal constructor(
    private val publication: Publication,
    private val metadata: io.shenread.core.model.book.EpubMetadata,
    private val originalLocation: (EpubLocation) -> EpubLocation,
    private val dispose: () -> Unit,
) {
    private var holders = 1
    private val lock = Mutex()
    private var cached: Pair<Int, EpubSpeechChapter>? = null
    val chapterCount: Int get() = metadata.readingOrder.size

    @Synchronized internal fun acquire(): Lease? {
        if (holders == 0) return null
        holders++
        return Lease(this)
    }

    @Synchronized internal fun release() {
        check(holders > 0)
        holders--
        if (holders == 0) {
            cached = null
            dispose()
        }
    }

    private suspend fun chapter(index: Int): EpubSpeechChapter = withContext(Dispatchers.IO) {
        lock.withLock {
            cached?.takeIf { it.first == index }?.second ?: read(index).also { cached = index to it }
        }
    }

    private suspend fun read(index: Int): EpubSpeechChapter {
        val chapter = metadata.readingOrder.getOrNull(index) ?: error("已到目录边界")
        val text = StringBuilder()
        val spans = mutableListOf<EpubSpeechSpan>()
        publication.readingOrder.forEachIndexed { resourceIndex, link ->
            currentCoroutineContext().ensureActive()
            val locator = publication.locatorFromLink(link) ?: return@forEachIndexed
            if (originalLocation(locator.toApp()).href.substringBefore('#') !=
                chapter.href.substringBefore('#')
            ) {
                return@forEachIndexed
            }
            val resource = publication.get(link) ?: return@forEachIndexed
            try {
                require(resource.length().getOrElse { MAX_RESOURCE_BYTES + 1 } <= MAX_RESOURCE_BYTES) {
                    "本章正文过大，暂时无法安全听书，请切换到其他章节"
                }
                val iterator = HtmlResourceContentIterator.Factory().create(
                    publication.manifest,
                    publication,
                    resourceIndex,
                    resource,
                    locator.mediaType,
                    locator,
                ) ?: return@forEachIndexed
                while (iterator.hasNext()) {
                    currentCoroutineContext().ensureActive()
                    val element = iterator.next() as? Content.TextElement
                    if (element != null && element.text.isNotBlank()) {
                        require(text.length.toLong() + element.text.length + 1 <= MAX_TEXT_CHARS) { "本章文字过长，暂时无法安全听书" }
                        if (text.isNotEmpty()) text.append('\n')
                        val start = text.length
                        text.append(element.text)
                        spans += EpubSpeechSpan(
                            start,
                            text.length,
                            originalLocation(element.locator.toApp()).copy(
                                highlight = element.text,
                                before = null,
                                after = null,
                                textOffset = 0,
                            ),
                        )
                    }
                }
            } finally {
                resource.close()
            }
        }
        return EpubSpeechChapter(chapter.title ?: "第 ${index + 1} 节", text.toString(), spans)
    }

    class Lease internal constructor(private val book: EpubSpeechBook) : Closeable {
        private var closed = false
        val chapterCount get() = book.chapterCount
        suspend fun chapter(index: Int): EpubSpeechChapter {
            check(!closed)
            val reading = requireNotNull(book.acquire())
            try {
                return book.chapter(index)
            } finally {
                reading.close()
            }
        }
        override fun close() {
            if (!closed) {
                closed = true
                book.release()
            }
        }
    }

    private companion object {
        const val MAX_RESOURCE_BYTES = 16L * 1024 * 1024
        const val MAX_TEXT_CHARS = 2 * 1024 * 1024
    }
}

private fun speechSelector(value: String): String = EpubChunkSelectors.normalize(value).replace(Regex("\\s*>\\s*"), ">")

/** Weak entries never keep books alive. Only a reader or speech lease owns the publication. */
object EpubSpeechBooks {
    private val books = mutableMapOf<String, java.lang.ref.WeakReference<EpubSpeechBook>>()
    private fun key(path: String, revision: String) = "$path\u0000$revision"

    @Synchronized internal fun register(path: String, revision: String, book: EpubSpeechBook) {
        books.entries.removeAll { it.value.get() == null }
        books[key(path, revision)] = java.lang.ref.WeakReference(book)
    }

    @Synchronized fun acquire(path: String, revision: String): EpubSpeechBook.Lease? = books[
        key(
            path,
            revision,
        ),
    ]?.get()?.acquire()
}
