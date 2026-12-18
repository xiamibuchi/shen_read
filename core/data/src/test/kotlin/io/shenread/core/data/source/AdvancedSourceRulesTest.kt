package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.test.runTest
import org.junit.Test

class AdvancedSourceRulesTest {
    @Test
    fun `definition decoding accepts legacy string rules and retains added compatibility fields`() {
        val json = """
            {
              "bookSourceUrl":"https://site.test", "bookSourceName":"测试", "bookSourceGroup":"常用",
              "ruleSearch":"{\"checkKeyWord\":\"指定书\"}",
              "ruleBookInfo":{"init":"$.payload"},
              "ruleToc":{
                "isVolume":"data-volume", "isVip":"data-vip", "isPay":"data-pay",
                "updateTime":"time@text", "formatJs":"title", "preUpdateJs":"true"
              },
              "ruleContent":{
                "replaceRegex":"##广告##", "title":"h1@text", "webJs":"document.title", "sourceRegex":"media"
              }
            }
        """.trimIndent()
        val source = io.shenread.core.data.repository.RoomBookSourceRepository.parseSourceDefinition(json)
        assertThat(source.ruleSearch?.checkKeyWord).isEqualTo("指定书")
        assertThat(source.ruleBookInfo?.init).isEqualTo("$.payload")
        assertThat(source.ruleToc?.isVolume).isEqualTo("data-volume")
        assertThat(source.ruleToc?.isVip).isEqualTo("data-vip")
        assertThat(source.ruleToc?.isPay).isEqualTo("data-pay")
        assertThat(source.ruleContent?.replaceRegex).isEqualTo("##广告##")
        assertThat(source.ruleContent?.sourceRegex).isEqualTo("media")
        assertThat(source.group).isEqualTo("常用")
    }

    private val book = Book(
        BookId("stable"), "测试书", "作者", "https://site.test", null, null, 0, 0,
        null, null, 0, sourceBookUrl = "https://site.test/book/1",
    )

    private fun host(body: String, finalUrl: String? = null): HostServices =
        object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult =
                HttpResult(spec.url, finalUrl ?: spec.url, body, 200)
        }

    @Test
    fun `detail init transforms parsing content before fields and toc url`() = runTest {
        val parser = RuleSourceParser(host("""{"payload":{"name":"初始化后的书","toc":"./toc"}}"""))
        val source =
            BookSource(
                "https://site.test",
                "测试",
                ruleBookInfo = BookSource.BookInfoRule(init = "$.payload", name = "$.name", tocUrl = "$.toc"),
            )
        assertThat(parser.bookInfo(source, "https://site.test/book/1")?.name).isEqualTo("初始化后的书")
        assertThat(parser.tocPageUrl(source, "https://site.test/book/1")).isEqualTo("https://site.test/book/toc")
    }

    @Test
    fun `toc preserves volumes access flags time and stateful formatted titles`() = runTest {
        val html = """
            <ul><li data-volume="1">第一卷</li>
            <li data-vip="yes" data-pay="true"><a href="chapter/1">正文</a><time>昨天</time></li></ul>
        """.trimIndent()
        val source = BookSource(
            "https://site.test",
            "测试",
            ruleToc = BookSource.TocRule(
                chapterList = "li", chapterName = "text", chapterUrl = "a@href", isVolume = "data-volume",
                isVip = "data-vip", isPay = "data-pay", updateTime = "time@text",
                preUpdateJs = "java.putVariable('prefix', book.name)",
                formatJs = "gInt++; java.getVariable('prefix') + ':' + index + ':' + gInt + ':' + title",
            ),
        )
        val result = RuleSourceParser(host(html, "https://cdn.test/books/toc")).toc(source, book.bookUrl, book)
        assertThat(result).hasSize(2)
        assertThat(result[0].isVolume).isTrue()
        assertThat(result[0].title).isEqualTo("测试书:1:1:第一卷")
        assertThat(result[1].title).isEqualTo("测试书:2:2:正文昨天")
        assertThat(result[1].url).isEqualTo("https://cdn.test/books/chapter/1")
        assertThat(result[1].isVip).isTrue()
        assertThat(result[1].isPay).isTrue()
        assertThat(result[1].updateTime).isEqualTo("昨天")
    }

    @Test
    fun `whole chapter replacement runs once after pagination and retains chapter context`() = runTest {
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult = HttpResult(
                spec.url,
                spec.url,
                if (spec.url.endsWith("/2")) {
                    "<article>第二页广告</article><h1>续页标题</h1>"
                } else {
                    "<article>第一页广告</article><h1>新标题</h1><a class='next' href='2'>下页</a>"
                },
                200,
            )
        }
        val source = BookSource(
            "https://site.test",
            "测试",
            ruleContent = BookSource.ContentRule(
                content = "article@text",
                nextContentUrl = "a.next@href",
                title = "h1@text",
                replaceRegex = "@js:java.putVariable('seen', 'yes'); " +
                    "String(result).replace(/广告/g,'') + ':' + book.name + ':' + chapter.index",
            ),
        )
        val result = RuleSourceParser(host).contentWithContext(
            source,
            "https://site.test/chapter/1",
            book,
            BookChapter(book.id, 7, "旧标题", url = "https://site.test/chapter/1"),
        )
        val text = (result.body as ChapterBody.Text).text
        assertThat(text).contains("第一页")
        assertThat(text).contains("第二页")
        assertThat(text).doesNotContain("广告")
        assertThat(text).endsWith(":测试书:7")
        assertThat(result.title).isEqualTo("新标题")
    }

    @Test
    fun `content special web request forwards script and resource regex unchanged`() = runTest {
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetchWebContent(spec: RequestSpec, script: String?, sourceRegex: String?): HttpResult {
                assertThat(script).isEqualTo("document.querySelector('video').play()")
                assertThat(sourceRegex).isEqualTo(".*\\.m3u8")
                return HttpResult(spec.url, spec.url, "https://media.test/a.m3u8", 200)
            }
        }
        val source =
            BookSource(
                "https://site.test",
                "视频",
                type = 4,
                ruleContent = BookSource.ContentRule(
                    content = "@js:result",
                    webJs = "document.querySelector('video').play()",
                    sourceRegex = ".*\\.m3u8",
                ),
            )
        assertThat(RuleSourceParser(host).content(source, "https://site.test/watch/1"))
            .isEqualTo("https://media.test/a.m3u8")
    }

    @Test
    fun `list item rules share variables but do not reuse the first item content`() = runTest {
        val source = BookSource(
            "https://site.test",
            "测试",
            searchUrl = "/search",
            ruleSearch = BookSource.SearchRule(
                bookList = "li",
                name = "@js:java.putVariable('selected', result.text()); result.text()",
                bookUrl = "@js:'/book/' + java.getVariable('selected')",
            ),
        )
        val result = RuleSourceParser(host("<ul><li>one</li><li>two</li></ul>")).search(source, "x")
        assertThat(result.map { it.name }).containsExactly("one", "two").inOrder()
        assertThat(
            result.map {
                it.bookUrl
            },
        ).containsExactly("https://site.test/book/one", "https://site.test/book/two").inOrder()
    }

    @Test
    fun `items inherit page variables without leaking a preceding item variable`() = runTest {
        val source = BookSource(
            "https://site.test",
            "测试",
            searchUrl = "/search",
            ruleSearch = BookSource.SearchRule(
                bookList = """li@put:{"prefix":"class.page-prefix@text"}""",
                name = "@js:if(String(result.text())==='one') java.putVariable('selected','first'); result.text()",
                bookUrl = "@js:'/book/' + java.getVariable('prefix') + '/' + " +
                    "(String(java.getVariable('selected')) || 'second')",
            ),
        )
        val html = "<span class='page-prefix'>page</span><ul><li>one</li><li>two</li></ul>"
        val result = RuleSourceParser(host(html)).search(source, "x")
        assertThat(
            result.map {
                it.bookUrl
            },
        ).containsExactly("https://site.test/book/page/first", "https://site.test/book/page/second").inOrder()
    }

    @Test
    fun `js init object and js list nodes retain structured json`() = runTest {
        val detail =
            BookSource(
                "https://site.test",
                "测试",
                ruleBookInfo = BookSource.BookInfoRule(init = "@js:JSON.parse(result).payload", name = "$.name"),
            )
        assertThat(RuleSourceParser(host("""{"payload":{"name":"详情"}}""")).bookInfo(detail, book.bookUrl)?.name)
            .isEqualTo("详情")
        val source = detail.copy(
            searchUrl = "/search",
            ruleSearch = BookSource.SearchRule(
                bookList = "@js:JSON.parse(result).items",
                name = "$.name",
                bookUrl = "$.url",
            ),
        )
        val result = RuleSourceParser(host("""{"items":[{"name":"甲","url":"/a"},{"name":"乙","url":"/b"}]}"""))
            .search(source, "x")
        assertThat(result.map { it.name }).containsExactly("甲", "乙").inOrder()
    }
}
