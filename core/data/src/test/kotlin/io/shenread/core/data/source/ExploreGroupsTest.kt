package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test
import java.util.concurrent.Executors

/**
 * `exploreUrl` 分组解析与发现页抓取。
 *
 * 真实书源里有三种写法，认不出任何一种都会让整类源的发现页失效。
 */
class ExploreGroupsTest {

    private val parser = RuleSourceParser(EmptyHost)

    private object EmptyHost : HostServices {
        override suspend fun fetch(spec: RequestSpec): HttpResult = HttpResult(spec.url, spec.url, "", 200)

        override suspend fun cacheFile(url: String, saveSeconds: Int): String? = null
        override fun readFile(path: String): ByteArray? = null
        override fun writeFile(path: String, data: ByteArray): String? = null
        override fun deleteFile(path: String): Boolean = false
        override suspend fun unArchive(zipPath: String): List<String> = emptyList()
        override suspend fun readArchiveText(archiveUrl: String, entryPath: String, charset: String?): String? = null

        override suspend fun readArchiveBytes(archiveUrl: String, entryPath: String): ByteArray? = null
        override fun getCookie(tag: String, key: String?): String = ""
        override fun setCookie(tag: String, value: String) = Unit
    }

    private fun source(exploreUrl: String?) = BookSource(url = "https://x.com", name = "发现源", exploreUrl = exploreUrl)

    @Test
    fun `parses json array form`() {
        val groups = parser.exploreGroups(
            source("""[{"title":"玄幻","url":"/lei/1/{{page}}/"},{"title":"都市","url":"/lei/2/{{page}}/"}]"""),
        )
        assertThat(groups.map { it.first }).containsExactly("玄幻", "都市").inOrder()
        assertThat(groups.map { it.second }).containsExactly("/lei/1/{{page}}/", "/lei/2/{{page}}/").inOrder()
    }

    @Test
    fun `skips json group headers without url`() {
        val groups = parser.exploreGroups(
            source("""[{"title":"全部作品","url":""},{"title":"玄幻","url":"/a"}]"""),
        )
        assertThat(groups).hasSize(1)
        assertThat(groups.single().first).isEqualTo("玄幻")
    }

    @Test
    fun `parses legacy name separator form`() {
        val groups = parser.exploreGroups(source("玄幻::/lei/1/{{page}}/,都市::/lei/2/{{page}}/"))
        assertThat(groups.map { it.first }).containsExactly("玄幻", "都市").inOrder()
    }

    @Test
    fun `js form is not statically parsed`() {
        assertThat(parser.exploreGroups(source("""@js: var a = [];"""))).isEmpty()
    }

    @Test
    fun `blank explore url yields nothing`() {
        assertThat(parser.exploreGroups(source(null))).isEmpty()
        assertThat(parser.exploreGroups(source("   "))).isEmpty()
    }

    @Test
    fun `explore parses items from discovery page`() = runTest {
        val page = """<div class="b"><a class="t" href="/book/1">剑来</a><span class="a">烽火</span></div>
                      <div class="b"><a class="t" href="/book/2">诡秘之主</a><span class="a">乌贼</span></div>"""
        val host = object : HostServices by EmptyHost {
            override suspend fun fetch(spec: RequestSpec): HttpResult = HttpResult(spec.url, spec.url, page, 200)
        }
        val src = BookSource(
            url = "https://x.com",
            name = "发现源",
            exploreUrl = """[{"title":"全部","url":"/list/{{page}}"}]""",
            ruleExplore = BookSource.ExploreRule(
                bookList = "class.b",
                name = "class.t@text",
                author = "class.a@text",
                bookUrl = "class.t@href",
            ),
        )
        val items = RuleSourceParser(host).explore(src, "/list/{{page}}")
        assertThat(items.map { it.name }).containsExactly("剑来", "诡秘之主").inOrder()
        assertThat(items.first().bookUrl).isEqualTo("https://x.com/book/1")
    }

    @Test
    fun `explore without rule returns empty`() = runTest {
        val src = BookSource(url = "https://x.com", name = "x", exploreUrl = """[{"title":"a","url":"/a"}]""")
        assertThat(parser.explore(src, "/a")).isEmpty()
    }

    @Test
    fun `discovery sends numeric page and resolves links against redirected page`() = runTest {
        var requestedUrl: String? = null
        val host = object : HostServices by EmptyHost {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                requestedUrl = spec.url
                return HttpResult(
                    spec.url,
                    "https://new.example/catalog/list/1",
                    """<div class="b"><a href="../book/1">剑来</a><img src="covers/1.jpg"></div>
                        <div class="b"><a href="../book/1">剑来</a></div>
                        <div class="b"><a>无链接</a></div>""",
                    200,
                )
            }
        }
        val src = source("/list/{{page}}").copy(
            ruleExplore = BookSource.ExploreRule(
                bookList = "class.b",
                name = "tag.a@text",
                bookUrl = "tag.a@href",
                coverUrl = "tag.img@src",
            ),
        )
        val items = RuleSourceParser(host).explore(src, "/list/{{page}}", page = 2)
        assertThat(requestedUrl).isEqualTo("https://x.com/list/2")
        assertThat(items).hasSize(1)
        assertThat(items.single().bookUrl).isEqualTo("https://new.example/catalog/book/1")
        assertThat(items.single().coverUrl).isEqualTo("https://new.example/catalog/list/covers/1.jpg")
    }

    @Test
    fun `discovery evaluates synchronous script requests off the caller thread`() = runTest {
        val threads = mutableListOf<String>()
        val host = object : HostServices by EmptyHost {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                threads += Thread.currentThread().name
                val body = if (spec.url.endsWith("helper")) "helper" else """<a href="/book/1">剑来</a>"""
                return HttpResult(spec.url, spec.url, body, 200)
            }
        }
        val src = source("/list/1").copy(
            jsLib = "java.ajax('https://x.com/helper');",
            ruleExplore = BookSource.ExploreRule(bookList = "tag.a", name = "text", bookUrl = "href"),
        )
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "explore-caller")
        }.asCoroutineDispatcher().use { caller ->
            withContext(caller) { RuleSourceParser(host).explore(src, "/list/1") }
        }
        assertThat(threads).isNotEmpty()
        assertThat(threads).doesNotContain("explore-caller")
    }
}
