package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.readium.r2.navigator.DecorableNavigator
import org.readium.r2.navigator.Decoration
import java.io.Closeable

/** One transient SDK decoration, isolated from persistent bookmarks and annotations. */
internal class ReadiumSearchDecorations(
    private val group: String = GROUP,
    private val decorationId: String = "selected-hit",
    private val tint: Int = HIGHLIGHT_TINT,
    private val underline: Boolean = false,
) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private var navigator: DecorableNavigator? = null
    private var job: Job? = null
    private var closed = false

    fun attach(navigator: DecorableNavigator?) {
        if (closed) return
        clear()
        this.navigator = navigator
    }

    fun highlight(location: EpubLocation) {
        val locator = location.toReadium() ?: return
        apply(listOf(Decoration(decorationId, locator, Decoration.Style.Highlight(tint, isActive = true))))
    }

    fun clear() = apply(emptyList())

    fun highlightAll(locations: List<Triple<String, EpubLocation, Int>>) = apply(
        locations.mapNotNull { (id, location, color) ->
            location.toReadium()?.let {
                Decoration(
                    id,
                    it,
                    if (underline) {
                        Decoration.Style.Underline(
                            color,
                            isActive = false,
                        )
                    } else {
                        Decoration.Style.Highlight(color, isActive = false)
                    },
                )
            }
        },
    )

    private fun apply(decorations: List<Decoration>) {
        if (closed) return
        val target = navigator ?: return
        job?.cancel()
        job = scope.launch {
            mutex.withLock { target.applyDecorations(decorations, group) }
        }
    }

    override fun close() {
        if (closed) return
        clear()
        closed = true
        navigator = null
        // SDK clearing can suspend. Let it finish before cancelling our lifetime scope.
        job?.invokeOnCompletion { scope.cancel() } ?: scope.cancel()
    }

    private companion object {
        const val GROUP = "shenread.search.transient"
        const val HIGHLIGHT_TINT = 0xFFFFC107.toInt()
    }
}
