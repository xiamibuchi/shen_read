package io.shenread.core.data.source

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.engine.url.HttpMethod
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/** Bounded WebView requests for rendered content and media URL interception. */
@Singleton
class WebContentLoader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sourceDns: io.shenread.core.data.repository.SourceDnsRepository? = null,
    private val sources: io.shenread.core.contracts.repository.BookSourceRepository? = null,
    private val sessions: io.shenread.core.data.repository.SourceSessionRepository? = null,
    private val browser: SourceBrowserRequests? = null,
    private val navigation: SourceNavigationRequests? = null,
) {
    private val session = Mutex()
    private val transport by lazy {
        OkHttpHostServices(
            60,
            sourceDns = sourceDns,
            browser = browser,
            navigation = navigation,
        )
    }

    internal fun intercept(spec: RequestSpec, request: WebResourceRequest): WebResourceResponse? =
        interceptSourceWebRequest(spec, request, transport)
    internal fun pageTransport(spec: () -> RequestSpec): SourcePageTransport {
        val scriptsState = lazy {
            val value = spec()
            val source =
                kotlinx.coroutines.runBlocking(Dispatchers.IO) { value.cookieTag?.let { sources?.getSource(it) } }
                    ?: io.shenread.core.model.source.BookSource(value.cookieTag ?: value.url, value.url)
            SourcePageScripts(source, null, sourcePageHost(context, transport), sessions, spec)
        }
        return SourcePageTransport(context, spec, transport) { method, args ->
            scriptsState.value.call(method, args)
        }.apply {
            onClose = { if (scriptsState.isInitialized()) scriptsState.value.close() }
        }
    }

    suspend fun fetch(spec: RequestSpec, script: String?, sourceRegex: String?): HttpResult {
        val match = sourceRegex?.takeIf { it.isNotBlank() }?.let(::Regex)
        if (match?.matches(spec.url) == true) return HttpResult(spec.url, spec.url, spec.url, HTTP_OK)
        val userAgent = withContext(Dispatchers.Main) { android.webkit.WebSettings.getDefaultUserAgent(context) }
        val request = if (spec.headers.keys.any { it.equals("User-Agent", true) }) {
            spec
        } else {
            spec.copy(headers = spec.headers + ("User-Agent" to userAgent))
        }
        return withTimeoutOrNull(spec.timeoutMs ?: TIMEOUT_MS) {
            session.withLock {
                val response = transport.fetch(request)
                val source = request.cookieTag?.let { sources?.getSource(it) }
                    ?: io.shenread.core.model.source.BookSource(request.cookieTag ?: request.url, request.url)
                if (response.error != null) response else load(request, script, match, response, source)
            }
        } ?: failure(spec, "WebView 正文抓取超时，请检查网页脚本或资源匹配规则后重试")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun load(
        spec: RequestSpec,
        script: String?,
        match: Regex?,
        response: HttpResult,
        source: io.shenread.core.model.source.BookSource,
    ): HttpResult = withContext(Dispatchers.Main) {
        val view = WebView(context)
        val scripts = SourcePageScripts(source, null, sourcePageHost(context, transport), sessions) { spec }
        val network = SourcePageTransport(context, { spec }, transport, scripts::call)
            .apply { onClose = scripts::close }
        var page: WebContentPage? = null
        try {
            seedSourceWebViewCookies(spec.cookieTag)
            suspendCancellableCoroutine { continuation ->
                val client = WebContentPage(
                    spec,
                    script,
                    match,
                    transport,
                    network,
                    response.statusCode,
                    response.finalUrl,
                    { continuation.isActive },
                ) {
                    if (continuation.isActive) continuation.resume(it)
                }
                page = client
                view.settings.javaScriptEnabled = true
                view.settings.domStorageEnabled = true
                view.settings.allowFileAccess = false
                view.settings.allowContentAccess = false
                view.webViewClient = client
                network.install(view)
                view.loadDataWithBaseURL(
                    response.finalUrl,
                    network.html(response.body.orEmpty()),
                    "text/html",
                    spec.charset ?: "utf-8",
                    null,
                )
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                page?.cancel()
                network.close()
                view.stopLoading()
                view.webViewClient = WebViewClient()
                view.destroy()
            }
        }
    }

    private companion object {
        const val TIMEOUT_MS = 60_000L
        const val HTTP_OK = 200
        fun failure(spec: RequestSpec, message: String) = HttpResult(spec.url, spec.url, null, 0, error = message)
    }
}

private class WebContentPage(
    private val spec: RequestSpec,
    private val script: String?,
    private val match: Regex?,
    private val transport: OkHttpHostServices,
    private val network: SourcePageTransport,
    private val responseStatus: Int,
    private val responseUrl: String,
    private val active: () -> Boolean,
    private val complete: (HttpResult) -> Unit,
) : WebViewClient() {
    private var finished = false

    fun cancel() {
        finished = true
    }
    private fun finish(view: WebView, body: String?, status: Int = responseStatus, error: String? = null) {
        if (finished || !active()) return
        finished = true
        val finalUrl = view.url?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: responseUrl.ifBlank { spec.url }
        spec.cookieTag?.let { tag ->
            listOf(spec.url, finalUrl).distinct().forEach { url ->
                CookieStore.syncWebViewCookies(tag, url, CookieManager.getInstance().getCookie(url))
            }
        }
        complete(HttpResult(spec.url, finalUrl, body, status, error = error))
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        request.url.scheme !in setOf("http", "https")

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val url = network.target(request)
        if (match?.matches(url) ==
            true
        ) {
            android.os.Handler(android.os.Looper.getMainLooper()).post { finish(view, url) }
        }
        return network.intercept(request) ?: interceptSourceWebRequest(spec, request, transport, network::html)
    }

    override fun onLoadResource(view: WebView, url: String) {
        if (match?.matches(url) == true) finish(view, url)
    }

    override fun onPageFinished(view: WebView, url: String?) {
        evaluateWhenReady(view)
    }

    private fun evaluateWhenReady(view: WebView) {
        if (finished || !active()) return
        if (match != null && script.isNullOrBlank()) return
        view.evaluateJavascript(script?.takeIf { it.isNotBlank() } ?: "document.documentElement.outerHTML") { raw ->
            if (match != null) return@evaluateJavascript
            val result = runCatching { JSONTokener(raw).nextValue() }.getOrNull()
            val body = result?.takeUnless { it == org.json.JSONObject.NULL }?.toString()
            if (body == null && !script.isNullOrBlank()) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    evaluateWhenReady(view)
                }, SCRIPT_POLL_MS)
            } else {
                finish(view, body, error = if (body == null) "WebView 正文脚本没有返回内容，请检查规则" else null)
            }
        }
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
        if (request.isForMainFrame) finish(view, null, 0, "WebView 网页加载失败，请检查网络后重试")
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
        if (request.isForMainFrame) finish(view, null, response.statusCode, "WebView 返回 HTTP ${response.statusCode}")
    }

    override fun onReceivedSslError(
        view: WebView,
        handler: android.webkit.SslErrorHandler,
        error: android.net.http.SslError,
    ) {
        handler.proceed()
    }

    override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
        finish(view, null, 0, "WebView 进程已退出，请重试")
        return true
    }

    private companion object {
        const val SCRIPT_POLL_MS = 250L
    }
}
