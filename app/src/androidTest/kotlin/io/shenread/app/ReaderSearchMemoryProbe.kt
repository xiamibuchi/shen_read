@file:Suppress("MagicNumber")

package io.shenread.app

import android.os.Debug
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** Identical before/after sampling; includes uncollected allocations, not an allocation profiler. */
internal class ReaderSearchMemoryProbe : AutoCloseable {
    private val running = AtomicBoolean(true)
    private val started = SystemClock.elapsedRealtime()
    private val samples = mutableListOf<JSONObject>()
    private val worker = Thread({
        while (running.get()) {
            val runtime = Runtime.getRuntime()
            val sample = JSONObject().apply {
                put("elapsedMs", SystemClock.elapsedRealtime() - started)
                put("appPssKiB", Debug.getPss())
                put("managedUsedBytes", runtime.totalMemory() - runtime.freeMemory())
                put("nativeUsedBytes", Debug.getNativeHeapAllocatedSize())
            }
            samples += sample
            Thread.sleep(50)
        }
    }, "epub-search-memory").apply {
        isDaemon = true
        start()
    }

    override fun close() {
        running.set(false)
        worker.join(5_000)
        check(!worker.isAlive)
    }

    fun report(): JSONObject = JSONObject().apply {
        put("sampleIntervalMs", 50)
        put("samples", JSONArray(samples))
        put("sampleCount", samples.size)
        put("appPssPeakMiB", samples.maxOf { it.getLong("appPssKiB") } / 1024.0)
        put("managedUsedPeakMiB", samples.maxOf { it.getLong("managedUsedBytes") } / 1048576.0)
        put("nativeUsedPeakMiB", samples.maxOf { it.getLong("nativeUsedBytes") } / 1048576.0)
    }
}
