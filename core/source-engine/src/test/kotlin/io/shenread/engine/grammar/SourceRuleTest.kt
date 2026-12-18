package io.shenread.engine.grammar

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 规则解析测试。
 *
 * 重点覆盖「顺序敏感」的部分：@put 必须先剥离、## 必须在 {{}} 之前切。
 * 顺序错了不会报错，只会让结果静默变化 —— 这类缺陷最难查。
 */
class SourceRuleTest {

    private fun render(rule: SourceRule, groups: List<String?>? = null): String = rule.render(
        regexGroups = groups,
        variableLookup = { "" },
        expressionEval = { "" },
    ).rule

    @Test
    fun `detects css prefix`() {
        val rule = SourceRule("@CSS:div.post")
        assertThat(rule.mode).isEqualTo(RuleMode.Default)
        assertThat(rule.rule).isEqualTo("div.post")
    }

    @Test
    fun `detects xpath prefix`() {
        val rule = SourceRule("@XPath://div")
        assertThat(rule.mode).isEqualTo(RuleMode.XPath)
        assertThat(rule.rule).isEqualTo("//div")
    }

    @Test
    fun `xpath inferred from leading slash`() {
        val rule = SourceRule("//div[@id='a']")
        assertThat(rule.mode).isEqualTo(RuleMode.XPath)
    }

    @Test
    fun `detects json prefix`() {
        val rule = SourceRule("@Json:$.data")
        assertThat(rule.mode).isEqualTo(RuleMode.Json)
        assertThat(rule.rule).isEqualTo("$.data")
    }

    @Test
    fun `json inferred from dollar dot`() {
        assertThat(SourceRule("\$.data.list").mode).isEqualTo(RuleMode.Json)
        assertThat(SourceRule("\$['data']").mode).isEqualTo(RuleMode.Json)
    }

    @Test
    fun `detects js prefix`() {
        assertThat(SourceRule("@js:result").mode).isEqualTo(RuleMode.Js)
    }

    @Test
    fun `double at strips to default mode`() {
        val rule = SourceRule("@@div.post")
        assertThat(rule.mode).isEqualTo(RuleMode.Default)
        assertThat(rule.rule).isEqualTo("div.post")
    }

    @Test
    fun `put map is stripped from rule text`() {
        val rule = SourceRule("""div.post@put:{key:"v"}""")
        assertThat(rule.putMap).containsEntry("key", "v")
        // @put 段必须从规则里消失，否则会被当成选择器
        assertThat(render(rule)).isEqualTo("div.post")
    }

    @Test
    fun `regex replacement is split into three parts`() {
        val rule = SourceRule("""div##\\s+## """)
        assertThat(rule.replaceRegex).isEqualTo("""\\s+""")
        assertThat(rule.replacement).isEqualTo(" ")
        assertThat(rule.replaceFirst).isFalse()
    }

    @Test
    fun `fourth segment means replace first only`() {
        val rule = SourceRule("a##b##c##x")
        assertThat(rule.replaceFirst).isTrue()
    }

    @Test
    fun `two segments means replace all with empty replacement`() {
        val rule = SourceRule("a##b")
        assertThat(rule.replaceRegex).isEqualTo("b")
        assertThat(rule.replacement).isEmpty()
        assertThat(rule.replaceFirst).isFalse()
    }

    @Test
    fun `three segments must not be treated as replace first`() {
        // 回归用例：曾把 `size > 2` 当成「第四段存在」，导致三段式被误判为只替换首个
        val rule = SourceRule("a##b##c")
        assertThat(rule.replaceRegex).isEqualTo("b")
        assertThat(rule.replacement).isEqualTo("c")
        assertThat(rule.replaceFirst).isFalse()
    }

    @Test
    fun `segments beyond fourth are ignored but keep replace first`() {
        val rule = SourceRule("a##b##c##d##e")
        assertThat(rule.replaceRegex).isEqualTo("b")
        assertThat(rule.replacement).isEqualTo("c")
        assertThat(rule.replaceFirst).isTrue()
    }

    @Test
    fun `regex group placeholder falls back to literal when group missing`() {
        val rule = SourceRule("""div.item$1""")
        assertThat(render(rule, groups = null)).isEqualTo("""div.item$1""")
        assertThat(render(rule, groups = listOf("A", "B"))).isEqualTo("div.itemB")
    }

    @Test
    fun `placeholder after replacement segment is not treated as group`() {
        // ## 之后的内容属于替换段，不应被当作 $N 占位符
        val rule = SourceRule("""div##<a href="$1">""")
        assertThat(rule.replaceRegex).isEqualTo("""<a href="$1">""")
        assertThat(render(rule)).isEqualTo("div")
    }

    @Test
    fun `double brace expression is extracted as part`() {
        val rule = SourceRule("{{baseUrl}}/search?q=x")
        assertThat(render(rule)).isEqualTo("/search?q=x")
    }

    @Test
    fun `get placeholder is extracted as variable`() {
        val rule = SourceRule("@get:{token}")
        val rendered = rule.render(
            regexGroups = null,
            variableLookup = { if (it == "token") "abc" else "" },
            expressionEval = { null },
        )
        assertThat(rendered.rule).isEqualTo("abc")
    }
}
