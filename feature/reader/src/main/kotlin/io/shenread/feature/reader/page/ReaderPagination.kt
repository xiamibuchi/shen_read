package io.shenread.feature.reader.page

/**
 * 分页算法依赖的只读布局视图。
 *
 * 抽这一层是为了让分页逻辑成为**纯函数**，可以脱离 Android 在 JVM 单测里验证。
 * 否则分页只能靠人眼看效果，属于最难回归的一类缺陷。
 */
interface PageableLayout {
    val lineCount: Int
    fun lineTop(line: Int): Int
    fun lineBottom(line: Int): Int
    fun lineStartOffset(line: Int): Int
    fun lineEndOffset(line: Int): Int
}

/**
 * 按可用高度把整章正文切成若干页，返回每页覆盖的字符区间。
 *
 * 算法是「逐行累加」而非二分：行高可能因行内样式不同而不一致
 * （图片行、标题行更高），线性扫描才不会把高行挤到页外。
 */
object ReaderPagination {

    fun paginate(layout: PageableLayout, textLength: Int, availableHeight: Int): List<IntRange> {
        if (textLength <= 0 || availableHeight <= 0 || layout.lineCount <= 0) {
            return emptyList()
        }

        val pages = ArrayList<IntRange>()
        var startLine = 0

        while (startLine < layout.lineCount) {
            val pageTop = layout.lineTop(startLine)
            var endLine = startLine

            // 继续纳入下一行，前提是它的底部仍在可用高度内
            while (endLine + 1 < layout.lineCount &&
                layout.lineBottom(endLine + 1) - pageTop <= availableHeight
            ) {
                endLine++
            }

            val startOffset = layout.lineStartOffset(startLine)
            val endOffset = layout.lineEndOffset(endLine).coerceIn(startOffset, textLength)
            if (endOffset > startOffset) {
                pages += startOffset until endOffset
            }

            // 即使单行就超出可用高度，也要前进，避免死循环
            startLine = endLine + 1
        }

        return pages
    }
}
