package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.js.JsRuntime
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.test.runTest
import org.junit.Test

class SourceObjectCompatibilityTest {
    @Test fun dynamicRateControlsRequestsWithoutRewritingTheImportedSource() = runTest {
        val source = BookSource("https://dynamic-rate.test", "动态并发", concurrentRate = "1s")
        val facade = SourceScriptSupport.source(source, null)
        facade.putConcurrent("")
        val limiter = SourceRateLimiter()
        kotlinx.coroutines.withTimeout(500) {
            assertThat(limiter.acquire(source.url, source.concurrentRate)).isEqualTo(0L)
            assertThat(limiter.acquire(source.url, source.concurrentRate)).isEqualTo(0L)
        }
        assertThat(facade.concurrentRate).isEqualTo("1s")
    }

    @Test fun reviewExtensionAndCommentsRemainAvailableToSourceScripts() {
        val source = io.shenread.core.data.repository.RoomBookSourceRepository.parseSourceDefinition(
            """{
          "bookSourceUrl":"https://reviews.test","bookSourceName":"段评",
          "bookSourceComment":"script configuration",
          "ruleReview":{"reviewUrl":"https://reviews.test/list","contentRule":"content","postReviewUrl":"/post"}
        }""",
        )
        val runtime = JsRuntime(strict = true).apply { bind(source = SourceScriptSupport.source(source, null)) }
        assertThat(source.ruleReview?.postReviewUrl).isEqualTo("/post")
        assertThat(runtime.evalJsOrThrow("source.ruleReview.reviewUrl", null)).isEqualTo("https://reviews.test/list")
        assertThat(runtime.evalJsOrThrow("source.bookSourceComment", null)).isEqualTo("script configuration")
    }

    @Test fun purchaseOnlyRunsOnExplicitCallAndKeepsBookChapterLibraryAndBrowserContext() = runTest {
        val opened = mutableListOf<Pair<String, String?>>()
        val logged = mutableListOf<String>()
        val host = object : HostServices by HostServices.Empty {
            override fun openBrowser(
                url: String,
                title: String,
                html: String?,
                cookieTag: String?,
                preloadJs: String?,
                savePath: String?,
            ) {
                opened += url to cookieTag
            }
            override fun log(message: String) {
                logged += message
            }
        }
        val source = BookSource(
            "https://purchase.test",
            "购买",
            jsLib = "function paid(){return true}",
            ruleContent = BookSource.ContentRule(
                payAction = "java.log(book.name+':'+chapter.index+':'+title+':'+baseUrl);paid()",
            ),
        )
        val book = io.shenread.core.model.book.Book(
            io.shenread.core.model.book.BookId("purchase-fixture"), "书名", "作者", source.url,
            null, null, 0, 0, null, null, 0,
        )
        val chapter = io.shenread.core.model.book.BookChapter(book.id, 3, "第三章", url = source.url + "/chapter/3")
        val parser = RuleSourceParser(host)
        assertThat(logged).isEmpty()
        assertThat(parser.payAction(source, book, chapter)).isTrue()
        assertThat(logged).containsExactly("书名:3:第三章:https://purchase.test/chapter/3")
        val urlSource = source.copy(
            ruleContent = BookSource.ContentRule(payAction = "'https://purchase.test/pay/'+chapter.index"),
        )
        assertThat(parser.payAction(urlSource, book, chapter)).isFalse()
        assertThat(opened).containsExactly("https://purchase.test/pay/3" to source.url)
    }

    @Test fun sourceMethodsUseTheActualRuntimeAndRestoreOuterBindingsAfterFailure() {
        val source =
            BookSource("https://source-methods.test", "source API", header = "@js:JSON.stringify({Token:helper()})")
        val facade = SourceScriptSupport.source(source, null)
        val runtime = JsRuntime(strict = true).apply { bind(source = facade, baseUrl = source.url) }
        runtime.evalJsOrThrow("function helper(){return 'token'}", null)
        assertThat(runtime.evalJsOrThrow("source.getHeaderMap().get('Token')", null)).isEqualTo("token")
        val headersScript = """
            source.putLoginHeader('{"Authorization":"login"}');
            source.getHeaderMap(true).get('Authorization');
        """.trimIndent()
        assertThat(runtime.evalJsOrThrow(headersScript, null)).isEqualTo("login")
        assertThat(runtime.evalJsOrThrow("source.getHeaderMap('MD3-UA').get('User-Agent')", null))
            .isEqualTo("MD3-UA")
        assertThat(runtime.evalJsOrThrow("source.getHeaderMap('MD3-UA',true).get('Authorization')", null))
            .isEqualTo("login")
        val afterFailure = """
            try{source.evalJS("throw new Error('fixture')")}catch(e){};
            result + ':' + java.md5Encode('abc');
        """.trimIndent()
        assertThat(runtime.evalJsOrThrow(afterFailure, "outer")).isEqualTo("outer:900150983cd24fb0d6963f7d28e17f72")
        assertThat(runtime.evalJsOrThrow("source.evalJS(\"java.md5Encode('abc')\")", null))
            .isEqualTo("900150983cd24fb0d6963f7d28e17f72")
        assertThat(
            runtime.evalJsOrThrow(
                "source.evalJS('marker',function(bindings){bindings.put('marker','configured');})",
                null,
            ),
        ).isEqualTo("configured")
        facade.setTemporaryVariable("temporary")
        assertThat(facade.getTemporaryVariable()).isEqualTo("temporary")
        assertThat(SourceScriptSupport.source(source, null).getTemporaryVariable()).isNull()
    }

    @Test fun loginDefaultsAndLoginFunctionAreAvailableWithoutMakingAnUnsolicitedRequest() {
        val source = BookSource(
            "https://source-login.test",
            "登录",
            loginUrl = "@js:function login(){source.put('logged','yes');}",
            loginUi = """[{"name":"account","default":"guest"},{"name":"submit","type":"button"}]""",
        )
        val facade = SourceScriptSupport.source(source, null)
        JsRuntime(strict = true).bind(source = facade, baseUrl = source.url)
        assertThat(facade.getLoginInfoMap()).containsExactly("account", "guest")
        assertThat(facade.get("logged")).isEmpty()
        facade.login()
        assertThat(facade.get("logged")).isEqualTo("yes")
        facade.removeLoginInfo()
        assertThat(facade.getLoginInfo()).isEmpty()
    }

    @Test fun refreshingLibraryActuallyDownloadsTheNextVersionAndRefreshExploreInvalidatesCachedKinds() = runTest {
        var libraryVersion = 1
        var kindsVersion = 1
        var libraryRequests = 0
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                val body = if (spec.url.endsWith("helper.js")) {
                    libraryRequests++
                    "function helper(){return $libraryVersion;}"
                } else {
                    "$kindsVersion"
                }
                return HttpResult(spec.url, spec.url, body, 200)
            }
        }
        val source = BookSource(
            "https://source-refresh.test",
            "刷新",
            eventListener = true,
            jsLib = """{"helper":"https://source-refresh.test/helper.js"}""",
            exploreUrl = """@js:
                var host='https://source-refresh.test';
                '分类'+java.ajax(host+'/version')+'::'+host+'/list';
            """.trimIndent(),
            ruleContent = BookSource.ContentRule(callBackJs = "source.refreshJSLib();source.refreshExplore();true"),
        )
        val parser = RuleSourceParser(host)
        assertThat(parser.exploreKinds(source).items.single().title).isEqualTo("分类1")
        kindsVersion = 2
        assertThat(parser.exploreKinds(source).items.single().title).isEqualTo("分类1")
        libraryVersion = 2
        assertThat(parser.sourceEvent(source, "clickCustomButton")).isTrue()
        assertThat(parser.exploreKinds(source).items.single().title).isEqualTo("分类2")
        assertThat(libraryRequests).isEqualTo(2)
    }
}
