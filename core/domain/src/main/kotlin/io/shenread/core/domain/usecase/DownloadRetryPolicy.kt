package io.shenread.core.domain.usecase

/** A chapter can be requested at most four times. Long server cooldowns require a later manual retry. */
object DownloadRetryPolicy {
    const val MAX_RETRIES = 3
    const val MAX_DELAY_MILLIS = 30_000L
    private const val INITIAL_DELAY_MILLIS = 1000L
    private const val JITTER_DIVISOR = 4

    fun nextDelayMillis(retriesUsed: Int, retryAfterMillis: Long? = null, jitterMillis: Long = 0): Long? {
        if (retriesUsed !in 0 until MAX_RETRIES) return null
        if (retryAfterMillis != null && retryAfterMillis > MAX_DELAY_MILLIS) return null
        val base = INITIAL_DELAY_MILLIS * (1L shl retriesUsed)
        return maxOf(base, retryAfterMillis ?: 0).plus(jitterMillis.coerceIn(0, base / JITTER_DIVISOR))
            .coerceAtMost(MAX_DELAY_MILLIS)
    }
}
