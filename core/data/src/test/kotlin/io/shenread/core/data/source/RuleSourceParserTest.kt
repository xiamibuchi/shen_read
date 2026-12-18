package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * 数据层 → 规则引擎的端到端验证。
 *
 * 用假站点 HTML 走完整链路：搜索 URL 规则 → 取响应 → 列表规则选中节点 →
 * 逐项套子规则 → 领域模型。这条链任何一环断掉，搜索都出不来结果。
 */
class RuleSourceParserTest {

    private val searchPage = """
        <html><body>
          <ul class="result">
            <li class="item">
              <a class="n" href="/book/1">剑来</a>
              <span class="a">烽火戏诸侯</span>
              <img class="c" src="/img/1.jpg"/>
            </li>
            <li class="item">
              <a class="n" href="/book/2">诡秘之主</a>
              <span class="a">爱潜水的乌贼</span>
              <img class="c" src="/img/2.jpg"/>
            </li>
          </ul>
        </body></html>
    """.trimIndent()

    private val tocPage = """
        <html><body><ul class="toc">
          <li><a href="/c/1">第一章</a></li>
          <li><a href="/c/2">第二章</a></li>
        </ul></body></html>
    """.trimIndent()

    private val contentPage = """
        <html><body><div id="content"><p>正文第一段。</p><p>正文第二段。</p></div></body></html>
    """.trimIndent()

    private val host = object : HostServices {
        val requested = ArrayList<String>()

        override suspend fun fetch(spec: RequestSpec): HttpResult {
            requested += spec.url
            val body = when {
                spec.url.contains("/c/") -> contentPage
                spec.url.contains("/toc") || spec.url.contains("/b/") -> tocPage
                else -> searchPage
            }
            return HttpResult(spec.url, spec.url, body, 200)
        }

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

    private val source = BookSource(
        url = "https://site.com",
        name = "测试源",
        searchUrl = "https://site.com/search?q={{key}}&page={{page}}",
        ruleSearch = BookSource.SearchRule(
            bookList = "class.result@tag.li",
            name = "class.n@text",
            author = "class.a@text",
            bookUrl = "class.n@href",
            coverUrl = "class.c@src",
        ),
    )

    private val parser = RuleSourceParser(host)

    @Test
    fun `search resolves url splits list and applies sub-rules per item`() = runTest {
        val results = parser.search(source, "剑来", page = 1)

        assertThat(host.requested).hasSize(1)
        // query 按 UTF-8 百分号编码是正确行为，断言编码后的形式
        assertThat(host.requested[0]).contains("%E5%89%91%E6%9D%A5")
        assertThat(host.requested[0]).contains("page=1")

        assertThat(results).hasSize(2)
        assertThat(results[0].name).isEqualTo("剑来")
        assertThat(results[0].author).isEqualTo("烽火戏诸侯")
        // 相对路径必须补全成绝对 URL，否则详情页取不到
        assertThat(results[0].bookUrl).isEqualTo("https://site.com/book/1")
        assertThat(results[0].coverUrl).isEqualTo("https://site.com/img/1.jpg")
        assertThat(results[1].name).isEqualTo("诡秘之主")
    }

    @Test
    fun `sub-rules apply per item not to the whole page`() = runTest {
        // 书源解析最典型的错误：拿整页套 `name` 会让所有结果都变成第一本
        val results = parser.search(source, "x")
        assertThat(results.map { it.name }).containsExactly("剑来", "诡秘之主").inOrder()
    }

    // ── 目录 + 正文（阅读主链路）────────────────────────────────

    private val readableSource = source.copy(
        ruleToc = BookSource.TocRule(
            chapterList = "class.toc@li",
            chapterName = "a@text",
            chapterUrl = "a@href",
        ),
        ruleContent = BookSource.ContentRule(content = "id.content@html"),
    )

    @Test
    fun `toc resolves chapter titles and absolute urls`() = runTest {
        val chapters = parser.toc(readableSource, "https://site.com/toc")

        assertThat(chapters).hasSize(2)
        assertThat(chapters[0].title).isEqualTo("第一章")
        assertThat(chapters[0].url).isEqualTo("https://site.com/c/1")
        assertThat(chapters[1].url).isEqualTo("https://site.com/c/2")
    }

    @Test
    fun `content extracts body text through the rule engine`() = runTest {
        // 这是「点开一本书能读到正文」的最后一段链路
        val text = parser.content(readableSource, "https://site.com/c/1")

        assertThat(text).isNotNull()
        assertThat(text).contains("正文第一段。")
        assertThat(text).contains("正文第二段。")
    }

    @Test
    fun `missing source rules yield empty instead of throwing`() = runTest {
        val bare = BookSource(url = "https://site.com", name = "空源")
        assertThat(parser.search(bare, "x")).isEmpty()
        assertThat(parser.toc(bare, "https://site.com/b/1")).isEmpty()
        assertThat(parser.content(bare, "https://site.com/c/1")).isNull()
    }
}
