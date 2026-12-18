package io.shenread.engine.url

import com.google.common.truth.Truth.assertThat
import io.shenread.engine.SourceEngine
import io.shenread.engine.js.HostServices
import io.shenread.engine.js.JsRuntime
import org.junit.Test

/**
 * URL 规则解析测试。
 *
 * 书源的 `ruleSearch` / `ruleToc` 本质就是 URL 规则，这里任何一个语义偏差
 * 都会让整类书源抓不到数据。
 */
class UrlRuleTest {
    @Test
    fun `binary type preserves bytes as hex and webView accepts legacy truthy options`() {
        val resolver = UrlResolver(SourceEngine(JsRuntime(strict = true)))
        val spec = resolver.resolve("""data:;base64,AP+A,{"type":"酷我"}""")
        assertThat(spec.responseAsHex).isTrue()
        assertThat(SourceDataUrl.response(spec)?.body).isEqualTo("00ff80")
        assertThat(resolver.resolve("""https://audio.test,{webView:“true”}""").useWebView).isTrue()
        assertThat(resolver.resolve("""https://audio.test,{"webView":"false"}""").useWebView).isFalse()
    }

    @Test
    fun `script segments replace results and templates reuse the previous value`() {
        val resolver = UrlResolver(SourceEngine(JsRuntime(strict = true)))
        assertThat(resolver.resolve("<js>'https://fixture.test/one'</js>@result/two").url)
            .isEqualTo("https://fixture.test/one/two")
        assertThat(resolver.resolve("https://fixture.test/one<js>result + '/two'</js><js>result + '/three'</js>").url)
            .isEqualTo("https://fixture.test/one/two/three")
    }

    @Test
    fun `page substitution preserves script tags and comparisons`() {
        val engine = SourceEngine(JsRuntime(strict = true))
        val resolver = UrlResolver(engine, "https://fixture.test")
        val spec = resolver.resolve("<js>if (1 < 2 && 3 > 2) 'https://fixture.test/page/' + page;</js>", 2)
        assertThat(spec.url).isEqualTo("https://fixture.test/page/2")
        assertThat(resolver.resolve("https://fixture.test/<one,two>@js:result + '?ok=1'", 2).url)
            .isEqualTo("https://fixture.test/two?ok=1")
    }

    @Test
    fun `malformed request options never silently become GET`() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            UrlRuleParser.parse("""https://a.com/search,{"method":"POST","body":{"page":}}""")
        }
    }

    @Test
    fun `plain url has no options`() {
        val rule = UrlRuleParser.parse("https://a.com/search?q=x")
        assertThat(rule.url).isEqualTo("https://a.com/search?q=x")
        assertThat(rule.options.method).isNull()
    }

    @Test
    fun `options after comma brace are parsed`() {
        val rule = UrlRuleParser.parse(
            """https://a.com/s,{"method":"POST","body":"k={{key}}","charset":"gbk"}""",
        )
        assertThat(rule.url).isEqualTo("https://a.com/s")
        assertThat(rule.options.method).isEqualTo("POST")
        assertThat(rule.options.body).isEqualTo("k={{key}}")
        assertThat(rule.options.charset).isEqualTo("gbk")
    }

    @Test
    fun `comma inside url is not treated as separator`() {
        // 逗号后面不是 { 时属于 URL 本身
        val rule = UrlRuleParser.parse("https://a.com/x?a=1,b=2")
        assertThat(rule.url).isEqualTo("https://a.com/x?a=1,b=2")
        assertThat(rule.options.method).isNull()
    }

    @Test
    fun `headers object is flattened`() {
        val rule = UrlRuleParser.parse("""https://a.com,{"headers":{"UA":"x","R":"y"}}""")
        assertThat(rule.options.headers).containsExactly("UA", "x", "R", "y")
    }

    @Test
    fun `json body stays structured`() {
        val rule = UrlRuleParser.parse("""https://a.com,{"body":{"a":1}}""")
        assertThat(rule.options.body).isEqualTo("""{"a":1}""")
    }

    @Test
    fun `page placeholder picks by 1-based index`() {
        val rule = "https://a.com/list/<1,2,3>.html"
        assertThat(UrlRuleParser.applyPage(rule, 1)).isEqualTo("https://a.com/list/1.html")
        assertThat(UrlRuleParser.applyPage(rule, 2)).isEqualTo("https://a.com/list/2.html")
    }

    @Test
    fun `page beyond candidates reuses last`() {
        // 漏掉这个回退，第 4 页之后会全部抓空
        val rule = "https://a.com/list/<1,2,3>.html"
        assertThat(UrlRuleParser.applyPage(rule, 9)).isEqualTo("https://a.com/list/3.html")
    }

    @Test
    fun `url encoding respects charset`() {
        val encoded = UrlEncoding.encodeParams("q=剑来", "gbk")
        assertThat(encoded).startsWith("q=%")
        assertThat(encoded).doesNotContain("剑来")
    }

    @Test
    fun `already encoded query is left untouched`() {
        assertThat(UrlEncoding.looksEncoded("q=%E5%89%91")).isTrue()
        assertThat(UrlEncoding.looksEncoded("q=abc")).isFalse()
    }

    @Test
    fun `escape charset means no encoding`() {
        assertThat(UrlEncoding.encodeParams("q=剑来", "escape")).isEqualTo("q=剑来")
    }

    // ── UrlResolver 端到端 ──────────────────────────────────────

    private val resolver = UrlResolver(
        SourceEngine(JsRuntime(HostServices.Empty)),
        baseUrl = "https://a.com/",
    )

    @Test
    fun `resolves relative url against base`() {
        val spec = resolver.resolve("/search?q=x")
        assertThat(spec.url).isEqualTo("https://a.com/search?q=x")
    }

    @Test
    fun `method defaults to get`() {
        assertThat(resolver.resolve("https://a.com/x").method).isEqualTo(HttpMethod.GET)
    }

    @Test
    fun `options js overrides url`() {
        val spec = resolver.resolve(
            """https://a.com/x,{"js":"'https://b.com/' + 'y'"}""",
        )
        assertThat(spec.url).isEqualTo("https://b.com/y")
    }

    @Test
    fun `post form body is encoded but json body is not`() {
        val form = resolver.resolve("""https://a.com,{"method":"POST","body":"a=1&b=2"}""")
        assertThat(form.body).isEqualTo("a=1&b=2")

        val json = resolver.resolve("""https://a.com,{"method":"POST","body":"{\"a\":1}"}""")
        assertThat(json.body).isEqualTo("""{"a":1}""")
    }

    @Test
    fun `brace expression is evaluated by js runtime`() {
        val spec = resolver.resolve("https://a.com/s?q={{java.hexEncodeToString('a')}}")
        assertThat(spec.url).isEqualTo("https://a.com/s?q=61")
    }

    @Test
    fun `page is a numeric binding in templates and refreshes on each request`() {
        assertThat(resolver.resolve("https://a.com/list/{{page}}", page = 1).url)
            .isEqualTo("https://a.com/list/1")
        assertThat(resolver.resolve("https://a.com/list/{{page + 1}}", page = 2).url)
            .isEqualTo("https://a.com/list/3")
    }

    @Test
    fun `page is available in url scripts and request options`() {
        assertThat(resolver.resolve("@js: 'https://a.com/list/' + page", page = 3).url)
            .isEqualTo("https://a.com/list/3")
        assertThat(resolver.resolve("""https://a.com/,{"js":"result + 'list/' + page"}""", page = 4).url)
            .isEqualTo("https://a.com/list/4")
    }
}
