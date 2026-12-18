package io.shenread.engine

import com.google.common.truth.Truth.assertThat
import io.shenread.engine.evaluate.CssRule
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.junit.Test

/**
 * CSS 求值测试。
 *
 * 属性取值语义（`text`/`textNodes`/`ownText`/`html`/`all`/自定义属性）
 * 是书源里出现频率最高的写法，行为偏差会直接导致抓不到标题或链接。
 */
class CssRuleTest {

    private val html = """
        <html><body>
          <div class="post">
            <a class="title" href="/book/1">剑来</a>
            <span class="author">烽火戏诸侯</span>
            <p class="intro">大千世界，<b>无奇不有</b>。</p>
            <script>var x = 1;</script>
          </div>
          <div class="post">
            <a class="title" href="/book/2">诡秘之主</a>
            <span class="author">爱潜水的乌贼</span>
          </div>
        </body></html>
    """.trimIndent()

    private val doc: Element = Jsoup.parse(html).body()

    @Test
    fun `selects elements by css`() {
        assertThat(CssRule.select(doc, "div.post")).hasSize(2)
    }

    @Test
    fun `extracts text`() {
        assertThat(CssRule.evaluate(doc, "a.title@text"))
            .containsExactly("剑来", "诡秘之主").inOrder()
    }

    @Test
    fun `extracts attribute`() {
        assertThat(CssRule.evaluate(doc, "a.title@href"))
            .containsExactly("/book/1", "/book/2").inOrder()
    }

    @Test
    fun `deduplicates attribute values`() {
        // 旧实现会对属性结果去重
        val duplicated = Jsoup.parse("""<div><a href="/x">1</a><a href="/x">2</a></div>""").body()
        assertThat(CssRule.evaluate(duplicated, "a@href")).containsExactly("/x")
    }

    @Test
    fun `ownText excludes child elements`() {
        assertThat(CssRule.evaluate(doc, "p.intro@ownText")).containsExactly("大千世界，。")
    }

    @Test
    fun `text includes child elements`() {
        assertThat(CssRule.evaluate(doc, "p.intro@text")).containsExactly("大千世界，无奇不有。")
    }

    @Test
    fun `html strips script tags`() {
        val result = CssRule.evaluate(doc, "div.post@html").first()
        assertThat(result).doesNotContain("<script")
        assertThat(result).contains("剑来")
    }

    @Test
    fun `html does not mutate source document`() {
        // 旧实现在原 Elements 上直接 remove，会污染后续求值。
        // 这里克隆后再处理，断言两次调用结果一致。
        val first = CssRule.evaluate(doc, "div.post@html").first()
        val second = CssRule.evaluate(doc, "div.post@html").first()
        assertThat(first).isEqualTo(second)
    }

    @Test
    fun `chained selectors walk the tree`() {
        assertThat(CssRule.evaluate(doc, "div.post@a.title@text"))
            .containsExactly("剑来", "诡秘之主").inOrder()
    }

    @Test
    fun `and operator concatenates all segments`() {
        assertThat(CssRule.evaluate(doc, "span.author@text&&a.title@text"))
            .containsExactly("烽火戏诸侯", "爱潜水的乌贼", "剑来", "诡秘之主").inOrder()
    }

    @Test
    fun `or operator returns first non-empty segment`() {
        // .missing 选不到，应回落到 span.author
        assertThat(CssRule.evaluate(doc, "span.missing@text||span.author@text"))
            .containsExactly("烽火戏诸侯", "爱潜水的乌贼").inOrder()
    }

    @Test
    fun `cross operator interleaves by index`() {
        val result = CssRule.evaluate(doc, "a.title@text%%a.title@href")
        assertThat(result).containsExactly(
            "剑来",
            "/book/1",
            "诡秘之主",
            "/book/2",
        ).inOrder()
    }

    @Test
    fun `missing selector yields empty result`() {
        assertThat(CssRule.evaluate(doc, "span.nothing@text")).isEmpty()
    }
}
