package io.shenread.feature.bookshelf

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import kotlinx.coroutines.CancellationException

/** Once long-pressed, consume in Initial before the lazy container can start scrolling. */
internal suspend fun PointerInputScope.detectShelfDragAfterLongPress(
    onDragStart: (Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onDrag: (PointerInputChange, Offset) -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val press = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
        onDragStart(press.position)
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == press.id }
                if (change == null || change.isConsumed) {
                    onDragCancel()
                    return@awaitEachGesture
                }
                if (!change.pressed) {
                    change.consume()
                    onDragEnd()
                    return@awaitEachGesture
                }
                onDrag(change, change.positionChange())
                change.consume()
            }
        } catch (cancel: CancellationException) {
            onDragCancel()
            throw cancel
        }
    }
}
