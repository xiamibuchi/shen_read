package io.shenread.core.data.translation

import java.io.IOException

/** HTTP failure that keeps enough metadata for the shared retry policy. */
class TranslationHttpException(val statusCode: Int, val retryAfterMillis: Long? = null, message: String) :
    IOException(message)

internal fun retryAfterMillis(value: String?, nowMillis: Long = System.currentTimeMillis()): Long? {
    val raw = value?.trim().orEmpty()
    if (raw.isBlank()) return null
    raw.toLongOrNull()?.let { return (it * 1_000L).coerceAtLeast(0L) }
    return runCatching {
        val date = java.time.ZonedDateTime.parse(raw, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        (date.toInstant().toEpochMilli() - nowMillis).coerceAtLeast(0L)
    }.getOrNull()
}
