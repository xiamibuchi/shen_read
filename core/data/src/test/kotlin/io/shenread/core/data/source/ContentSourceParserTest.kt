package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.source.ContentSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ContentSourceParserTest {
    @Test fun legacyAlternativePageTemplatesReachTheSharedUrlResolver() = runTest {
        val requests = mutableListOf<String>()
        val network = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                requests += spec.url
                return HttpResult(spec.url, spec.url, "<li><a href='/one'>一</a></li>", 200)
            }
        }
        val source =
            ContentSource(
                "https://feed.test",
                "分页兼容",
                """{
            "sortUrl":"/list?page=<1,2,3>","ruleArticles":"li","ruleTitle":"a@text","ruleLink":"a@href",
            "ruleNextPage":"PAGE"}""",
            )
        val parser = ContentSourceParser(network)
        val first = parser.page(source)
        parser.page(source, first.nextUrl, io.shenread.core.model.source.ContentQuery(page = 2))
        assertThat(requests).containsExactly("https://feed.test/list?page=1", "https://feed.test/list?page=2").inOrder()
    }

    @Test fun feedPaginationAndMediaEnclosuresUseTheSameRulePageContext() = runTest {
        val source = ContentSource(
            "https://feed.test",
            "播客",
            """{"sortUrl":"/feed?page={{page}}","ruleNextPage":"PAGE"}""",
        )
        val parser = ContentSourceParser(
            host(
                """<rss><channel><item><title>播客</title><link>/episode</link>
            <enclosure type="audio/mpeg" url="/episode.mp3"/></item></channel></rss>""",
            ),
        )
        val result = parser.page(source)
        assertThat(result.nextUrl).isEqualTo("/feed?page={{page}}")
        assertThat(result.articles.single().content).contains("<audio")
        assertThat(result.articles.single().content).contains("https://feed.test/episode.mp3")
    }

    @Test fun articleLinksKeepRequestOptionsAndEncodeSpaces() {
        assertThat(ContentSourceParser.absolute("https://feed.test/list", """/article name,{"method":"POST"}"""))
            .isEqualTo("""https://feed.test/article%20name,{"method":"POST"}""")
    }

    @Test fun atomAlternateLinkXhtmlXmlBaseAndFeedNextArePreserved() = runTest {
        val parser =
            ContentSourceParser(
                host(
                    """<feed xmlns="http://www.w3.org/2005/Atom" xml:base="https://cdn.test/root/">
            <link rel="next" href="next.xml"/><entry xml:base="news/">
            <title>Atom 正文</title><link rel="self" href="entry.xml"/><link rel="alternate" type="text/html" href="one"/>
            <content type="xhtml"><div xmlns="http://www.w3.org/1999/xhtml"><b>保留格式</b><img src="cover.png"/></div></content>
            </entry></feed>""",
                ),
            )
        val result = parser.page(ContentSource("https://feed.test/rss", "资讯", "{}"))
        assertThat(result.articles.single().url).isEqualTo("https://cdn.test/root/news/one")
        assertThat(result.articles.single().content).contains("<b>保留格式</b>")
        assertThat(result.articles.single().image).isEqualTo("https://cdn.test/root/news/cover.png")
        assertThat(result.nextUrl).isEqualTo("https://cdn.test/root/next.xml")
    }

    @Test fun rssCdataMediaAndEncodedBodyRemainHtml() = runTest {
        val result = ContentSourceParser(
            host(
                """<rss xmlns:content="content" xmlns:media="media"><channel><item>
            <title>新闻</title><link>/one</link><description><![CDATA[<p>摘要</p>]]></description>
            <content:encoded><![CDATA[<article><b>正文</b></article>]]></content:encoded>
            <media:thumbnail url="/cover.jpg"/></item></channel></rss>""",
            ),
        )
            .page(ContentSource("https://feed.test/rss", "资讯", "{}"))
        assertThat(result.articles.single().content).contains("<b>正文</b>")
        assertThat(result.articles.single().description).isEqualTo("摘要")
        assertThat(result.articles.single().image).isEqualTo("https://feed.test/cover.jpg")
    }

    @Test fun pageKeywordAndReverseRulesKeepTheOriginalTemplateForNextRequest() = runTest {
        val requests = mutableListOf<String>()
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                requests += spec.url
                return HttpResult(spec.url, spec.url, "<li><a href='/one'>一</a></li><li><a href='/two'>二</a></li>", 200)
            }
        }
        val source =
            ContentSource(
                "https://feed.test",
                "资讯",
                """{
            "sortUrl":"/list?page={{page}}", "ruleArticles":"-li", "ruleTitle":"a@text",
            "ruleLink":"a@href", "ruleNextPage":"PAGE" }""",
            )
        val parser = ContentSourceParser(host)
        val first = parser.page(source)
        parser.page(source, first.nextUrl, io.shenread.core.model.source.ContentQuery(page = 2))
        assertThat(first.articles.map { it.title }).containsExactly("二", "一").inOrder()
        assertThat(requests).containsExactly("https://feed.test/list?page=1", "https://feed.test/list?page=2").inOrder()
    }

    @Test fun singleUrlResolvesSortUrlAndContentPaginationUsesNextContentRule() = runTest {
        val source =
            ContentSource(
                "https://feed.test",
                "单页",
                """{
            "singleUrl":true,"sortUrl":"@js:'/start'","ruleContent":"article@html",
            "ruleNextContentUrl":".next@href" }""",
            )
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec) = HttpResult(
                spec.url,
                spec.url,
                if (spec.url.endsWith(
                        "/start",
                    )
                ) {
                    "<article>上</article><a class='next' href='/end'>下页</a>"
                } else {
                    "<article>下</article>"
                },
                200,
            )
        }
        val parser = ContentSourceParser(host)
        val article = parser.page(source).articles.single()
        assertThat(article.url).isEqualTo("https://feed.test/start")
        assertThat(parser.content(source, article)).isEqualTo("<article>上</article>\n<article>下</article>")
    }

    @Test fun categoriesSearchAndJumpScriptsUseSourceLibraryAndCorrectContext() = runTest {
        val requests = mutableListOf<String>()
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                requests += spec.url
                return HttpResult(spec.url, spec.url, "<li><a href='/news'>资讯</a></li>", 200)
            }
        }
        val source =
            ContentSource(
                "https://feed.test",
                "资讯",
                """{
            "jsLib":"function categories(){return [{name:'新闻',url:'/news'}, {title:'科技',url:'/tech'}];}",
            "sortUrl":"@js:categories()","searchUrl":"/search?q={{key}}&page={{page}}",
            "ruleArticles":"li","ruleTitle":"a@text","ruleLink":"a@href",
            "startHtml":"@js:'<article>'+rssArticle.title+'</article>'",
            "shouldOverrideUrlLoading":"url.indexOf('/blocked')>=0"
        }""",
            )
        val parser = ContentSourceParser(host)
        assertThat(parser.categories(source).map { it.name }).containsExactly("新闻", "科技").inOrder()
        val page = parser.page(
            source,
            query = io.shenread.core.model.source.ContentQuery(keyword = "space value", page = 2),
        )
        assertThat(java.net.URLDecoder.decode(requests.single().substringAfter("q=").substringBefore('&'), "UTF-8"))
            .isEqualTo("space value")
        assertThat(requests.single()).contains("page=2")
        assertThat(parser.content(source, page.articles.single())).isEqualTo("<article>资讯</article>")
        assertThat(parser.overrideUrl(source, page.articles.single(), "https://feed.test/blocked")).isTrue()
        assertThat(parser.overrideUrl(source, page.articles.single(), "https://feed.test/allowed")).isFalse()
    }

    @Test fun rssSourceAliasesAndLibraryProduceDynamicHeadersForArticles() = runTest {
        val source =
            ContentSource(
                "https://headers.test/rss",
                "资讯源",
                """{
            "jsLib":"function token(){ return source.sourceName + source.sourceUrl; }",
            "header":"@js:JSON.stringify({'X-Feed':token()})"
        }""",
            )
        assertThat(ContentSourceParser(host("")).requestHeaders(source))
            .containsEntry("X-Feed", "资讯源https://headers.test/rss")
    }

    private fun host(body: String) = object : HostServices by HostServices.Empty {
        override suspend fun fetch(spec: RequestSpec) = HttpResult(spec.url, spec.url, body, 200)
    }

    @Test fun rssAndAtomAreReadWithoutCustomRules() = runTest {
        val source = ContentSource("https://feed.test/rss", "资讯", "{}")
        val rss = ContentSourceParser(
            host(
                """<rss><channel><item><title>新闻</title><link>/one</link>
            <description>摘要</description><pubDate>今天</pubDate></item></channel></rss>""",
            ),
        ).page(source)
        assertThat(rss.articles.single().url).isEqualTo("https://feed.test/one")
        assertThat(rss.articles.single().pubDate).isEqualTo("今天")
        val atom = ContentSourceParser(
            host(
                """<feed><entry><title>Atom</title><link href="/two"/>
            <summary>简介</summary></entry></feed>""",
            ),
        ).page(source)
        assertThat(atom.articles.single().url).isEqualTo("https://feed.test/two")
    }

    @Test fun ruleDrivenFeedKeepsItemContextsAndNextPage() = runTest {
        val source =
            ContentSource(
                "https://feed.test/list",
                "网页",
                """{
            "ruleArticles":"li","ruleTitle":"a@text","ruleLink":"a@href",
            "ruleNextPage":".next@href","ruleContent":"article@html"
        }""",
            )
        val parser =
            ContentSourceParser(
                host(
                    """<ul><li><a href="/a">甲</a></li><li><a href="/b">乙</a></li></ul>
            <a class="next" href="/page2">下一页</a>""",
                ),
            )
        val page = parser.page(source)
        assertThat(page.articles.map { it.title }).containsExactly("甲", "乙").inOrder()
        assertThat(page.articles.first().image).isNull()
        assertThat(page.articles.first().pubDate).isNull()
        assertThat(page.articles.map { it.url }).containsExactly("https://feed.test/a", "https://feed.test/b").inOrder()
        assertThat(page.nextUrl).isEqualTo("https://feed.test/page2")
        val body = ContentSourceParser(host("<article><b>正文</b></article>")).content(source, page.articles.first())
        assertThat(body).contains("<b>正文</b>")
    }
}
