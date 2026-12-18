package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** 正文净化是否真的接在了取正文的链路上。 */
class ContentFormattingTest {
    @Test
    fun `file sources can extract downloads directly from book info without content or toc rules`() = runTest {
        val host = Host().apply { body = "<div class='bookbutton'><a href='/book.zip?x=1&amp;y=2'>下载</a></div>" }
        val file = source("").copy(
            type = 3,
            ruleContent = null,
            ruleBookInfo = BookSource.BookInfoRule(downloadUrls = ".bookbutton@a@href"),
        )
        assertThat(RuleSourceParser(host).contentBody(file, "https://x.com/book/1")).isEqualTo(
            io.shenread.core.model.book.ChapterBody.File("https://x.com/book.zip?x=1&y=2"),
        )
    }

    @Test
    fun `audio url bypasses entity decoding and indentation`() = runTest {
        val host = Host().apply { body = "ignored" }
        val url = "https://cdn.example/a.mp3?token=A&amp;signature=B%2B%3D"
        val audio = source("@js:'$url'").copy(type = 1)
        val result = RuleSourceParser(host).contentBody(audio, "https://x.com/c/1")
        assertThat(result).isEqualTo(io.shenread.core.model.book.ChapterBody.Media(url))
    }

    @Test
    fun `images preserve order and resolve relative paths`() = runTest {
        val host = Host().apply { body = "ignored" }
        val images = source("@js:['/a.jpg','https://cdn.example/b.jpg','data:image/png;base64,AAAA']").copy(type = 2)
        val result = RuleSourceParser(host).contentBody(images, "https://x.com/c/1")
        assertThat(
            result,
        ).isEqualTo(
            io.shenread.core.model.book.ChapterBody.Images(
                listOf("https://x.com/a.jpg", "https://cdn.example/b.jpg", "data:image/png;base64,AAAA"),
            ),
        )
    }

    @Test
    fun `html images are extracted without formatting urls`() = runTest {
        val host = Host().apply { body = "<div id='content'><img src='/a.jpg'><img data-src='/b.jpg'></div>" }
        val result = RuleSourceParser(host).contentBody(source("id.content@html").copy(type = 2), "https://x.com/c/1")
        assertThat(
            result,
        ).isEqualTo(
            io.shenread.core.model.book.ChapterBody.Images(listOf("https://x.com/a.jpg", "https://x.com/b.jpg")),
        )
    }

    @Test
    fun `file and video return distinct typed bodies`() = runTest {
        val parser = RuleSourceParser(Host().apply { body = "ignored" })
        val source = source("@js:'https://cdn.example/file?x=1&amp;y=2'")
        assertThat(parser.contentBody(source.copy(type = 3), "https://x.com")).isEqualTo(
            io.shenread.core.model.book.ChapterBody.File("https://cdn.example/file?x=1&amp;y=2"),
        )
        assertThat(parser.contentBody(source.copy(type = 4), "https://x.com")).isEqualTo(
            io.shenread.core.model.book.ChapterBody.Media("https://cdn.example/file?x=1&amp;y=2", video = true),
        )
    }

    private val page = """
        <div id="content"><p>第一段&nbsp;&nbsp;内容</p><p>第二段</p></div>
    """.trimIndent()

    private class Host : HostServices {
        var body = ""
        override suspend fun fetch(spec: RequestSpec): HttpResult = HttpResult(spec.url, spec.url, body, 200)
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

    private fun source(contentRule: String) = BookSource(
        url = "https://x.com",
        name = "源",
        ruleContent = BookSource.ContentRule(content = contentRule),
    )

    @Test
    fun `html content is cleaned before returning`() = runTest {
        val host = Host().apply { body = page }
        val text = RuleSourceParser(host).content(source("id.content@html"), "https://x.com/c/1")

        assertThat(text).isNotNull()
        assertThat(text!!).doesNotContain("<p>")
        assertThat(text).doesNotContain("&nbsp;")
        assertThat(text).contains("第一段")
        assertThat(text).contains("第二段")
    }

    @Test
    fun `text content is cleaned too`() = runTest {
        val host = Host().apply { body = page }
        val text = RuleSourceParser(host).content(source("id.content@text"), "https://x.com/c/1")

        assertThat(text).doesNotContain("&nbsp;")
        assertThat(text).contains("第一段")
    }
}
