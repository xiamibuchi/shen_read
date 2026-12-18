package io.shenread.core.domain.share

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 分享文本解析。
 *
 * 输入是「用户从别人那儿复制来的一段话」，同样一段可能同时含说明文字、
 * 短链、JSON。解析器必须能从中挖出可用的部分，而不是要求用户自己清洗。
 */
class ShareLinkParserTest {

    @Test
    fun `plain json is imported inline`() {
        val json = """{"bookSourceUrl":"https://a.com","bookSourceName":"源"}"""
        val result = ShareLinkParser.parse(json)
        assertThat(result).isInstanceOf(ShareLinkParser.Result.InlineJson::class.java)
        assertThat((result as ShareLinkParser.Result.InlineJson).json).isEqualTo(json)
    }

    @Test
    fun `json array is imported inline`() {
        val json = """[{"bookSourceUrl":"https://a.com","bookSourceName":"源"}]"""
        assertThat(ShareLinkParser.parse(json)).isInstanceOf(ShareLinkParser.Result.InlineJson::class.java)
    }

    @Test
    fun `custom scheme yields src url`() {
        val text = "我的书源 yuedu://booksource/importonline?src=https://yckceo.com/a.json 快导入"
        val result = ShareLinkParser.parse(text)
        assertThat(result).isInstanceOf(ShareLinkParser.Result.RemoteUrl::class.java)
        assertThat((result as ShareLinkParser.Result.RemoteUrl).url).isEqualTo("https://yckceo.com/a.json")
    }

    @Test
    fun `removed scheme does not import its embedded url`() {
        val text = "LEGADO://import/bookSource?src=https://x.com/s.json"
        assertThat(ShareLinkParser.parse(text)).isEqualTo(ShareLinkParser.Result.Unrecognized)
        val mixed = "$text 其他书源 https://x.com/other.json"
        assertThat((ShareLinkParser.parse(mixed) as ShareLinkParser.Result.RemoteUrl).url)
            .isEqualTo("https://x.com/other.json")
    }

    @Test
    fun `bare json url is preferred over other links`() {
        val text = "看这个 https://example.com/index.html 还有 https://cdn.site/source.json"
        val result = ShareLinkParser.parse(text)
        assertThat((result as ShareLinkParser.Result.RemoteUrl).url).isEqualTo("https://cdn.site/source.json")
    }

    @Test
    fun `trailing punctuation is trimmed`() {
        val result = ShareLinkParser.parse("书源地址：https://cdn.site/a.json。")
        assertThat((result as ShareLinkParser.Result.RemoteUrl).url).isEqualTo("https://cdn.site/a.json")
    }

    @Test
    fun `plain url without json suffix still works`() {
        val result = ShareLinkParser.parse("https://cdn.site/api/sources")
        assertThat((result as ShareLinkParser.Result.RemoteUrl).url).isEqualTo("https://cdn.site/api/sources")
    }

    @Test
    fun `garbage yields unrecognized`() {
        assertThat(ShareLinkParser.parse("随便一句话")).isEqualTo(ShareLinkParser.Result.Unrecognized)
        assertThat(ShareLinkParser.parse("")).isEqualTo(ShareLinkParser.Result.Unrecognized)
        assertThat(ShareLinkParser.parse(null)).isEqualTo(ShareLinkParser.Result.Unrecognized)
    }

    @Test
    fun `broken json falls back to other signals`() {
        // 以 { 开头但不是合法 JSON：不能当成 InlineJson
        val result = ShareLinkParser.parse("{ 这不是 json } https://x.com/a.json")
        assertThat(result).isInstanceOf(ShareLinkParser.Result.RemoteUrl::class.java)
    }
}
