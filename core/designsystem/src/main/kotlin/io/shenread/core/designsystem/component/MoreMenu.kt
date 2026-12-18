package io.shenread.core.designsystem.component

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenStyle
import io.shenread.core.designsystem.window.ShenWindowWidth
import io.shenread.core.designsystem.window.currentShenWindowSize

/** Shared action menu; longer menus may use a sheet in compact windows. */
@Composable
fun MoreMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    focusable: Boolean = true,
    dismissOnClickOutside: Boolean = true,
    sheetOnCompact: Boolean = false,
    minWidth: Dp = ShenStyle.MenuMinWidth.dp,
    verticalPadding: Dp = ShenStyle.SpaceXs.dp,
    trigger: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val inSheet = sheetOnCompact && currentShenWindowSize().width == ShenWindowWidth.Compact
    Box(modifier) {
        trigger()
        if (expanded) {
            if (inSheet) {
                ActionMenuSheet(onDismiss, content)
            } else {
                AnchoredMoreMenu(
                    anchor = null,
                    onDismiss = onDismiss,
                    focusable = focusable,
                    dismissOnClickOutside = dismissOnClickOutside,
                    alignEnd = true,
                    minWidth = minWidth,
                    verticalPadding = verticalPadding,
                    content = content,
                )
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun ActionMenuSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val maxHeight = menuAvailableHeight()
    EdgeToEdgeSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = (maxHeight - 24.dp).coerceAtLeast(0.dp))
                .verticalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 16.dp),
            content = content,
        )
    }
}

/** Keep the scroll viewport within the current window's safe drawing area. */
@Composable
private fun menuAvailableHeight(): androidx.compose.ui.unit.Dp {
    val density = LocalDensity.current
    val height = LocalWindowInfo.current.containerSize.height
    val safe = WindowInsets.safeDrawing
    val available = with(density) {
        (height - safe.getTop(density) - safe.getBottom(density)).coerceAtLeast(0).toDp()
    }
    return (available - 16.dp).coerceAtLeast(0.dp)
}

/** The same menu surface for a trigger whose bounds are supplied by the caller. */
@Composable
fun AnchoredMoreMenu(
    anchor: IntRect?,
    onDismiss: () -> Unit,
    focusable: Boolean = true,
    dismissOnClickOutside: Boolean = true,
    alignEnd: Boolean = false,
    minWidth: Dp = ShenStyle.MenuMinWidth.dp,
    verticalPadding: Dp = ShenStyle.SpaceXs.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val maxHeight = menuAvailableHeight()
    AnchoredPanel(
        anchor,
        onDismiss,
        focusable = focusable,
        dismissOnClickOutside = dismissOnClickOutside,
        alignEnd = alignEnd,
        gap = 4.dp,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            Modifier.testTag("more-menu-panel")
                .widthIn(min = minWidth, max = 280.dp)
                .width(IntrinsicSize.Min).heightIn(max = maxHeight)
                .verticalScroll(
                    rememberScrollState(),
                ).padding(vertical = verticalPadding),
            content = content,
        )
    }
}
