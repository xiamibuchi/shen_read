package io.shenread.feature.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch

/** Delay single-tap chrome so a double tap can reach the image zoom handler without a backdrop intercepting it. */
@androidx.compose.runtime.Composable
internal fun Modifier.readerChromeTap(enabled: Boolean = true, toggle: () -> Unit): Modifier {
    if (!enabled) return this
    val current = androidx.compose.runtime.rememberUpdatedState(toggle)
    return pointerInput(Unit) {
        kotlinx.coroutines.coroutineScope {
            var pending: kotlinx.coroutines.Job? = null
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val doubleTap = pending?.isActive == true
                pending?.cancel()
                var moved = false
                do {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    if (event.changes.size > 1 ||
                        (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                    ) {
                        moved = true
                    }
                    if (!change.pressed) {
                        if (!moved && !doubleTap &&
                            change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis
                        ) {
                            pending = launch {
                                kotlinx.coroutines.delay(viewConfiguration.doubleTapTimeoutMillis)
                                current.value()
                            }
                        }
                        return@awaitEachGesture
                    }
                } while (true)
            }
        }
    }
}
