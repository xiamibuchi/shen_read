package io.shenread.core.model.book

/** 章节正文。 */
data class ChapterContent(
    val chapter: BookChapter,
    val text: String,
    /** 正文里是否含图片/多媒体，阅读器需要切换渲染方式。 */
    val hasImage: Boolean = false,
    val revision: String = "",
    val canonicalStart: Long = 0,
    val windowOffset: Long = 0,
    val chapterLength: Long = text.length.toLong(),
    val originalText: String = text,
    val offsetMap: TextOffsetMap = TextOffsetMap(),
    val isLocal: Boolean = false,
    val applyReplacements: Boolean = true,
    /** Non-text bodies never enter pagination, replacement or speech processing. */
    val body: ChapterBody = ChapterBody.Text(text),
    val sourceKey: String? = null,
)
