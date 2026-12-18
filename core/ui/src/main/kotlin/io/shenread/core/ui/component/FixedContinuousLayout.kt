package io.shenread.core.ui.component

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal fun continuousPageHeight(width: Dp, height: Dp, scale: Float, ratio: Float?, maxScreens: Int?): Dp {
    val natural = (width * scale / (ratio ?: (width / height))).coerceAtLeast(MIN_PAGE_HEIGHT_DP.dp)
    return if (maxScreens == null) natural else natural.coerceAtMost(height * maxScreens)
}

private const val MIN_PAGE_HEIGHT_DP = 64
