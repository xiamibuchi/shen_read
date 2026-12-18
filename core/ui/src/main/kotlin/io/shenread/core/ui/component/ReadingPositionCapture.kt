package io.shenread.core.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf

/** Lets the reader sample its current viewport before it pauses or replaces the presentation. */
class ReadingPositionCapture {
    internal var viewport: (() -> Unit)? = null

    fun capture() {
        viewport?.invoke()
    }
}

val LocalReadingPositionCapture = staticCompositionLocalOf<ReadingPositionCapture?> { null }

@Composable
fun <T> rememberReadingPresentation(requested: T, capture: () -> Unit): T {
    val displayed = remember { mutableStateOf(requested) }
    LaunchedEffect(requested) {
        if (displayed.value != requested) {
            capture()
            displayed.value = requested
        }
    }
    return displayed.value
}

@Composable
fun ReadingViewportCapture(capture: () -> Unit) {
    val owner = LocalReadingPositionCapture.current ?: return
    val latest = rememberUpdatedState(capture)
    DisposableEffect(owner) {
        val viewport = { latest.value() }
        owner.viewport = viewport
        onDispose {
            if (owner.viewport === viewport) {
                viewport()
                owner.viewport = null
            }
        }
    }
}
