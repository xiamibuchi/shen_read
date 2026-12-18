package io.shenread.core.model.book

/**
 * 高亮 / 划线。
 *
 * `colorIndex` 而不是直接存 ARGB：颜色跟随主题变化（夜间模式的黄色需要降饱和），
 * 存索引让渲染层按当前主题映射，用户选的是「第 3 种标记色」而不是某个具体色值。
 */
data class Highlight(
    val id: Long = 0,
    val bookId: BookId,
    val chapterIndex: Int,
    val range: TextRange,
    val colorIndex: Int = 0,
    val note: String? = null,
    val createdAt: Long = 0,
    val locator: ReadingLocator? = null,
)
