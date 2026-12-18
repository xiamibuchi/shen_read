@file:Suppress(
    "TooManyFunctions",
    "UnusedParameter",
    "FunctionOnlyReturningConstant",
)

package io.shenread.engine.js

import io.shenread.engine.url.HttpMethod
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.runBlocking
import java.util.Locale
import java.util.UUID

/**
 * 书源 JS 里 `java.*` 的全部 API。
 *
 * ## 为什么要 1:1 覆盖 118 个函数
 *
 * 书源脚本是**外部资产**，我们无法修改它们。少一个函数，对应书源就会抛
 * `TypeError: Cannot call method "xxx" of undefined` —— 而且是在用户点开某本书时才炸。
 * 所以这里的原则是：**函数必须存在，并且返回值类型符合脚本预期**；
 * 确实无法提供的能力（WebView、真实浏览器）返回 null，让脚本走自己的兜底分支。
 *
 * ## 关于 detekt 抑制
 *
 * `TooManyFunctions` / `UnusedParameter` / `FunctionOnlyReturningConstant` 三条规则
 * 在本文件里被**有意抑制**，原因不是图省事：
 * - 函数数量由书源生态决定，不是我们可以重构的（少一个就有一批书源失效）
 * - 部分参数（`skipRateLimit`、`flags`、`mimeType`…）是脚本按位置传进来的，
 *   我们必须接受，即使当前实现用不到
 * - `refreshBookInfo()` 等返回 `false` 是明确的「未处理」语义，不是遗漏
 * 其余规则（MagicNumber 等）仍然生效并已修复。
 *
 * ## 与旧实现的关系
 *
 * 旧 `JsExtensions.kt`（1389 行）直接把 Activity / WebView / Room DAO 塞进来，
 * 导致引擎无法脱离 App 测试。这里改为经 [HostServices] 注入，
 * 纯算法（编码、时间、中文数字、URL）则内联实现，语义与旧实现逐条对齐。
 */
class JsBridge(
    private val host: HostServices = HostServices.Empty,
    private val variables: MutableMap<String, String> = HashMap(),
    private val coroutineContext: kotlin.coroutines.CoroutineContext = kotlin.coroutines.EmptyCoroutineContext,
) {
    internal var resolveRequest: ((String) -> RequestSpec)? = null
    internal var readRule: ((String) -> String)? = null
    internal var readRules: ((String) -> List<String>)? = null

    @JvmOverloads
    fun getString(rule: String, isUrl: Boolean = false): String {
        val value = readRule?.invoke(rule).orEmpty()
        return if (isUrl && value.isNotBlank()) resolveRequest?.invoke(value)?.url ?: value else value
    }

    fun getStringList(rule: String): List<String> = readRules?.invoke(rule).orEmpty()
    fun getVariable(key: String): String = variables[key].orEmpty()
    fun putVariable(key: String, value: String) {
        variables[key] = value
    }

    fun put(key: String, value: Any?): String = org.htmlunit.corejs.javascript.Context.toString(value).also {
        variables[key] = it
    }

    fun md5Encode(value: String): String = java.security.MessageDigest.getInstance("MD5")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun md5Encode16(value: String): String = md5Encode(value).substring(MD5_SHORT_START, MD5_SHORT_END)

    /** 运行时注入的绑定对象，供 `java.source` / `java.book` 之类反射访问。 */
    var source: Any? = null
    var book: Any? = null
    var chapter: Any? = null
    var chapters: Any? = null
    var result: Any? = null
    var baseUrl: String? = null
    var title: String? = null
    var rssArticle: Any? = null
    var nextChapterUrl: String? = null
    var fromBookInfo: Boolean = false
    var onExploreRefresh: ((Boolean) -> Unit)? = null
    var onLoginData: ((Map<String, String>) -> Unit)? = null

    fun refreshExplore() {
        onExploreRefresh?.invoke(false)
    }

    @JvmOverloads
    fun reLoginView(deltaUp: Boolean = false) {
        onExploreRefresh?.invoke(deltaUp)
    }

    /** Login-panel compatibility callback used by source actions to update visible fields. */
    fun upLoginData(data: Any?) {
        val values = when (data) {
            is Map<*, *> -> data.entries.mapNotNull { (key, value) ->
                key?.toString()?.let { it to value?.toString().orEmpty() }
            }.toMap()

            is org.htmlunit.corejs.javascript.NativeObject -> data.ids.mapNotNull { id ->
                id.toString() to org.htmlunit.corejs.javascript.Context.toString(data.get(id))
            }.toMap()

            else -> emptyMap()
        }
        if (values.isNotEmpty()) onLoginData?.invoke(values)
    }

    private val ticks = HashMap<String, Int>()
    private val fonts = FontSupport(object : HostServices by host {
        override fun readFile(path: String): ByteArray? =
            runCatching { host.sourceReadFile(path, cookieTag) }.getOrNull() ?: host.readFile(path)
    })

    // ════════════════════════════════════════════════════════════
    // 上下文
    // ════════════════════════════════════════════════════════════

    fun source(): Any? = source

    fun book(): Any? = book

    fun chapter(): Any? = chapter

    fun tag(): String = (source as? Map<*, *>)?.get("bookSourceName")?.toString() ?: ""

    /** 旧实现返回协程上下文，脚本里基本不用；返回 null 安全。 */
    fun sourceNavigationContext(): Any? = null

    fun batchContext(): Any? = null

    // ════════════════════════════════════════════════════════════
    // 刷新（读源信息 / 目录 / 正文）
    //
    // 这三个会回调引擎重新抓取。当前返回 false 表示「未处理」，
    // 脚本侧一般用 try/catch 或忽略返回值，不会因此中断。
    // ════════════════════════════════════════════════════════════

    fun refreshBookInfo(): Boolean = false

    fun refreshBookToc(): Boolean = false

    fun refreshContent(): Boolean = false

    // ════════════════════════════════════════════════════════════
    // 网络
    // ════════════════════════════════════════════════════════════

    @JvmOverloads
    fun ajax(url: Any?, callTimeout: Long? = null): String? = runCatching {
        request(url.toString(), null, null, callTimeout).body
    }.getOrNull()

    @JvmOverloads
    fun ajaxAll(urlList: Array<String>, skipRateLimit: Boolean = false): Array<JsResponse> =
        urlList.map { url -> request(url, null, null, null) }.toTypedArray()

    @JvmOverloads
    fun ajaxTestAll(urlList: Array<String>, timeout: Int = 0, skipRateLimit: Boolean = false): Array<JsResponse> =
        urlList.map { url -> request(url, null, null, timeout.toLong().takeIf { it > 0 }) }.toTypedArray()

    @JvmOverloads
    fun connect(urlStr: String, header: String? = null, callTimeout: Long? = null): JsResponse =
        request(urlStr, null, parseHeaders(header), callTimeout)

    @JvmOverloads
    fun get(urlStr: String, headers: Any? = null, timeout: Int? = null): Any? =
        if (headers == null && timeout == null &&
            variables.containsKey(urlStr)
        ) {
            variables[urlStr].orEmpty()
        } else {
            request(urlStr, HttpMethod.GET, toHeaderMap(headers), timeout?.toLong())
        }

    @JvmOverloads
    fun head(urlStr: String, headers: Any? = null, timeout: Int? = null): JsResponse =
        request(urlStr, HttpMethod.HEAD, toHeaderMap(headers), timeout?.toLong())

    @JvmOverloads
    fun post(urlStr: String, body: String, headers: Any? = null, timeout: Int? = null): JsResponse =
        request(urlStr, HttpMethod.POST, toHeaderMap(headers), timeout?.toLong(), body)

    private fun request(
        url: String,
        method: HttpMethod?,
        headers: Map<String, String>?,
        timeoutMs: Long?,
        body: String? = null,
    ): JsResponse = runCatching {
        val resolved = resolveRequest?.invoke(url) ?: io.shenread.engine.url.UrlResolver(
            io.shenread.engine.SourceEngine(),
            baseUrl,
            cookieTag,
        ).resolve(url)
        val spec = resolved.copy(
            method = method ?: resolved.method,
            headers = resolved.headers + headers.orEmpty(),
            body = body ?: resolved.body,
            timeoutMs = timeoutMs ?: resolved.timeoutMs,
            cookieTag = cookieTag,
        )
        val result =
            io.shenread.engine.url.SourceDataUrl.response(spec) ?: runBlocking(
                coroutineContext.minusKey(kotlin.coroutines.ContinuationInterceptor),
            ) {
                if (spec.useWebView && !spec.responseAsHex) {
                    host.fetchWebContent(
                        spec,
                        "document.documentElement.outerHTML",
                        null,
                    )
                } else {
                    host.fetch(spec)
                }
            }
        JsResponse(
            body = result.body,
            statusCode = result.statusCode,
            url = result.url,
            finalUrl = result.finalUrl,
            headerMap = result.headers,
            cookieValue = cookieTag?.let { host.getCookie(it, result.finalUrl) }.orEmpty(),
            error = result.error,
            responseBytes = result.responseBytes,
            requestSpec = result.request ?: spec,
        )
    }.getOrElse { error ->
        JsResponse(null, 0, url, url, emptyMap(), "", error.message)
    }

    private fun parseHeaders(header: String?): Map<String, String>? {
        if (header.isNullOrBlank()) return null
        return runCatching {
            com.google.gson.JsonParser.parseString(header).asJsonObject.entrySet()
                .associate { (k, v) -> k to v.asString }
        }.getOrNull()
    }

    @Suppress("UNCHECKED_CAST")
    private fun toHeaderMap(headers: Any?): Map<String, String>? = when (headers) {
        null -> null

        is Map<*, *> ->
            headers.entries
                .filter { it.key != null }
                .associate { it.key.toString() to it.value.toString() }

        is String -> parseHeaders(headers)

        else -> null
    }

    // ════════════════════════════════════════════════════════════
    // WebView / 浏览器
    //
    // 这些必须由宿主提供真实 WebView；未接入时返回 null，
    // 脚本里的 `if (result) ...` 兜底分支会照常走。
    // ════════════════════════════════════════════════════════════

    @JvmOverloads
    fun webView(html: String?, url: String?, js: String?, cacheFirst: Boolean = false): String? =
        host.webViewForSource(html, url, js, cacheFirst, cookieTag)

    @JvmOverloads
    fun webViewGetSource(
        html: String?,
        url: String?,
        js: String?,
        sourceRegex: String,
        cacheFirst: Boolean = false,
    ): String? {
        val content = host.webViewForSource(html, url, js, cacheFirst, cookieTag) ?: return null
        return Regex(sourceRegex, RegexOption.DOT_MATCHES_ALL)
            .find(content)?.groupValues?.getOrNull(1)
    }

    @JvmOverloads
    fun webViewGetOverrideUrl(
        html: String?,
        url: String?,
        js: String?,
        overrideUrlRegex: String,
        cacheFirst: Boolean = false,
    ): String? = webViewGetSource(html, url, js, overrideUrlRegex, cacheFirst)

    fun openVideoPlayer(url: String, title: String, isFloat: Boolean = false) {
        host.toast("openVideoPlayer: $title")
    }

    @JvmOverloads
    fun startBrowser(url: String, title: String, html: String? = null) {
        host.openBrowser(url, title, html, cookieTag)
    }

    @JvmOverloads
    fun startBrowserAwait(
        url: String,
        title: String,
        refetchAfterSuccess: Boolean = true,
        html: String? = null,
    ): JsResponse = runCatching {
        val result =
            runBlocking(coroutineContext.minusKey(kotlin.coroutines.ContinuationInterceptor)) {
                val verified = host.startBrowserAwait(url, title, html, cookieTag)
                if (verified != null &&
                    refetchAfterSuccess
                ) {
                    host.fetch(RequestSpec(url, cookieTag = cookieTag))
                } else {
                    verified
                }
            }
        if (result == null) {
            JsResponse(null, 0, url, url, emptyMap(), "", "书源网页已取消或当前环境无法打开，请返回前台后重试")
        } else {
            JsResponse(
                result.body,
                result.statusCode,
                result.url,
                result.finalUrl,
                result.headers,
                cookieTag?.let { host.getCookie(it, result.finalUrl) }.orEmpty(),
                result.error,
            )
        }
    }.getOrElse {
        if (it is kotlinx.coroutines.CancellationException) throw it
        JsResponse(null, 0, url, url, emptyMap(), "", it.message)
    }

    /** The reader enters the code on the foreground verification page. */
    fun getVerificationCode(imageUrl: String): String =
        runBlocking(coroutineContext.minusKey(kotlin.coroutines.ContinuationInterceptor)) {
            host.verificationCode(imageUrl, cookieTag)
        }

    fun getWebViewUA(): String = host.webViewUserAgent()

    fun toast(msg: Any?) = host.toast(msg.toString())

    fun longToast(msg: Any?) = host.toast(msg.toString())

    @JvmOverloads
    fun openUrl(url: String, mimeType: String? = null) = host.openSourceUrl(url, mimeType, cookieTag)

    fun addBook(url: String) = host.addSourceBook(url, cookieTag)

    @JvmOverloads
    fun showBrowser(url: String, html: String? = null, preloadJs: String? = null, savePath: String? = null) =
        host.openBrowser(url, "书源网页", html, cookieTag, preloadJs, savePath)

    // ════════════════════════════════════════════════════════════
    // 缓存 / 文件 / 压缩包
    // ════════════════════════════════════════════════════════════

    @JvmOverloads
    fun cacheFile(urlStr: String, saveTime: Int = 0): String? = runCatching {
        runBlocking(coroutineContext.minusKey(kotlin.coroutines.ContinuationInterceptor)) {
            host.sourceCacheText(urlStr, saveTime, cookieTag)
        }
    }.getOrNull()

    fun downloadFile(url: String): String? =
        runBlocking(coroutineContext.minusKey(kotlin.coroutines.ContinuationInterceptor)) {
            host.sourceDownload(url, null, cookieTag)
        }

    fun downloadFile(content: String, url: String): String? =
        runBlocking(coroutineContext.minusKey(kotlin.coroutines.ContinuationInterceptor)) {
            host.sourceDownload(url, content, cookieTag)
        }

    fun importScript(path: String): String? = if (path.startsWith("http")) cacheFile(path) else readTxtFile(path)

    fun getFile(path: String): JsSourceFile = JsSourceFile(host, cookieTag, path)

    fun readFile(path: String): ByteArray? = host.sourceReadFile(path, cookieTag)

    @JvmOverloads
    fun readTxtFile(path: String, charsetName: String = "UTF-8"): String? =
        readFile(path)?.toString(charsetOf(charsetName))

    fun deleteFile(path: String): Boolean = host.sourceDeleteFile(path, cookieTag)

    fun unzipFile(zipPath: String): String = unArchive(zipPath)

    fun un7zFile(zipPath: String): String = unArchive(zipPath)

    fun unrarFile(zipPath: String): String = unArchive(zipPath)

    fun unArchiveFile(zipPath: String): String = unArchive(zipPath)

    private fun unArchive(path: String): String =
        runBlocking(coroutineContext.minusKey(kotlin.coroutines.ContinuationInterceptor)) {
            host.sourceExtractArchive(path, cookieTag).orEmpty()
        }

    /** 返回目录下第一个 txt 文件名。 */
    fun getTxtInFolder(path: String): String? = host.sourceFolderText(path, cookieTag)

    @JvmOverloads
    fun getZipStringContent(url: String, path: String, charsetName: String? = null): String? =
        archiveText(url, path, charsetName)

    @JvmOverloads
    fun getRarStringContent(url: String, path: String, charsetName: String? = null): String? =
        archiveText(url, path, charsetName)

    @JvmOverloads
    fun get7zStringContent(url: String, path: String, charsetName: String? = null): String? =
        archiveText(url, path, charsetName)

    fun getZipByteArrayContent(url: String, path: String): ByteArray? = archiveBytes(url, path)

    fun getRarByteArrayContent(url: String, path: String): ByteArray? = archiveBytes(url, path)

    fun get7zByteArrayContent(url: String, path: String): ByteArray? = archiveBytes(url, path)

    private fun archiveText(url: String, path: String, charsetName: String?): String? = runCatching {
        runBlocking(coroutineContext.minusKey(kotlin.coroutines.ContinuationInterceptor)) {
            host.sourceArchiveText(url, path, charsetName, cookieTag)
        }
    }.getOrNull()

    private fun archiveBytes(url: String, path: String): ByteArray? = runCatching {
        runBlocking(coroutineContext.minusKey(kotlin.coroutines.ContinuationInterceptor)) {
            host.sourceArchiveBytes(url, path, cookieTag)
        }
    }.getOrNull()

    @JvmOverloads
    fun getCookie(tag: String, key: String? = null): String = host.getCookie(tag, key)

    /** 当前书源标识，由 [JsRuntime.bind] 注入；为空时 cookie API 一律不动作。 */
    var cookieTag: String? = null

    /** JS 侧的 `cookie` 对象：书源脚本里写 `cookie.removeCookie(url)` 就是它。 */
    val cookieApi: CookieApi by lazy { CookieApi() }

    inner class CookieApi {
        fun getCookie(url: String): String = cookieTag?.let { host.getCookie(it, url) }.orEmpty()

        fun setCookie(url: String, value: String) {
            cookieTag?.let { host.setCookie(it, url, value) }
        }

        fun removeCookie(url: String) {
            cookieTag?.let { host.removeCookie(it, url) }
        }
    }

    // ════════════════════════════════════════════════════════════
    // 编码（纯算法）
    // ════════════════════════════════════════════════════════════

    @JvmOverloads
    fun strToBytes(str: String, charset: String = "UTF-8"): ByteArray = str.toByteArray(charsetOf(charset))

    @JvmOverloads
    fun bytesToStr(bytes: ByteArray, charset: String = "UTF-8"): String = bytes.toString(charsetOf(charset))

    @JvmOverloads
    fun base64Encode(str: String, flags: Int = 0): String =
        java.util.Base64.getEncoder().encodeToString(str.toByteArray(Charsets.UTF_8))

    @JvmOverloads
    fun base64Decode(str: String?, charset: String = "UTF-8"): String =
        base64DecodeToByteArray(str)?.toString(charsetOf(charset)).orEmpty()

    /** 与旧签名兼容：第二参数是 flags 而不是 charset。 */
    fun base64Decode(str: String, flags: Int): String =
        base64DecodeToByteArray(str, flags)?.toString(Charsets.UTF_8).orEmpty()

    @JvmOverloads
    fun base64DecodeToByteArray(str: String?, flags: Int = 0): ByteArray? = runCatching {
        java.util.Base64.getMimeDecoder().decode(str.orEmpty())
    }.getOrNull()

    fun hexEncodeToString(utf8: String): String = utf8.toByteArray(Charsets.UTF_8).joinToString("") {
        "%02x".format(it)
    }

    fun hexDecodeToByteArray(hex: String): ByteArray? = runCatching {
        val clean = hex.replace(Regex("[^0-9a-fA-F]"), "")
        ByteArray(clean.length / 2) { i ->
            clean.substring(i * HEX_CHARS_PER_BYTE, i * HEX_CHARS_PER_BYTE + HEX_CHARS_PER_BYTE)
                .toInt(HEX_RADIX).toByte()
        }
    }.getOrNull()

    fun hexDecodeToString(hex: String): String? = hexDecodeToByteArray(hex)?.toString(Charsets.UTF_8)

    @JvmOverloads
    fun encodeURI(str: String, enc: String = "UTF-8"): String = java.net.URLEncoder.encode(str, charsetOf(enc))

    @JvmOverloads
    fun htmlFormat(str: String, redirectUrl: String = ""): String = org.jsoup.Jsoup.parse(str).body()?.html().orEmpty()

    // ════════════════════════════════════════════════════════════
    // 时间 / 文本
    // ════════════════════════════════════════════════════════════

    fun timeFormat(time: Long): String =
        java.text.SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()).format(java.util.Date(time))

    /** `sh` 是时区偏移小时数。 */
    fun timeFormatUTC(time: Long, format: String, sh: Int): String {
        val fmt = java.text.SimpleDateFormat(format, Locale.getDefault())
        fmt.timeZone = java.util.TimeZone.getTimeZone(String.format(Locale.ROOT, "GMT%+03d:00", sh))
        return fmt.format(java.util.Date(time))
    }

    fun t2s(text: String): String = host.toSimplified(text)

    fun s2t(text: String): String = host.toTraditional(text)

    /**
     * 章节名里的中文数字转阿拉伯数字：`第一百二十三章` → `第123章`。
     *
     * 书源里用来做「章节名归一化」以便跨源比对，算法与旧实现一致，
     * 包括 `一零二五`（逐位读法）与 `一千二`（省略单位）两种特殊形式。
     */
    fun toNumChapter(s: String?): String? {
        s ?: return null
        val matcher = TITLE_NUM.find(s) ?: return s
        val raw = fullToHalf(matcher.groupValues[2]).replace(Regex("""\s+"""), "")
        // 顺序与旧实现 stringToInt 一致：先按整数解析，失败才走中文数字
        val value = raw.toIntOrNull() ?: chineseNumToInt(raw)
        return matcher.groupValues[1] + value + matcher.groupValues[3]
    }

    /** 中文数字转整数；无法解析返回 -1（与旧实现一致）。 */
    fun chineseNumToInt(chNum: String): Int {
        if (chNum.isEmpty()) return -1
        // 逐位读法：一零二五
        if (chNum.length > 1 && chNum.all { it in DIGIT_CHARS }) {
            return chNum.map {
                ASCII_ZERO + (CHN_MAP[it] ?: 0)
            }.joinToString("") { it.toChar().toString() }.toIntOrNull()
                ?: -1
        }
        return runCatching {
            var result = 0
            var tmp = 0
            var billion = 0
            val cn = chNum.toCharArray()
            for (i in cn.indices) {
                val unit = CHN_MAP[cn[i]] ?: return -1
                when {
                    unit == HUNDRED_MILLION -> {
                        result += tmp
                        result *= unit
                        billion = billion * HUNDRED_MILLION + result
                        result = 0
                        tmp = 0
                    }

                    unit == TEN_THOUSAND -> {
                        result += tmp
                        result *= unit
                        tmp = 0
                    }

                    unit >= DECIMAL_UNIT -> {
                        if (tmp == 0) tmp = 1
                        result += unit * tmp
                        tmp = 0
                    }

                    else -> {
                        tmp = if (i >= ABBREVIATED_DIGIT_POSITION && i == cn.size - 1 &&
                            (CHN_MAP[cn[i - 1]] ?: 0) > DECIMAL_UNIT
                        ) {
                            unit * (CHN_MAP[cn[i - 1]] ?: 1) / DECIMAL_UNIT
                        } else {
                            tmp * DECIMAL_UNIT + unit
                        }
                    }
                }
            }
            result + tmp + billion
        }.getOrDefault(-1)
    }

    // ════════════════════════════════════════════════════════════
    // 字体反混淆
    // ════════════════════════════════════════════════════════════

    @JvmOverloads
    fun queryTTF(data: Any?, useCache: Boolean = true): io.shenread.engine.font.QueryTrueTypeFont? =
        fonts.load(data, useCache)

    /** 旧 API，等价于 `queryTTF(data)`。 */
    fun queryBase64TTF(data: String?): io.shenread.engine.font.QueryTrueTypeFont? = fonts.load(data)

    @JvmOverloads
    fun replaceFont(
        text: String,
        errorQueryTTF: io.shenread.engine.font.QueryTrueTypeFont?,
        correctQueryTTF: io.shenread.engine.font.QueryTrueTypeFont?,
        filter: Boolean = false,
    ): String = fonts.replace(text, errorQueryTTF, correctQueryTTF, filter)

    // ════════════════════════════════════════════════════════════
    // 其它
    // ════════════════════════════════════════════════════════════

    @JvmOverloads
    fun toURL(url: String, base: String? = null): JsUrl =
        if (base.isNullOrBlank()) JsUrl(url) else JsUrl(base).resolve(url)

    fun randomUUID(): String = UUID.randomUUID().toString()

    fun androidId(): String = host.androidId()

    fun log(msg: Any?): Any? {
        host.log(msg.toString())
        return msg
    }

    fun logType(any: Any?) {
        host.log(any?.javaClass?.name ?: "null")
    }

    fun tick(name: String): Int = ticks.merge(name, 1, Int::plus) ?: 1

    fun <T> lock(name: String, block: () -> T): T = host.withLock(name, block)

    fun <T> singleFlight(name: String, block: () -> T): T = host.withLock(name, block)

    fun getReadBookConfig(): String = host.readBookConfigJson()

    fun getThemeMode(): String = host.themeMode()

    fun getThemeConfig(): String = host.themeConfigJson()

    /** 旧实现返回 Map，脚本按 `cfg["key"]` 取值；这里解析 JSON 后返回。 */
    fun getReadBookConfigMap(): Map<String, Any> = parseJsonMap(host.readBookConfigJson())

    fun getThemeConfigMap(): Map<String, Any> = parseJsonMap(host.themeConfigJson())

    private fun parseJsonMap(json: String): Map<String, Any> = runCatching {
        com.google.gson.JsonParser.parseString(json).asJsonObject.entrySet()
            .associate { (k, v) -> k to (if (v.isJsonPrimitive) v.asString else v.toString()) }
    }.getOrDefault(emptyMap())

    // ════════════════════════════════════════════════════════════

    private fun charsetOf(name: String): java.nio.charset.Charset = runCatching {
        java.nio.charset.Charset.forName(name)
    }.getOrDefault(Charsets.UTF_8)

    /** 全角转半角（数字/字母），`toNumChapter` 需要。 */
    private fun fullToHalf(input: String): String = buildString(input.length) {
        for (c in input) {
            when {
                c.code == FULL_WIDTH_SPACE -> append(' ')
                c in '\uFF01'..'\uFF5E' -> append((c.code - FULL_HALF_OFFSET).toChar())
                else -> append(c)
            }
        }
    }

    private companion object {
        const val MD5_SHORT_START = 8
        const val MD5_SHORT_END = 24
        const val HUNDRED_MILLION = 100000000
        const val TEN_THOUSAND = 10000
        const val FULL_WIDTH_SPACE = 12288
        const val FULL_HALF_OFFSET = 0xFEE0
        const val HEX_CHARS_PER_BYTE = 2
        const val HEX_RADIX = 16
        const val ASCII_ZERO = 48

        /** 十、拾。中文数字里 >= 该值即为量级单位。 */
        const val DECIMAL_UNIT = 10

        /** 「一千二」这种省略单位的写法，数字至少出现在第 3 位。 */
        const val ABBREVIATED_DIGIT_POSITION = 2

        val TITLE_NUM = Regex("""(第)(.+?)(章)""")

        const val DIGIT_CHARS = "〇零一二三四五六七八九壹贰叁肆伍陆柒捌玖"

        val CHN_MAP: Map<Char, Int> = buildMap {
            "零一二三四五六七八九十".forEachIndexed { i, c -> put(c, i) }
            "〇壹贰叁肆伍陆柒捌玖拾".forEachIndexed { i, c -> put(c, i) }
            put('两', 2)
            put('百', 100)
            put('佰', 100)
            put('千', 1000)
            put('仟', 1000)
            put('万', TEN_THOUSAND)
            put('亿', HUNDRED_MILLION)
        }
    }
}
