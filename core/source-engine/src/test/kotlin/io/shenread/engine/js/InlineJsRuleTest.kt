package io.shenread.engine.js

import com.google.common.truth.Truth.assertThat
import io.shenread.engine.SourceEngine
import io.shenread.engine.grammar.RulePipeline
import org.junit.Test

/**
 * 规则内嵌 JS 的回归测试。
 *
 * 语料 18,161 条规则里 6.2% 含 `@js:`，其中 3.4% 位于规则中间
 * （`$.name@js:result.trim()`、`h4@a@href@js:'https://x'+result`）。
 * 这类规则曾经整类失效 —— 早前的 differential 用 `requiresJs` 过滤掉了它们，
 * 所以 0 不一致的结果并不覆盖这部分。这些用例就是补那个盲区。
 */
class InlineJsRuleTest {

    private fun engine(content: String): SourceEngine = SourceEngine(JsRuntime(HostServices.Empty)).setContent(content)

    @Test
    fun `json path then js transform`() {
        val e = engine("""{"name":" 剑来 "}""")
        assertThat(e.getStringList("""$.name@js:result.trim()""")).containsExactly("剑来")
    }

    @Test
    fun `pure js rule operates on whole content`() {
        val e = engine("""{"name":"剑来"}""")
        assertThat(e.getStringList("""@js:JSON.parse(result).name""")).containsExactly("剑来")
    }

    @Test
    fun `css then js concatenates base url`() {
        val e = engine("""<h4><a href="/b/1">剑来</a></h4>""")
        assertThat(e.getStringList("""h4@a@href@js:'https://x.com'+result"""))
            .containsExactly("https://x.com/b/1")
    }

    @Test
    fun `css then js replaces text`() {
        val e = engine("""<a class='t'>剑来</a>""")
        assertThat(e.getStringList("""class.t@text@js:result+'!'""")).containsExactly("剑来!")
    }

    @Test
    fun `js tag form is equivalent to at-js prefix`() {
        val e = engine("""<a class='t'>剑来</a>""")
        assertThat(e.getStringList("""class.t@text<js>result+'?'</js>""")).containsExactly("剑来?")
    }

    @Test
    fun `replace segment applies before js`() {
        val e = engine("""<div class="c">你正在使用xx，敬请见谅。</div>""")
        // ## 先清掉广告语，再由 JS 包一层括号
        assertThat(e.getStringList("""class.c@text##你正在使用.*?。@js:'['+result+']'"""))
            .containsExactly("[]")
    }

    @Test
    fun `plain rule without js is untouched`() {
        val e = engine("""<a class='t'>剑来</a>""")
        assertThat(e.getStringList("""class.t@text""")).containsExactly("剑来")
    }

    @Test
    fun `pipeline splits literal and js segments in order`() {
        val segments = RulePipeline.split("""class.t@text@js:result+'!'""")
        assertThat(segments).hasSize(2)
        assertThat(segments[0].rule).isEqualTo("class.t@text")
        assertThat(segments[1].rule).isEqualTo("result+'!'")
    }

    @Test
    fun `pipeline keeps multiple js tags as separate segments`() {
        val segments = RulePipeline.split("""a@href<js>result</js><js>result.length</js>""")
        assertThat(segments).hasSize(3)
        assertThat(segments[1].rule).isEqualTo("result")
        assertThat(segments[2].rule).isEqualTo("result.length")
    }

    @Test
    fun `pipeline detects js quickly`() {
        assertThat(RulePipeline.hasJsSegment("""$.a@js:x""")).isTrue()
        assertThat(RulePipeline.hasJsSegment("""class.a@text""")).isFalse()
    }

    @Test
    fun `js returning undefined yields no result`() {
        val e = engine("""<a class='t'>剑来</a>""")
        assertThat(e.getStringList("""class.t@text@js:undefined""")).isEmpty()
    }

    @Test
    fun `js returning array yields multiple results`() {
        val e = engine("""<a class='t'>剑来</a>""")
        assertThat(e.getStringList("""class.t@text@js:[result,result]"""))
            .containsExactly("剑来", "剑来").inOrder()
    }
}
