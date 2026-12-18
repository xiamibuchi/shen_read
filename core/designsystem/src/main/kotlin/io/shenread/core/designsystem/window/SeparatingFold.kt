package io.shenread.core.designsystem.window

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker

data class SeparatingFold(val bounds: IntRect, val vertical: Boolean)

@Composable
fun currentSeparatingFolds(): List<SeparatingFold> {
    val activity = LocalContext.current.findActivity() ?: return emptyList()
    val folds by produceState(emptyList<SeparatingFold>(), activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).collect { layout ->
            value = layout.displayFeatures.filterIsInstance<FoldingFeature>()
                .filter { it.isSeparating }
                .map { feature ->
                    val bounds = feature.bounds
                    SeparatingFold(
                        IntRect(bounds.left, bounds.top, bounds.right, bounds.bottom),
                        feature.orientation == FoldingFeature.Orientation.VERTICAL,
                    )
                }
        }
    }
    return folds
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

internal fun paneForAnchor(window: IntRect, anchor: IntOffset, folds: List<SeparatingFold>): IntRect =
    folds.fold(window) { pane, fold ->
        val bounds = fold.bounds
        when {
            fold.vertical && bounds.left > pane.left && bounds.right < pane.right ->
                if (anchor.x <= bounds.center.x) pane.copy(right = bounds.left) else pane.copy(left = bounds.right)

            !fold.vertical && bounds.top > pane.top && bounds.bottom < pane.bottom ->
                if (anchor.y <= bounds.center.y) pane.copy(bottom = bounds.top) else pane.copy(top = bounds.bottom)

            else -> pane
        }
    }
