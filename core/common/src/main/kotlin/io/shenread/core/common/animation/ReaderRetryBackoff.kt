package io.shenread.core.common.animation

import android.os.SystemClock

/** One target's retry delay. A new target or a successful load resets the delay. */
class ReaderRetryBackoff(private val nowMillis: () -> Long = SystemClock::elapsedRealtime) {
    private var delayMillis = INITIAL_DELAY_MS
    private var retryAt = 0L

    fun remainingMillis(): Long = (retryAt - nowMillis()).coerceAtLeast(0)

    fun failed() {
        retryAt = nowMillis() + delayMillis
        delayMillis = (delayMillis * 2).coerceAtMost(MAX_DELAY_MS)
    }

    fun reset() {
        retryAt = 0L
        delayMillis = INITIAL_DELAY_MS
    }

    private companion object {
        const val INITIAL_DELAY_MS = 1_000L
        const val MAX_DELAY_MS = 8_000L
    }
}
