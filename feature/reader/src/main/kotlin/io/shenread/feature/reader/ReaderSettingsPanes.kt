package io.shenread.feature.reader

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import io.shenread.core.designsystem.window.SeparatingFold
import io.shenread.core.designsystem.window.ShenWindowWidth
import kotlin.math.roundToInt

internal data class ReaderSettingsPanes(val reading: IntRect, val settings: IntRect? = null)

private const val MIN_READING_WIDTH_DP = 360
private const val PREFERRED_SIDEBAR_WIDTH_DP = 440

internal fun readerSettingsPanes(
    window: IntRect,
    folds: List<SeparatingFold>,
    origin: IntOffset,
    open: Boolean,
    density: Float,
    widthClass: ShenWindowWidth,
): ReaderSettingsPanes {
    if (!open) return ReaderSettingsPanes(window)
    val fold = folds.firstNotNullOfOrNull { splitAtFold(window, it, origin) }
    if (fold != null) {
        val (reading, settings) = fold
        return ReaderSettingsPanes(reading, settings)
    }
    if (widthClass != ShenWindowWidth.Expanded) return ReaderSettingsPanes(window)
    val sideWidth = (PREFERRED_SIDEBAR_WIDTH_DP * density).roundToInt()
    val divider = window.right - sideWidth
    return if (divider - window.left >= MIN_READING_WIDTH_DP * density) {
        ReaderSettingsPanes(window.copy(right = divider), window.copy(left = divider))
    } else {
        ReaderSettingsPanes(window)
    }
}

private fun splitAtFold(window: IntRect, fold: SeparatingFold, origin: IntOffset): Pair<IntRect, IntRect>? {
    val bounds = fold.bounds.translate(IntOffset(-origin.x, -origin.y))
    return when {
        fold.vertical && bounds.left > window.left && bounds.right < window.right ->
            window.copy(right = bounds.left) to window.copy(left = bounds.right)

        !fold.vertical && bounds.top > window.top && bounds.bottom < window.bottom ->
            window.copy(bottom = bounds.top) to window.copy(top = bounds.bottom)

        else -> null
    }
}
