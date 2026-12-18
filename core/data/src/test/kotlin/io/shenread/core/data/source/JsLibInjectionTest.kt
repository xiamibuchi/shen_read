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
 * 源级 `jsLib` 注入。
 *
 * 大量书源把辅助函数写在 `jsLib` 里，规则直接调用（如 `getUrl(x)`）。
 * 不先执行 jsLib，规则里的函数全是 undefined → 静默返回空，且不报错。
 */
class JsLibInjectionTest {

    private val page = """<div id="c">正文</div>"""

    private class FakeHost : HostServices {
        override suspend fun fetch(spec: RequestSpec): HttpResult =
            HttpResult(spec.url, spec.url, """<div id="c">正文</div>""", 200)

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

    private fun source(jsLib: String?) = BookSource(
        url = "https://x.com",
        name = "带 jsLib 的源",
        jsLib = jsLib,
        ruleContent = BookSource.ContentRule(
            // 规则直接调用 jsLib 里定义的两个函数
            content = """id.c@text@js:decorate(prefix + result)""",
        ),
    )

    @Test
    fun `jsLib functions are available to rules`() = runTest {
        val text = RuleSourceParser(FakeHost()).content(
            source(jsLib = "var prefix = '《'; function decorate(s) { return s + '》'; }"),
            "https://x.com/c/1",
        )
        // 正文会经过 HtmlFormatter 净化：首段统一加全角缩进
        assertThat(text).isEqualTo("　　《正文》")
    }

    @Test
    fun `missing jsLib makes the rule fall back to empty rather than crash`() = runTest {
        val text = RuleSourceParser(FakeHost()).content(source(jsLib = null), "https://x.com/c/1")
        // 函数未定义 → Rhino 抛错被吞掉 → 无结果，而不是崩溃
        assertThat(text).isNull()
    }

    @Test
    fun `broken jsLib does not break the whole source`() = runTest {
        // jsLib 语法错误：不能让整条链路挂掉
        val text = RuleSourceParser(FakeHost()).content(
            source(jsLib = "function broken( { syntax error"),
            "https://x.com/c/1",
        )
        assertThat(text).isNull()
    }
}
