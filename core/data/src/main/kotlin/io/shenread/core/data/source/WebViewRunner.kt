package io.shenread.core.data.source

import android.annotation.SuppressLint
import android.content.Context
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.contracts.source.SourceParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * 在真实 WebView 里执行 JS。
 *
 * 为什么必须有它：一部分书源的内容是页面脚本渲染出来的，
 * 直接 HTTP 拿到的是空骨架；`@webjs` 与 `java.webView` 就是让规则
 * 在浏览器环境里跑。用 Rhino 跑同一段 JS 拿到的同样是骨架，没有意义。
 *
 * 三条硬约束：
 * 1. WebView 只能在**主线程**创建与操作
 * 2. 调用方（规则求值）在 IO 线程，且 `HostServices.webView` 是同步方法
 * 3. 必须有超时：页面一直不结束会把整条搜索链拖死
 */
@Singleton
class WebViewRunner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val loader: WebContentLoader? = null,
) {

    /**
     * 复用的 WebView 实例。
     *
     * 一个规则可能被套在每一条搜索结果上（几十次），每次 new 一个 WebView
     * 会同时压垮内存与渲染进程 —— 实测在模拟器上直接 `Renderer process crash`。
     * 旧项目同样是池化（`PooledWebView`），这里先做单实例复用。
     */
    private var pooled: WebView? = null
    private val session = Mutex()
    private var network: SourcePageTransport? = null

    @SuppressLint("SetJavaScriptEnabled")
    fun evaluate(html: String?, url: String?, script: String?, cookieTag: String? = null): String? {
        if (script.isNullOrBlank()) return null
        // 已经在主线程时不能阻塞等待自己 —— 直接返回 null，避免死锁。
        // 正常情况下调用方都在 IO（RuleSourceParser 已保证）。
        if (Looper.myLooper() == Looper.getMainLooper()) return null

        return runBlocking {
            if (html.isNullOrBlank() && !url.isNullOrBlank() && loader != null) {
                val spec = io.shenread.engine.url.UrlResolver(
                    io.shenread.engine.SourceEngine(),
                    url,
                    cookieTag,
                ).resolve(url)
                return@runBlocking loader.fetch(spec, script, null).body
            }
            session.withLock {
                try {
                    withTimeoutOrNull(TIMEOUT_MS) { runOnMain(html, url, script, cookieTag) }
                } finally {
                    withContext(NonCancellable + Dispatchers.Main) {
                        network?.close()
                        network = null
                        pooled?.let { view ->
                            view.webViewClient = WebViewClient()
                            view.stopLoading()
                        }
                    }
                }
            }
        }
    }

    private suspend fun runOnMain(html: String?, url: String?, script: String, cookieTag: String?): String? =
        withContext(Dispatchers.Main) {
            val webView = obtain()
            webView.onResume()
            network =
                url?.let { loader?.pageTransport { io.shenread.engine.url.RequestSpec(it, cookieTag = cookieTag) } }
            network?.install(webView)
            seedSourceWebViewCookies(cookieTag)
            suspendCancellableCoroutine { continuation ->
                var finished = false

                fun finish(value: String?) {
                    if (finished) return
                    finished = true
                    if (cookieTag != null && url != null) {
                        CookieStore.syncWebViewCookies(
                            cookieTag,
                            url,
                            android.webkit.CookieManager.getInstance().getCookie(url),
                        )
                    }
                    if (continuation.isActive) continuation.resume(value)
                    // 只停加载，不销毁：实例留给下一次复用
                    runCatching { webView.stopLoading() }
                }

                webView.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = url?.let {
                        network?.intercept(request)
                            ?: loader?.intercept(io.shenread.engine.url.RequestSpec(it, cookieTag = cookieTag), request)
                    }

                    override fun onPageFinished(view: WebView, pageUrl: String?) {
                        pollScript(webView, script, { continuation.isActive && !finished }, ::finish)
                    }

                    // 主文档请求失败就别等了，直接失败返回
                    override fun onReceivedError(
                        view: WebView,
                        request: WebResourceRequest,
                        error: android.webkit.WebResourceError,
                    ) {
                        if (request.isForMainFrame) finish(null)
                    }

                    override fun onReceivedSslError(
                        view: WebView,
                        handler: android.webkit.SslErrorHandler,
                        error: android.net.http.SslError,
                    ) {
                        handler.proceed()
                    }

                    // 渲染进程崩溃：丢掉这个实例并让本次规则失败，下次自动重建
                    override fun onRenderProcessGone(
                        view: WebView,
                        detail: android.webkit.RenderProcessGoneDetail,
                    ): Boolean {
                        discard(view)
                        finish(null)
                        return true
                    }
                }

                when {
                    !html.isNullOrBlank() -> loadHtml(webView, html, url)
                    !url.isNullOrBlank() -> webView.loadUrl(url)
                    else -> finish(null)
                }
            }
        }

    private fun pollScript(view: WebView, script: String, active: () -> Boolean, finish: (String?) -> Unit) {
        if (!active()) return
        view.evaluateJavascript(script) { raw ->
            val result = decodeJsString(raw)
            if (result != null) {
                finish(result)
            } else {
                android.os.Handler(Looper.getMainLooper()).postDelayed({
                    pollScript(view, script, active, finish)
                }, SCRIPT_POLL_MS)
            }
        }
    }

    /** 取一个可用的 WebView（必要时新建）。 */
    private fun obtain(): WebView = pooled ?: create().also { pooled = it }

    @SuppressLint("SetJavaScriptEnabled")
    private fun create(): WebView = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.blockNetworkImage = true // 图片不影响规则，省流量也省时间
        settings.userAgentString = USER_AGENT
    }

    /** 丢弃实例（渲染进程崩溃后必须重建）。 */
    private fun discard(view: WebView) {
        if (pooled === view) pooled = null
        runCatching { view.destroy() }
    }

    private fun loadHtml(webView: WebView, html: String, baseUrl: String?) {
        // 有 baseUrl 时用它，保证页面里的相对路径脚本/样式能加载
        webView.loadDataWithBaseURL(baseUrl, network?.html(html) ?: html, "text/html", "utf-8", null)
    }

    /**
     * `evaluateJavascript` 返回的是 JSON 字符串字面量，需要去掉引号并还原转义。
     * 返回值不是字符串（对象/数组/数字）时原样返回。
     */
    private fun decodeJsString(raw: String?): String? {
        if (raw == null || raw == "null") return null
        if (!raw.startsWith("\"")) return raw
        return runCatching { com.google.gson.JsonParser.parseString(raw).asString }.getOrNull()
    }

    private companion object {
        /** 页面加载 + 脚本执行的总时限；超时按失败处理，规则会退化为空结果。 */
        const val TIMEOUT_MS = 60_000L
        const val SCRIPT_POLL_MS = 250L

        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}
