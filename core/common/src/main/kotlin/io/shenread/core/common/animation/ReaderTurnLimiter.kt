package io.shenread.core.common.animation

import android.os.SystemClock

/** Limits discrete page requests, never animation frames or updates within a held gesture. */
class ReaderTurnLimiter(private val now: () -> Long = SystemClock::uptimeMillis) {
    private var lastStart: Long? = null
    private var serial = 0L

    fun canStart(): Boolean = lastStart?.let { now() - it >= MIN_INTERVAL_MS } ?: true

    fun acquire(): Permit? {
        if (!canStart()) return null
        val previous = lastStart
        lastStart = now()
        return Permit(++serial, previous)
    }

    inner class Permit internal constructor(private val token: Long, private val previous: Long?) {
        private var cancelled = false
        fun cancel() {
            if (!cancelled && token == serial) lastStart = previous
            cancelled = true
        }
    }

    companion object {
        const val MIN_INTERVAL_MS = 200L
    }
}
