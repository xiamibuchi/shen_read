package io.shenread.feature.reader

import io.shenread.core.model.book.BookSearchHit
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.book.ChapterContent

private const val SEARCH_WINDOW_CONTEXT = 128
private const val SEARCH_WINDOW_EXTENSION = 256

/** Complete a boundary-spanning TXT hit without loading the rest of its chapter. */
internal suspend fun completeBookSearchWindow(
    content: ChapterContent,
    hit: BookSearchHit?,
    load: suspend (Long) -> ChapterContent?,
): ChapterContent {
    if (hit == null || !content.isUnmodifiedLocalText()) return content
    val anchor = hit.locator
    val start = content.canonicalStart + content.windowOffset
    val end = start + content.originalText.length
    val matchEnd = anchor.endOffset ?: return content
    val sameHit = anchor.resource == "txt" && anchor.chapterIndex == content.chapter.index &&
        anchor.revision == content.revision && anchor.sourceKey == content.sourceKey
    if (!sameHit || anchor.offset !in start until end || matchEnd <= end) return content
    val required = matchEnd - end
    require(required <= SEARCH_WINDOW_EXTENSION && matchEnd <= content.canonicalStart + content.chapterLength) {
        "搜索结果范围已变化，请重新搜索"
    }
    val nextOffset = content.windowOffset + content.originalText.length
    val next = requireNotNull(load(nextOffset)) { "下一段正文不可读取，请重新搜索" }
    require(next.continues(content, nextOffset) && next.originalText.length >= required) {
        "正文窗口已变化，请重新搜索"
    }
    var length = minOf(next.originalText.length, (required + SEARCH_WINDOW_CONTEXT).toInt(), SEARCH_WINDOW_EXTENSION)
    // Context may stop before an emoji; the matched range itself is always retained.
    if (length > required && length < next.originalText.length &&
        Character.isHighSurrogate(next.originalText[length - 1]) &&
        Character.isLowSurrogate(next.originalText[length])
    ) {
        length--
    }
    val text = content.originalText + next.originalText.take(length)
    return content.copy(text = text, originalText = text, body = ChapterBody.Text(text))
}

private fun ChapterContent.isUnmodifiedLocalText(): Boolean =
    isLocal && body is ChapterBody.Text && offsetMap.stages.isEmpty() && text == originalText

private fun ChapterContent.continues(previous: ChapterContent, offset: Long): Boolean {
    val sameDocument = revision == previous.revision && sourceKey == previous.sourceKey &&
        canonicalStart == previous.canonicalStart && chapterLength == previous.chapterLength
    val sameChapter = chapter.bookId == previous.chapter.bookId && chapter.index == previous.chapter.index &&
        chapter.url == previous.chapter.url
    return sameDocument && sameChapter && windowOffset == offset && isUnmodifiedLocalText()
}
