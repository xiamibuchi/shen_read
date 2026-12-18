package io.shenread.engine

import com.google.common.truth.Truth.assertThat
import io.shenread.engine.js.HostServices
import io.shenread.engine.js.JsRuntime
import org.junit.Test

/**
 * `@webjs` 的分流契约。
 *
 * 关键语义：`@webjs:` 必须交给**宿主 WebView**执行，而不是在 Rhino 里跑。
 * 这类书源的内容是页面脚本渲染出来的，用 Rhino 跑同一段 JS 只会得到空骨架 ——
 * 而且不会报错，属于「静默失效」。
 *
 * 这里用假宿主验证分流本身（不需要真实浏览器），
 * 真实 WebView 的行为另由端到端验证覆盖。
 */
class WebJsRoutingTest {

    private class FakeHost(private val webViewResult: String?) : HostServices {
        var webViewCalls = 0
        var evalCalls = 0
        var lastScript: String? = null
        var lastUrl: String? = null

        override fun webView(html: String?, url: String?, js: String?, cacheFirst: Boolean): String? {
            webViewCalls++
            lastScript = js
            lastUrl = url
            return webViewResult
        }

        override suspend fun fetch(spec: io.shenread.engine.url.RequestSpec): io.shenread.engine.url.HttpResult =
            error("unused")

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

    @Test
    fun `webjs rule goes through host webview`() {
        val host = FakeHost("来自浏览器")
        val engine = SourceEngine(JsRuntime(host)).setContent("<a>hi</a>")

        val result = engine.getStringList("@webjs:document.querySelector('a').innerText")

        assertThat(result).containsExactly("来自浏览器")
        assertThat(host.webViewCalls).isEqualTo(1)
        assertThat(host.lastScript).contains("querySelector")
    }

    @Test
    fun `js rule does not touch webview`() {
        val host = FakeHost("不该被用到")
        val engine = SourceEngine(JsRuntime(host)).setContent("<a>hi</a>")

        val result = engine.getStringList("@js:'直接算'")

        assertThat(result).containsExactly("直接算")
        assertThat(host.webViewCalls).isEqualTo(0)
    }

    @Test
    fun `webjs receives base url`() {
        val host = FakeHost("x")
        val engine = SourceEngine(JsRuntime(host))
            .setContent("<a>hi</a>", baseUrl = "https://site.com/page")

        engine.getStringList("@webjs:1+1")

        assertThat(host.lastUrl).isEqualTo("https://site.com/page")
    }

    @Test
    fun `webview failure yields empty instead of crashing`() {
        val host = FakeHost(null)
        val engine = SourceEngine(JsRuntime(host)).setContent("<a>hi</a>")

        assertThat(engine.getStringList("@webjs:1+1")).isEmpty()
    }
}
