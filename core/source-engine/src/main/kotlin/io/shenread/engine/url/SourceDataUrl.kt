package io.shenread.engine.url

import okio.ByteString.Companion.toByteString
import java.net.URLDecoder
import java.nio.charset.Charset
import java.util.Base64

/** Legado sources use data URLs as local search/list responses, not as outbound HTTP requests. */
object SourceDataUrl {
    fun response(spec: RequestSpec): HttpResult? {
        if (!spec.url.startsWith("data:", true)) return null
        val separator = spec.url.indexOf(',')
        require(separator >= 0) { "data URL 缺少数据分隔符" }
        val metadata = spec.url.substring(PREFIX_LENGTH, separator)
        val charset = Charset.forName(
            spec.charset ?: metadata.split(';').firstOrNull { it.startsWith("charset=", true) }
                ?.substringAfter('=') ?: "UTF-8",
        )
        val payload = spec.url.substring(separator + 1)
        val bytes = if (metadata.split(';').any { it.equals("base64", true) }) {
            Base64.getDecoder().decode(payload.filterNot(Char::isWhitespace))
        } else {
            URLDecoder.decode(payload.replace("+", "%2B"), charset.name()).toByteArray(charset)
        }
        return HttpResult(
            spec.url,
            spec.url,
            if (spec.responseAsHex) bytes.toByteString().hex() else bytes.toString(charset),
            HTTP_OK,
            mapOf(
                "Content-Type" to listOf(metadata.substringBefore(';').ifBlank { "text/plain" }),
                "Content-Length" to listOf(bytes.size.toString()),
            ),
            responseBytes = bytes,
            request = spec,
        )
    }

    private const val PREFIX_LENGTH = 5
    private const val HTTP_OK = 200
}
