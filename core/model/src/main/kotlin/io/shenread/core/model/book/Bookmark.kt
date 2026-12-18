package io.shenread.core.model.book

/**
 * 书签。
 *
 * 位置用 [TextAnchor]（字符偏移）而不是页码 —— 页码会随字号/行距/屏幕变化而漂移。
 */
data class Bookmark(
    val id: Long,
    val bookId: BookId,
    val chapterIndex: Int,
    val chapterTitle: String,
    /** 章节内字符偏移，渲染时换算成页码。 */
    val charOffset: Int,
    val note: String?,
    val createdAt: Long,
    val locator: ReadingLocator? = null,
) {
    companion object {
        const val MAX_NOTE_LENGTH = 4000
    }
}
