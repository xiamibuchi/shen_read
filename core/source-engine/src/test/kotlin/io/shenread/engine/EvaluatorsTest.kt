package io.shenread.engine

import com.google.common.truth.Truth.assertThat
import io.shenread.engine.evaluate.JsonPathRule
import io.shenread.engine.evaluate.RegexRule
import io.shenread.engine.evaluate.XPathRule
import org.junit.Test

/**
 * JSONPath / XPath / 正则三种求值测试。
 *
 * 这三条路径书源用量都很高：JSONPath 对应 API 型书源，
 * XPath 对应老站点，正则兜底那些结构混乱的页面。
 */
class EvaluatorsTest {

    // ── JSONPath ────────────────────────────────────────────────

    private val json = """
        {
          "data": {
            "list": [
              {"name": "剑来", "url": "/b/1", "author": "烽火戏诸侯"},
              {"name": "诡秘之主", "url": "/b/2", "author": "爱潜水的乌贼"}
            ],
            "total": 2
          }
        }
    """.trimIndent()

    @Test
    fun `jsonpath reads scalar`() {
        assertThat(JsonPathRule.evaluate(json, "$.data.total")).containsExactly("2")
    }

    @Test
    fun `jsonpath maps list`() {
        assertThat(JsonPathRule.evaluate(json, "$.data.list[*].name"))
            .containsExactly("剑来", "诡秘之主").inOrder()
    }

    @Test
    fun `jsonpath and operator concatenates`() {
        val result = JsonPathRule.evaluate(json, "$.data.list[*].name&&$.data.list[*].url")
        assertThat(result).containsExactly("剑来", "诡秘之主", "/b/1", "/b/2").inOrder()
    }

    @Test
    fun `jsonpath cross operator interleaves`() {
        val result = JsonPathRule.evaluate(json, "$.data.list[*].name%%$.data.list[*].url")
        assertThat(result).containsExactly("剑来", "/b/1", "诡秘之主", "/b/2").inOrder()
    }

    @Test
    fun `jsonpath missing path yields empty`() {
        assertThat(JsonPathRule.evaluate(json, "$.data.nothing")).isEmpty()
    }

    // ── XPath ───────────────────────────────────────────────────

    private val html = """
        <html><body>
          <ul class="list">
            <li><a href="/b/1">剑来</a></li>
            <li><a href="/b/2">诡秘之主</a></li>
          </ul>
        </body></html>
    """.trimIndent()

    @Test
    fun `xpath selects nodes`() {
        assertThat(XPathRule.evaluate(html, "//ul/li/a/text()"))
            .containsExactly("剑来", "诡秘之主").inOrder()
    }

    @Test
    fun `xpath selects attributes`() {
        assertThat(XPathRule.evaluate(html, "//a/@href")).containsExactly("/b/1", "/b/2").inOrder()
    }

    @Test
    fun `xpath wraps table fragments`() {
        // 不少书源站直接吐 <tr>/<td> 片段，不补壳 jsoup 会解析变形
        val fragment = "<tr><td>甲</td></tr><tr><td>乙</td></tr>"
        assertThat(XPathRule.evaluate(fragment, "//td/text()")).containsExactly("甲", "乙").inOrder()
    }

    @Test
    fun `xpath and operator concatenates`() {
        val result = XPathRule.evaluate(html, "//a/text()&&//a/@href")
        assertThat(result).containsExactly("剑来", "诡秘之主", "/b/1", "/b/2").inOrder()
    }

    // ── Regex ───────────────────────────────────────────────────

    @Test
    fun `regex extracts groups`() {
        val content = """<a href="/b/1">剑来</a><a href="/b/2">诡秘之主</a>"""
        // groupValues 含 group 0（整个匹配），与旧实现 AnalyzeByRegex.getElement 一致
        val result = RegexRule.evaluate(content, """<a href="([^"]+)">([^<]+)</a>""")
        assertThat(result).containsExactly(
            """<a href="/b/1">剑来</a>""",
            "/b/1",
            "剑来",
            """<a href="/b/2">诡秘之主</a>""",
            "/b/2",
            "诡秘之主",
        ).inOrder()
    }

    @Test
    fun `regex chain concatenates all matches before next level`() {
        // 第一级匹配全部 <li>，拼接后再用第二级取链接。
        // 若只取第一个匹配，第二条记录会丢失 —— 这是最隐蔽的回归。
        val content = """<li><a href="/b/1">剑来</a></li><li><a href="/b/2">诡秘之主</a></li>"""
        val result = RegexRule.evaluate(content, """<li>.*?</li>&&href="([^"]+)"""")
        // 第二级每条匹配产出 [group0, group1]，这里只关心首个分组的取值顺序
        assertThat(result.filter { it.startsWith("/b/") }).containsExactly("/b/1", "/b/2").inOrder()
    }

    @Test
    fun `regex without match yields empty`() {
        assertThat(RegexRule.evaluate("abc", """xyz""")).isEmpty()
    }

    @Test
    fun `invalid regex does not throw`() {
        assertThat(RegexRule.evaluate("abc", "([")).isEmpty()
    }
}
