package io.shenread.core.common.performance

import android.os.SystemClock

/** Opt-in local diagnostics. No book names, paths or text are recorded. Disabled in normal use. */
object ReaderPerformanceTrace {
    data class Event(val name: String, val startNanos: Long, val durationNanos: Long, val thread: String)

    @Volatile var sink: ((Event) -> Unit)? = null

    fun mark(name: String) {
        sink?.invoke(Event(name, SystemClock.elapsedRealtimeNanos(), 0, Thread.currentThread().name))
    }

    fun <T> span(name: String, block: () -> T): T {
        val recorder = sink ?: return block()
        val start = SystemClock.elapsedRealtimeNanos()
        return try {
            block()
        } finally {
            recorder(Event(name, start, SystemClock.elapsedRealtimeNanos() - start, Thread.currentThread().name))
        }
    }

    suspend fun <T> suspendSpan(name: String, block: suspend () -> T): T {
        val recorder = sink ?: return block()
        val start = SystemClock.elapsedRealtimeNanos()
        return try {
            block()
        } finally {
            recorder(Event(name, start, SystemClock.elapsedRealtimeNanos() - start, Thread.currentThread().name))
        }
    }
}
