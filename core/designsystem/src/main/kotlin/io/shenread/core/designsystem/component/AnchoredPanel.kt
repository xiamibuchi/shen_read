package io.shenread.core.designsystem.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import io.shenread.core.designsystem.theme.ShenMotion

/** Explicit window anchor, or a live parent anchor when null. Nested parents are tracked by Popup. */
@Composable
fun AnchoredPanel(
    anchor: IntRect?,
    onDismiss: () -> Unit,
    preferAbove: Boolean = false,
    focusable: Boolean = true,
    dismissOnClickOutside: Boolean = true,
    alignEnd: Boolean = false,
    gap: Dp = 0.dp,
    animateEntry: Boolean = false,
    visible: Boolean = true,
    readyForEntry: Boolean = true,
    onHidden: () -> Unit = {},
    paneBounds: IntRect? = null,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val safe = WindowInsets.safeDrawing
    val top = safe.getTop(density)
    val bottom = safe.getBottom(density)
    val left = safe.getLeft(density, LayoutDirection.Ltr)
    val right = safe.getRight(density, LayoutDirection.Ltr)
    val gapPx = with(density) { gap.roundToPx() }
    var positioned by remember { mutableStateOf(false) }
    val progress = remember { Animatable(if (animateEntry) 0f else 1f) }
    LaunchedEffect(positioned, animateEntry, visible, readyForEntry) {
        if (animateEntry && positioned && (!visible || readyForEntry)) {
            if (visible) {
                withFrameNanos { }
                withFrameNanos { }
            }
            progress.animateTo(
                if (visible) 1f else 0f,
                tween(durationMillis = ShenMotion.PanelMs, easing = FastOutSlowInEasing),
            )
            if (!visible) onHidden()
        }
    }
    Popup(
        popupPositionProvider = object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val target = anchor ?: anchorBounds
                val minX = maxOf(left, paneBounds?.left ?: 0)
                val minY = maxOf(top, paneBounds?.top ?: 0)
                val rightEdge = minOf(windowSize.width - right, paneBounds?.right ?: windowSize.width)
                val bottomEdge = minOf(windowSize.height - bottom, paneBounds?.bottom ?: windowSize.height)
                val maxX = (rightEdge - popupContentSize.width).coerceAtLeast(minX)
                val desiredX = if (alignEnd) target.right - popupContentSize.width else target.left
                val x = desiredX.coerceIn(minX, maxX)
                val below = target.bottom + gapPx
                val above = target.top - gapPx - popupContentSize.height
                val y = if (preferAbove && above >= minY) {
                    above
                } else if (below + popupContentSize.height <= bottomEdge) {
                    below
                } else {
                    above
                }
                val maxY = (bottomEdge - popupContentSize.height).coerceAtLeast(minY)
                val resolvedY = y.coerceIn(minY, maxY)
                if (animateEntry && !positioned) positioned = true
                return IntOffset(x, resolvedY)
            }
        },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = focusable, dismissOnClickOutside = dismissOnClickOutside),
    ) {
        Surface(
            modifier = if (animateEntry) {
                Modifier.graphicsLayer {
                    alpha = progress.value
                }
            } else {
                Modifier
            },
            shape = MaterialTheme.shapes.medium,
            shadowElevation = 0.dp,
            color = containerColor,
        ) { content() }
    }
}
