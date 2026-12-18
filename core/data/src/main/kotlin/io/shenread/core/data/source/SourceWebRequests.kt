package io.shenread.core.data.source

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import io.shenread.engine.url.HttpMethod
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayInputStream

private const val BAD_GATEWAY = 502

private val SOURCE_REDIRECT_CODES = 300..399
private const val SOURCE_HTTP_OK = 200

/** WebView's worker thread uses the same DNS, Cookie and certificate policy as source HTTP. */
internal fun interceptSourceWebRequest(
    parent: RequestSpec,
    request: WebResourceRequest,
    transport: OkHttpHostServices,
    rewriteHtml: ((String) -> String)? = null,
): WebResourceResponse? {
    if (request.url.scheme !in setOf("http", "https") || request.method !in setOf("GET", "HEAD")) return null
    val sameHost = request.url.host == java.net.URI(parent.url).host
    val headers = parent.headers.filterKeys {
        sameHost || (!it.equals("Authorization", true) && !it.equals("Cookie", true))
    }.filterKeys { !it.equals("Accept-Encoding", true) } + request.requestHeaders.filterKeys {
        !it.equals("Accept-Encoding", true)
    }
    val cleanHeaders = headers.mapValues { (name, value) ->
        if (name.equals("Referer", true)) cleanSourceReferer(value) else value
    }
    return try {
        val response = runBlocking {
            transport.openResponse(
                parent.copy(
                    url = request.url.toString(),
                    method = HttpMethod.valueOf(request.method),
                    body = null,
                    headers = cleanHeaders,
                    dnsIp = parent.dnsIp.takeIf { sameHost },
                ),
            )
        }
        response.headers.values("Set-Cookie").forEach {
            android.webkit.CookieManager.getInstance().setCookie(response.request.url.toString(), it)
        }
        val mime = response.body.contentType()
        val pageOrigin = android.net.Uri.parse(parent.url)
        val finalUrl = android.net.Uri.parse(response.request.url.toString())
        val trustedHtml = finalUrl.scheme == pageOrigin.scheme && finalUrl.authority == pageOrigin.authority
        if (trustedHtml && mime?.subtype == "html" && rewriteHtml != null) {
            val html = response.use { rewriteHtml(it.body.string()) }
            return WebResourceResponse(
                "text/html",
                "utf-8",
                response.code.takeUnless { it in SOURCE_REDIRECT_CODES } ?: SOURCE_HTTP_OK,
                response.message.ifBlank { "Response" },
                response.headers.toMultimap()
                    .filterKeys { !it.equals("Content-Length", true) && !it.equals("Content-Encoding", true) }
                    .mapValues { it.value.joinToString(", ") },
                ByteArrayInputStream(html.toByteArray()),
            )
        }
        // WebResourceResponse cannot represent 3xx; no-follow responses keep Location and an empty body.
        val status = response.code.takeUnless { it in SOURCE_REDIRECT_CODES } ?: SOURCE_HTTP_OK
        WebResourceResponse(
            mime?.let { "${it.type}/${it.subtype}" } ?: "application/octet-stream",
            mime?.charset()?.name() ?: "utf-8",
            status,
            response.message.ifBlank { "Response" },
            response.headers.toMultimap().mapValues { it.value.joinToString(", ") },
            object : java.io.FilterInputStream(response.body.byteStream()) {
                override fun close() {
                    super.close()
                    response.close()
                }
            },
        )
    } catch (_: java.io.IOException) {
        WebResourceResponse(
            "text/plain",
            "utf-8",
            BAD_GATEWAY,
            "Network failure",
            emptyMap(),
            ByteArrayInputStream(byteArrayOf()),
        )
    }
}

private fun cleanSourceReferer(value: String): String {
    val url = value.toHttpUrlOrNull() ?: return value
    return url.newBuilder().removeAllQueryParameters("__shenread_worker")
        .removeAllQueryParameters("__shenread_worker_get").removeAllQueryParameters("__shenread_transport")
        .build().toString()
}
