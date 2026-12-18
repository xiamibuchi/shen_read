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
 * 目录 / 正文翻页。
 *
 * 长书常把目录拆成多页，不跟随 `nextTocUrl` 就只拿到第一页；
 * 正文同理。旧项目语料里这两个字段有真实占比，之前完全没实现。
 */
class RuleSourcePaginationTest {

    /** 每页 2 章，共 3 页；第 3 页没有「下一页」链接。 */
    private val tocPages = mapOf(
        "https://x.com/toc?p=1" to """
            <ul class="toc">
              <li><a href="/c/1">第一章</a></li>
              <li><a href="/c/2">第二章</a></li>
            </ul>
            <a class="next" href="/toc?p=2">下一页</a>
        """.trimIndent(),
        "https://x.com/toc?p=2" to """
            <ul class="toc">
              <li><a href="/c/3">第三章</a></li>
              <li><a href="/c/4">第四章</a></li>
            </ul>
            <a class="next" href="/toc?p=3">下一页</a>
        """.trimIndent(),
        "https://x.com/toc?p=3" to """
            <ul class="toc">
              <li><a href="/c/5">第五章</a></li>
            </ul>
        """.trimIndent(),
    )

    /** 一章分两页正文。 */
    private val contentPages = mapOf(
        "https://x.com/c/1" to """
            <div id="c"><p>上半段</p></div>
            <a class="next" href="/c/1?p=2">下一页</a>
        """.trimIndent(),
        "https://x.com/c/1?p=2" to """<div id="c"><p>下半段</p></div>""".trimIndent(),
    )

    private class FakeHost(private val pages: Map<String, String>) : HostServices {
        val requested = ArrayList<String>()
        override suspend fun fetch(spec: RequestSpec): HttpResult {
            requested += spec.url
            return HttpResult(spec.url, spec.url, pages[spec.url], 200)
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

    private fun source(nextTocUrl: String? = null, nextContentUrl: String? = null) = BookSource(
        url = "https://x.com",
        name = "测试源",
        ruleToc = BookSource.TocRule(
            chapterList = "class.toc@tag.li",
            chapterName = "tag.a@text",
            chapterUrl = "tag.a@href",
            nextTocUrl = nextTocUrl,
        ),
        ruleContent = BookSource.ContentRule(
            content = "id.c@text",
            nextContentUrl = nextContentUrl,
        ),
    )

    @Test
    fun `toc follows next page links`() = runTest {
        val host = FakeHost(tocPages)
        val chapters = RuleSourceParser(host).toc(source(nextTocUrl = "class.next@href"), "https://x.com/toc?p=1")

        assertThat(chapters.map { it.title })
            .containsExactly("第一章", "第二章", "第三章", "第四章", "第五章").inOrder()
        assertThat(host.requested).hasSize(3)
    }

    @Test
    fun `toc stops when no next link`() = runTest {
        val host = FakeHost(tocPages)
        val chapters = RuleSourceParser(host).toc(source(), "https://x.com/toc?p=1")

        // 没配 nextTocUrl 就只拿第一页
        assertThat(chapters).hasSize(2)
        assertThat(host.requested).hasSize(1)
    }

    @Test
    fun `toc does not loop forever when next points to itself`() = runTest {
        val selfLoop = mapOf(
            "https://x.com/toc" to """
                <ul class="toc"><li><a href="/c/1">第一章</a></li></ul>
                <a class="next" href="/toc">下一页</a>
            """.trimIndent(),
        )
        val host = FakeHost(selfLoop)
        val chapters = RuleSourceParser(host).toc(source(nextTocUrl = "class.next@href"), "https://x.com/toc")

        assertThat(chapters).hasSize(1)
        // visited 去重挡住自我指向
        assertThat(host.requested).hasSize(1)
    }

    @Test
    fun `content joins paginated pages`() = runTest {
        val host = FakeHost(contentPages)
        val text = RuleSourceParser(host).content(source(nextContentUrl = "class.next@href"), "https://x.com/c/1")

        assertThat(text).isNotNull()
        assertThat(text!!).contains("上半段")
        assertThat(text).contains("下半段")
    }

    @Test
    fun `content without next rule reads single page`() = runTest {
        val host = FakeHost(contentPages)
        val text = RuleSourceParser(host).content(source(), "https://x.com/c/1")

        // 正文经 HtmlFormatter 净化后会带段落缩进
        assertThat(text).isEqualTo("　　上半段")
        assertThat(host.requested).hasSize(1)
    }

    @Test
    fun `missing page yields no crash`() = runTest {
        val host = FakeHost(emptyMap())
        assertThat(RuleSourceParser(host).toc(source(nextTocUrl = "class.next@href"), "https://x.com/toc")).isEmpty()
        assertThat(RuleSourceParser(host).content(source(), "https://x.com/c/1")).isNull()
    }
}
