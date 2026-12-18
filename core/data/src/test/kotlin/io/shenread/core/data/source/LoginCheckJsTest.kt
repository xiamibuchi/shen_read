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
 * `loginCheckJs`：每次拿到响应后执行的登录检测 / Cookie 清理钩子。
 *
 * 真实书源用它来清站点的限流 Cookie —— 例如 22k 小说会回
 * `Set-Cookie: ss_search_delay=1`，不清掉连续搜索永远返回空页。
 */
class LoginCheckJsTest {

    private val page = """<div class="item"><a class="n" href="/b/1">剑来</a></div>"""

    private class FakeHost : HostServices {
        val removed = ArrayList<String>()
        val set = ArrayList<String>()
        var body: String? = null
        var throwOnFetch = false

        override suspend fun fetch(spec: RequestSpec): HttpResult {
            if (throwOnFetch) error("网络挂了")
            return HttpResult(spec.url, spec.url, body, 200)
        }

        override fun getCookie(tag: String, key: String?): String = "a=1"
        override fun setCookie(tag: String, value: String) {
            set += value
        }
        override fun removeCookie(tag: String, url: String) {
            removed += "$tag|$url"
        }

        override suspend fun cacheFile(url: String, saveSeconds: Int): String? = null
        override fun readFile(path: String): ByteArray? = null
        override fun writeFile(path: String, data: ByteArray): String? = null
        override fun deleteFile(path: String): Boolean = false
        override suspend fun unArchive(zipPath: String): List<String> = emptyList()
        override suspend fun readArchiveText(archiveUrl: String, entryPath: String, charset: String?): String? = null

        override suspend fun readArchiveBytes(archiveUrl: String, entryPath: String): ByteArray? = null
    }

    private fun source(loginCheckJs: String?) = BookSource(
        url = "https://x.com",
        name = "测试源",
        searchUrl = "https://x.com/s?q={{key}}",
        loginCheckJs = loginCheckJs,
        ruleSearch = BookSource.SearchRule(
            bookList = "class.item",
            name = "tag.a@text",
            bookUrl = "tag.a@href",
        ),
    )

    @Test
    fun `login check js runs after each response`() = runTest {
        val host = FakeHost().apply { body = page }
        val parser = RuleSourceParser(host)

        parser.search(source("""cookie.removeCookie('https://x.com/s')"""), "剑来")

        assertThat(host.removed).hasSize(1)
        assertThat(host.removed.first()).isEqualTo("https://x.com|https://x.com/s")
    }

    @Test
    fun `login check js can read the response body`() = runTest {
        val host = FakeHost().apply { body = page }
        val parser = RuleSourceParser(host)

        // 脚本把响应体长度写进 Cookie，验证 result 是响应对象
        parser.search(source("""cookie.setCookie(result.url, 'len=' + result.body.length)"""), "剑来")

        assertThat(host.set).hasSize(1)
        assertThat(host.set.first()).contains("len=")
    }

    @Test
    fun `broken login check js does not break the request`() = runTest {
        val host = FakeHost().apply { body = page }
        val parser = RuleSourceParser(host)

        // 语法错误：搜索结果必须照常返回
        val hits = parser.search(source("function broken( { syntax"), "剑来")

        assertThat(hits).hasSize(1)
        assertThat(hits.first().name).isEqualTo("剑来")
    }

    @Test
    fun `no login check js means no extra work`() = runTest {
        val host = FakeHost().apply { body = page }
        val parser = RuleSourceParser(host)

        parser.search(source(null), "剑来")

        assertThat(host.removed).isEmpty()
        assertThat(host.set).isEmpty()
    }
}
