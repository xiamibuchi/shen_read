package io.shenread.engine.js

import com.google.common.truth.Truth.assertThat
import io.shenread.engine.SourceEngine
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import org.junit.Test

/**
 * JS 运行时集成测试。
 *
 * 验证「书源脚本真的能调到 `java.*`」这条链路：
 * 作用域绑定 → Rhino 求值 → 返回值归一化 → 引擎消费。
 */
class JsRuntimeTest {
    @Test fun downloadedFontPathsUseTheSourceFileNamespace() {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/number.ttf")).use { it.readBytes() }
        val host = object : HostServices by HostServices.Empty {
            override fun sourceReadFile(path: String, sourceKey: String?): ByteArray? =
                bytes.takeIf { path == "/downloads/source-scope-number.ttf" && sourceKey == "https://font.test" }
        }
        val runtime = JsRuntime(host, true).apply { bind(cookieTag = "https://font.test") }
        val glyph = runtime.evalJsOrThrow(
            "java.queryTTF('/downloads/source-scope-number.ttf').getGlyfIdByUnicode(48)",
            null,
        )
        assertThat((glyph as Number).toInt()).isEqualTo(1)
    }

    /** 记录请求并回放固定响应，用于验证 `java.get/post` 的落点。 */
    private class FakeHost : HostServices {
        val recorded = ArrayList<RequestSpec>()

        override suspend fun fetch(spec: RequestSpec): HttpResult {
            recorded += spec
            return HttpResult(
                url = spec.url,
                finalUrl = spec.url,
                body = """{"ok":true,"method":"${spec.method}"}""",
                statusCode = 200,
            )
        }

        override suspend fun cacheFile(url: String, saveSeconds: Int): String? = "/tmp/$url"
        override fun readFile(path: String): ByteArray? = "file-content".toByteArray()
        override fun writeFile(path: String, data: ByteArray): String? = path
        override fun deleteFile(path: String): Boolean = true
        override suspend fun unArchive(zipPath: String): List<String> = listOf("a.txt")
        override suspend fun readArchiveText(archiveUrl: String, entryPath: String, charset: String?): String? = "entry"
        override suspend fun readArchiveBytes(archiveUrl: String, entryPath: String): ByteArray? = byteArrayOf(1)
        override fun getCookie(tag: String, key: String?): String = "sid=abc"
        override fun setCookie(tag: String, value: String) = Unit
    }

    private val host = FakeHost()
    private val runtime = JsRuntime(host)
    private val engine = SourceEngine(runtime)

    @Test
    fun `java base64 helpers are reachable from script`() {
        assertThat(engine.evaluateJs("java.base64Encode('剑来')", null)).isEqualTo("5YmR5p2l")
        assertThat(engine.evaluateJs("java.hexEncodeToString('ab')", null)).isEqualTo("6162")
    }

    @Test
    fun `java toNumChapter works from script`() {
        assertThat(engine.evaluateJs("java.toNumChapter('第十二章')", null)).isEqualTo("第12章")
    }

    @Test
    fun `java get performs the request and exposes body`() {
        val body = engine.evaluateJs("java.get('https://a.com/x', {}).body", null)
        assertThat(body).isEqualTo("""{"ok":true,"method":"GET"}""")
        assertThat(host.recorded).hasSize(1)
        assertThat(host.recorded[0].url).isEqualTo("https://a.com/x")
    }

    @Test
    fun `java post sends body`() {
        val body = engine.evaluateJs(
            "java.post('https://a.com/x', 'k=v', {'Content-Type':'text/plain'}).body",
            null,
        ) as String
        assertThat(body).contains("POST")
        assertThat(host.recorded[0].body).isEqualTo("k=v")
    }

    @Test
    fun `java ajax returns plain text`() {
        val text = engine.evaluateJs("java.ajax('https://a.com/y')", null)
        assertThat(text).isEqualTo("""{"ok":true,"method":"GET"}""")
    }

    @Test
    fun `result binding is visible to script`() {
        engine.setContent("<a href='/b/1'>x</a>")
        val value = engine.evaluateJs("result.length", "<a href='/b/1'>x</a>")
        assertThat(value).isEqualTo(20)
    }

    @Test
    fun `variables round trip through put and get`() {
        runtime.bind(cookieTag = "test-source")
        runtime.putVariable("token", "abc")
        assertThat(engine.evaluateJs("java.get('x').cookie()", null)).isEqualTo("sid=abc")
        assertThat(host.recorded.single().cookieTag).isEqualTo("test-source")
        assertThat(runtime.getVariable("token")).isEqualTo("abc")
        assertThat(engine.evaluateJs("java.putVariable('token','updated'); java.getVariable('token')", null))
            .isEqualTo("updated")
        assertThat(runtime.getVariable("token")).isEqualTo("updated")
    }

    @Test
    fun `unbound scripts do not expose another source cookies`() {
        assertThat(engine.evaluateJs("java.get('x').cookie()", null)).isEqualTo("")
        assertThat(host.recorded.single().cookieTag).isNull()
    }

    @Test
    fun `script returning array is unwrapped to list`() {
        val result = engine.evaluateJs("['a','b']", null)
        assertThat(result).isInstanceOf(List::class.java)
        @Suppress("UNCHECKED_CAST")
        assertThat(result as List<Any?>).containsExactly("a", "b").inOrder()
    }

    @Test
    fun `script returning object is unwrapped to map`() {
        val result = engine.evaluateJs("({x: 1, y: 'z'})", null)
        assertThat(result).isInstanceOf(Map::class.java)
    }

    @Test
    fun `undefined unwraps to null`() {
        assertThat(engine.evaluateJs("undefined", null)).isNull()
    }

    @Test
    fun `syntax error does not throw to caller`() {
        // 书源里写错 JS 很常见，引擎必须降级为 null 而不是崩掉整个解析流程
        assertThat(engine.evaluateJs("function (", null)).isNull()
    }

    @Test
    fun `java queryTTF is reachable and parses a real font`() {
        // 用测试资源里的 number.ttf 走一遍「JS → JsBridge → 字体解析」全链路
        val bytes = checkNotNull(javaClass.getResourceAsStream("/number.ttf"))
            .use { it.readBytes() }
        val encoded = java.util.Base64.getEncoder().encodeToString(bytes)

        val glyphId = engine.evaluateJs("java.queryTTF('$encoded').getGlyfIdByUnicode(48)", null)
        // '0' 在该字体里映射到 glyph 1
        assertThat(glyphId).isEqualTo(1)
    }

    @Test
    fun `java replaceFont with identical fonts keeps text`() {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/number.ttf"))
            .use { it.readBytes() }
        val encoded = java.util.Base64.getEncoder().encodeToString(bytes)

        val result = engine.evaluateJs(
            "var f = java.queryTTF('$encoded'); java.replaceFont('012', f, f, false)",
            null,
        )
        assertThat(result).isEqualTo("012")
    }

    @Test
    fun `compiled script cache reuses across calls`() {
        repeat(5) { engine.evaluateJs("java.hexEncodeToString('z')", null) }
        assertThat(engine.evaluateJs("java.hexEncodeToString('z')", null)).isEqualTo("7a")
    }

    @Test
    fun `image src is independent from binary result while ordinary rules retain src`() {
        assertThat(runtime.evalJs("String(src)", "ordinary")).isEqualTo("ordinary")
        runtime.bindImageUrl("https://test/image")
        assertThat(runtime.evalJs("String(src) + ':' + result.length", byteArrayOf(1, 2)))
            .isEqualTo("https://test/image:2")
    }
}
