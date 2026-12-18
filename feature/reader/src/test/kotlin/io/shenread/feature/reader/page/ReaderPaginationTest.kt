package io.shenread.feature.reader.page

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 分页算法单测。
 *
 * [ReaderPagination] 之所以能这样测，是因为它只依赖 [PageableLayout] 抽象，
 * 不依赖 StaticLayout / Android。自绘排版最容易出回归的就是分页，
 * 而这种回归肉眼很难发现（只有某几页内容缺失），必须由测试守住。
 */
class ReaderPaginationTest {

    /** 等行高的假布局：每行 20px，每行 10 个字符。 */
    private class FixedLayout(
        override val lineCount: Int,
        private val lineHeight: Int,
        private val charsPerLine: Int,
    ) : PageableLayout {
        override fun lineTop(line: Int): Int = line * lineHeight
        override fun lineBottom(line: Int): Int = (line + 1) * lineHeight
        override fun lineStartOffset(line: Int): Int = line * charsPerLine
        override fun lineEndOffset(line: Int): Int = (line + 1) * charsPerLine
    }

    @Test
    fun `returns empty when text or height is invalid`() {
        val layout = FixedLayout(lineCount = 10, lineHeight = 20, charsPerLine = 10)

        assertThat(ReaderPagination.paginate(layout, textLength = 0, availableHeight = 100))
            .isEmpty()
        assertThat(ReaderPagination.paginate(layout, textLength = 100, availableHeight = 0))
            .isEmpty()
    }

    @Test
    fun `packs exactly as many lines as fit`() {
        // 10 行 * 20px = 200px，可用 100px => 每页 5 行
        val layout = FixedLayout(lineCount = 10, lineHeight = 20, charsPerLine = 10)

        val pages = ReaderPagination.paginate(layout, textLength = 100, availableHeight = 100)

        assertThat(pages).hasSize(2)
        assertThat(pages[0]).isEqualTo(0 until 50)
        assertThat(pages[1]).isEqualTo(50 until 100)
    }

    @Test
    fun `covers the whole text without gaps or overlaps`() {
        val layout = FixedLayout(lineCount = 37, lineHeight = 22, charsPerLine = 13)
        val textLength = 37 * 13

        val pages = ReaderPagination.paginate(layout, textLength, availableHeight = 110)

        var expectedNext = 0
        pages.forEach { range ->
            assertThat(range.first).isEqualTo(expectedNext)
            expectedNext = range.last + 1
        }
        assertThat(expectedNext).isEqualTo(textLength)
    }

    @Test
    fun `single line taller than page still advances`() {
        // 每行 200px，可用高度只有 50px —— 单行放不下，但绝不能死循环
        val layout = FixedLayout(lineCount = 3, lineHeight = 200, charsPerLine = 10)

        val pages = ReaderPagination.paginate(layout, textLength = 30, availableHeight = 50)

        assertThat(pages).hasSize(3)
        assertThat(pages.map { it.first }).containsExactly(0, 10, 20).inOrder()
    }

    @Test
    fun `clamps end offset to text length`() {
        // 布局报告的末行结束位置超出实际文本长度（排版测量误差时可能发生）
        val layout = FixedLayout(lineCount = 2, lineHeight = 20, charsPerLine = 10)

        val pages = ReaderPagination.paginate(layout, textLength = 15, availableHeight = 40)

        assertThat(pages).hasSize(1)
        assertThat(pages[0].last).isEqualTo(14)
    }
}
