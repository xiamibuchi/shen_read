package io.shenread.core.lan

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.LanNoteCreate
import io.shenread.core.contracts.repository.LanNoteEdit
import io.shenread.core.contracts.repository.LanReadingNotes
import io.shenread.core.contracts.repository.LanReadingNotesRepository
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.contracts.repository.WebChapter
import io.shenread.core.contracts.repository.WebReadingRepository
import io.shenread.core.epub.EpubEngines
import io.shenread.core.epub.EpubSpeechChapter
import io.shenread.core.epub.EpubSpeechSpan
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.security.MessageDigest
import javax.inject.Inject

/** Coordinates are derived from current owned text; clients never submit executable markup or arbitrary locators. */
class LanReadingNotesService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notes: LanReadingNotesRepository,
    private val reading: WebReadingRepository,
    private val publications: LocalPublicationRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    suspend fun list(id: String, chapter: Int, revision: String): LanReadingNotes = withContext(io) {
        withTimeout(TIMEOUT) {
            val content = reading.read(id, chapter, 0)
            require(content.revision == revision) { "正文版本已变化，请重新打开图书" }
            val snapshot = notes.list(id, chapter, revision)
            if (content.format.startsWith("epub")) {
                epubNotes(content, snapshot)
            } else {
                snapshot.copy(
                    items = snapshot.items.map { item ->
                        val anchor = item.locator
                        val exists = content.chapters.any { it.index == item.chapter }
                        val same = anchor != null && (
                            if (content.format == "txt") {
                                anchor.revision == revision
                            } else {
                                item.chapter == chapter && webRevision(anchor) == revision
                            }
                            )
                        val offset = anchor?.offsetInChapter ?: item.offset
                        item.copy(
                            offset = if (same) offset else 0,
                            jumpable = exists && (same || item.jumpable),
                            exact = same,
                        )
                    },
                )
            }
        }
    }

    suspend fun create(request: LanNoteCreate) = withContext(io) {
        withTimeout(TIMEOUT) {
            require(request.kind in setOf("BOOKMARK", "HIGHLIGHT")) { "标记类型无效" }
            require(request.offset >= 0) { "请选择有效位置" }
            val content = reading.read(request.bookId, request.chapter, request.offset)
            require(content.revision == request.revision) { "正文版本已变化，请重新选择文字" }
            val windowEnd = content.windowStart + content.text.length
            val end = request.endOffset ?: (request.offset + QUOTE_LENGTH).coerceAtMost(windowEnd)
            require(end >= request.offset && end - request.offset <= MAX_SELECTION) { "选文最多 4000 字" }
            require(request.kind != "HIGHLIGHT" || end > request.offset) { "请先选择需要批注的文字" }
            val startInWindow = request.offset - content.windowStart
            val endInWindow = end - content.windowStart
            val length = content.text.length.toLong()
            require(startInWindow in 0..length && endInWindow in startInWindow..length) {
                "选择超出当前正文窗口，请重新选择"
            }
            val quote = content.text.substring(startInWindow.toInt(), endInWindow.toInt())
            require(request.quote == quote) { "选中文字已变化，请重新选择" }
            val locator = anchor(content, request.offset, end, quote)
            val created = notes.create(request.copy(endOffset = end), locator)
            created.copy(
                offset = request.offset,
                endOffset = if (request.kind == "HIGHLIGHT") end else null,
                jumpable = true,
                exact = true,
            )
        }
    }

    suspend fun update(request: LanNoteEdit) = notes.update(request)
    suspend fun delete(request: LanNoteEdit) = notes.delete(request)

    private fun anchor(content: WebChapter, start: Long, end: Long, quote: String): ReadingLocator {
        val title = content.chapters.firstOrNull { it.index == content.index }?.title.orEmpty()
        val span = content.spans.lastOrNull { it.start <= start }
        val epub = if (content.format.startsWith("epub")) {
            requireNotNull(span) { "此位置没有可靠的文字锚点" }
            require(start < span.end) { "请选择段落中的文字" }
            val crosses = end > span.end
            span.location.copy(
                cssSelector = if (crosses) "body" else span.location.cssSelector,
                highlight = quote,
                before = content.text.substring(maxOf(0, start.toInt() - CONTEXT_LENGTH), start.toInt()),
                after = content.text.substring(end.toInt(), minOf(content.text.length, end.toInt() + CONTEXT_LENGTH)),
                textOffset = if (crosses) null else start.toInt() - span.start,
            )
        } else {
            null
        }
        return ReadingLocator(
            content.revision, start, content.index,
            resource = if (epub == null) "txt" else "epub-v1", endOffset = end,
            offsetInChapter = if (epub == null) start else null, quote = quote, epub = epub, chapterTitle = title,
        )
    }

    private suspend fun epubNotes(content: WebChapter, snapshot: LanReadingNotes): LanReadingNotes {
        val epub = requireNotNull(publications.epub(BookId(content.book.id))) { "EPUB 已不存在" }
        require(epub.revision == content.revision) { "正文版本已变化，请重新打开图书" }
        val engine = EpubEngines.create(context)
        return engine.open(epub.path, prepareReading = false).use { session ->
            val spans = content.spans.map { EpubSpeechSpan(it.start, it.end, it.location) }
            val currentText = EpubSpeechChapter("", content.text, spans)
            snapshot.copy(
                items = snapshot.items.map { item ->
                    val anchor = item.locator
                    val location = anchor?.epub
                    val order = session.metadata.readingOrder
                    val index = location?.href?.let { LanSearchCoordinates.chapterIndex(it, order) }
                    val valid = anchor?.revision == content.revision && index != null
                    val offset = if (valid && index == content.index && location != null) {
                        LanSearchCoordinates.exactOffset(currentText, location)
                    } else {
                        null
                    }
                    item.copy(
                        chapter = index ?: -1,
                        offset = offset?.toLong() ?: 0,
                        endOffset = canonicalEpubEnd(currentText, location, offset, item.kind),
                        jumpable = valid,
                        exact = offset != null,
                    )
                },
            )
        }
    }

    private fun canonicalEpubEnd(
        content: EpubSpeechChapter,
        location: EpubLocation?,
        offset: Int?,
        kind: String,
    ): Long? {
        if (kind != "HIGHLIGHT" || offset == null) return null
        val quote = location?.highlight?.takeIf { it.isNotEmpty() } ?: return null
        val end = offset.toLong() + quote.length
        return end.takeIf {
            it <= content.text.length && content.text.regionMatches(offset, quote, 0, quote.length)
        }
    }

    private fun webRevision(anchor: ReadingLocator): String {
        val identity = listOf(anchor.revision, anchor.sourceKey, anchor.chapterUrl).joinToString("\u0000")
        return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val TIMEOUT = 25_000L
        const val MAX_SELECTION = 4000L
        const val QUOTE_LENGTH = 64L
        const val CONTEXT_LENGTH = 32
    }
}
