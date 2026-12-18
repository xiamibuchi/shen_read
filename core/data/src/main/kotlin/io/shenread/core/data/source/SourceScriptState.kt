package io.shenread.core.data.source

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Process-local overrides have the same lifetime as upstream's dynamic rate and discovery invalidation. */
internal object SourceScriptState {
    private val rates = ConcurrentHashMap<String, String>()
    private val discovery = ConcurrentHashMap<String, AtomicLong>()
    fun rate(key: String, fallback: String?): String? = rates[key] ?: fallback
    fun updateRate(key: String, value: String) {
        rates[key] = value
    }
    fun revision(key: String): Long = discovery[key]?.get() ?: 0L
    fun invalidate(key: String) {
        discovery.getOrPut(key) { AtomicLong() }.incrementAndGet()
    }
}
