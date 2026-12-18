package io.shenread.core.data.source

import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SourcePageScriptsTest {
    @Test fun removingPageLoginHeadersClearsTheSourceCookieAsWell() {
        val cookies = mutableListOf<String?>()
        val host = object : HostServices by HostServices.Empty {
            override fun setCookie(tag: String, url: String, value: String) {
                cookies += value
            }
            override fun removeCookie(tag: String, url: String) {
                cookies += null
            }
        }
        val page = SourcePageScripts(BookSource("https://login.test", "登录"), null, host, null)
        try {
            page.call("putLoginHeader", """["{\"Cookie\":\"session=test\"}"]""")
            assertEquals("session=test", cookies.last())
            page.call("source.removeLoginHeader", "[]")
            assertEquals(null, cookies.last())
            assertEquals("", page.call("getLoginHeader", "[]"))
        } finally {
            page.close()
        }
    }

    @Test fun webpageSourceMetadataIncludesRulesAndBranchAliasesWithoutRawPayload() {
        val source = BookSource(
            "https://metadata.test",
            "元数据",
            type = 1,
            group = "听书",
            rawJson = """{"bookSourceComment":"说明","variableComment":"变量"}""",
            ruleReview = BookSource.ReviewRule(reviewUrl = "/reviews"),
        )
        val page = SourcePageScripts(source, null, HostServices.Empty, null)
        try {
            val metadata = com.google.gson.JsonParser.parseString(page.call("getSource", "[]")).asJsonObject
            assertEquals(1, metadata["bookSourceType"].asInt)
            assertEquals("听书", metadata["bookSourceGroup"].asString)
            assertEquals("说明", metadata["bookSourceComment"].asString)
            assertEquals("变量", metadata["variableComment"].asString)
            assertEquals("/reviews", metadata["ruleReview"].asJsonObject["reviewUrl"].asString)
            assertTrue(!metadata.has("rawJson"))
        } finally {
            page.close()
        }
    }

    @Test fun webpageFacadeRetainsTypedSourceMethodsAndSharedBinaryCacheAcrossCalls() {
        val disk = mutableMapOf<Pair<String?, String>, ByteArray>()
        val host = object : HostServices by HostServices.Empty {
            override fun sourceWriteFile(path: String, data: ByteArray, sourceKey: String?): String {
                disk[sourceKey to path] = data
                return path
            }
            override fun sourceReadFile(path: String, sourceKey: String?): ByteArray? = disk[sourceKey to path]
            override fun sourceDeleteFile(path: String, sourceKey: String?): Boolean =
                disk.remove(sourceKey to path) != null
        }
        val page =
            SourcePageScripts(
                BookSource("https://page-source-api.test", "网页", header = """{"X-Test":"value"}"""),
                null,
                host,
                null,
            )
        val key = java.util.UUID.randomUUID().toString()
        try {
            assertTrue(page.call("source.getHeaderMap", "[]").contains("X-Test"))
            page.call("source.setTemporaryVariable", """["temporary"]""")
            assertEquals("\"temporary\"", page.call("source.getTemporaryVariable", "[]"))
            page.call("cache.putBytes", """["$key",[0,255,128],0]""")
            assertEquals("[0,-1,-128]", page.call("cache.getByteArray", """["$key"]"""))
            page.call("cache.delete", """["$key"]""")
            assertEquals("null", page.call("cache.getByteArray", """["$key"]"""))
        } finally {
            page.close()
        }
    }

    @get:Rule val temporary = TemporaryFolder()

    @Test fun fileBridgeKeepsBinaryHeadersDnsAndRhinoSemantics() {
        val root = temporary.newFolder()
        val requests = mutableListOf<RequestSpec>()
        val host = object : HostServices by HostServices.Empty {
            override fun pageFileRoot(sourceKey: String): String = root.absolutePath
            override suspend fun fetchBytes(spec: RequestSpec): ByteArray {
                requests += spec
                return "function library(){return 'cached';}".toByteArray()
            }
        }
        val source = BookSource(
            "https://files.test",
            "文件",
            jsLib = "var loaded=java.cacheFile('library.js',60);var decoded=java.base64Decode('5Lit5paH');",
        )
        val page = SourcePageScripts(source, null, host, null) {
            RequestSpec("https://files.test/dir/page", dnsIp = "127.0.0.1", headers = mapOf("X-Source" to "yes"))
        }
        try {
            val expected = "function library(){return 'cached';}"
            assertEquals(expected, page.call("cacheFile", """["library.js",60]"""))
            assertEquals(expected, page.call("importScript", """["https://files.test/dir/library.js"]"""))
            assertEquals(1, requests.size)
            assertEquals("127.0.0.1", requests.single().dnsIp)
            assertEquals("yes", requests.single().headers["X-Source"])
            val path = page.call("downloadFile", """["4142","https://files.test/book.txt"]""")
            assertEquals("AB", page.call("readTxtFile", """["$path"]"""))
            assertEquals("AB", page.call("run", """["java.readTxtFile('$path')"]"""))
            assertEquals("true", page.call("run", """["java.getFile('$path').exists()"]"""))
            assertEquals("中文", page.call("run", """["decoded"]"""))
        } finally {
            page.close()
        }
    }

    @Test fun navigationResolvesRelativeUrlsAndCarriesSourceCookieAndPreload() {
        val calls = mutableListOf<List<String?>>()
        val host = object : HostServices by HostServices.Empty {
            override fun openBrowser(
                url: String,
                title: String,
                html: String?,
                cookieTag: String?,
                preloadJs: String?,
                savePath: String?,
            ) {
                calls += listOf(url, title, html, cookieTag, preloadJs, savePath)
            }
        }
        val page = SourcePageScripts(BookSource("https://nav.test", "导航"), null, host, null) {
            RequestSpec("https://nav.test/chapter/page")
        }
        try {
            page.call("startBrowser", """["../login","登录","<b>verify</b>"]""")
            assertEquals(
                listOf("https://nav.test/login", "登录", "<b>verify</b>", "https://nav.test", null, null),
                calls.single(),
            )
            page.call("run", """["java.showBrowser('/news','<p>news</p>','window.ready=true')"]""")
            assertEquals("window.ready=true", calls.last()[4])
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                page.call("openUrl", """["file:///private/data"]""")
            }
        } finally {
            page.close()
        }
    }

    @Test fun relativeAjaxUsesTheCurrentDocumentAndRuntimeVariablesSurviveSeparateRuns() {
        val requests = mutableListOf<RequestSpec>()
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                requests += spec
                return HttpResult(spec.url, spec.url, "正文", 200)
            }
        }
        val page = SourcePageScripts(BookSource("https://source.test", "书源"), null, host, null) {
            RequestSpec("https://source.test/novel/chapter", dnsIp = "127.0.0.1")
        }
        try {
            assertEquals("正文", page.call("ajax", """["next"]"""))
            assertEquals("https://source.test/novel/next", requests.single().url)
            assertEquals("127.0.0.1", requests.single().dnsIp)
            page.call("run", """["java.putVariable('saved','value');"]""")
            assertEquals("value", page.call("run", """["java.getVariable('saved');"]"""))
        } finally {
            page.close()
        }
    }
}
