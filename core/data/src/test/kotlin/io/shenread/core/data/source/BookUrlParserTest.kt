package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.test.runTest
import org.junit.Test

class BookUrlParserTest {
    private val detail = "<h1>剑来</h1><span class='author'>烽火戏诸侯</span>" +
        "<img src='/cover.png'><a class='toc' href='/toc/1'>目录</a><p>简介</p>"
    private var body = detail
    private var finalUrl = "https://detail.test/book/1"
    private var requested: RequestSpec? = null
    private val host = object : HostServices by HostServices.Empty {
        override suspend fun fetch(spec: RequestSpec): HttpResult {
            requested = spec
            return HttpResult(spec.url, finalUrl, body, 200)
        }
    }
    private val parser = RuleSourceParser(host)
    private val source = BookSource(
        "https://source.test",
        "书源",
        searchUrl = "/search?q={{key}}",
        ruleSearch = BookSource.SearchRule(bookList = "li", name = "a@text", bookUrl = "a@href"),
        ruleBookInfo = BookSource.BookInfoRule(
            name = "h1@text",
            author = ".author@text",
            coverUrl = "img@src",
            intro = "p@text",
            tocUrl = ".toc@href",
        ),
        bookUrlPattern = "https://detail[.]test/book/.*",
        header = """{"Referer":"https://source.test/"}""",
    )

    @Test fun `search redirect matches final response URL and parses full detail`() = runTest {
        val hit = parser.search(source, "剑来").single()
        assertThat(hit.name).isEqualTo("剑来")
        assertThat(hit.bookUrl).isEqualTo(finalUrl)
        assertThat(hit.coverUrl).isEqualTo("https://detail.test/cover.png")
        assertThat(hit.tocUrl).isEqualTo("https://detail.test/toc/1")
        assertThat(hit.intro).isEqualTo("简介")
    }

    @Test fun `detail URL parses without search rules and preserves headers cookie tag`() = runTest {
        val hit = parser.bookInfo(source.copy(ruleSearch = null, searchUrl = null), finalUrl)
        assertThat(hit?.author).isEqualTo("烽火戏诸侯")
        assertThat(requested?.headers).containsEntry("Referer", "https://source.test/")
        assertThat(requested?.cookieTag).isEqualTo(source.url)
    }

    @Test fun `missing pattern falls back to detail for an empty search list`() = runTest {
        assertThat(parser.search(source.copy(bookUrlPattern = null), "剑来").single().name).isEqualTo("剑来")
    }

    @Test fun `invalid pattern does not break normal search list`() = runTest {
        body = "<li><a href='/book/1'>剑来</a></li><li><a href='/book/1'>剑来</a></li>"
        val hits = parser.search(source.copy(bookUrlPattern = "["), "剑来")
        assertThat(hits).hasSize(1)
        assertThat(hits.single().bookUrl).isEqualTo("https://detail.test/book/1")
    }

    @Test fun `NONE prevents empty list detail fallback`() = runTest {
        assertThat(parser.search(source.copy(bookUrlPattern = "NONE"), "剑来")).isEmpty()
    }
}
