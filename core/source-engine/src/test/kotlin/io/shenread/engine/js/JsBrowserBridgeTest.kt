package io.shenread.engine.js

import com.google.common.truth.Truth.assertThat
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertThrows
import org.junit.Test

class JsBrowserBridgeTest {
    @Test
    fun browserCompletionRefetchesWithTheSameSourceCookieNamespace() {
        var requested: RequestSpec? = null
        val host = object : HostServices by HostServices.Empty {
            override suspend fun startBrowserAwait(
                url: String,
                title: String,
                html: String?,
                cookieTag: String?,
            ): HttpResult {
                assertThat(cookieTag).isEqualTo("source-a")
                return HttpResult(url, "https://example.org/verified", "browser page", 200)
            }
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                requested = spec
                return HttpResult(spec.url, spec.url, "refetched", 200)
            }
        }
        val bridge = JsBridge(host).apply { cookieTag = "source-a" }
        val result = bridge.startBrowserAwait("https://example.org/book", "验证")
        assertThat(result.body).isEqualTo("refetched")
        assertThat(requested?.cookieTag).isEqualTo("source-a")
        requested = null
        assertThat(bridge.startBrowserAwait("https://example.org/book", "验证", false).body).isEqualTo("browser page")
        assertThat(requested).isNull()
    }

    @Test
    fun cancelledVerificationDoesNotResumeNetworkRequests() {
        val host = object : HostServices by HostServices.Empty {
            override suspend fun startBrowserAwait(
                url: String,
                title: String,
                html: String?,
                cookieTag: String?,
            ): HttpResult? = throw CancellationException("cancelled")
        }
        assertThrows(CancellationException::class.java) {
            JsBridge(host).startBrowserAwait("https://example.org", "验证")
        }
    }

    @Test
    fun manualCaptchaAndNonWaitingPagesReachTheHost() {
        var opened = ""
        val host = object : HostServices by HostServices.Empty {
            override fun openBrowser(
                url: String,
                title: String,
                html: String?,
                cookieTag: String?,
                preloadJs: String?,
                savePath: String?,
            ) {
                opened = "$cookieTag:$url:$preloadJs:$savePath"
            }
            override suspend fun verificationCode(imageUrl: String, cookieTag: String?): String = "$cookieTag:1234"
        }
        val bridge = JsBridge(host).apply { cookieTag = "source-a" }
        bridge.showBrowser("https://example.org", preloadJs = "ready()", savePath = "page.html")
        assertThat(opened).isEqualTo("source-a:https://example.org:ready():page.html")
        assertThat(bridge.getVerificationCode("https://example.org/captcha")).isEqualTo("source-a:1234")
    }
}
