package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** A full-height, edge-attached chapter drawer. Vertical drags belong only to its list. */
@Composable
internal fun ReaderTocDrawer(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(drawer) { drawer.open() }
    LaunchedEffect(drawer) {
        snapshotFlow { Triple(drawer.currentValue, drawer.targetValue, drawer.isAnimationRunning) }
            .dropWhile { it.first == DrawerValue.Closed && it.second == DrawerValue.Closed && !it.third }
            .first { it.first == DrawerValue.Closed && it.second == DrawerValue.Closed && !it.third }
        dismiss()
    }
    Dialog(
        onDismissRequest = { scope.launch { drawer.close() } },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        SideEffect {
            generateSequence(view.parent) { it.parent }.filterIsInstance<DialogWindowProvider>()
                .firstOrNull()?.window?.setDimAmount(0f)
        }
        ReaderSystemBars(MaterialTheme.colorScheme.surface.toArgb(), coverWindowAnimation = false)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = readerDrawerWidth(maxWidth)
            ModalNavigationDrawer(
                drawerState = drawer,
                modifier = Modifier.fillMaxSize().testTag("reader-toc-overlay"),
                drawerContent = {
                    ModalDrawerSheet(
                        modifier = Modifier.width(width).fillMaxHeight().testTag("reader-toc-panel"),
                        drawerShape = RectangleShape,
                        windowInsets = WindowInsets.safeDrawing,
                        content = content,
                    )
                },
                content = {},
            )
        }
    }
}

internal fun readerDrawerWidth(width: androidx.compose.ui.unit.Dp): androidx.compose.ui.unit.Dp = minOf(
    if (width < 600.dp) width * COMPACT_FRACTION else minOf(width * WIDE_FRACTION, 720.dp),
    (width - 32.dp).coerceAtLeast(0.dp),
)

private const val COMPACT_FRACTION = .88f
private const val WIDE_FRACTION = .72f
