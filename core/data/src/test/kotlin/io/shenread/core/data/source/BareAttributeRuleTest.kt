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
 * 裸属性名子规则（`text` / `href` / `src`）。
 *
 * 书源里极常见：列表规则选出节点后，子规则直接写 `href` 而不是 `tag.a@href`。
 * 这是「对当前节点取属性」的语义（旧实现 `getResultLast` 的 else 分支）。
 *
 * 曾经的 bug：`getElementList` 把选中的节点转成 outerHTML 字符串，
 * 再解析时当前节点变成了 document，导致 `href` 取到空串 ——
 * 目录整章列表为空，而单元测试里若用 `tag.a@href` 写法则完全测不出来。
 */
class BareAttributeRuleTest {

    private val tocPage = """
        <dl class="Volume">
          <dd><a href="/c/1">第一章</a></dd>
          <dd><a href="/c/2">第二章</a></dd>
        </dl>
    """.trimIndent()

    private class FakeHost(private val body: String) : HostServices {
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

    private fun source(chapterUrlRule: String) = BookSource(
        url = "https://x.com",
        name = "裸属性源",
        ruleToc = BookSource.TocRule(
            chapterList = "class.Volume@tag.dd@a",
            chapterName = "text",
            chapterUrl = chapterUrlRule,
        ),
    )

    @Test
    fun `bare href sub-rule resolves per item`() = runTest {
        val chapters = RuleSourceParser(FakeHost(tocPage)).toc(source("href"), "https://x.com/toc")

        assertThat(chapters.map { it.title }).containsExactly("第一章", "第二章").inOrder()
        assertThat(chapters.map { it.url })
            .containsExactly("https://x.com/c/1", "https://x.com/c/2").inOrder()
    }

    @Test
    fun `explicit tag a rule gives the same result`() = runTest {
        val chapters = RuleSourceParser(FakeHost(tocPage)).toc(source("tag.a@href"), "https://x.com/toc")

        assertThat(chapters.map { it.url })
            .containsExactly("https://x.com/c/1", "https://x.com/c/2").inOrder()
    }
}
