package io.shenread.core.data.source

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.gson.Gson
import io.shenread.engine.url.HttpMethod
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private val SOURCE_REDIRECT_CODES = 300..399
private const val SOURCE_HTTP_OK = 200
private const val SOURCE_BAD_GATEWAY = 502

/** Document-start capture keeps browser request bytes before WebResourceRequest discards them. */
internal class SourcePageTransport(
    context: Context,
    private val parent: () -> RequestSpec,
    private val transport: OkHttpHostServices,
    private val call: (String, String) -> String = { method, _ ->
        if (method in setOf("getSource", "getArticle")) "{}" else error("此页面没有书源脚本上下文")
    },
) : AutoCloseable {
    private class Pending(
        val spec: RequestSpec,
        val origin: String,
        val mode: String,
        val browserHeaders: Map<String, String>,
        val withCredentials: Boolean,
    ) {
        @Volatile var cancelled = false

        @Volatile var job: Job? = null

        @Volatile var response: okhttp3.Response? = null
    }
    private val pending = ConcurrentHashMap<String, Pending>()
    private val active = ConcurrentHashMap<String, Pending>()
    private val key = UUID.randomUUID().toString()
    private val name = "shen_" + UUID.randomUUID().toString().replace("-", "")
    private val workerId = UUID.randomUUID().toString()
    private val workerBroker = java.security.MessageDigest.getInstance("SHA-256")
        .digest((parent().cookieTag ?: origin(parent().url)).toByteArray()).joinToString("") { "%02x".format(it) }
    private val workerOrigins = ConcurrentHashMap.newKeySet<String>()
    private var handler: ScriptHandler? = null
    private var webView: WebView? = null
    var onClose: () -> Unit = {}

    @Volatile private var closed = false
    private val gson = Gson()
    private val requests = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
    )
    private val script = context.assets.open("source-page-bridge.js").bufferedReader().use { it.readText() }
        .replace("__NATIVE_NAME__", gson.toJson(name)).replace("__CAPABILITY__", gson.toJson(key))
        .replace("__ORIGIN__", gson.toJson(origin(parent().url)))
        .replace("__SESSION__", gson.toJson(workerBroker))
    private val workerScript = context.assets.open("source-worker-bridge.js").bufferedReader().use { it.readText() }
        .replace("__SESSION__", gson.toJson(workerBroker))

    @SuppressLint("JavascriptInterface")
    fun install(view: WebView) {
        webView = view
        SourceServiceWorkers.attach(workerId, this)
        view.addJavascriptInterface(Gateway(), name)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            handler = WebViewCompat.addDocumentStartJavaScript(view, script, setOf(origin(parent().url)))
        }
    }

    fun html(value: String): String {
        val bootstrap = "<script>$script</script>"
        val head = Regex("<head\\b[^>]*>", RegexOption.IGNORE_CASE).find(value)
        return if (head ==
            null
        ) {
            bootstrap + value
        } else {
            value.replaceRange(head.range.last + 1, head.range.last + 1, bootstrap)
        }
    }

    inner class Gateway {
        @JavascriptInterface
        fun request(secret: String, method: String, arguments: String, id: String) {
            if (secret != key || closed) return
            requests.launch {
                val reply = invoke(secret, method, arguments)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (!closed) {
                        webView?.evaluateJavascript(
                            "window.__shenreadDeliverResult(${gson.toJson(id)},$reply);",
                            null,
                        )
                    }
                }
            }
        }

        @JavascriptInterface
        fun worker(secret: String, url: String): String {
            check(secret == key && !closed) { "网页桥已关闭或身份无效" }
            require(origin(url) == origin(parent().url)) { "Service Worker 必须与书源页面同源" }
            workerOrigins.add(origin(url))
            return Uri.parse(url).buildUpon().appendQueryParameter(WORKER_PARAM, workerBroker).toString()
        }

        @JavascriptInterface
        fun capture(secret: String, json: String): String {
            check(secret == key) { "网页桥身份无效" }
            check(!closed) { "网页已经关闭" }
            val node = com.google.gson.JsonParser.parseString(json).asJsonObject
            val target = node["url"].asString
            require(Uri.parse(target).scheme in setOf("http", "https")) { "仅支持 HTTP(S) 请求" }
            check(pending.size < MAX_PENDING) { "待执行网页请求过多" }
            val base = parent()
            val sameHost = Uri.parse(target).host == Uri.parse(base.url).host
            val headers = base.headers.filterKeys {
                sameHost || (!it.equals("Cookie", true) && !it.equals("Authorization", true))
            } + node["headers"].asJsonObject.entrySet().associate { it.key to it.value.asString }
            val credentials = node["credentials"]?.asString ?: "same-origin"
            val cookies = credentials == "include" || (credentials != "omit" && origin(target) == origin(base.url))
            val spec = base.copy(
                url = target,
                method = HttpMethod.valueOf(node["method"].asString),
                headers =
                    headers.filterKeys {
                        !it.equals("Accept-Encoding", true) && (cookies || !it.equals("Cookie", true))
                    } +
                        (if (origin(target) != origin(base.url)) mapOf("Origin" to origin(base.url)) else emptyMap()),
                body = null,
                bodyBytes = Base64.getDecoder().decode(node["body"].asString),
                dnsIp = base.dnsIp.takeIf { sameHost },
                cookieTag = base.cookieTag.takeIf { cookies },
                followRedirects = node["redirect"]?.asString?.let { it != "manual" && it != "error" }
                    ?: base.followRedirects,
            )
            val id = UUID.randomUUID().toString()
            pending[id] = Pending(
                spec,
                origin(base.url),
                node["mode"]?.asString ?: "cors",
                node["headers"].asJsonObject.entrySet().associate { it.key to it.value.asString },
                credentials == "include",
            )
            return Uri.parse(target).buildUpon().appendQueryParameter(PARAM, id).build().toString()
        }

        @JavascriptInterface
        fun cancel(secret: String, proxy: String) {
            if (secret != key) return
            val id = Uri.parse(proxy).getQueryParameter(PARAM) ?: return
            val item = pending.remove(id) ?: active.remove(id) ?: return
            item.cancelled = true
            item.job?.cancel()
            item.response?.close()
        }

        @JavascriptInterface
        fun release(secret: String, proxy: String) {
            if (secret == key) Uri.parse(proxy).getQueryParameter(PARAM)?.let { pending.remove(it) }
        }

        @JavascriptInterface
        // Native WebView callbacks return script errors instead of throwing into Chromium.
        @Suppress("TooGenericExceptionCaught")
        fun invoke(secret: String, method: String, arguments: String): String {
            check(secret == key) { "网页桥身份无效" }
            return try {
                check(!closed) { "网页已经关闭" }
                gson.toJson(mapOf("ok" to true, "value" to call(method, arguments)))
            } catch (error: Exception) {
                gson.toJson(mapOf("ok" to false, "error" to (error.message ?: "网页脚本执行失败")))
            }
        }
    }

    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        if (request.url.scheme !in setOf("http", "https")) return null
        return workerRequest(request) ?: capturedRequest(request)
    }

    @Suppress("TooGenericExceptionCaught") // Chromium callback boundary; cancelled requests receive a failed response.
    private fun capturedRequest(request: WebResourceRequest): WebResourceResponse? {
        val id = request.url.getQueryParameter(PARAM) ?: return null
        val item = pending.remove(id) ?: return failure("网页请求已取消或已经执行")
        active[id] = item
        return try {
            val response = runBlocking {
                item.job = coroutineContext.job
                check(!item.cancelled) { "网页请求已取消" }
                val spec = item.spec
                spec.cookieTag?.let { tag ->
                    CookieStore.syncWebViewCookies(
                        tag,
                        spec.url,
                        android.webkit.CookieManager.getInstance().getCookie(spec.url),
                    )
                }
                checkCorsPreflight(item)
                transport.openResponse(spec).also { item.response = it }
            }
            if (item.cancelled) {
                response.close()
                return failure("网页请求已取消")
            }
            prepareResponse(id, item.spec, response)
        } catch (error: Exception) {
            active.remove(id)
            failure(error.message ?: "网页请求失败")
        }
    }

    private fun prepareResponse(id: String, spec: RequestSpec, response: okhttp3.Response): WebResourceResponse {
        acceptCookies(spec, response)
        val mime = response.body.contentType()
        if (mime?.subtype == "html" && origin(response.request.url.toString()) == origin(parent().url)) {
            val body = response.use { html(it.body.string()) }.toByteArray()
            active.remove(id)
            return WebResourceResponse(
                "text/html",
                "utf-8",
                response.code.takeUnless { it in SOURCE_REDIRECT_CODES } ?: SOURCE_HTTP_OK,
                response.message.ifBlank { "Response" },
                response.headers.toMultimap()
                    .filterKeys { !it.equals("Content-Length", true) && !it.equals("Content-Encoding", true) }
                    .mapValues { it.value.joinToString(", ") },
                ByteArrayInputStream(body),
            )
        }
        return WebResourceResponse(
            mime?.let { "${it.type}/${it.subtype}" } ?: "application/octet-stream",
            mime?.charset()?.name() ?: "utf-8",
            response.code.takeUnless { it in SOURCE_REDIRECT_CODES } ?: SOURCE_HTTP_OK,
            response.message.ifBlank { "Response" },
            response.headers.toMultimap().mapValues { it.value.joinToString(", ") },
            object : java.io.FilterInputStream(response.body.byteStream()) {
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        response.close()
                        active.remove(id)
                    }
                }
            },
        )
    }

    private fun acceptCookies(spec: RequestSpec, response: okhttp3.Response) {
        if (spec.cookieTag != null) {
            response.headers.values("Set-Cookie").forEach {
                android.webkit.CookieManager.getInstance().setCookie(response.request.url.toString(), it)
            }
        }
    }

    private fun workerRequest(request: WebResourceRequest): WebResourceResponse? {
        if (ownsWorkerNavigation(request)) return workerNavigation(request)
        if (request.url.getQueryParameter(WORKER_GET_PARAM) != null) return failure("Service Worker 页面已关闭")
        val registration = request.url.getQueryParameter(WORKER_PARAM) ?: return null
        return if (registration == workerBroker) loadWorker(request) else failure("Service Worker 书源会话不匹配")
    }

    fun owns(request: WebResourceRequest): Boolean {
        if (!request.url.isHierarchical) return false
        return request.url.getQueryParameter(WORKER_PARAM) == workerBroker ||
            request.url.getQueryParameter(PARAM)?.let { pending.containsKey(it) } == true
    }

    fun workerOwns(url: String): Boolean = runCatching { origin(url) in workerOrigins }.getOrDefault(false)

    fun workerResource(request: WebResourceRequest): WebResourceResponse? =
        interceptSourceWebRequest(parent(), request, transport)

    fun ownsWorkerNavigation(request: WebResourceRequest): Boolean =
        request.url.isHierarchical && request.method == "GET" &&
            request.url.getQueryParameter(WORKER_GET_PARAM) == workerBroker &&
            runCatching { origin(request.url.toString()) == origin(parent().url) }.getOrDefault(false)

    fun workerNavigation(request: WebResourceRequest): WebResourceResponse? {
        val target = request.url.toString().toHttpUrl().newBuilder().removeAllQueryParameters(WORKER_GET_PARAM)
            .build().toString()
        val clean = object : WebResourceRequest by request {
            override fun getUrl(): Uri = Uri.parse(target)
        }
        return interceptSourceWebRequest(parent(), clean, transport, ::html)
    }

    @Suppress("TooGenericExceptionCaught") // Never propagate script/IO failures into a Chromium callback.
    private fun loadWorker(request: WebResourceRequest): WebResourceResponse = try {
        val target = request.url.toString().toHttpUrl().newBuilder().removeAllQueryParameters(WORKER_PARAM)
            .build().toString()
        val base = parent()
        require(origin(target) == origin(base.url)) { "Service Worker 来源无效" }
        workerOrigins.add(origin(target))
        val response = runBlocking(requests.coroutineContext) {
            transport.openResponse(
                base.copy(
                    url = target,
                    method = HttpMethod.GET,
                    body = null,
                    bodyBytes = null,
                    followRedirects = false,
                ),
            )
        }
        response.use {
            require(it.body.contentType()?.subtype in setOf("javascript", "ecmascript", "x-javascript")) {
                "Service Worker 响应不是 JavaScript"
            }
            // respondWith stops immediate propagation: this last handler only supplies the network fallback.
            val fallback = "\n;self.addEventListener('fetch',event=>event.respondWith(self.fetch(event.request)));"
            val bytes = (workerScript + "\n" + it.body.string() + fallback).toByteArray()
            WebResourceResponse(
                "application/javascript",
                "utf-8",
                it.code.takeUnless { code -> code in SOURCE_REDIRECT_CODES }
                    ?: SOURCE_BAD_GATEWAY,
                it.message.ifBlank { "Response" },
                it.headers.toMultimap().filterKeys { header ->
                    !header.equals("Content-Length", true) && !header.equals("Content-Encoding", true)
                }.mapValues { header -> header.value.joinToString(", ") },
                ByteArrayInputStream(bytes),
            )
        }
    } catch (error: Exception) {
        failure(error.message ?: "Service Worker 脚本加载失败")
    }

    private suspend fun checkCorsPreflight(item: Pending) {
        if (item.mode != "cors" || origin(item.spec.url) == item.origin) return
        val unsafe = item.browserHeaders.filter { (name, value) ->
            name.lowercase() !in setOf("accept", "accept-language", "content-language") &&
                !(
                    name.equals(
                        "content-type",
                        true,
                    ) && value.substringBefore(
                        ';',
                    ).lowercase() in setOf("text/plain", "application/x-www-form-urlencoded", "multipart/form-data")
                    )
        }.keys.map(String::lowercase)
        if (item.spec.method.name in setOf("GET", "HEAD", "POST") && unsafe.isEmpty()) return
        val headers = mapOf("Origin" to item.origin, "Access-Control-Request-Method" to item.spec.method.name) +
            if (unsafe.isEmpty()) emptyMap() else mapOf("Access-Control-Request-Headers" to unsafe.joinToString(","))
        transport.openResponse(
            item.spec.copy(
                method = HttpMethod.OPTIONS,
                body = null,
                bodyBytes = null,
                headers = headers,
                cookieTag = null,
            ),
        ).use { response ->
            val allowed = response.header("Access-Control-Allow-Origin")
            check(response.isSuccessful && (allowed == item.origin || (allowed == "*" && !item.withCredentials))) {
                "跨域请求预检未获准"
            }
            check(!item.withCredentials || response.header("Access-Control-Allow-Credentials") == "true") {
                "跨域凭据请求未获准"
            }
            val methods = response.header("Access-Control-Allow-Methods").orEmpty().split(',').map {
                it.trim().uppercase()
            }
            check(item.spec.method.name in methods || ("*" in methods && !item.withCredentials)) { "跨域请求方法未获准" }
            val names = response.header("Access-Control-Allow-Headers").orEmpty().split(',').map {
                it.trim().lowercase()
            }
            check(unsafe.all { it in names || ("*" in names && !item.withCredentials && it != "authorization") }) {
                "跨域请求头未获准"
            }
        }
    }

    fun target(request: WebResourceRequest): String =
        request.url.takeIf { it.isHierarchical }?.getQueryParameter(PARAM)?.let {
            pending[it]?.spec?.url
        } ?: request.url.toString()

    override fun close() {
        closed = true
        SourceServiceWorkers.detach(workerId)
        requests.cancel()
        onClose()
        handler?.remove()
        webView?.removeJavascriptInterface(name)
        pending.clear()
        active.values.forEach {
            it.job?.cancel()
            it.response?.close()
        }
        active.clear()
        webView = null
    }

    private fun failure(message: String) = WebResourceResponse(
        "text/plain",
        "utf-8",
        SOURCE_BAD_GATEWAY,
        "Network failure",
        emptyMap(),
        ByteArrayInputStream(message.toByteArray()),
    )
    private companion object {
        const val PARAM = "__shenread_transport"
        const val WORKER_PARAM = "__shenread_worker"
        const val WORKER_GET_PARAM = "__shenread_worker_get"
        const val MAX_PENDING = 256
        fun origin(url: String): String = url.toHttpUrl().newBuilder()
            .username("").password("").encodedPath("/").query(null).fragment(null).build().toString().removeSuffix("/")
    }
}
