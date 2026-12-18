package io.shenread.core.data.source

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.model.source.ContentSource
import io.shenread.core.model.source.SubscriptionArticle
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject

/** Article rendering shares the source transport and its Legado-compatible TLS behavior. */
class ContentArticleWebViews @Inject constructor(
    private val transport: OkHttpHostServices,
    private val parser: ContentSourceParser,
    private val sessions: io.shenread.core.data.repository.SourceSessionRepository? = null,
    private val offline: ContentOfflineAssets? = null,
    private val mediaRequests: ContentMediaRequests? = null,
    private val playback: io.shenread.core.data.repository.PlaybackCoordinator? = null,
) {
    private val consoles = java.util.WeakHashMap<WebView, Boolean>()
    fun console(view: WebView, enabled: Boolean) {
        consoles[view] = enabled
        if (enabled) {
            val script = view.context.assets.open("web-console/eruda.js").bufferedReader().use { it.readText() }
            val storage = view.context.assets.open("web-console/bootstrap.js").bufferedReader().use { it.readText() }
            view.evaluateJavascript(
                storage + script + "\n;if(window.eruda){if(!window.__shenreadEruda){eruda.init();" +
                    "window.__shenreadEruda=true;}eruda.show();}",
                null,
            )
        } else {
            view.evaluateJavascript(
                "if(window.__shenreadEruda && window.eruda){eruda.destroy();window.__shenreadEruda=false;}",
                null,
            )
        }
    }
    fun applyAppearance(view: WebView, css: String, zoom: Int, background: Int? = null, force: Boolean = false) {
        view.settings.textZoom = zoom
        if (background != null) view.setBackgroundColor(background)
        if (view.tag == css && !force) return
        view.tag = css
        val value = com.google.gson.Gson().toJson(css)
        view.evaluateJavascript(
            "(function(){var s=document.getElementById('shenread-appearance');" +
                "if(!s){s=document.createElement('style');s.id='shenread-appearance';document.head.appendChild(s);}s.textContent=$value;})()",
            null,
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("TooGenericExceptionCaught") // Script/network boundary displays failures; cancellation propagates.
    fun create(
        context: Context,
        article: SubscriptionArticle,
        source: ContentSource?,
        onDisplayed: () -> Unit = {},
        onPosition: (Float) -> Unit = {},
        appearanceCss: String = "",
        onImage: (String) -> Unit = {},
    ): WebView {
        val node = source?.let { JsonParser.parseString(it.rawJson).asJsonObject } ?: JsonObject()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var displayed = false
        val requestSpec = AtomicReference(
            RequestSpec(
                ContentSourceParser.address(article.url),
                cookieTag = article.sourceUrl.takeIf { source != null && node.flag("enabledCookieJar", true) },
            ),
        )
        val preload = node.text("preloadJs").orEmpty()
        val inject = node.text("injectJs").orEmpty()
        val style = node.text("style").orEmpty() + node.text("startStyle").orEmpty()
        val scripts = SourcePageScripts(
            io.shenread.core.model.source.BookSource(
                source?.sourceUrl ?: article.sourceUrl,
                source?.sourceName ?: "离线文章",
                jsLib = node.text("jsLib"),
                header = node.text("header"),
                enabledCookieJar = source != null && node.flag("enabledCookieJar", true),
            ),
            article,
            sourcePageHost(context, transport),
            sessions.takeIf { source != null },
            { requestSpec.get() },
        )
        val network = SourcePageTransport(context, { requestSpec.get() }, transport, scripts::call)
            .apply { onClose = scripts::close }
        return object : WebView(context) {
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                clipBounds = android.graphics.Rect(0, 0, w, h)
            }
            override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
                super.onScrollChanged(l, t, oldl, oldt)
                val range = (computeVerticalScrollRange() - height).coerceAtLeast(1)
                if (displayed) onPosition(t.toFloat() / range)
            }
            override fun destroy() {
                scope.cancel()
                network.close()
                super.destroy()
            }
        }.apply {
            outlineProvider = android.view.ViewOutlineProvider.BOUNDS
            clipToOutline = true
            settings.javaScriptEnabled = node.flag("enableJs", true)
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webChromeClient = android.webkit.WebChromeClient()
            installMedia(this, article.id, scope)
            setOnLongClickListener {
                val hit = hitTestResult
                if (hit.type in listOf(WebView.HitTestResult.IMAGE_TYPE, WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE)) {
                    hit.extra?.let(onImage)
                    true
                } else {
                    false
                }
            }
            network.install(this)
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                    offline?.intercept(article.id, request.url.toString()) ?: network.intercept(request)
                        ?: interceptSourceWebRequest(requestSpec.get(), request, transport, network::html)
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.url.scheme !in setOf("http", "https")) return true
                    val target = request.url.toString()
                    if (node.text("shouldOverrideUrlLoading").isNullOrBlank().not()) {
                        scope.launch {
                            try {
                                val handled = withContext(Dispatchers.IO) {
                                    parser.overrideUrl(requireNotNull(source), article, target)
                                }
                                if (!handled) view.loadUrl(target, requestSpec.get().headers)
                            } catch (
                                error: kotlinx.coroutines.CancellationException,
                            ) {
                                throw error
                            } catch (error: Exception) {
                                transport.log("订阅跳转脚本失败：${error.message}")
                            }
                        }
                        return true
                    }
                    val blacklist = node.text("contentBlacklist")?.takeIf(String::isNotBlank)
                    val whitelist = node.text("contentWhitelist")?.takeIf(String::isNotBlank)
                    return blacklist?.let { Regex(it).containsMatchIn(target) } == true ||
                        whitelist?.let { !Regex(it).containsMatchIn(target) } == true
                }
                override fun onPageFinished(view: WebView, url: String?) {
                    if (mediaRequests != null) view.evaluateJavascript(MEDIA_BRIDGE, null)
                    if (consoles[view] == true) console(view, true)
                    applyAppearance(view, view.tag as? String ?: appearanceCss, view.settings.textZoom, force = true)
                    if (!displayed) {
                        view.post {
                            view.scrollTo(
                                0,
                                (
                                    (view.contentHeight * view.scale - view.height).coerceAtLeast(0f) *
                                        article.scrollFraction
                                    ).toInt(),
                            )
                            displayed = true
                            onDisplayed()
                        }
                    }
                    if (inject.isNotBlank()) view.evaluateJavascript(inject, null)
                    if (node.text(
                            "startJs",
                        ).isNullOrBlank().not()
                    ) {
                        view.evaluateJavascript(node.text("startJs").orEmpty(), null)
                    }
                    if (url != null) {
                        requestSpec.get().cookieTag?.let { tag ->
                            CookieStore.syncWebViewCookies(
                                tag,
                                url,
                                android.webkit.CookieManager.getInstance().getCookie(url),
                            )
                        }
                    }
                }
                override fun onReceivedSslError(
                    view: WebView,
                    handler: android.webkit.SslErrorHandler,
                    error: android.net.http.SslError,
                ) {
                    handler.proceed()
                }
            }
            val body = ContentArticleHtml.body(article)
            val html = """<html><head><meta name="viewport" content="width=device-width,initial-scale=1">""" +
                "<style>body{padding:16px;overflow-wrap:anywhere}img{max-width:100%}$appearanceCss$style</style>" +
                "<script>$preload</script><script>${if (mediaRequests != null) MEDIA_BRIDGE else ""}</script>" +
                "</head><body>$body</body></html>"
            scope.launch {
                try {
                    val prepared = withContext(Dispatchers.IO) { source?.let { parser.articleRequest(it, article) } }
                    if (prepared != null) requestSpec.set(prepared)
                    if (node.flag("loadWithBaseUrl", true)) {
                        loadDataWithBaseURL(requestSpec.get().url, network.html(html), "text/html", "utf-8", null)
                    } else {
                        loadData(network.html(html), "text/html; charset=utf-8", "utf-8")
                    }
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    val notice = "<p>部分资源或脚本不可用：${escape(error.message ?: "订阅脚本执行失败")}</p>"
                    loadDataWithBaseURL(
                        article.url,
                        network.html(html.replaceFirst("<body>", "<body>$notice")),
                        "text/html",
                        "utf-8",
                        null,
                    )
                }
            }
        }
    }
    private fun escape(value: String) = value.replace("&", "&amp;").replace("<", "&lt;")
        .replace("\"", "&quot;")

    private fun installMedia(view: WebView, articleId: String, scope: CoroutineScope) {
        mediaRequests?.let { view.addJavascriptInterface(ContentMediaBridge(it, articleId), "ShenReadMedia") }
        playback?.let { coordinator ->
            scope.launch {
                coordinator.state.collect { state ->
                    if (state.playing) {
                        view.evaluateJavascript(
                            "document.querySelectorAll('audio,video').forEach(function(m){m.pause();});",
                            null,
                        )
                    }
                }
            }
        }
    }

    private companion object {
        const val MEDIA_BRIDGE = """
            (function(){
              if(window.__shenreadMediaBridge)return;
              window.__shenreadMediaBridge=true;
              document.addEventListener('play',function(e){
                var m=e.target;
                if(!m||!m.matches||!m.matches('audio,video'))return;
                var u=m.currentSrc||m.src;
                if(u&&/^https?:/i.test(u)&&ShenReadMedia.play(u,m.tagName==='VIDEO'))m.pause();
              },true);
            })();
        """
    }
}

internal class ContentMediaBridge(private val requests: ContentMediaRequests, private val article: String) {
    @android.webkit.JavascriptInterface
    fun play(url: String, video: Boolean): Boolean = requests.open(article, url, video)
}
