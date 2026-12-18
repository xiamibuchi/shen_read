package io.shenread.core.data.download

import java.net.HttpURLConnection

internal const val MAX_ASSET_RETRIES = 3
internal const val MAX_RETRY_DELAY_MILLIS = 30_000L
internal const val RETRY_JITTER_MILLIS = 250L
internal const val HTTP_RANGE_NOT_SATISFIABLE = 416
internal const val HTTP_TOO_MANY_REQUESTS = 429
internal const val LAST_MODIFIED_SAFETY_SECONDS = 60L
internal val EXPIRED_HTTP_CODES = setOf(
    HttpURLConnection.HTTP_UNAUTHORIZED,
    HttpURLConnection.HTTP_FORBIDDEN,
    HttpURLConnection.HTTP_GONE,
)
internal val RETRYABLE_HTTP_CODES = setOf(
    HttpURLConnection.HTTP_CLIENT_TIMEOUT,
    HTTP_TOO_MANY_REQUESTS,
    HttpURLConnection.HTTP_INTERNAL_ERROR,
    HttpURLConnection.HTTP_BAD_GATEWAY,
    HttpURLConnection.HTTP_UNAVAILABLE,
    HttpURLConnection.HTTP_GATEWAY_TIMEOUT,
)
