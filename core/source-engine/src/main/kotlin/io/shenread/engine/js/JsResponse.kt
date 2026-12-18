package io.shenread.engine.js

import com.script.rhino.CatchableNativeJavaObject
import com.script.rhino.RhinoWrapFactory
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.htmlunit.corejs.javascript.BaseFunction
import org.htmlunit.corejs.javascript.Context
import org.htmlunit.corejs.javascript.Function
import org.htmlunit.corejs.javascript.Scriptable
import org.htmlunit.corejs.javascript.ScriptableObject
import org.htmlunit.corejs.javascript.VarScope
import org.htmlunit.corejs.javascript.Wrapper

private const val COOKIE_SEPARATOR = ';'
private const val KEY_VALUE_SEPARATOR = '='
private val SUCCESS_RANGE = 200..299
private const val UNSPECIFIED_PORT = -1
private const val HTTPS_PORT = 443
private const val HTTP_PORT = 80
private const val SCHEME_HTTPS = "https"
private const val SCHEME_HTTP = "http"

/**
 * JS 里拿到一次网络响应的对象。
 *
 * 书源脚本的写法（与旧实现的 jsoup `Connection.Response` 对齐）：
 * ```javascript
 * var r = java.get(url, headers)
 * r.body        // 正文
 * r.statusCode  // 状态码
 * r.url         // 最终 URL
 * r.headers()   // 响应头
 * r.cookie()    // Cookie
 * ```
 * 所以这里**必须**用同名属性/方法，改成 Kotlin 数据类风格会直接让书源失效。
 */
class JsResponse(
    @JvmField val body: String?,
    @JvmField val statusCode: Int,
    @JvmField val url: String,
    @JvmField val finalUrl: String,
    private val headerMap: Map<String, List<String>>,
    private val cookieValue: String,
    @JvmField val error: String?,
    private val responseBytes: ByteArray? = null,
    private val requestSpec: RequestSpec? = null,
) {
    fun body(): String? = body

    fun url(): String = finalUrl

    fun code(): Int = statusCode

    fun headers(): Headers = Headers.Builder().apply {
        headerMap.forEach { (name, values) -> values.forEach { add(name, it) } }
    }.build()

    /** Snapshot, not a live socket; reading its body cannot close the host's response. */
    fun raw(): Response = Response.Builder()
        .request(
            Request.Builder().url(finalUrl).apply {
                requestSpec?.let { spec ->
                    spec.headers.forEach { (key, value) -> header(key, value) }
                    val bytes = spec.bodyBytes ?: spec.body?.toByteArray(charset(spec.charset ?: "UTF-8"))
                    val requestBody = if (spec.method.name in
                        setOf("GET", "HEAD")
                    ) {
                        null
                    } else {
                        (bytes ?: byteArrayOf()).toRequestBody()
                    }
                    method(spec.method.name, requestBody)
                }
            }.build(),
        )
        .protocol(Protocol.HTTP_1_1).code(statusCode).message("")
        .headers(headers()).body(
            responseBytes?.toResponseBody(header("Content-Type").toMediaTypeOrNull())
                ?: body.orEmpty().toResponseBody(header("Content-Type").toMediaTypeOrNull()),
        ).build()

    fun toHttpResult(): HttpResult = HttpResult(
        url,
        finalUrl,
        body,
        statusCode,
        headerMap,
        error,
        responseBytes = responseBytes,
        request = requestSpec,
    )

    fun header(name: String): String = headerMap.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }
        ?.value?.firstOrNull().orEmpty()

    fun cookie(): String = cookies().entries.joinToString("; ") { "${it.key}=${it.value}" }

    fun cookies(): Map<String, String> {
        val stored = cookieValue.split(COOKIE_SEPARATOR)
        val received = headerMap.entries.filter { it.key.equals("Set-Cookie", true) }
            .flatMap { it.value }.map { it.substringBefore(COOKIE_SEPARATOR) }
        return (stored + received).mapNotNull { part ->
            val idx = part.indexOf(KEY_VALUE_SEPARATOR)
            if (idx <= 0) null else part.substring(0, idx).trim() to part.substring(idx + 1).trim()
        }.toMap()
    }

    fun isSuccessful(): Boolean = error == null && statusCode in SUCCESS_RANGE

    override fun toString(): String = body.orEmpty()

    companion object {
        init {
            // A callable scalar supports both old property-style scripts and Legado's method API.
            RhinoWrapFactory.register(JsResponse::class.java) { scope, value, type ->
                val response = value as JsResponse
                object : CatchableNativeJavaObject(scope, value, type) {
                    private val bodyMember = ResponseMember(scope, response.body)
                    private val urlMember = ResponseMember(scope, response.finalUrl)
                    override fun get(name: String, start: Scriptable): Any? = when (name) {
                        "body" -> bodyMember
                        "url" -> urlMember
                        else -> super.get(name, start)
                    }
                }
            }
        }
    }
}

/** Rhino unwraps final results to the scalar, while in-script calls return that same value. */
private class ResponseMember(scope: VarScope?, private val value: Any?) :
    BaseFunction(),
    Wrapper {
    init {
        parentScope = scope
        if (scope != null) prototype = ScriptableObject.getFunctionPrototype(scope)
    }

    override fun call(context: Context, scope: VarScope, thisObject: Scriptable, arguments: Array<Any>): Any? =
        Context.javaToJS(value, scope)

    override fun getDefaultValue(typeHint: Class<*>?): Any? = value

    override fun unwrap(): Any? = value

    override fun get(name: String, start: Scriptable): Any? {
        if (value is String && parentScope != null) {
            if (name == "length") return value.length
            val text = Context.toObject(value, parentScope)
            val member = ScriptableObject.getProperty(text, name)
            if (member is Function) {
                return object : BaseFunction() {
                    override fun call(cx: Context, scope: VarScope, target: Scriptable, args: Array<Any>): Any? =
                        member.call(cx, scope, text, args)
                }
            }
            if (member !== Scriptable.NOT_FOUND) return member
        }
        return super.get(name, start)
    }
}

/**
 * `java.toURL(...)` 的返回值。
 *
 * 书源里用 `java.toURL(url).host` / `.path` / `.query` 做 URL 拆解，
 * 属性名需与 jsoup `URL` 保持一致。
 */
class JsUrl(raw: String) {
    private val parsed: java.net.URI? = runCatching { java.net.URI(raw) }.getOrNull()

    @JvmField val url: String = raw
    val protocol: String get() = parsed?.scheme.orEmpty()
    val host: String get() = parsed?.host.orEmpty()
    val port: Int get() = if (parsed?.port == UNSPECIFIED_PORT) defaultPort() else (parsed?.port ?: 0)
    val path: String get() = parsed?.path.orEmpty()
    val query: String get() = parsed?.query.orEmpty()
    val ref: String get() = parsed?.fragment.orEmpty()
    val userInfo: String get() = parsed?.userInfo.orEmpty()

    /** `java.toURL(url, "a")` 形式：解析相对路径。 */
    fun resolve(relative: String): JsUrl = JsUrl(
        runCatching { parsed?.resolve(relative)?.toString() }.getOrNull() ?: relative,
    )

    private fun defaultPort(): Int = when (protocol.lowercase()) {
        SCHEME_HTTPS -> HTTPS_PORT
        SCHEME_HTTP -> HTTP_PORT
        else -> 0
    }

    override fun toString(): String = url
}
