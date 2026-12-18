package io.shenread.core.model.book

/** An immutable editing snapshot. Keys identify source ranges, never a text search result. */
data class BookCorrection(
    val bookId: BookId,
    val revision: String,
    val resource: String,
    val title: String,
    val parts: List<CorrectionPart>,
    val resume: ReadingLocator,
)

data class CorrectionPart(val key: String, val text: String)

/** UTF-16 replacement, also used to move reading positions and annotations. */
data class CorrectionChange(val start: Long, val end: Long, val text: String) {
    fun move(offset: Long): Long = when {
        offset <= start -> offset
        offset >= end -> offset + text.length - (end - start)
        else -> start + minOf(offset - start, text.length.toLong())
    }

    companion object {
        fun between(old: String, new: String, base: Long = 0): CorrectionChange {
            var start = old.commonPrefixWith(new).length
            if (start > 0 && start < old.length && old[start].isLowSurrogate()) start--
            var tail = old.substring(start).commonSuffixWith(new.substring(start)).length
            if (tail > 0 && old[old.length - tail].isLowSurrogate()) tail--
            return CorrectionChange(base + start, base + old.length - tail, new.substring(start, new.length - tail))
        }
    }
}
