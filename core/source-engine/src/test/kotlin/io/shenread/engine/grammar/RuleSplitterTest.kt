package io.shenread.engine.grammar

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 规则切分器测试。
 *
 * 这些用例直接对应「书源作者会写出来的规则」，是兼容性的第一道防线。
 * 括号感知是最容易写错的地方：一旦 `a[href]` 被切开，整条书源静默失效。
 */
class RuleSplitterTest {

    @Test
    fun `plain rule has no operator`() {
        val result = RuleSplitter.split("div.post")
        assertThat(result.segments).containsExactly("div.post")
        assertThat(result.operator).isNull()
    }

    @Test
    fun `splits on and operator`() {
        val result = RuleSplitter.split("div.post&&a@href")
        assertThat(result.segments).containsExactly("div.post", "a@href").inOrder()
        assertThat(result.operator).isEqualTo("&&")
    }

    @Test
    fun `splits on or operator`() {
        val result = RuleSplitter.split(".fallback1||.fallback2")
        assertThat(result.segments).containsExactly(".fallback1", ".fallback2").inOrder()
        assertThat(result.operator).isEqualTo("||")
    }

    @Test
    fun `splits on cross operator`() {
        val result = RuleSplitter.split(".title%%a@href%%span.author")
        assertThat(result.segments).hasSize(3)
        assertThat(result.operator).isEqualTo("%%")
    }

    @Test
    fun `does not split inside css attribute selector`() {
        // a[href*="x"] 里的 && 不能被当成操作符
        val rule = """a[href*="x&&y"]&&span"""
        val result = RuleSplitter.split(rule)
        assertThat(result.segments).containsExactly("""a[href*="x&&y"]""", "span").inOrder()
    }

    @Test
    fun `does not split inside xpath predicate`() {
        val rule = """//div[@class="a" and @id="b"]&&//span"""
        val result = RuleSplitter.split(rule)
        assertThat(result.segments).hasSize(2)
        assertThat(result.segments[0]).isEqualTo("""//div[@class="a" and @id="b"]""")
    }

    @Test
    fun `does not split inside parentheses`() {
        val rule = """contains(text(),"a||b")&&span"""
        val result = RuleSplitter.split(rule)
        assertThat(result.segments).hasSize(2)
        assertThat(result.segments[0]).isEqualTo("""contains(text(),"a||b")""")
    }

    @Test
    fun `first operator wins when mixed`() {
        // 旧实现的 elementsType 只记首次匹配，混合写法按首个操作符切
        val result = RuleSplitter.split("a&&b||c")
        assertThat(result.operator).isEqualTo("&&")
        assertThat(result.segments).containsExactly("a", "b||c").inOrder()
    }

    @Test
    fun `escaped bracket does not open a group`() {
        val result = RuleSplitter.split("""a\[b&&c""")
        assertThat(result.operator).isEqualTo("&&")
    }

    @Test
    fun `splitChar respects nested brackets`() {
        val chain = RuleSplitter.splitChar("""div[data-x="a@b"]@href""", '@')
        assertThat(chain).containsExactly("""div[data-x="a@b"]""", "href").inOrder()
    }
}
