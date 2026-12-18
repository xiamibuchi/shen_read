package io.shenread.core.ui.component

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope

/** The item index is a display group, so split and double-page views share their viewport priority. */
val LocalComicPageLoad = staticCompositionLocalOf<ComicPageLoad?> { null }

class ComicPageLoad internal constructor(private val queue: ComicLoadQueue, private val index: Int) {
    suspend fun <T> run(block: suspend () -> T): T = queue.load(index, block)
}

internal data class ComicLoadWindow(val visible: IntRange, val retained: IntRange, val backward: Boolean = false) {
    fun priority(index: Int): Int {
        if (index in visible) return 0
        val ahead = if (backward) index < visible.first else index > visible.last
        val distance = if (index < visible.first) visible.first - index else index - visible.last
        return distance * 2 + if (ahead) 0 else 1
    }
}

internal fun comicLoadWindow(
    layout: LazyListLayoutInfo,
    count: Int,
    backward: Boolean,
    aheadPx: Int,
    behindPx: Int,
    estimatedExtent: (Int) -> Int,
): ComicLoadWindow? {
    val first = layout.visibleItemsInfo.firstOrNull { it.offset + it.size > layout.viewportStartOffset } ?: return null
    val last = layout.visibleItemsInfo.lastOrNull { it.offset < layout.viewportEndOffset } ?: return null
    val visible = first.index..last.index
    if (visible.isEmpty()) return null
    val before = if (backward) aheadPx else behindPx
    val after = if (backward) behindPx else aheadPx
    val low = extendComicWindow(
        first.index,
        -1,
        count,
        before - (layout.viewportStartOffset - first.offset)
            .coerceAtLeast(0),
        estimatedExtent,
    )
    val high = extendComicWindow(
        last.index,
        1,
        count,
        after - (last.offset + last.size - layout.viewportEndOffset)
            .coerceAtLeast(0),
        estimatedExtent,
    )
    return ComicLoadWindow(visible, low..high, backward)
}

private fun extendComicWindow(edge: Int, direction: Int, count: Int, budget: Int, extent: (Int) -> Int): Int {
    var remaining = budget
    var index = edge
    while (remaining > 0 && index + direction in 0 until count) {
        index += direction
        remaining -= extent(index).coerceAtLeast(1)
    }
    return index
}

/** Main-thread queue shared by archive reads and image preparation in a continuous reader. */
internal class ComicLoadQueue(private val limit: Int, initial: Int) {
    private class Stale : CancellationException("Comic page left the loading window")
    private class Request(val index: Int, val permit: CompletableDeferred<Unit>, val cancel: () -> Unit)
    private val waiting = mutableListOf<Request>()
    private val running = mutableSetOf<Request>()
    private var window = ComicLoadWindow(initial..initial, initial..initial)

    fun update(next: ComicLoadWindow) {
        if (window == next) return
        window = next
        running.filter { it.index !in next.retained }.forEach { it.cancel() }
        drain()
    }

    suspend fun <T> load(index: Int, block: suspend () -> T): T = supervisorScope {
        while (true) {
            ensureActive()
            val permit = CompletableDeferred<Unit>()
            val task = async {
                permit.await()
                block()
            }
            val request = Request(index, permit) { task.cancel(Stale()) }
            waiting += request
            drain()
            try {
                return@supervisorScope task.await()
            } catch (_: Stale) {
                // A kept-alive Compose item may reenter the window before it is disposed.
                task.join()
            } finally {
                waiting.remove(request)
                running.remove(request)
                drain()
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("Unreachable")
    }

    private fun drain() {
        while (running.size < limit) {
            val candidate = waiting.asSequence().filter { it.index in window.retained }
                .minByOrNull { window.priority(it.index) } ?: return
            // Leave a slot free for a newly visible page when prefetch is all the queue has.
            if (limit > 1 && candidate.index !in window.visible && running.size >= limit - 1) return
            waiting.remove(candidate)
            running += candidate
            candidate.permit.complete(Unit)
        }
    }
}
