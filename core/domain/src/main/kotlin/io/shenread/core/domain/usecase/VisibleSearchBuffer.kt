package io.shenread.core.domain.usecase

import io.shenread.core.model.book.*

/** Long chapters can cross raw windows only without whole-chapter replacements, as in the reader. */
internal class VisibleSearchBuffer {
    private var tail = ""
    private var previousEnd: Long? = null
    private var revision: String? = null

    fun join(content: ChapterContent): Pair<ChapterContent, Int> {
        require(revision == null || revision == content.revision) { "正文版本已变化，请重新搜索" }
        require(previousEnd == null || previousEnd == content.windowOffset) { "正文窗口不连续，请重新搜索" }
        val prefix = tail
        require(prefix.isEmpty() || content.offsetMap.stages.isEmpty()) { "分块替换无法保真搜索" }
        val joined = if (prefix.isEmpty()) {
            content
        } else {
            content.copy(
                text = prefix + content.text,
                originalText = prefix + content.originalText,
                windowOffset = content.windowOffset - prefix.length,
            )
        }
        revision = content.revision
        previousEnd = content.windowOffset + content.originalText.length
        var start = maxOf(0, joined.originalText.length - TAIL_LENGTH)
        if (start > 0 && Character.isLowSurrogate(joined.originalText[start]) &&
            Character.isHighSurrogate(joined.originalText[start - 1])
        ) {
            start--
        }
        tail = joined.originalText.substring(start)
        return joined to prefix.length
    }

    companion object {
        private const val TAIL_LENGTH = 256
        private const val EXCERPT_CONTEXT = 40
        fun hit(content: ChapterContent, start: Int, end: Int, rulesKey: String): BookSearchHit {
            val locator = content.locatorAt(start, end)
            val displayStart = content.windowOffset + start
            val displayEnd = content.windowOffset + end
            val from = maxOf(0, start - EXCERPT_CONTEXT)
            val to = minOf(content.text.length, end + EXCERPT_CONTEXT)
            return BookSearchHit(
                "${locator.revision}:${locator.chapterIndex}:${locator.offset}:${locator.endOffset}:$displayStart:$displayEnd",
                content.chapter.title, content.text.substring(from, to), start - from, end - from, locator, rulesKey,
                displayStart, displayEnd,
            )
        }
    }
}
