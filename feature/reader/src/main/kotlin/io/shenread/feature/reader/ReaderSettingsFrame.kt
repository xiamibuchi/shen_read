package io.shenread.feature.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import io.shenread.core.designsystem.window.ShenWindowSize
import io.shenread.core.designsystem.window.ShenWindowWidth
import io.shenread.core.designsystem.window.currentSeparatingFolds
import kotlin.math.roundToInt

/** Keeps the reader mounted while its available area changes with the open settings panel. */
@Composable
internal fun ReaderSettingsFrame(
    open: Boolean,
    reader: @Composable () -> Unit,
    settings: @Composable (IntRect?, Dp) -> Unit,
) {
    val folds = currentSeparatingFolds()
    val density = LocalDensity.current
    var origin by remember { mutableStateOf(IntOffset.Zero) }
    BoxWithConstraints(
        Modifier.fillMaxSize().onGloballyPositioned {
            val position = it.positionInWindow()
            origin = IntOffset(position.x.roundToInt(), position.y.roundToInt())
        },
    ) {
        val width = maxWidth
        val height = maxHeight
        val windowClass = ShenWindowSize.calculate(width.value, height.value).width
        val window = with(density) { IntRect(IntOffset.Zero, IntSize(width.roundToPx(), height.roundToPx())) }
        val panes = readerSettingsPanes(window, folds, origin, open, density.density, windowClass)
        val bottomWidth = if (windowClass == ShenWindowWidth.Compact) Dp.Unspecified else 480.dp
        Layout(content = {
            Box { reader() }
            if (open) Box { settings(panes.settings?.translate(origin), bottomWidth) }
        }) { children, _ ->
            val reading = children[0].measure(panes.reading.fixedConstraints())
            val panelBounds = panes.settings ?: window
            val panel = children.getOrNull(1)?.measure(panelBounds.fixedConstraints())
            layout(window.width, window.height) {
                reading.place(panes.reading.left, panes.reading.top)
                panel?.place(panelBounds.left, panelBounds.top)
            }
        }
    }
}

private fun IntRect.fixedConstraints() = Constraints.fixed(width, height)
