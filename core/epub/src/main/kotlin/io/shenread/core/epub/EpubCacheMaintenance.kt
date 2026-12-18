package io.shenread.core.epub

import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val CACHE_CLEANUP_GROWTH_BYTES = 32L * 1024 * 1024
private const val CACHE_CLEANUP_INTERVAL_HOURS = 6L

/** Process-wide, coalesced IO maintenance. Reads never wait for a directory scan. */
internal class EpubCacheMaintenance(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val now: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    private val intervalMs: Long = TimeUnit.HOURS.toMillis(CACHE_CLEANUP_INTERVAL_HOURS),
    private val growthBytes: Long = CACHE_CLEANUP_GROWTH_BYTES,
    private val delayMs: Long = 5_000,
    private val before: suspend () -> Unit = {},
) {
    private class Entry(
        var clean: () -> Unit,
        var last: Long? = null,
        var added: Long = 0,
        var running: Boolean = false,
    )
    private val entries = mutableMapOf<String, Entry>()

    @Synchronized fun request(root: File, added: Long = 0, clean: () -> Unit) {
        val entry = entries.getOrPut(root.absolutePath) { Entry(clean) }
        entry.clean = clean
        entry.added += added
        if (entry.running || entry.last?.let { now() - it < intervalMs && entry.added < growthBytes } == true) return
        entry.running = true
        scope.launch {
            try {
                delay(delayMs)
                before()
                val action = synchronized(this@EpubCacheMaintenance) {
                    entry.added = 0
                    entry.last = now()
                    entry.clean
                }
                action()
            } catch (_: IOException) {
                // Disposable cache failures must not interrupt reading.
            } catch (_: SecurityException) {
                // Same policy as cache writes.
            } finally {
                synchronized(this@EpubCacheMaintenance) {
                    entry.running = false
                    if (entry.added >= growthBytes) request(root, clean = entry.clean)
                }
            }
        }
    }

    companion object {
        val shared =
            EpubCacheMaintenance(before = { io.shenread.core.common.performance.readerStartupWork.awaitIdle() })
    }
}
