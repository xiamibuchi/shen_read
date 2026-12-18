package io.shenread.engine.js

import com.google.common.truth.Truth.assertThat
import io.shenread.engine.url.HttpMethod
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import org.junit.Test

class JsResponseCompatibilityTest {
    @Test fun rawResponsePreservesPostRequestAndBinaryBytesAcrossIndependentReads() {
        val spec = RequestSpec(
            "https://fixture.test/post",
            method = io.shenread.engine.url.HttpMethod.POST,
            headers = mapOf("Content-Type" to "application/octet-stream"),
            bodyBytes = byteArrayOf(0, -1, 7),
        )
        val response = JsResponse(
            "00ff80", 200, spec.url, spec.url,
            mapOf("Content-Type" to listOf("application/octet-stream")), "", null,
            responseBytes = byteArrayOf(0, -1, -128), requestSpec = spec,
        )
        assertThat(response.raw().request.method).isEqualTo("POST")
        assertThat(response.raw().request.body?.contentLength()).isEqualTo(3L)
        assertThat(response.raw().body.bytes()).isEqualTo(byteArrayOf(0, -1, -128))
        assertThat(response.raw().body.bytes()).isEqualTo(byteArrayOf(0, -1, -128))
        assertThat(response.toHttpResult().request?.method).isEqualTo(io.shenread.engine.url.HttpMethod.POST)
    }

    @Test fun responseCookiesRemainReadableWithoutEnablingThePersistentCookieJar() {
        val response = JsResponse(
            "",
            200,
            "https://fixture.test",
            "https://fixture.test",
            mapOf("Set-Cookie" to listOf("server=2; Path=/; HttpOnly", "signature=x=y; Secure")),
            "old=1; server=1",
            null,
        )
        assertThat(response.cookies()).containsExactly("old", "1", "server", "2", "signature", "x=y")
        val runtime = JsRuntime(strict = true)
        assertThat(runtime.evalJsOrThrow("result.cookies().get('server')", response)).isEqualTo("2")
    }
    private val requests = mutableListOf<RequestSpec>()
    private val host = object : HostServices by HostServices.Empty {
        override suspend fun fetch(spec: RequestSpec): HttpResult {
            requests += spec
            return HttpResult(
                spec.url,
                "https://fixture.test/final",
                "payload",
                201,
                mapOf("Location" to listOf("/next")),
            )
        }
    }

    @Test fun responseSupportsPropertyAndMethodAccessWithoutLosingHeaders() {
        val runtime = JsRuntime(host, true)
        assertThat(runtime.evalJsOrThrow("java.connect('https://fixture.test').body", null)).isEqualTo("payload")
        assertThat(runtime.evalJsOrThrow("java.connect('https://fixture.test').body()", null)).isEqualTo("payload")
        assertThat(
            runtime.evalJsOrThrow("String(java.connect('https://fixture.test').body)", null),
        ).isEqualTo("payload")
        assertThat(runtime.evalJsOrThrow("java.connect('https://fixture.test').body.substring(0, 3)", null))
            .isEqualTo("pay")
        assertThat(runtime.evalJsOrThrow("java.connect('https://fixture.test').body.length", null)).isEqualTo(7)
        assertThat(runtime.evalJsOrThrow("java.connect('https://fixture.test').url()", null))
            .isEqualTo("https://fixture.test/final")
        assertThat(runtime.evalJsOrThrow("java.connect('https://fixture.test').code()", null)).isEqualTo(201)
        assertThat(runtime.evalJsOrThrow("java.connect('https://fixture.test').headers().get('location')", null))
            .isEqualTo("/next")
        assertThat(runtime.evalJsOrThrow("java.connect('https://fixture.test').raw().request().url().host()", null))
            .isEqualTo("fixture.test")
    }

    @Test fun nestedBridgeRequestsResolveOptionsAndShareSearchBindings() {
        val runtime = JsRuntime(host, true).apply {
            bind(baseUrl = "https://fixture.test/", cookieTag = "source")
            setSearchKey("三体")
            setPage(3)
        }
        runtime.evalJsOrThrow(
            """java.connect('/search,{"method":"POST","body":{"title":"{{key}}","page":{{page}}}}').body()""",
            null,
        )
        val request = requests.single()
        assertThat(request.url).isEqualTo("https://fixture.test/search")
        assertThat(request.method).isEqualTo(HttpMethod.POST)
        assertThat(request.body).isEqualTo("""{"title":"三体","page":3}""")
        assertThat(request.cookieTag).isEqualTo("source")
        assertThat(runtime.evalJsOrThrow("key + ':' + searchKey + ':' + searchPage", null)).isEqualTo("三体:三体:3")
        assertThat(runtime.evalJsOrThrow("java.put('page', page); java.get('page')", null)).isEqualTo("3")
        assertThat(runtime.evalJsOrThrow("java.getVariable('missingVariable')", null)).isEqualTo("")
    }

    @Test fun inlineDataAndVariableReadsDoNotMakeHttpRequests() {
        val runtime = JsRuntime(host, true)
        assertThat(runtime.evalJsOrThrow("java.ajax('data:;base64,5LiJ5L2T')", null)).isEqualTo("三体")
        assertThat(runtime.evalJsOrThrow("java.connect('data:,a+b%20c').body()", null)).isEqualTo("a+b c")
        assertThat(requests).isEmpty()
    }
}
