package io.shenread.core.data.source

import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [HostServices] 的 OkHttp 实现。
 *
 * 只实现引擎真正需要的部分；其余能力（WebView / 解压 / Cookie 持久化）
 * 由后续模块补齐，未实现时走接口默认值（返回 null / 空），不会让脚本崩。
 */
@Singleton
class OkHttpHostServices(
    /** 超时秒数。探针/过滤批量跑时需要比生产更短，否则大量死站点会拖上几十分钟。 */
    private val timeoutSeconds: Long,
    /** WebView 执行器；纯 JVM 环境（单测/探针）为 null，此时 `webView` 返回 null。 */
    private val webViewRunner: WebViewRunner? = null,
    private val sourceDns: io.shenread.core.data.repository.SourceDnsRepository? = null,
    private val browser: SourceBrowserRequests? = null,
    private val webContent: WebContentLoader? = null,
    private val appContext: android.content.Context? = null,
    private val navigation: SourceNavigationRequests? = null,
) : HostServices {

    /** 生产：默认超时 + 真实 WebView。探针/单测走两参构造并传 null。 */
    @Inject
    @Suppress("UnusedParameter") // sessions 的初始化负责恢复此进程共享的 CookieStore。
    constructor(
        webViewRunner: WebViewRunner,
        sessions: SourceSessionRepository,
        sourceDns: io.shenread.core.data.repository.SourceDnsRepository,
        browser: SourceBrowserRequests,
        webContent: WebContentLoader,
        @dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
        navigation: SourceNavigationRequests,
    ) : this(
        DEFAULT_TIMEOUT_SECONDS,
        webViewRunner,
        sourceDns,
        browser,
        webContent,
        context,
        navigation,
    )

    override fun openSourceUrl(url: String, mimeType: String?, sourceKey: String?) =
        checkNotNull(navigation) { "当前环境不支持前台导航" }.openUrl(url, mimeType, sourceKey)
    override fun addSourceBook(url: String, sourceKey: String?) =
        checkNotNull(navigation) { "当前环境不支持加书导航" }.addBook(url, sourceKey)

    override fun toast(message: String) {
        val context = appContext ?: return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun log(message: String) {
        if (appContext != null) android.util.Log.i("SourceScript", message)
    }

    override suspend fun fetchWebContent(spec: RequestSpec, script: String?, sourceRegex: String?): HttpResult =
        if (script.isNullOrBlank() &&
            sourceRegex.isNullOrBlank()
        ) {
            fetch(spec)
        } else {
            webContent?.fetch(spec, script, sourceRegex)
                ?: HttpResult(spec.url, spec.url, null, 0, error = "当前环境不支持 WebView 正文抓取")
        }

    override fun openBrowser(
        url: String,
        title: String,
        html: String?,
        cookieTag: String?,
        preloadJs: String?,
        savePath: String?,
    ) {
        checkNotNull(browser) { "当前环境无法打开书源网页" }.open(url, title, html, cookieTag, preloadJs, savePath)
    }

    override suspend fun startBrowserAwait(url: String, title: String, html: String?): HttpResult? =
        startBrowserAwait(url, title, html, null)

    override suspend fun startBrowserAwait(url: String, title: String, html: String?, cookieTag: String?): HttpResult? {
        val requests = browser ?: return null
        val result = requests.await(requests.open(url, title, html, cookieTag)) ?: return null
        return HttpResult(url, result.url, result.body, result.statusCode)
    }

    override suspend fun verificationCode(imageUrl: String, cookieTag: String?): String {
        val requests = browser ?: return ""
        return requests.await(requests.open(imageUrl, "输入验证码", cookieTag = cookieTag, captcha = true))?.body.orEmpty()
    }

    /**
     * 按 `(cookieTag, dnsIp)` 缓存 OkHttpClient。
     *
     * 为什么不是全局单例：CookieJar 必须绑定到具体书源，
     * 而 `dnsIp` 会改变域名解析结果 —— 两者都只能在建 client 时定死。
     * 缓存避免每个请求都新建连接池（那会丢掉 keep-alive，慢一个量级）。
     */
    private val clients = object : LinkedHashMap<String, OkHttpClient>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, OkHttpClient>?): Boolean {
            if (size <= 32) return false
            eldest?.value?.connectionPool?.evictAll()
            return true
        }
    }
    internal class RequestTrace(@Volatile var host: String, @Volatile var localNetwork: Boolean = false)
    private class ActiveCall(@Volatile var call: okhttp3.Call? = null)

    private fun clientFor(spec: RequestSpec): OkHttpClient = synchronized(clients) {
        val originHost = spec.url.toHttpUrl().host
        val key = listOf(
            spec.cookieTag.orEmpty(),
            spec.dnsIp.orEmpty(),
            spec.followRedirects,
            originHost,
            spec.dnsOverrides,
            sourceDns?.revision,
        ).joinToString("|")
        clients.getOrPut(key) {
            OkHttpClient.Builder()
                .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .callTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .followRedirects(false)
                .cookieJar(TaggedCookieJar(spec.cookieTag))
                .eventListenerFactory { call ->
                    object : okhttp3.EventListener() {
                        override fun dnsEnd(
                            call: okhttp3.Call,
                            domainName: String,
                            inetAddressList: List<java.net.InetAddress>,
                        ) {
                            call.request().tag(RequestTrace::class.java)?.localNetwork =
                                inetAddressList.any { it.isSiteLocalAddress || it.isLinkLocalAddress }
                        }
                        override fun dnsStart(call: okhttp3.Call, domainName: String) {
                            call.request().tag(RequestTrace::class.java)?.host = domainName
                        }
                    }
                }
                .dns(
                    Dns { hostname ->
                        when {
                            hostname == originHost && !spec.dnsIp.isNullOrBlank() -> listOf(
                                java.net.InetAddress.getByName(spec.dnsIp),
                            )

                            spec.dnsOverrides.containsKey(
                                hostname,
                            ) -> spec.dnsOverrides.getValue(hostname).map(java.net.InetAddress::getByName)

                            else -> sourceDns?.lookupApproved(hostname) ?: try {
                                Dns.SYSTEM.lookup(hostname)
                            } catch (error: java.net.UnknownHostException) {
                                val fallback = sourceDns ?: throw error
                                fallback.resolve(hostname).addresses.map(java.net.InetAddress::getByName)
                            }
                        }
                    },
                )
                .apply {
                    SourceTls.configure(this)
                }
                .build()
        }
    }

    /** Redirects never carry another host's explicit credentials. */
    internal suspend fun openResponse(initial: RequestSpec, trace: RequestTrace? = null): okhttp3.Response {
        var spec = initial
        repeat(MAX_REDIRECTS + 1) { hop ->
            val response = awaitResponse(spec, trace)
            val next = response.header("Location")?.let { response.request.url.resolve(it) }
            if (spec.followRedirects == false || next == null || response.code !in REDIRECT_CODES) {
                return response
            }
            response.close()
            check(hop < MAX_REDIRECTS) { "网页重定向次数过多" }
            val sameHost = next.host == response.request.url.host
            val get = response.code == SEE_OTHER || (response.code in POST_TO_GET_CODES && spec.method.name == "POST")
            spec = spec.copy(
                url = next.toString(),
                method = if (get && spec.method != io.shenread.engine.url.HttpMethod.HEAD) {
                    io.shenread.engine.url.HttpMethod.GET
                } else {
                    spec.method
                },
                body = if (get) null else spec.body,
                bodyBytes = if (get) null else spec.bodyBytes,
                headers = spec.headers.filterKeys {
                    (sameHost || (!it.equals("Authorization", true) && !it.equals("Cookie", true))) &&
                        (!get || (!it.equals("Content-Type", true) && !it.equals("Content-Length", true)))
                },
                dnsIp = spec.dnsIp.takeIf { sameHost },
            )
        }
        error("网页重定向次数过多")
    }

    private suspend fun awaitResponse(spec: RequestSpec, trace: RequestTrace?): okhttp3.Response {
        val active = ActiveCall()
        val request = buildRequest(spec).newBuilder().tag(RequestTrace::class.java, trace)
            .tag(ActiveCall::class.java, active).build()
        val call = clientFor(spec).newCall(request)
        active.call = call
        spec.timeoutMs?.let { call.timeout().timeout(it, TimeUnit.MILLISECONDS) }
        return kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, error: java.io.IOException) {
                    if (continuation.isActive) continuation.resumeWith(Result.failure(error))
                }
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    continuation.resume(response) { _, value, _ -> value.close() }
                }
            })
        }
    }

    /** Keep cancellation attached until the body has finished, not just until headers arrive. */
    private suspend fun <T> readResponse(response: okhttp3.Response, read: (okhttp3.Response) -> T): T =
        kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { response.request.tag(ActiveCall::class.java)?.call?.cancel() }
            val result = runCatching { response.use(read) }
            if (continuation.isActive) continuation.resumeWith(result)
        }

    /**
     * 发请求。
     *
     * **必须在这里切到 IO**：OkHttp 的 `execute()` 是阻塞调用，
     * 而调用方可能来自 `viewModelScope.launch`（默认 Main）。
     * 在 Main 上调用会抛 `NetworkOnMainThreadException`，
     * 而它的 `message` 是 **null** —— 被下面 `runCatching` 吞掉后，
     * 结果就是 `statusCode=0, error=null`，表现为「请求凭空失败、毫无提示」。
     *
     * 这个坑已经出现过两次（发现页、书源远程导入），所以修在源头：
     * 数据层不假设调用方在哪个线程。
     */
    override suspend fun fetch(spec: RequestSpec): HttpResult = fetchResponse(spec, null)

    /** Source subscriptions are bounded while reading, before a response can become a large String. */
    suspend fun fetchBounded(spec: RequestSpec, maxBytes: Long): HttpResult {
        require(maxBytes > 0)
        return fetchResponse(spec, maxBytes)
    }

    private suspend fun fetchResponse(spec: RequestSpec, maxBytes: Long?): HttpResult = withContext(Dispatchers.IO) {
        inlineResponse(spec, maxBytes)?.let { return@withContext it }
        val trace = RequestTrace(spec.url.toHttpUrl().host)
        runCatching {
            readResponse(openResponse(spec, trace)) { response ->
                if (maxBytes != null) {
                    if (response.body.contentLength() > maxBytes) throw SourceResponseTooLargeException()
                    val bodySource = response.body.source()
                    bodySource.request(maxBytes + 1)
                    if (bodySource.buffer.size > maxBytes) throw SourceResponseTooLargeException()
                }
                val responseBytes = response.body.bytes()
                HttpResult(
                    spec.url,
                    response.request.url.toString(),
                    SourceResponseText.decode(
                        responseBytes,
                        response.body.contentType()?.charset(),
                        spec.charset,
                        spec.responseAsHex,
                    ),
                    response.code,
                    response.headers.toMultimap(),
                    responseBytes = responseBytes,
                    request = spec.copy(
                        url = response.request.url.toString(),
                        method = io.shenread.engine.url.HttpMethod.valueOf(response.request.method),
                        headers = response.request.headers.toMap(),
                        body = spec.body.takeIf { response.request.method == spec.method.name },
                        bodyBytes = spec.bodyBytes.takeIf { response.request.method == spec.method.name },
                    ),
                )
            }
        }.getOrElse { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
            if (error !is java.io.IOException || error is javax.net.ssl.SSLException) throw error
            networkFailure(spec, trace, error)
        }
    }

    private fun inlineResponse(spec: RequestSpec, maxBytes: Long?): HttpResult? =
        io.shenread.engine.url.SourceDataUrl.response(spec)?.also {
            if (maxBytes != null && it.headers.getValue("Content-Length").single().toLong() > maxBytes) {
                throw SourceResponseTooLargeException()
            }
        }

    private fun networkFailure(spec: RequestSpec, trace: RequestTrace, error: java.io.IOException): HttpResult {
        val kind = when (error) {
            is java.net.UnknownHostException -> "DNS"
            is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> "TIMEOUT"
            is java.net.ConnectException, is java.net.NoRouteToHostException -> "CONNECTION"
            else -> "NETWORK"
        }
        val label = when (kind) {
            "DNS" -> "域名解析失败"
            "TIMEOUT" -> "网络请求超时"
            "CONNECTION" -> "站点连接失败"
            else -> "网络连接失败"
        }
        return HttpResult(
            spec.url,
            spec.url,
            null,
            0,
            error = "$label：${error.message ?: error::class.java.simpleName}",
            failureKind = if (trace.localNetwork) "LOCAL_CONNECTION" else kind,
            failedHost = trace.host,
        )
    }

    override suspend fun fetchBytes(url: String): ByteArray? = runCatching { fetchBytes(RequestSpec(url)) }
        .getOrElse { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
            null
        }

    override suspend fun fetchBytes(spec: RequestSpec): ByteArray? = fetchBytes(spec, Int.MAX_VALUE)

    override suspend fun fetchBytes(spec: RequestSpec, maxBytes: Int): ByteArray? = withContext(Dispatchers.IO) {
        require(maxBytes > 0)
        try {
            readResponse(openResponse(spec)) { response ->
                checkDownloadResponse(response.code, response.headers.toMultimap())
                require(response.body.contentLength() <= maxBytes) { "图片超过大小限制" }
                val source = response.body.source()
                source.request(maxBytes.toLong() + 1)
                require(source.buffer.size <= maxBytes) { "图片超过大小限制" }
                source.readByteArray()
            }
        } catch (error: java.io.IOException) {
            throw imageNetworkFailure(error)
        }
    }

    private fun imageNetworkFailure(error: java.io.IOException): java.io.IOException =
        if (error is javax.net.ssl.SSLException ||
            error is io.shenread.core.contracts.source.TransientNetworkException
        ) {
            error
        } else {
            io.shenread.core.contracts.source.TransientNetworkException(
                "图片网络连接失败",
                cause = error,
            )
        }

    override suspend fun cacheFile(url: String, saveSeconds: Int): String? = fetchBytes(url)?.let { bytes ->
        runCatching {
            val file = java.io.File(java.io.File(System.getProperty("java.io.tmpdir")), url.hashCode().toString())
            file.writeBytes(bytes)
            file.absolutePath
        }.getOrNull()
    }

    // ── 未接入的能力：保持接口默认语义，返回空值而不是抛异常 ──
    override fun readFile(path: String): ByteArray? = runCatching { java.io.File(path).readBytes() }.getOrNull()

    override fun writeFile(path: String, data: ByteArray): String? = runCatching {
        java.io.File(path).apply { parentFile?.mkdirs() }.writeBytes(data)
        path
    }.getOrNull()

    override fun deleteFile(path: String): Boolean = runCatching { java.io.File(path).delete() }.getOrDefault(false)

    override fun pageFileRoot(sourceKey: String): String {
        val root = appContext?.filesDir ?: java.io.File(System.getProperty("java.io.tmpdir"), "shenread-script")
        val key = java.security.MessageDigest.getInstance("SHA-256").digest(sourceKey.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return java.io.File(root, "source-web/$key").absolutePath
    }
    private fun sourceFiles(
        key: String?,
        context: kotlin.coroutines.CoroutineContext = kotlin.coroutines.EmptyCoroutineContext,
    ): SourcePageFiles = SourcePageFiles(java.io.File(pageFileRoot(key ?: "anonymous"))) { url ->
        val engine = io.shenread.engine.SourceEngine(io.shenread.engine.js.JsRuntime(this))
        val spec = io.shenread.engine.url.UrlResolver(engine, key, key).resolve(url)
        runBlocking(context.minusKey(kotlin.coroutines.ContinuationInterceptor)) {
            requireNotNull(fetchBytes(spec)) { "下载压缩包失败" }
        }
    }
    override suspend fun sourceCacheText(url: String, seconds: Int, sourceKey: String?): String =
        sourceFiles(sourceKey, kotlinx.coroutines.currentCoroutineContext()).cache(url, seconds.toLong())
    override suspend fun sourceDownload(url: String, hex: String?, sourceKey: String?): String =
        sourceFiles(sourceKey, kotlinx.coroutines.currentCoroutineContext()).download(url, hex)
    override fun sourceReadFile(path: String, sourceKey: String?): ByteArray? = sourceFiles(sourceKey).read(path)
    override fun sourceWriteFile(path: String, data: ByteArray, sourceKey: String?): String =
        sourceFiles(sourceKey).save(path, data)
    override fun sourceDeleteFile(path: String, sourceKey: String?): Boolean = sourceFiles(sourceKey).delete(path)
    override fun sourceFileExists(path: String, sourceKey: String?): Boolean = sourceFiles(sourceKey).exists(path)
    override fun sourceFileLength(path: String, sourceKey: String?): Long = sourceFiles(sourceKey).length(path)
    override fun sourceFolderText(path: String, sourceKey: String?): String = sourceFiles(sourceKey).folderText(path)
    override suspend fun sourceExtractArchive(path: String, sourceKey: String?): String = SourcePageArchives(
        sourceFiles(sourceKey, kotlinx.coroutines.currentCoroutineContext()),
        kotlinx.coroutines.currentCoroutineContext(),
    ).unpack(path)
    override suspend fun sourceArchiveBytes(value: String, path: String, sourceKey: String?): ByteArray? =
        SourcePageArchives(
            sourceFiles(sourceKey, kotlinx.coroutines.currentCoroutineContext()),
            kotlinx.coroutines.currentCoroutineContext(),
        ).bytes(value, path)
    override suspend fun sourceArchiveText(value: String, path: String, charset: String?, sourceKey: String?): String =
        SourcePageArchives(
            sourceFiles(sourceKey, kotlinx.coroutines.currentCoroutineContext()),
            kotlinx.coroutines.currentCoroutineContext(),
        ).text(value, path, charset)

    override suspend fun unArchive(zipPath: String): List<String> = listOf(sourceExtractArchive(zipPath, null))

    override suspend fun readArchiveText(archiveUrl: String, entryPath: String, charset: String?): String =
        sourceArchiveText(archiveUrl, entryPath, charset, null)

    override suspend fun readArchiveBytes(archiveUrl: String, entryPath: String): ByteArray? =
        sourceArchiveBytes(archiveUrl, entryPath, null)

    override fun getCookie(tag: String, key: String?): String =
        if (key.isNullOrBlank()) "" else CookieStore.cookieHeader(tag, key)

    override fun webView(html: String?, url: String?, js: String?, cacheFirst: Boolean): String? =
        webViewRunner?.evaluate(html, url, js)

    override fun webViewForSource(
        html: String?,
        url: String?,
        js: String?,
        cacheFirst: Boolean,
        cookieTag: String?,
    ): String? = webViewRunner?.evaluate(html, url, js, cookieTag)

    override fun webViewUserAgent(): String = WEBVIEW_USER_AGENT

    override fun removeCookie(tag: String, url: String) {
        CookieStore.remove(tag, url)
    }

    override fun setCookie(tag: String, value: String) {
        // JS 里是 setCookie(url, cookieString)
        val url = tag
        if (url.startsWith("http", ignoreCase = true)) CookieStore.setCookieHeader(url, url, value)
    }

    override fun setCookie(tag: String, url: String, value: String) {
        CookieStore.setCookieHeader(tag, url, value)
    }

    private fun buildRequest(spec: RequestSpec): Request {
        val builder = Request.Builder().url(spec.url)
        spec.headers.forEach { (key, value) -> builder.header(key, value) }
        when (spec.method) {
            io.shenread.engine.url.HttpMethod.GET -> builder.get()

            io.shenread.engine.url.HttpMethod.HEAD -> builder.head()

            else -> {
                val charset = java.nio.charset.Charset.forName(spec.charset ?: "UTF-8")
                val bytes = spec.bodyBytes ?: spec.body.orEmpty().toByteArray(charset)
                val mime = spec.headers.entries.firstOrNull { it.key.equals("Content-Type", true) }
                    ?.value?.toMediaTypeOrNull()
                builder.method(spec.method.name, bytes.toRequestBody(mime))
            }
        }
        return builder.build()
    }

    private companion object {
        const val MAX_REDIRECTS = 10
        const val SEE_OTHER = 303
        val REDIRECT_CODES = setOf(301, 302, SEE_OTHER, 307, 308)
        val POST_TO_GET_CODES = setOf(301, 302)
        const val DEFAULT_TIMEOUT_SECONDS = 20L
        const val WEBVIEW_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}
