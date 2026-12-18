package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpMethod
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.test.runTest
import org.junit.Test

class JsSearchCompatibilityTest {
    @Test fun searchVariablesAreBoundBeforeLibrariesAndRetainedInItemRules() = runTest {
        val requests = mutableListOf<RequestSpec>()
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                requests += spec
                return HttpResult(spec.url, spec.url, """[{"name":"三体","url":"/book"}]""", 200)
            }
        }
        val source = BookSource(
            "https://fixture.test",
            "variables",
            jsLib = "var libraryKey = key;",
            searchUrl = "@js: '/s?q=' + encodeURIComponent(key) + '&page=' + page",
            ruleSearch = BookSource.SearchRule(
                bookList = "$[*]",
                name = "@js: libraryKey + ':' + key + ':' + page",
                bookUrl = "$.url",
            ),
        )
        val parser = RuleSourceParser(host).apply { strictJs = true }
        val hit = parser.search(source, "三体", 2).single()
        assertThat(requests.single().url).isEqualTo("https://fixture.test/s?q=%E4%B8%89%E4%BD%93&page=2")
        assertThat(hit.name).isEqualTo("三体:三体:2")
    }

    @Test fun legacyPostAndLoginRetryUseTheReplacementResponse() = runTest {
        val requests = mutableListOf<RequestSpec>()
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                requests += spec
                val body = when {
                    spec.url.endsWith("/visitorLogin") -> """{"token":"fixture"}"""
                    spec.headers["Authorization"] == "Bearer fixture" -> """[{"name":"book","url":"/book"}]"""
                    else -> """{"statusCode":301}"""
                }
                return HttpResult(spec.url, spec.url, body, 200)
            }
        }
        val source = BookSource(
            "https://fixture.test",
            "legacy",
            searchUrl = """
                https://fixture.test/search,{"method":"POST",
                "body":{"title":"searchKey","page":{{searchPage}}}}
            """.trimIndent(),
            loginCheckJs = """
                var replacement = result;
                if (JSON.parse(result.body()).statusCode == 301) {
                    var login = java.connect('/visitorLogin,{"method":"POST","body":{}}');
                    var token = JSON.parse(login.body()).token;
                    replacement = java.connect(url,
                        JSON.stringify({Authorization: 'Bearer ' + token}));
                }
                replacement;
            """.trimIndent(),
            ruleSearch = BookSource.SearchRule(bookList = "$[*]", name = "$.name", bookUrl = "$.url"),
        )
        val parser = RuleSourceParser(host).apply { strictJs = true }
        assertThat(parser.search(source, "三体", 2).single().name).isEqualTo("book")
        assertThat(requests).hasSize(3)
        assertThat(requests.all { it.method == HttpMethod.POST }).isTrue()
        assertThat(requests.first().body).isEqualTo("""{"title":"三体","page":2}""")
        assertThat(requests.last().headers).containsEntry("Authorization", "Bearer fixture")
    }
}
