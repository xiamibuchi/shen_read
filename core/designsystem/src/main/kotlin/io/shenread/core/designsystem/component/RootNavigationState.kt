package io.shenread.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Root destinations stay composed while the shelf's batch bar covers the navigation. */
@Stable
class RootNavigationState {
    var overlay: (@Composable () -> Unit)? by mutableStateOf(null)
}

val LocalRootNavigation = staticCompositionLocalOf<RootNavigationState?> { null }
val LocalRootPageChrome = staticCompositionLocalOf<@Composable (Int) -> Unit> { {} }
val LocalRootPagePadding = compositionLocalOf { PaddingValues(0.dp) }

/** Root pages keep their own geometry while full-screen destinations enter and leave. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun RootPage(index: Int = 0, content: @Composable () -> Unit) {
    val padding = LocalRootPagePadding.current
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Box(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
                .windowInsetsPadding(
                    WindowInsets.statusBarsIgnoringVisibility.union(
                        WindowInsets.displayCutout,
                    ).only(WindowInsetsSides.Top),
                ),
        ) {
            content()
        }
        LocalRootPageChrome.current(index)
    }
}
