package io.shenread.core.data.source

import io.shenread.core.contracts.source.SourceHttpException
import io.shenread.core.contracts.source.TransientNetworkException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal fun checkDownloadResponse(status: Int, headers: Map<String, List<String>>, error: String? = null) {
    if (status in HTTP_SUCCESS_CODES && error == null) return
    val base = if (status == 0) "网络连接失败" else "请求失败：HTTP $status"
    val message = error?.takeIf { it.isNotBlank() }?.let { "$base：$it" } ?: base
    if (status == 0 || status in RETRYABLE_HTTP_CODES) {
        val retryAfter = headers.entries.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
            ?.value?.firstOrNull()?.let(::parseDownloadRetryAfter)
        throw TransientNetworkException(message, retryAfter)
    }
    throw SourceHttpException(status, message)
}

internal fun parseDownloadRetryAfter(value: String, nowMillis: Long = System.currentTimeMillis()): Long? {
    val seconds = value.trim().toLongOrNull()
    if (seconds != null) return seconds.coerceIn(0, Long.MAX_VALUE / MILLIS_PER_SECOND) * MILLIS_PER_SECOND
    return runCatching {
        (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - nowMillis)
            .coerceAtLeast(0)
    }.getOrNull()
}

private val RETRYABLE_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504)
private val HTTP_SUCCESS_CODES = 200..299
private const val MILLIS_PER_SECOND = 1000L
