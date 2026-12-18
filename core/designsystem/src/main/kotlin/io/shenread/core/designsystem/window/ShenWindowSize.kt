package io.shenread.core.designsystem.window

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.window.core.layout.WindowSizeClass

enum class ShenWindowWidth { Compact, Medium, Expanded }
enum class ShenWindowHeight { Compact, Medium, Expanded }

data class ShenWindowSize(val width: ShenWindowWidth, val height: ShenWindowHeight) {
    companion object {
        @Suppress("DEPRECATION")
        fun calculate(widthDp: Float, heightDp: Float): ShenWindowSize {
            val size = WindowSizeClass.compute(widthDp.coerceAtLeast(0f), heightDp.coerceAtLeast(0f))
            val width = when {
                size.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND) -> ShenWindowWidth.Expanded
                size.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND) -> ShenWindowWidth.Medium
                else -> ShenWindowWidth.Compact
            }
            val height = when {
                size.isHeightAtLeastBreakpoint(
                    WindowSizeClass.HEIGHT_DP_EXPANDED_LOWER_BOUND,
                ) -> ShenWindowHeight.Expanded

                size.isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND) -> ShenWindowHeight.Medium

                else -> ShenWindowHeight.Compact
            }
            return ShenWindowSize(width, height)
        }
    }
}

private val LocalShenWindowSize = staticCompositionLocalOf<ShenWindowSize?> { null }

/** Actual app-window bounds update on resize, split screen and fold/unfold. */
@Composable
fun ShenWindowSizeProvider(content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val size = ShenWindowSize.calculate(maxWidth.value, maxHeight.value)
        CompositionLocalProvider(LocalShenWindowSize provides size, content = content)
    }
}

@Composable
fun currentShenWindowSize(): ShenWindowSize {
    val configuration = LocalConfiguration.current
    return LocalShenWindowSize.current ?: ShenWindowSize.calculate(
        configuration.screenWidthDp.toFloat(),
        configuration.screenHeightDp.toFloat(),
    )
}
