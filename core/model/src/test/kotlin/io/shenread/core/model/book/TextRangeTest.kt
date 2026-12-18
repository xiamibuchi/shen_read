package io.shenread.core.model.book

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 文本区间语义测试。
 *
 * 高亮与书签都依赖它，边界错一位就会出现「首字漏高亮」或「多高亮一个字」，
 * 这类问题肉眼很难发现，必须由测试守住。
 */
class TextRangeTest {

    @Test
    fun `range is half-open`() {
        val range = TextRange.of(0, 5)
        assertThat(range.length).isEqualTo(5)
        assertThat(range.contains(0)).isTrue()
        assertThat(range.contains(4)).isTrue()
        // 半开区间：结束位置本身不属于区间
        assertThat(range.contains(5)).isFalse()
        assertThat(range.asIntRange()).isEqualTo(0 until 5)
    }

    @Test
    fun `of normalises reversed input`() {
        assertThat(TextRange.of(5, 2)).isEqualTo(TextRange.of(2, 5))
    }

    @Test
    fun `negative offset is rejected`() {
        val error = runCatching { CharOffset(-1) }.exceptionOrNull()
        assertThat(error).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `end before start is rejected`() {
        val error = runCatching { TextRange(CharOffset(5), CharOffset(2)) }.exceptionOrNull()
        assertThat(error).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `intersect returns overlapping part`() {
        val a = TextRange.of(10, 20)
        val b = TextRange.of(15, 25)
        assertThat(a.intersect(b)).isEqualTo(TextRange.of(15, 20))
    }

    @Test
    fun `intersect returns null when disjoint`() {
        assertThat(TextRange.of(0, 5).intersect(TextRange.of(10, 15))).isNull()
        // 首尾相接不算重叠（半开区间）
        assertThat(TextRange.of(0, 5).intersect(TextRange.of(5, 10))).isNull()
    }

    @Test
    fun `empty range is recognised`() {
        assertThat(TextRange.of(3, 3).isEmpty).isTrue()
        assertThat(TextRange.of(3, 3).intersect(TextRange.of(0, 10))).isNull()
    }
}
