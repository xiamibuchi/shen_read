package io.shenread.feature.reader

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.media3.common.Player
import kotlin.math.abs

@Composable
internal fun VideoTapGestureLayer(
    modifier: Modifier,
    onTap: () -> Unit,
    onDoubleTap: () -> Unit,
    onLongPress: (Boolean) -> Unit,
) {
    Box(
        modifier.pointerInput(Unit) {
            detectTapGestures(
                onDoubleTap = { onDoubleTap() },
                onLongPress = { onLongPress(true) },
                onPress = {
                    tryAwaitRelease()
                    onLongPress(false)
                },
                onTap = { onTap() },
            )
        },
    )
}

@Composable
internal fun VideoDragGestureLayer(
    modifier: Modifier,
    player: Player?,
    duration: Long,
    onSeekPreview: (Long?) -> Unit,
    onBrightness: (Float) -> Unit,
    onVolume: (Float) -> Unit,
) {
    Box(
        modifier.pointerInput(player, duration) {
            var startX = 0f
            var startY = 0f
            var startPosition = 0L
            var horizontal = false
            var preview = 0L
            detectDragGestures(
                onDragStart = { offset ->
                    startX = offset.x
                    startY = offset.y
                    startPosition = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
                    horizontal = false
                    preview = startPosition
                },
                onDragCancel = { onSeekPreview(null) },
                onDragEnd = {
                    if (horizontal) {
                        player?.seekTo(preview)
                        onSeekPreview(preview)
                    }
                },
                onDrag = { change, amount ->
                    val total = change.position.x - startX
                    val totalY = change.position.y - startY
                    if (!horizontal && abs(total) > abs(totalY)) {
                        horizontal = true
                    }
                    if (horizontal) {
                        // About 15 seconds for a short 150 px drag, with longer drags scaling naturally.
                        preview = (startPosition + (total * 100f).toLong()).coerceIn(0L, duration.coerceAtLeast(0L))
                        onSeekPreview(preview)
                    } else if (startX < size.width * .32f) {
                        onBrightness(-amount.y / size.height.coerceAtLeast(1))
                    } else if (startX > size.width * .68f) {
                        onVolume(-amount.y / size.height.coerceAtLeast(1))
                    }
                    change.consume()
                },
            )
        },
    )
}
