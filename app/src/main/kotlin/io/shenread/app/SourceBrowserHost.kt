
package io.shenread.app

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.data.source.CookieStore
import io.shenread.core.data.source.SourceBrowserPage
import io.shenread.core.data.source.SourceBrowserRequests
import io.shenread.core.data.source.SourceBrowserResult
import io.shenread.core.data.source.SourceWebPages
import io.shenread.core.data.source.seedSourceWebViewCookies
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.OutlinedTextField
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.ShenTopAppBar
import io.shenread.core.designsystem.component.TextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONTokener
import java.io.File

private const val SOURCE_BROWSER_HTTP_OK = 200
private val LocalSourceWebPages = androidx.compose.runtime.staticCompositionLocalOf<SourceWebPages?> { null }

/** Source verification is explicit and stays above the current reading/search destination. */
@Composable
internal fun SourceBrowserHost(
    requests: SourceBrowserRequests,
    webPages: io.shenread.core.data.source.SourceWebPages? = null,
) {
    val page by requests.page.collectAsStateWithLifecycle()
    page?.let { request ->
        key(request.id) {
            androidx.compose.runtime.CompositionLocalProvider(LocalSourceWebPages provides webPages) {
                SourceBrowserDialog(request) { requests.finish(request.id, it) }
            }
        }
    }
}

@Composable
private fun SourceBrowserDialog(request: SourceBrowserPage, finish: (SourceBrowserResult?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { SourceBrowserState() }
    Dialog(onDismissRequest = { finish(null) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = {
            SourceBrowserTopBar(request, state, { finish(null) }) { body ->
                scope.launch { completeBrowserPage(context.filesDir, request, state, body, finish) }
            }
        }) { padding ->
            SourceBrowserContent(request, state, Modifier.fillMaxSize().padding(padding))
        }
    }
}

@Composable
private fun SourceBrowserTopBar(
    request: SourceBrowserPage,
    state: SourceBrowserState,
    cancel: () -> Unit,
    complete: (String) -> Unit,
) {
    ShenTopAppBar(title = { Text(request.title.ifBlank { "书源网页验证" }, maxLines = 1) }, actions = {
        TextButton(onClick = {
            state.error = null
            state.status = SOURCE_BROWSER_HTTP_OK
            state.view?.reload()
        }, enabled = !state.saving && state.view != null) { Text("重试") }
        TextButton(onClick = cancel) { Text("取消") }
        TextButton(
            enabled = state.canComplete(request),
            onClick = action@{
                if (state.saving || !request.isActive) return@action
                state.saving = true
                if (request.captcha) {
                    complete(state.code.trim())
                } else {
                    state.capture(complete) { state.saving = false }
                }
            },
        ) { Text("完成") }
    })
}

@Composable
private fun SourceBrowserContent(request: SourceBrowserPage, state: SourceBrowserState, modifier: Modifier) {
    Column(modifier) {
        Text(state.url.ifBlank { request.url }, modifier = Modifier.padding(horizontal = 12.dp), maxLines = 2)
        Text("在网页完成登录或验证后点击完成，继续原来的操作。", Modifier.padding(12.dp))
        state.error?.let { Text(it, modifier = Modifier.padding(12.dp)) }
        if (!state.loaded || state.saving) ShenLinearProgress(Modifier.fillMaxWidth())
        if (request.captcha) {
            OutlinedTextField(
                state.code,
                { state.code = it },
                label = { Text("图片中的验证码") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(12.dp),
            )
        }
        SourceBrowserView(request, state, Modifier.weight(1f).fillMaxWidth())
    }
}

/** UI boundary for filesystem and Android CookieManager errors; cancellation still propagates. */
@Suppress("TooGenericExceptionCaught")
private suspend fun completeBrowserPage(
    root: File,
    request: SourceBrowserPage,
    state: SourceBrowserState,
    body: String,
    finish: (SourceBrowserResult?) -> Unit,
) {
    try {
        if (!request.isActive) return
        request.savePath?.takeIf { it.isNotBlank() }?.let { path ->
            withContext(Dispatchers.IO) { saveBrowserPage(root, path, body) }
        }
        if (!request.isActive) return
        state.syncCookies(request)
        finish(SourceBrowserResult(state.url.ifBlank { request.url }, body, state.status))
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        state.error = error.message ?: "保存网页失败，请重试"
    } finally {
        state.saving = false
    }
}

private class SourceBrowserState {
    var network: io.shenread.core.data.source.SourceWebPageSession? = null
    var view: WebView? = null
    var url by mutableStateOf("")
    var loaded by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var status = SOURCE_BROWSER_HTTP_OK
    var code by mutableStateOf("")
    var saving by mutableStateOf(false)
    val visited = linkedSetOf<String>()

    fun canComplete(request: SourceBrowserPage): Boolean = loaded && !saving && error == null &&
        (!request.captcha || code.isNotBlank())

    fun syncCookies(request: SourceBrowserPage) {
        if (!request.isActive) return
        val tag = request.cookieTag ?: return
        val cookies = CookieManager.getInstance()
        (visited + request.url).forEach { target ->
            if (request.isActive) CookieStore.syncWebViewCookies(tag, target, cookies.getCookie(target))
        }
        cookies.flush()
    }

    fun capture(complete: (String) -> Unit, failed: () -> Unit) {
        val current = view
        if (current == null) {
            failed()
            return
        }
        runCatching {
            current.evaluateJavascript(
                "(function(){var s=document.documentElement.outerHTML;return s.length<=2097152?s:null;})()",
            ) { raw ->
                if (view !== current) return@evaluateJavascript
                val body = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
                if (body == null) {
                    error = "网页内容无法读取或超过 2 MiB，请更换页面后重试"
                    failed()
                } else {
                    complete(body)
                }
            }
        }.onFailure {
            error = "网页内容读取失败，请重新打开验证页面后重试"
            failed()
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SourceBrowserView(request: SourceBrowserPage, state: SourceBrowserState, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val webPages = LocalSourceWebPages.current
    AndroidView(modifier = modifier, factory = { context ->
        WebView(context).apply {
            state.view = this
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webChromeClient = android.webkit.WebChromeClient()
            state.network = webPages?.attach(this, request.url, request.cookieTag)
            webViewClient = sourceBrowserClient(request, state)
            val created = this
            scope.launch { loadBrowserPage(request, state, created) }
        }
    }, onRelease = { view ->
        state.network?.close()
        state.network = null
        if (state.view === view) {
            state.view = null
            view.stopLoading()
            view.webViewClient = WebViewClient()
            view.destroy()
        }
    })
}

/** UI boundary for cookie injection and WebView provider errors. */
@Suppress("TooGenericExceptionCaught")
private suspend fun loadBrowserPage(request: SourceBrowserPage, state: SourceBrowserState, view: WebView) {
    try {
        seedSourceWebViewCookies(request.cookieTag)
        if (state.view !== view || !request.isActive) return
        if (request.html.isNullOrBlank()) {
            view.loadUrl(request.url)
        } else {
            view.loadDataWithBaseURL(
                request.url,
                state.network?.html(request.html.orEmpty()) ?: request.html.orEmpty(),
                "text/html",
                "UTF-8",
                null,
            )
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        state.error = error.message ?: "网页登录状态同步失败，请重新登录后重试"
        state.status = 0
        state.loaded = true
    }
}

private fun sourceBrowserClient(request: SourceBrowserPage, state: SourceBrowserState): WebViewClient {
    return object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, target: WebResourceRequest) =
            state.network?.intercept(target)
        override fun shouldOverrideUrlLoading(view: WebView, target: WebResourceRequest): Boolean =
            target.url.scheme !in setOf("http", "https")

        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            if (state.view !== view || !request.isActive) return
            state.loaded = false
            state.error = null
            state.status = SOURCE_BROWSER_HTTP_OK
            state.url = url.orEmpty()
        }

        override fun onPageFinished(view: WebView, url: String?) {
            if (state.view !== view || !request.isActive) return
            state.url = url.orEmpty()
            url?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?.let(state.visited::add)
            request.preloadJs?.let { view.evaluateJavascript(it, null) }
            state.loaded = true
        }

        override fun onReceivedError(
            view: WebView,
            target: WebResourceRequest,
            error: android.webkit.WebResourceError,
        ) {
            if (state.view !== view || !request.isActive) return
            if (target.isForMainFrame) {
                state.loaded = true
                state.status = 0
                state.error = "网页加载失败，请检查网络后点击重试"
            }
        }

        override fun onReceivedHttpError(
            view: WebView,
            target: WebResourceRequest,
            response: android.webkit.WebResourceResponse,
        ) {
            if (state.view !== view || !request.isActive) return
            if (target.isForMainFrame) {
                state.loaded = true
                state.status = response.statusCode
                state.error = "网页返回 HTTP ${response.statusCode}，请重试或取消后更新书源"
            }
        }

        override fun onReceivedSslError(
            view: WebView,
            handler: android.webkit.SslErrorHandler,
            error: android.net.http.SslError,
        ) {
            handler.proceed()
        }

        override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
            if (state.view === view) {
                state.error = "网页进程已退出，请取消后重新打开书源验证"
                state.loaded = false
                state.view = null
            }
            (view.parent as? android.view.ViewGroup)?.removeView(view)
            view.destroy()
            return true
        }
    }
}

private fun saveBrowserPage(root: File, path: String, body: String) {
    val target = File(root, path).canonicalFile
    require(target.toPath().startsWith(root.canonicalFile.toPath()) && target != root.canonicalFile) {
        "网页保存位置必须在应用私有目录内，请修改书源 savePath"
    }
    target.parentFile?.mkdirs()
    target.writeText(body)
}
