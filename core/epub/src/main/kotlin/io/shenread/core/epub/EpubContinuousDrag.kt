package io.shenread.core.epub

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.lazy.LazyListState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** A captured Android gesture cannot be transferred to Compose by releasing interception. */
internal interface EpubScrollHandoff {
    fun start()
    fun scrollBy(pixels: Float)
    fun finish(velocity: Float)
    fun cancel()
}

/** Use a real user-input scroll mutation so progress, cancellation and fling stay owned by the list. */
internal class EpubContinuousDrag(
    private val scope: CoroutineScope,
    private val list: LazyListState,
    private val fling: FlingBehavior,
    private val onForwardDrag: () -> Unit,
) : EpubScrollHandoff {
    private class Drag {
        val deltas = Channel<Float>(Channel.UNLIMITED)
        var velocity = 0f
    }
    private var active: Drag? = null
    private var job: Job? = null

    override fun start() {
        cancel()
        val drag = Drag()
        active = drag
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                list.scroll(MutatePriority.UserInput) {
                    for (delta in drag.deltas) {
                        scrollBy(delta)
                        if (delta > 0) onForwardDrag()
                    }
                    with(fling) { performFling(drag.velocity) }
                }
            } finally {
                drag.deltas.cancel()
                if (active === drag) active = null
            }
        }
    }

    override fun scrollBy(pixels: Float) {
        active?.deltas?.trySend(pixels)
    }

    override fun finish(velocity: Float) {
        active?.let {
            it.velocity = velocity
            it.deltas.close()
        }
    }

    override fun cancel() {
        active?.deltas?.cancel()
        active = null
        job?.cancel()
        job = null
    }
}
