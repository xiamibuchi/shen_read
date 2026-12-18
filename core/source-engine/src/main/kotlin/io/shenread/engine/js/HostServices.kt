// 方法数超过阈值是必然的：这个接口覆盖的是书源 JS 的全部宿主能力，
// 拆分只会把复杂度转移到调用方。其余规则不受影响。
@file:Suppress("TooManyFunctions")

package io.shenread.engine.js

import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec

/**
 * 书源 JS 需要的宿主能力。
 *
 * 为什么要抽这一层：旧实现里 `JsExtensions`（1389 行）直接 import 了三个 Activity、
 * WebView、Room DAO 与缓存单例，导致整个引擎无法在 JVM 里测试，也无法脱离 App 运行。
 * 抽成接口后：
 * - 引擎纯逻辑可在 JVM 单测里跑
 * - 需要 Android 的能力由 `core:data` / `app` 注入
 * - 未实现的能力有明确的默认行为（返回 null / false），不会抛 `undefined is not a function`
 */
interface HostServices {

    /** 网络。`java.ajax` / `java.connect` / `java.get|post|head` 的落点。 */
    suspend fun fetch(spec: RequestSpec): HttpResult

    suspend fun fetchWebContent(spec: RequestSpec, script: String?, sourceRegex: String?): HttpResult =
        if (script.isNullOrBlank() &&
            sourceRegex.isNullOrBlank()
        ) {
            fetch(spec)
        } else {
            HttpResult(spec.url, spec.url, null, 0, error = "当前环境不支持 WebView 正文抓取")
        }

    /** 下载二进制（字体等）。默认走字符串通道会损坏数据，必须单独提供。 */
    suspend fun fetchBytes(url: String): ByteArray? = null

    /** Binary requests retain source headers, URL options and the tagged cookie jar. */
    suspend fun fetchBytes(spec: RequestSpec): ByteArray? = fetchBytes(spec.url)
    suspend fun fetchBytes(spec: RequestSpec, maxBytes: Int): ByteArray? = fetchBytes(spec)?.also {
        require(it.size <= maxBytes) { "图片超过大小限制" }
    }

    /** 缓存文件并返回本地路径；`saveSeconds` 为过期时间。 */
    suspend fun cacheFile(url: String, saveSeconds: Int = 0): String?

    /** 读本地文件。 */
    fun readFile(path: String): ByteArray?

    /** 写本地文件，返回路径。 */
    fun writeFile(path: String, data: ByteArray): String?

    fun deleteFile(path: String): Boolean

    /** Private, source-isolated storage for the value-only webpage file facade. */
    fun pageFileRoot(sourceKey: String): String? = null
    suspend fun sourceCacheText(url: String, seconds: Int, sourceKey: String?): String? =
        cacheFile(url, seconds)?.let { readFile(it)?.toString(Charsets.UTF_8) }
    suspend fun sourceDownload(url: String, hex: String?, sourceKey: String?): String? =
        if (hex == null) cacheFile(url) else null
    fun sourceReadFile(path: String, sourceKey: String?): ByteArray? = readFile(path)
    fun sourceWriteFile(path: String, data: ByteArray, sourceKey: String?): String? = null
    fun sourceDeleteFile(path: String, sourceKey: String?): Boolean = deleteFile(path)
    fun sourceFileExists(path: String, sourceKey: String?): Boolean = sourceReadFile(path, sourceKey) != null
    fun sourceFileLength(path: String, sourceKey: String?): Long = sourceReadFile(path, sourceKey)?.size?.toLong() ?: 0
    fun sourceFolderText(path: String, sourceKey: String?): String = ""
    suspend fun sourceExtractArchive(path: String, sourceKey: String?): String? = null
    suspend fun sourceArchiveBytes(value: String, path: String, sourceKey: String?): ByteArray? =
        readArchiveBytes(value, path)
    suspend fun sourceArchiveText(value: String, path: String, charset: String?, sourceKey: String?): String? =
        readArchiveText(value, path, charset)

    /** 解压。格式由实现按扩展名判断。 */
    suspend fun unArchive(zipPath: String): List<String>

    /** 读取压缩包内某个文件的文本。 */
    suspend fun readArchiveText(archiveUrl: String, entryPath: String, charset: String?): String?

    /** 读取压缩包内某个文件的字节。 */
    suspend fun readArchiveBytes(archiveUrl: String, entryPath: String): ByteArray?

    /** Cookie 读写。 */
    fun getCookie(tag: String, key: String? = null): String

    fun setCookie(tag: String, value: String)
    fun setCookie(tag: String, url: String, value: String) = setCookie(tag, value)

    /**
     * 清除某个 URL 的 Cookie。
     *
     * 书源的 `loginCheckJs` 常用 `cookie.removeCookie(url)` 主动清登录态 ——
     * 有些站点把「搜索过频」写成 Cookie，不清理会一直返回空页。
     */
    fun removeCookie(tag: String, url: String) = Unit

    /** WebView 执行。未接入 WebView 时返回 null。 */
    fun webView(html: String?, url: String?, js: String?, cacheFirst: Boolean): String? = null
    fun webViewForSource(html: String?, url: String?, js: String?, cacheFirst: Boolean, cookieTag: String?): String? =
        webView(html, url, js, cacheFirst)

    /** 打开浏览器等待结果。 */
    suspend fun startBrowserAwait(url: String, title: String, html: String?): HttpResult? = null

    /** Visible source verification retains the cookie namespace of the requesting source. */
    suspend fun startBrowserAwait(url: String, title: String, html: String?, cookieTag: String?): HttpResult? =
        startBrowserAwait(url, title, html)

    fun openBrowser(
        url: String,
        title: String,
        html: String?,
        cookieTag: String?,
        preloadJs: String? = null,
        savePath: String? = null,
    ) = Unit

    suspend fun verificationCode(imageUrl: String, cookieTag: String?): String = ""

    fun openSourceUrl(url: String, mimeType: String?, sourceKey: String?) {
        require(java.net.URI(url).scheme in setOf("http", "https")) { "当前环境不支持外部应用跳转" }
        openBrowser(url, "书源网页", null, sourceKey)
    }
    fun addSourceBook(url: String, sourceKey: String?) {
        error("当前环境不支持加书导航")
    }

    /** 简繁转换。需要词典，未注入时原样返回。 */
    fun toSimplified(text: String): String = text

    fun toTraditional(text: String): String = text

    fun androidId(): String = ""

    fun webViewUserAgent(): String = DEFAULT_UA

    fun toast(message: String) = Unit

    fun log(message: String) = Unit

    /** 阅读器/主题配置，`java.getReadBookConfig()` 等使用。 */
    fun readBookConfigJson(): String = "{}"

    fun themeConfigJson(): String = "{}"

    fun themeMode(): String = "light"

    /** 锁：`java.lock(name)` / `java.singleFlight(...)`。 */
    fun <T> withLock(name: String, block: () -> T): T = block()

    companion object {
        const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0.0.0 Mobile Safari/537.36"

        /** 什么都没有的实现：所有能力返回空，用于纯逻辑测试与降级。 */
        val Empty: HostServices = object : HostServices {
            override suspend fun fetch(spec: RequestSpec): HttpResult =
                HttpResult(spec.url, spec.url, null, 0, error = "no host")

            override suspend fun fetchBytes(url: String): ByteArray? = null
            override suspend fun cacheFile(url: String, saveSeconds: Int): String? = null
            override fun readFile(path: String): ByteArray? = null
            override fun writeFile(path: String, data: ByteArray): String? = null
            override fun deleteFile(path: String): Boolean = false
            override suspend fun unArchive(zipPath: String): List<String> = emptyList()
            override suspend fun readArchiveText(archiveUrl: String, entryPath: String, charset: String?): String? =
                null
            override suspend fun readArchiveBytes(archiveUrl: String, entryPath: String): ByteArray? = null
            override fun getCookie(tag: String, key: String?): String = ""
            override fun setCookie(tag: String, value: String) = Unit
        }
    }
}
