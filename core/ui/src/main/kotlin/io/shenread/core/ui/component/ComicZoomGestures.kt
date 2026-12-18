package io.shenread.core.ui.component

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/** Observe without stealing pinch/pan; consume the second release before it becomes a menu tap. */
internal fun Modifier.comicDoubleTapZoom(key: Any, action: (Offset) -> Unit): Modifier = pointerInput(key) {
    var previousTime: Long? = null
    var previousPosition = Offset.Zero
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var moved = false
        var multiple = false
        var up = down
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            multiple = multiple || event.changes.count { it.pressed } > 1
            event.changes.firstOrNull { it.id == down.id }?.let { up = it }
            moved = moved || (up.position - down.position).getDistance() > viewConfiguration.touchSlop
        } while (event.changes.any { it.pressed })
        val tap = !moved && !multiple && up.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis
        val previous = previousTime
        val double =
            tap && previous != null && down.uptimeMillis - previous <= viewConfiguration.doubleTapTimeoutMillis &&
                (down.position - previousPosition).getDistance() < viewConfiguration.touchSlop * DOUBLE_TAP_SLOP
        if (double) {
            up.consume()
            previousTime = null
            action(down.position)
        } else {
            previousTime = up.uptimeMillis.takeIf { tap }
            previousPosition = down.position
        }
    }
}

private const val DOUBLE_TAP_SLOP = 2
