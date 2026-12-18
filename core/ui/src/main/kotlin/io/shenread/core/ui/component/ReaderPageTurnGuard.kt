package io.shenread.core.ui.component

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import io.shenread.core.common.animation.ReaderTurnLimiter
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Only a new horizontal page gesture is rate limited; taps, zoom and vertical pan pass through. */
@Composable
internal fun Modifier.readerPageTurnGuard(
    pager: PagerState,
    limiter: ReaderTurnLimiter,
    enabled: Boolean,
    reverseLayout: Boolean = false,
): Modifier {
    val host = LocalView.current
    val origin = remember { mutableFloatStateOf(0f) }
    return onGloballyPositioned {
        origin.floatValue = it.positionInWindow().x
    }.pointerInput(pager, limiter, enabled, reverseLayout) {
        coroutineScope {
            val scope = this
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (!enabled) return@awaitEachGesture
                if (host.isBackGestureEdge(down.position.x + origin.floatValue)) {
                    down.consume()
                    consumeRemainingTouches()
                    return@awaitEachGesture
                }
                val origin = pager.settledPage
                val horizontal = awaitHorizontalTurn(down) ?: return@awaitEachGesture
                val delta = horizontal.changes.first().position.x - down.position.x
                val permit = pager.acquireTurn(limiter, delta, reverseLayout)
                if (permit == null) {
                    consumeRemainder(horizontal)
                    return@awaitEachGesture
                }
                var observingSettle = false
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                    } while (event.changes.any { it.pressed })
                    scope.observeTurnCompletion(pager, origin, permit)
                    observingSettle = true
                } finally {
                    if (!observingSettle) permit.cancel()
                }
            }
        }
    }
}

private fun kotlinx.coroutines.CoroutineScope.observeTurnCompletion(
    pager: PagerState,
    origin: Int,
    permit: ReaderTurnLimiter.Permit,
) = launch {
    try {
        withFrameNanos { /* Allow the pager to start its release/snap. */ }
        snapshotFlow { pager.isScrollInProgress }.first { !it }
    } finally {
        if (pager.settledPage == origin) permit.cancel()
    }
}

private fun android.view.View.isBackGestureEdge(x: Float): Boolean {
    val insets = androidx.core.view.ViewCompat.getRootWindowInsets(this)
        ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemGestures())
    val margin = 24 * resources.displayMetrics.density
    return x < maxOf(margin, insets?.left?.toFloat() ?: 0f) ||
        x >= rootView.width - maxOf(margin, insets?.right?.toFloat() ?: 0f)
}

private suspend fun AwaitPointerEventScope.consumeRemainingTouches() {
    do {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        event.changes.forEach { it.consume() }
    } while (event.changes.any { it.pressed })
}

private fun PagerState.acquireTurn(
    limiter: ReaderTurnLimiter,
    physicalDelta: Float,
    reverseLayout: Boolean,
): ReaderTurnLimiter.Permit? {
    val delta = if (reverseLayout) -physicalDelta else physicalDelta
    if ((delta > 0f && !canScrollBackward) || (delta < 0f && !canScrollForward)) return null
    return limiter.acquire()
}

private suspend fun AwaitPointerEventScope.awaitHorizontalTurn(down: PointerInputChange): PointerEvent? {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        if (event.changes.size != 1) return null
        val change = event.changes.first()
        if (!change.pressed || change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) {
            return null
        }
        val delta = change.position - down.position
        if (abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) >= abs(delta.x)) return null
        if (abs(delta.x) > viewConfiguration.touchSlop && abs(delta.x) > abs(delta.y)) return event
    }
}

private suspend fun AwaitPointerEventScope.consumeRemainder(first: PointerEvent) {
    var event = first
    do {
        event.changes.forEach { it.consume() }
        if (event.changes.none { it.pressed }) return
        event = awaitPointerEvent(PointerEventPass.Initial)
    } while (true)
}
