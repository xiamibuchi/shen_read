package io.shenread.feature.source.login

import android.webkit.CookieManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import io.shenread.core.data.source.CookieStore
import kotlinx.coroutines.launch

/**
 * 书源登录：内嵌 WebView + Cookie 回收。
 *
 * 为什么必须内嵌而不是跳系统浏览器：书源的登录态就是站点的 Cookie，
 * 跳到外部浏览器后 App 拿不到那些 Cookie，登录等于白登。
 *
 * 覆盖面：验证码、短信、扫码、第三方登录这些「没法用表单描述」的场景，
 * 只有这条路能处理 —— 现实里要登录的源大多属于这类。
 */
@Composable
fun WebViewLogin(
    url: String,
    cookieTag: String,
    onCookiesSaved: (count: Int) -> Unit,
    modifier: Modifier = Modifier,
    webPages: io.shenread.core.data.source.SourceWebPages? = null,
) {
    val scope = rememberCoroutineScope()
    val session = androidx.compose.runtime.remember {
        java.util.concurrent.atomic.AtomicReference<io.shenread.core.data.source.SourceWebPageSession?>()
    }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            android.webkit.WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // 登录页经常要跳转，保留同窗口导航
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                webChromeClient = android.webkit.WebChromeClient()
                session.set(webPages?.attach(this, url, cookieTag))
                webViewClient = object : android.webkit.WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: android.webkit.WebView,
                        request: android.webkit.WebResourceRequest,
                    ) = session.get()?.intercept(request)
                    override fun onReceivedSslError(
                        view: android.webkit.WebView,
                        handler: android.webkit.SslErrorHandler,
                        error: android.net.http.SslError,
                    ) {
                        handler.proceed()
                    }

                    override fun onPageFinished(view: android.webkit.WebView, pageUrl: String?) {
                        // 每完成一次页面加载就尝试同步：登录成功后站点往往会跳转，
                        // 这一跳就是「Cookie 已经写好了」的信号。
                        val saved = syncCookies(baseUrl = url, pageUrl = pageUrl, tag = cookieTag)
                        if (saved > 0) onCookiesSaved(saved)
                    }
                }
                val view = this
                scope.launch {
                    io.shenread.core.data.source.seedSourceWebViewCookies(cookieTag)
                    view.loadUrl(url)
                }
            }
        },
        onRelease = {
            session.getAndSet(null)?.close()
            it.stopLoading()
            it.destroy()
        },
    )
}

/**
 * 把 WebView 里的 Cookie 搬到 [CookieStore]。
 *
 * 只搬与书源同域的：登录页可能带第三方统计域名，一并存进来既没用又脏。
 * 返回本次写入的条数（0 表示还没有任何 Cookie）。
 */
fun syncCookies(baseUrl: String, pageUrl: String?, tag: String): Int {
    val manager = CookieManager.getInstance()
    val hosts = listOfNotNull(baseUrl, pageUrl)
        .mapNotNull { runCatching { java.net.URI(it).host }.getOrNull() }
        .distinct()
    if (hosts.isEmpty()) return 0

    var saved = 0
    for (host in hosts) {
        val target = "https://$host/"
        val raw = runCatching { manager.getCookie(target) }.getOrNull()
        if (!raw.isNullOrBlank()) {
            CookieStore.setCookieHeader(tag, target, raw)
            saved += raw.split(';').count { it.contains('=') }
        }
    }
    runCatching { manager.flush() }
    return saved
}
