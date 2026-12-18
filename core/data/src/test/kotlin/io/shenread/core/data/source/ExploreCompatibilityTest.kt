package io.shenread.core.data.source

import io.mockk.*
import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** The expected values follow BookSourceExtensions.exploreKinds and BookList in Legado. */
class ExploreCompatibilityTest {
    @Test fun persistedCategoriesAndControlValuesSurviveParserRecreation() = runTest {
        val sessions = mockk<SourceSessionRepository>()
        val cache = mutableMapOf<String, String>()
        var values = emptyMap<String, String>()
        every { sessions.variables(any()) } returns emptyMap()
        every { sessions.exploreValues(any()) } answers { values }
        every { sessions.saveExploreValues(any(), any()) } answers {
            values = secondArg()
            Unit
        }
        every { sessions.exploreCache(any()) } answers { cache[firstArg()] }
        every { sessions.saveExploreCache(any(), any()) } answers {
            val value = secondArg<String?>()
            if (value == null) cache.remove(firstArg()) else cache[firstArg()] = value
            Unit
        }
        var requests = 0
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                requests++
                return HttpResult(
                    spec.url,
                    spec.url,
                    """[{"title":"排序","type":"text"},{"title":"全部","url":"/a"}]""",
                    200,
                )
            }
        }
        val source = source("@js:java.ajax('/categories')")
        val first = RuleSourceParser(host, sessions = sessions)
        first.exploreKinds(source)
        first.storeExploreValues(source, mapOf("排序" to "最新"))
        val recreated = RuleSourceParser(host, sessions = sessions)
        assertEquals("最新", recreated.exploreKinds(source).values["排序"])
        assertEquals(1, requests)
        recreated.exploreKinds(source.copy(header = """{"X-Changed":"true"}"""))
        assertEquals(2, requests)
    }

    @Test fun reverseDiscoveryListMatchesLegadoAndBindsRedirectedBaseUrl() = runTest {
        val parser = parser { spec ->
            HttpResult(
                spec.url,
                "https://redirect.example/catalog",
                """<li><a href="/1">一</a></li><li><a href="/2">二</a></li>""",
                200,
            )
        }
        val source = source("全部::/list").copy(
            ruleExplore = BookSource.ExploreRule(
                bookList = "-li",
                name = "a@text",
                bookUrl = "a@href<js>baseUrl + result</js>",
            ),
        )
        val books = parser.explore(source, "/list")
        assertEquals(listOf("二", "一"), books.map { it.name })
        assertEquals("https://redirect.example/catalog/2", books.first().bookUrl)
    }
    private fun source(rule: String) = BookSource("https://source.example", "分类源", exploreUrl = rule)
    private fun parser(response: (RequestSpec) -> HttpResult = { HttpResult(it.url, it.url, "", 200) }) =
        RuleSourceParser(object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec) = response(spec)
        })

    @Test fun legacySeparatorsKeepRequestOptionsAndCommaUrls() = runTest {
        val source =
            source(
                """
            |玄幻::/list?a=1,b=2,{"method":"POST","body":"x=1"}&&都市::/city
            |榜单::/rank
                """.trimMargin(),
            )
        val kinds = parser().exploreKinds(source).items
        assertEquals(listOf("玄幻", "都市", "榜单"), kinds.map { it.title })
        assertEquals("""/list?a=1,b=2,{"method":"POST","body":"x=1"}""", kinds.first().url)
    }

    @Test fun jsonPreservesHeadingsStylesAndAllFiveControlTypes() = runTest {
        val kinds = parser().exploreKinds(
            source(
                """[
            {"title":"男生","style":{"layout_wrapBefore":true,"layout_flexBasisPercent":1}},
            {"title":"玄幻","url":"/a","icon":"bookmark","style":{"layout_flexBasisPercent":0.25,"layout_flexGrow":1,
                "layout_flexShrink":0,"layout_alignSelf":"baseline","layout_justifySelf":"flex_start"}},
            {"title":"关键词","type":"text"},{"title":"刷新","type":"button","action":"java.refreshExplore()"},
            {"title":"完结","type":"toggle","chars":[null,"是","否"],"default":"否"},
            {"title":"排序","type":"select","chars":["热门","最新"]}
        ]""",
            ),
        ).items
        assertEquals(6, kinds.size)
        assertFalse(kinds.first().isLink)
        assertTrue(kinds.first().style.wrapBefore)
        assertEquals(.25f, kinds[1].style.flexBasisPercent)
        assertEquals("baseline", kinds[1].style.alignSelf)
        assertEquals("bookmark", kinds[1].icon)
        assertEquals(listOf("是", "否"), kinds[4].chars)
    }

    @Test fun dynamicCategoriesUseSharedLibraryHeadersAndCookieAndCacheUntilRefresh() = runTest {
        val requests = mutableListOf<RequestSpec>()
        val parser = parser { spec ->
            requests += spec
            HttpResult(spec.url, spec.url, """[{"title":"动态${requests.size}","url":"/books"}]""", 200)
        }
        val source = source("@JS: fetchKinds()").copy(
            jsLib = "function fetchKinds(){return java.ajax('/categories');}",
            header = """{"X-Test":"source"}""",
        )
        assertEquals("动态1", parser.exploreKinds(source).items.single().title)
        assertEquals("动态1", parser.exploreKinds(source).items.single().title)
        assertEquals(1, requests.size)
        assertEquals("动态2", parser.exploreKinds(source, refresh = true).items.single().title)
        assertEquals("https://source.example/categories", requests.first().url)
        assertEquals("source", requests.first().headers["X-Test"])
        assertEquals(source.url, requests.first().cookieTag)
        val noCookies = source.copy(url = "https://other.example", enabledCookieJar = false)
        parser.exploreKinds(noCookies)
        assertNull(requests.last().cookieTag)
    }

    @Test fun scriptCanReturnNativeArrayAndXmlJsFormIsCaseInsensitive() = runTest {
        val rule = "<JS>[{title:'动态',url:'/a'}]</JS>"
        assertEquals("动态", parser().exploreKinds(source(rule)).items.single().title)
    }

    @Test fun failedScriptIsNotCachedAndRuleChangesInvalidateTheCache() = runTest {
        var count = 0
        val parser = parser { spec ->
            count++
            HttpResult(spec.url, spec.url, if (count == 1) "[broken" else """[{"title":"恢复","url":"/a"}]""", 200)
        }
        val source = source("@js:java.ajax('/categories')")
        assertTrue(runCatching { parser.exploreKinds(source) }.isFailure)
        assertEquals("恢复", parser.exploreKinds(source).items.single().title)
        assertEquals("新规则", parser.exploreKinds(source.copy(exploreUrl = "@js:'新规则::/new'")).items.single().title)
    }

    @Test fun controlsShareInfoMapWithLabelsActionsAndPageUrlExpressions() = runTest {
        val requests = mutableListOf<RequestSpec>()
        val parser = parser { spec ->
            requests += spec
            HttpResult(spec.url, spec.url, """<li><a href="book/1">正文书</a></li>""", 200)
        }
        val source = source(
            """[
            {"title":"排序","type":"select","chars":["hot","new"],"default":"hot"},
            {"title":"设置","type":"button","action":"source.setVariable('local');java.refreshExplore();"},
            {"title":"打开","url":"/list/{{infoMap.get('排序')}}/{{page}}",
                "viewName":"'排序：'+infoMap.get('排序')"}
        ]""",
        ).copy(ruleSearch = BookSource.SearchRule(bookList = "li", name = "a@text", bookUrl = "a@href"))
        val original = parser.exploreKinds(source)
        assertEquals("hot", original.values["排序"])
        val changed = parser.exploreAction(source, original.items[0], "new")
        assertEquals("排序：new", changed.items[2].displayTitle)
        parser.explore(source, changed.items[2].url.orEmpty(), page = 2)
        assertEquals("https://source.example/list/new/2", requests.last().url)
        parser.exploreAction(source, original.items[1])
        parser.explore(source, "/{{source.getVariable()}}/{{page}}")
        assertEquals("https://source.example/local/1", requests.last().url)
    }

    @Test fun controlValuesAreIsolatedBySourceAndPersistBeforeDebouncedActions() = runTest {
        val parser = parser()
        val first = source("""[{"title":"查询","type":"text"}]""")
        val second = first.copy(url = "https://second.example")
        parser.storeExploreValues(first, mapOf("查询" to "剑来"))
        assertEquals("剑来", parser.exploreKinds(first).values["查询"])
        assertNull(parser.exploreKinds(second).values["查询"])
    }

    @Test fun missingDiscoveryListFallsBackToSearchAndKeepsAllFields() = runTest {
        val parser = parser { spec ->
            HttpResult(
                spec.url,
                "https://redirect.example/list/1",
                """<li><a href="../book/1">书名</a><span class="author">作者</span><p>简介</p>
                <b>玄幻</b><i>最新章</i><em>10万字</em><img src="cover.jpg"></li>""",
                200,
            )
        }
        val source = source("全部::/list/1").copy(
            ruleExplore = BookSource.ExploreRule(name = "错误规则"),
            ruleSearch = BookSource.SearchRule(
                "li",
                "a@text",
                ".author@text",
                "a@href",
                "img@src",
                "p@text",
                "b@text",
                "i@text",
                "em@text",
            ),
        )
        val book = parser.explore(source, "/list/1").single()
        assertEquals("书名", book.name)
        assertEquals("作者", book.author)
        assertEquals("简介", book.intro)
        assertEquals("玄幻", book.kind)
        assertEquals("最新章", book.lastChapter)
        assertEquals("10万字", book.wordCount)
        assertEquals("https://redirect.example/book/1", book.bookUrl)
        assertEquals("https://redirect.example/list/cover.jpg", book.coverUrl)
    }
}
