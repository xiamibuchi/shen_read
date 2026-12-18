package io.shenread.core.common.text

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 正文净化。
 *
 * 行为对着旧版阅读器 的 `HtmlFormatter` 写，另有两处刻意差异：
 * 1. 旧实现首行会双重缩进（`<p>` 的换行被缩进两次），这里不复刻
 * 2. 缩进由参数传入（默认两个全角空格），便于用户改成不缩进或制表符
 */
class HtmlFormatterTest {

    private val indent = HtmlFormatter.DEFAULT_INDENT

    @Test
    fun `block tags become paragraph breaks`() {
        val html = "<p>第一段</p><p>第二段</p>"
        assertThat(HtmlFormatter.format(html)).isEqualTo("${indent}第一段\n${indent}第二段")
    }

    @Test
    fun `br and div also split paragraphs`() {
        assertThat(HtmlFormatter.format("甲<br>乙")).isEqualTo("${indent}甲\n${indent}乙")
        assertThat(HtmlFormatter.format("<div>甲</div><div>乙</div>"))
            .isEqualTo("${indent}甲\n${indent}乙")
    }

    @Test
    fun `nbsp runs collapse into one space`() {
        assertThat(HtmlFormatter.format("甲&nbsp;&nbsp;&nbsp;乙")).isEqualTo("${indent}甲 乙")
    }

    @Test
    fun `ensp and emsp become spaces`() {
        assertThat(HtmlFormatter.format("甲&ensp;乙&emsp;丙")).isEqualTo("${indent}甲 乙 丙")
    }

    @Test
    fun `invisible entities are removed`() {
        assertThat(HtmlFormatter.format("甲&thinsp;乙&zwnj;丙")).isEqualTo("${indent}甲乙丙")
    }

    @Test
    fun `html comments are removed`() {
        assertThat(HtmlFormatter.format("甲<!-- 广告 -->乙")).isEqualTo("${indent}甲乙")
    }

    @Test
    fun `inline tags are stripped but text kept`() {
        assertThat(HtmlFormatter.format("<span>甲</span><b>乙</b>")).isEqualTo("${indent}甲乙")
    }

    @Test
    fun `escaped line breaks are restored`() {
        // 有些站点把换行写成字面量 \n（两个字符）
        assertThat(HtmlFormatter.format("""甲\n乙""")).isEqualTo("${indent}甲\n${indent}乙")
    }

    @Test
    fun `blank lines between paragraphs collapse`() {
        val html = """
            |<p>甲</p>
            |
            |
            |<p>乙</p>
        """.trimMargin()
        assertThat(HtmlFormatter.format(html)).isEqualTo("${indent}甲\n${indent}乙")
    }

    @Test
    fun `leading and trailing whitespace is trimmed`() {
        assertThat(
            HtmlFormatter.format(
                """
            |
            |
            |  <p>甲</p>${"  "}
            |
            |
                """.trimMargin(),
            ),
        ).isEqualTo("${indent}甲")
    }

    @Test
    fun `intro keeps no indent`() {
        assertThat(HtmlFormatter.formatIntro("<p>这是一本书</p><p>第二段</p>"))
            .isEqualTo("这是一本书\n第二段")
    }

    @Test
    fun `null and blank input`() {
        assertThat(HtmlFormatter.format(null)).isEmpty()
        assertThat(HtmlFormatter.format("")).isEmpty()
    }

    @Test
    fun `plain text gets a single indent`() {
        assertThat(HtmlFormatter.format("一句话。")).isEqualTo("${indent}一句话。")
    }

    @Test
    fun `custom indent is applied`() {
        assertThat(HtmlFormatter.format("<p>甲</p><p>乙</p>", indent = ""))
            .isEqualTo("甲\n乙")
        assertThat(HtmlFormatter.format("<p>甲</p>", indent = "\t"))
            .isEqualTo("\t甲")
    }

    @Test
    fun `named entities are decoded by default`() {
        assertThat(HtmlFormatter.format("他说&ldquo;好&rdquo;然后&hellip;", indent = ""))
            .isEqualTo("他说“好”然后…")
    }

    @Test
    fun `numeric and hex entities are decoded`() {
        assertThat(HtmlFormatter.format("it&#39;s&#x4E00;", indent = "")).isEqualTo("it's一")
    }

    @Test
    fun `entity decoding can be turned off`() {
        assertThat(HtmlFormatter.format("&hellip;", decodeEntities = false, indent = ""))
            .isEqualTo("&hellip;")
    }

    @Test
    fun `unknown entity is kept instead of dropped`() {
        assertThat(HtmlFormatter.format("&zzzznope;", indent = "")).isEqualTo("&zzzznope;")
    }

    @Test
    fun `entity prefix matching follows html rules`() {
        // `&not` 本身是合法实体（¬），浏览器同样会这样匹配 —— 不是 bug
        assertThat(HtmlFormatter.format("&notrealentity;", indent = "")).isEqualTo("¬realentity;")
    }

    @Test
    fun `real world messy content`() {
        val html = """
            <div class="content">
            <p>　　陈平安蹲在墙根下。&nbsp;</p>
            <p>风从北边来。<br/>带着凉意。</p>
            <!-- 本站域名 xxx.com -->
            </div>
        """.trimIndent()

        val result = HtmlFormatter.format(html)

        assertThat(result).contains("陈平安蹲在墙根下。")
        assertThat(result).contains("风从北边来。\n${indent}带着凉意。")
        assertThat(result).doesNotContain("<!--")
        assertThat(result).doesNotContain("<p>")
        assertThat(result).doesNotContain("&nbsp;")
    }
}
