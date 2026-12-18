package io.shenread.engine.url

/** HTTP methods used by source rules and captured browser requests. */
enum class HttpMethod { GET, POST, HEAD, PUT, PATCH, DELETE, OPTIONS }

/**
 * 一次请求的完整描述。
 *
 * 引擎产出具 [RequestSpec]，由宿主（`core:data`）执行 ——
 * 引擎不持有 OkHttp、不关心 Cookie 存储，这样它可以在纯 JVM 里测试。
 */
data class RequestSpec(
    val url: String,
    val method: HttpMethod = HttpMethod.GET,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    /** 响应与请求体的编码；null 表示按 Content-Type 或 UTF-8。 */
    val charset: String? = null,
    val timeoutMs: Long? = null,
    val followRedirects: Boolean? = null,
    val retry: Int = 0,
    /** 把域名解析到指定 IP（书源的 `dnsIp`）；用于被墙/被污染的站点。 */
    val dnsIp: String? = null,
    /** Cookie 归属的书源标识；不同书源的 Cookie 必须互相隔离。 */
    val cookieTag: String? = null,
    /** 校验期间的精确域名临时覆盖；不改变 URL、Cookie 或 TLS。 */
    val dnsOverrides: Map<String, List<String>> = emptyMap(),
    /** Browser bodies may contain arbitrary multipart/file bytes, independent of a text charset. */
    val bodyBytes: ByteArray? = null,
    val useWebView: Boolean = false,
    /** A nonblank legacy URL `type` option returns response bytes as hexadecimal text. */
    val responseAsHex: Boolean = false,
)

/** 响应。字段与旧实现对齐，方便书源 JS 直接读 `java.ajax(...)` 的结果。 */
data class HttpResult(
    val url: String,
    val finalUrl: String,
    val body: String?,
    val statusCode: Int,
    val headers: Map<String, List<String>> = emptyMap(),
    val error: String? = null,
    val failureKind: String? = null,
    val failedHost: String? = null,
    @Transient val responseBytes: ByteArray? = null,
    @Transient val request: RequestSpec? = null,
) {
    val isSuccessful: Boolean get() = error == null && statusCode in 200..299
}
