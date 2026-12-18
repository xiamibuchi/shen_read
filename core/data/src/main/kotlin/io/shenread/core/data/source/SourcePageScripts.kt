package io.shenread.core.data.source

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SubscriptionArticle
import io.shenread.engine.SourceEngine
import io.shenread.engine.js.HostServices
import io.shenread.engine.js.JsRuntime
import io.shenread.engine.url.HttpMethod
import io.shenread.engine.url.RequestSpec
import io.shenread.engine.url.UrlResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

internal fun sourcePageHost(context: android.content.Context, host: HostServices): HostServices =
    object : HostServices by host {
        override fun toast(message: String) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(
                    context.applicationContext,
                    message,
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
        override fun log(message: String) {
            android.util.Log.i("SourceWebScript", message)
        }
        override fun pageFileRoot(sourceKey: String): String = java.io.File(
            context.filesDir,
            "source-web/" + java.security.MessageDigest.getInstance("SHA-256")
                .digest(sourceKey.toByteArray()).joinToString("") { "%02x".format(it) },
        ).absolutePath
        private fun storage(sourceKey: String?): SourcePageFiles = SourcePageFiles(
            java.io.File(pageFileRoot(sourceKey ?: "anonymous")),
        ) { error("Script cache storage does not download files") }
        override fun sourceReadFile(path: String, sourceKey: String?): ByteArray? = storage(sourceKey).read(path)
        override fun sourceWriteFile(path: String, data: ByteArray, sourceKey: String?): String =
            storage(sourceKey).save(path, data)
        override fun sourceDeleteFile(path: String, sourceKey: String?): Boolean = storage(sourceKey).delete(path)
    }

/** Only this explicit value-returning API is exposed to Chromium, never a native Java object. */
internal class SourcePageScripts(
    private val source: BookSource,
    private val article: SubscriptionArticle?,
    baseHost: HostServices,
    private val sessions: SourceSessionRepository?,
    private val policy: (() -> RequestSpec)? = null,
) {
    private val host = if (policy == null) {
        baseHost
    } else {
        object : HostServices by baseHost {
            override suspend fun fetch(spec: RequestSpec): io.shenread.engine.url.HttpResult =
                baseHost.fetch(configured(spec))
            override suspend fun fetchBytes(spec: RequestSpec): ByteArray? = baseHost.fetchBytes(configured(spec))
            private fun configured(spec: RequestSpec): RequestSpec {
                val base = policy.invoke()
                val sameHost = java.net.URI(spec.url).host == java.net.URI(base.url).host
                val headers = base.headers.filterKeys {
                    sameHost ||
                        (!it.equals("Cookie", true) && !it.equals("Authorization", true))
                }
                return spec.copy(
                    headers = headers + spec.headers,
                    dnsIp = spec.dnsIp ?: base.dnsIp.takeIf { sameHost },
                    dnsOverrides =
                        base.dnsOverrides + spec.dnsOverrides,
                    timeoutMs = spec.timeoutMs ?: base.timeoutMs,
                )
            }
        }
    }
    private var content = article?.content.orEmpty()
    private var baseUrl = article?.url ?: policy?.invoke()?.url ?: source.url
    private var explicitBaseUrl = false
    private val values = mutableMapOf<String, String>()
    private val gson = Gson()
    private val sourceBridge = SourceScriptSupport.source(source, sessions, host)

    private val callJob = kotlinx.coroutines.SupervisorJob()

    @Synchronized
    fun call(method: String, arguments: String): String = runBlocking(Dispatchers.IO + callJob) {
        withTimeout(SCRIPT_TIMEOUT) {
            val args = Arguments(arguments)
            localCall(method, args)?.let { return@withTimeout it }
            val documentUrl = if (explicitBaseUrl) baseUrl else args.documentUrl ?: baseUrl
            val runtime = JsRuntime(host, true, coroutineContext)
            runtime.bind(
                source = sourceBridge,
                rssArticle = article,
                baseUrl = documentUrl,
                cookieTag = source.url.takeIf { source.enabledCookieJar },
            )
            val engine = SourceEngine(runtime).apply { setContent(content, documentUrl) }
            val api = PageScriptApi(engine, source, host, sourceBridge, values, coroutineContext, documentUrl)
            api.files = host.pageFileRoot(source.url)?.let { SourcePageFiles(java.io.File(it), api::downloadBytes) }
            runtime.bindJava(api)
            SourceScriptSupport.library(source, host, runtime)
            boundCall(method, args, runtime, api)?.let { return@withTimeout it }
            if (method == "getHeaders") {
                return@withTimeout gson.toJson(
                    SourceScriptSupport.headers(source.header) { runtime.evalJsOrThrow(it, null) } +
                        SourceScriptSupport.headers(sourceBridge.getLoginHeader()) { runtime.evalJsOrThrow(it, null) },
                )
            }
            execute(method, args, runtime, engine, api, documentUrl)
        }
    }

    private fun boundCall(method: String, args: Arguments, runtime: JsRuntime, api: PageScriptApi): String? {
        val owner = method.substringBefore('.')
        val name = method.substringAfter('.', "")
        return when (owner) {
            "utility" -> {
                require(name in UTILITY_METHODS) { "Unsupported utility method: $name" }
                val result = if (name == "bytesToStr") {
                    api.bytesToStr(args.bytes(0), args[1].ifBlank { "UTF-8" })
                } else {
                    runtime.evalWithBindings("java[${gson.toJson(name)}].apply(java,${args.json()})")
                }
                gson.toJson(result)
            }

            "source" -> boundValue("source", name, SOURCE_METHODS, args, runtime)

            "cache" -> if (name == "putBytes") {
                runtime.scriptCache().put(args[0], args.bytes(1), args[2].toIntOrNull() ?: 0)
                "null"
            } else {
                boundValue("cache", name, CACHE_METHODS, args, runtime)
            }

            else -> null
        }
    }

    private fun boundValue(
        owner: String,
        name: String,
        methods: Set<String>,
        args: Arguments,
        runtime: JsRuntime,
    ): String {
        require(name in methods) { "Unsupported $owner method: $name" }
        return gson.toJson(runtime.evalWithBindings("$owner[${gson.toJson(name)}].apply($owner,${args.json()})"))
    }

    private fun localCall(method: String, args: Arguments): String? = when (method) {
        "getSource" -> sourceJson()

        "getArticle" -> articleJson()

        "sourceGet" -> sourceBridge.get(args[0])

        "sourcePut", "put" -> sourceBridge.put(args[0], args[1])

        "getVariable" -> sourceBridge.getVariable()

        "putVariable" -> {
            sourceBridge.setVariable(args[0])
            ""
        }

        "getLoginInfo" -> sourceBridge.getLoginInfo()

        "putLoginInfo" -> {
            sourceBridge.putLoginInfo(args[0])
            ""
        }

        "getLoginHeader" -> sourceBridge.getLoginHeader()

        "putLoginHeader" -> {
            sourceBridge.putLoginHeader(args[0])
            ""
        }

        "setContent" -> {
            content = args[0]
            args[1].takeIf(String::isNotBlank)?.let {
                baseUrl = it
                explicitBaseUrl = true
            }
            ""
        }

        "setBaseUrl" -> {
            baseUrl = args[0]
            explicitBaseUrl = true
            ""
        }

        "log" -> {
            host.log(args[0])
            args[0]
        }

        "toast", "longToast" -> {
            host.toast(args[0])
            ""
        }

        else -> null
    }

    private fun sourceJson(): String {
        val metadata = gson.toJsonTree(source).asJsonObject
        metadata.remove("rawJson")
        metadata.addProperty("sourceUrl", source.url)
        metadata.addProperty("sourceName", source.name)
        metadata.addProperty("bookSourceUrl", source.url)
        metadata.addProperty("bookSourceName", source.name)
        metadata.addProperty("bookSourceType", source.type)
        metadata.addProperty("bookSourceGroup", source.group)
        metadata.addProperty("bookSourceComment", sourceBridge.bookSourceComment)
        metadata.addProperty("variableComment", sourceBridge.variableComment)
        return gson.toJson(metadata)
    }

    private fun articleJson(): String {
        val value = article ?: return "null"
        return gson.toJsonTree(value).asJsonObject.apply {
            addProperty("link", value.url)
            addProperty("origin", value.sourceUrl)
        }.toString()
    }

    private fun execute(
        method: String,
        args: Arguments,
        runtime: JsRuntime,
        engine: SourceEngine,
        api: PageScriptApi,
        documentUrl: String,
    ): String = when (method) {
        "run" -> runtime.evalJsOrThrow(SourceScriptSupport.script(args[0]), null)?.let {
            if (it is String) it else gson.toJson(it)
        }.orEmpty()

        "get" -> if (args.size == 1 && !args[0].startsWith("http")) {
            sourceBridge.get(args[0])
        } else {
            api.request(args[0], HttpMethod.GET, null, args[1], args[2].toLongOrNull()).body.orEmpty()
        }

        "ajax" -> api.request(args[0], timeout = args[1].toLongOrNull()).body.orEmpty()

        "post" -> api.request(args[0], HttpMethod.POST, args[1], args[2], args[3].toLongOrNull()).body.orEmpty()

        "head" -> gson.toJson(api.request(args[0], HttpMethod.HEAD, null, args[1]).headers)

        "connect" -> gson.toJson(api.request(args[0], headers = args[1]))

        "getString" -> engine.fork(args[1].ifBlank { content }, documentUrl).getString(args[0]).orEmpty()

        "getStringList" -> gson.toJson(engine.fork(args[1].ifBlank { content }, documentUrl).getStringList(args[0]))

        else -> api.extension(method, args.strings())
    }

    fun close() {
        callJob.cancel()
    }

    private class Arguments(raw: String) {
        private val node = JsonParser.parseString(raw)
        private val values = if (node.isJsonArray) node.asJsonArray else node.asJsonObject["values"].asJsonArray
        val documentUrl: String? = if (node.isJsonObject) node.asJsonObject["documentUrl"]?.asString else null
        val size get() = values.size()
        fun json(): String = values.toString()
        fun bytes(index: Int): ByteArray = values[index].asJsonArray.map { it.asInt.toByte() }.toByteArray()
        fun strings(): List<String> = (0 until size).map { get(it) }
        operator fun get(index: Int): String {
            if (index >= size) return ""
            val value = values[index]
            if (value.isJsonNull) return ""
            return if (value.isJsonPrimitive) value.asString else value.toString()
        }
    }

    private companion object {
        val UTILITY_METHODS = setOf(
            "md5Encode", "md5Encode16", "strToBytes", "bytesToStr", "base64Encode", "base64Decode",
            "base64DecodeToByteArray", "hexEncodeToString", "hexDecodeToString", "hexDecodeToByteArray",
            "encodeURI", "htmlFormat", "timeFormat", "timeFormatUTC", "toNumChapter", "chineseNumToInt", "randomUUID",
        )
        val SOURCE_METHODS = setOf(
            "getHeaderMap", "getLoginHeaderMap", "getLoginInfoMap", "getLoginJs", "login", "evalJS",
            "refreshExplore", "refreshJSLib", "putConcurrent", "getTemporaryVariable", "setTemporaryVariable",
            "removeLoginHeader", "removeLoginInfo",
        )
        val CACHE_METHODS = setOf(
            "put", "get", "getInt", "getLong", "getFloat", "getDouble", "getByteArray", "putFile", "getFile",
            "putMemory", "getFromMemory", "deleteMemory", "delete",
        )
        const val SCRIPT_TIMEOUT = 30_000L
    }
}

/** The Rhino side of java.run has parsing/network/source data, without filesystem or activity handles. */
@Suppress("TooManyFunctions") // Public method names are the compatibility API consumed through Rhino.
internal class PageScriptApi(
    private val engine: SourceEngine,
    private val source: BookSource,
    private val host: HostServices,
    private val sourceBridge: ExploreSource,
    private val values: MutableMap<String, String>,
    private val context: kotlin.coroutines.CoroutineContext,
    private val baseUrl: String,
) : PageScriptUtilities() {
    internal var files: SourcePageFiles? = null
    private val extensions by lazy { SourcePageExtensions(host, source, baseUrl, context) { files } }
    internal fun extension(method: String, args: List<String>): String = extensions.call(method, args)
    fun cacheFile(url: String): String = extension("cacheFile", listOf(url))
    fun cacheFile(url: String, seconds: Int): String = extension("cacheFile", listOf(url, seconds.toString()))
    fun downloadFile(url: String): String = extension("downloadFile", listOf(url))
    fun downloadFile(content: String, url: String): String = extension("downloadFile", listOf(content, url))
    fun importScript(path: String): String = extension("importScript", listOf(path))
    fun readTxtFile(path: String): String = extension("readTxtFile", listOf(path))
    fun readTxtFile(path: String, charset: String): String = extension("readTxtFile", listOf(path, charset))
    fun readFile(path: String): ByteArray? = files?.read(path)
    fun deleteFile(path: String): Boolean = extension("deleteFile", listOf(path)).toBoolean()
    fun getTxtInFolder(path: String): String = extension("getTxtInFolder", listOf(path))
    fun unzipFile(path: String): String = extension("unzipFile", listOf(path))
    fun unrarFile(path: String): String = extension("unrarFile", listOf(path))
    fun un7zFile(path: String): String = extension("un7zFile", listOf(path))
    fun unArchiveFile(path: String): String = extension("unArchiveFile", listOf(path))

    @JvmOverloads
    fun getZipStringContent(value: String, path: String, charset: String? = null): String =
        extension("getZipStringContent", listOf(value, path, charset.orEmpty()))

    @JvmOverloads
    fun getRarStringContent(value: String, path: String, charset: String? = null): String =
        extension("getRarStringContent", listOf(value, path, charset.orEmpty()))

    @JvmOverloads
    fun get7zStringContent(value: String, path: String, charset: String? = null): String =
        extension("get7zStringContent", listOf(value, path, charset.orEmpty()))
    fun getZipByteArrayContent(value: String, path: String): ByteArray? =
        files?.let { SourcePageArchives(it, context).bytes(value, path) }
    fun getRarByteArrayContent(value: String, path: String): ByteArray? = getZipByteArrayContent(value, path)
    fun get7zByteArrayContent(value: String, path: String): ByteArray? = getZipByteArrayContent(value, path)
    fun addBook(url: String) {
        extension("addBook", listOf(url))
    }
    fun getFile(path: String): PageFileValue = requireNotNull(files) { "此环境没有网页文件存储" }.fileValue(path)
    fun openUrl(url: String) {
        extension("openUrl", listOf(url))
    }
    fun openUrl(url: String, mimeType: String?) {
        extension("openUrl", listOf(url, mimeType.orEmpty()))
    }

    @JvmOverloads
    fun startBrowser(url: String, title: String, html: String? = null) {
        extension("startBrowser", listOf(url, title, html.orEmpty()))
    }

    @JvmOverloads
    fun showBrowser(url: String, html: String? = null, preloadJs: String? = null, savePath: String? = null) {
        extension("showBrowser", listOf(url, html.orEmpty(), preloadJs.orEmpty(), savePath.orEmpty()))
    }

    @JvmOverloads
    fun startBrowserAwait(
        url: String,
        title: String,
        refetch: Boolean = true,
        html: String? = null,
    ): io.shenread.engine.js.JsResponse {
        val result = Gson().fromJson(
            extension("startBrowserAwait", listOf(url, title, refetch.toString(), html.orEmpty())),
            io.shenread.engine.url.HttpResult::class.java,
        )
        return io.shenread.engine.js.JsResponse(
            result.body,
            result.statusCode,
            result.url,
            result.finalUrl,
            result.headers,
            "",
            result.error,
        )
    }

    internal fun downloadBytes(url: String): ByteArray = runBlocking(context) {
        requireNotNull(host.fetchBytes(requestSpec(url))) { "下载文件失败" }
    }
    fun getSource(): ExploreSource = sourceBridge
    fun get(key: String): String = sourceBridge.get(key)
    fun put(key: String, value: String): String = sourceBridge.put(key, value)
    fun getVariable(key: String): String = values[key].orEmpty()
    fun putVariable(key: String, value: String) {
        values[key] = value
    }
    fun getString(rule: String): String = engine.getString(rule).orEmpty()
    fun getStringList(rule: String): List<String> = engine.getStringList(rule)
    fun ajax(url: String): String = request(url).body.orEmpty()
    fun log(message: String): String {
        host.log(message)
        return message
    }
    fun toast(message: String) {
        host.toast(message)
    }
    fun setContent(value: String) {
        engine.setContent(value, baseUrl)
    }

    @JvmOverloads
    fun request(
        url: String,
        method: HttpMethod = HttpMethod.GET,
        body: String? = null,
        headers: String? = null,
        timeout: Long? = null,
    ) = runBlocking(context.minusKey(kotlin.coroutines.ContinuationInterceptor)) {
        val spec = requestSpec(url)
        host.fetch(
            spec.copy(
                method = if (method == HttpMethod.GET) spec.method else method,
                body = body ?: spec.body,
                headers = spec.headers + SourceScriptSupport.headers(headers) { null },
                timeoutMs = timeout ?: spec.timeoutMs,
            ),
        )
    }

    private fun requestSpec(url: String): RequestSpec {
        val spec = UrlResolver(engine, baseUrl, source.url.takeIf { source.enabledCookieJar }).resolve(url)
        val configured = SourceScriptSupport.headers(source.header) { engine.evaluateJs(it, null) } +
            SourceScriptSupport.headers(sourceBridge.getLoginHeader()) { engine.evaluateJs(it, null) }
        return spec.copy(headers = configured + spec.headers)
    }
}
