package io.shenread.feature.reader

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.*
import androidx.compose.ui.zIndex

internal enum class SelectionPanelMode { TOOLBAR, MORE, DICTIONARY }

internal data class SelectionPanelPlacement(val offset: IntOffset, val height: Int)

/** Cached together: switching content only selects a plan, never changes its anchor or measures a window. */
internal class SelectionPanelGeometry(
    private val anchor: IntRect,
    private val window: IntSize,
    private val insets: IntRect,
    private val gap: Int,
    val width: Int,
    private val dictionaryHeight: Int,
    private val moreHeight: Int,
    private val dividerHeight: Int,
) {
    private val plans = mutableMapOf<Int, Map<SelectionPanelMode, SelectionPanelPlacement>>()
    var toolbarHeight: Int = 0
        private set

    fun placement(toolbarHeight: Int, mode: SelectionPanelMode): SelectionPanelPlacement {
        this.toolbarHeight = toolbarHeight
        return plans.getOrPut(toolbarHeight) {
            val base = calculate(toolbarHeight, toolbarHeight)
            SelectionPanelMode.entries.associateWith { state ->
                val divider = if (toolbarHeight > 0) dividerHeight else 0
                val extra = when (state) {
                    SelectionPanelMode.TOOLBAR -> 0
                    SelectionPanelMode.MORE -> moreHeight + divider
                    SelectionPanelMode.DICTIONARY -> dictionaryHeight + divider
                }
                if (toolbarHeight == 0) {
                    calculate(0, extra)
                } else {
                    expandFrom(base, toolbarHeight + extra)
                }
            }
        }.getValue(mode)
    }

    private fun expandFrom(base: SelectionPanelPlacement, wantedHeight: Int): SelectionPanelPlacement {
        val belowSpace = window.height - insets.bottom - base.offset.y
        val aboveSpace = base.offset.y + base.height - insets.top
        val growDown = when {
            belowSpace >= wantedHeight -> true
            aboveSpace >= wantedHeight -> false
            else -> belowSpace >= aboveSpace
        }
        val available = if (growDown) belowSpace else aboveSpace
        val height = minOf(wantedHeight, available.coerceAtLeast(base.height))
        val y = if (growDown) base.offset.y else base.offset.y + base.height - height
        return SelectionPanelPlacement(IntOffset(base.offset.x, y), height)
    }

    private fun calculate(toolbarHeight: Int, wantedHeight: Int): SelectionPanelPlacement {
        val aboveSpace = (anchor.top - gap - insets.top).coerceAtLeast(0)
        val belowSpace = (window.height - insets.bottom - anchor.bottom - gap).coerceAtLeast(0)
        val above = when {
            aboveSpace >= wantedHeight -> true
            belowSpace >= wantedHeight -> false
            else -> aboveSpace >= belowSpace
        }
        val available = if (above) aboveSpace else belowSpace
        val height = minOf(wantedHeight, available.coerceAtLeast(toolbarHeight))
        val maxX = (window.width - insets.right - width).coerceAtLeast(insets.left)
        val maxY = (window.height - insets.bottom - height).coerceAtLeast(insets.top)
        val y = if (above) anchor.top - gap - height else anchor.bottom + gap
        return SelectionPanelPlacement(
            IntOffset(
                (anchor.center.x - width / 2).coerceIn(insets.left, maxX),
                y.coerceIn(insets.top, maxY),
            ),
            height,
        )
    }
}

/** Render inside the reader's existing window so height and position commit in the same frame. */
@Composable
internal fun ReaderSelectionPanel(
    geometry: SelectionPanelGeometry,
    dismiss: () -> Unit,
    nativeSelection: Boolean = false,
    mode: SelectionPanelMode = SelectionPanelMode.DICTIONARY,
    toolbar: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val origin = remember { IntArray(2) }
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    val background = if (dark) scheme.surfaceContainerHigh else scheme.inverseSurface
    val foreground = if (dark) scheme.onSurface else scheme.inverseOnSurface
    Box(Modifier.fillMaxSize().zIndex(1f)) {
        if (!nativeSelection) {
            Spacer(Modifier.fillMaxSize().pointerInput(dismiss) { detectTapGestures { dismiss() } })
        }
        MaterialTheme(
            colorScheme = scheme.copy(
                surface = background,
                onSurface = foreground,
                onSurfaceVariant = foreground.copy(alpha = 0.72f),
                primary = if (dark) scheme.primary else scheme.inversePrimary,
                outlineVariant = foreground.copy(alpha = 0.18f),
            ),
        ) {
            Layout(
                modifier = Modifier.fillMaxSize().onPlaced {
                    val position = it.positionInWindow()
                    origin[0] = position.x.toInt()
                    origin[1] = position.y.toInt()
                },
                content = {
                    Surface(
                        modifier = Modifier.testTag("reader-selection-panel"),
                        shape = MaterialTheme.shapes.medium,
                        color = background,
                        contentColor = foreground,
                    ) {
                        SelectionPanelBody(geometry, mode, toolbar, content)
                    }
                },
            ) { children, constraints ->
                val panel = children.single().measure(Constraints.fixedWidth(geometry.width))
                val plan = geometry.placement(geometry.toolbarHeight, mode)
                layout(constraints.maxWidth, constraints.maxHeight) {
                    panel.place(plan.offset.x - origin[0], plan.offset.y - origin[1])
                }
            }
        }
    }
}

@Composable
private fun SelectionPanelBody(
    geometry: SelectionPanelGeometry,
    mode: SelectionPanelMode,
    toolbar: (@Composable () -> Unit)?,
    content: @Composable ColumnScope.() -> Unit,
) {
    Layout(content = {
        Box { toolbar?.invoke() }
        if (mode != SelectionPanelMode.TOOLBAR) {
            Column {
                if (toolbar != null) HorizontalDivider()
                content()
            }
        }
    }) { children, constraints ->
        val toolbarItem = children.first().measure(Constraints.fixedWidth(constraints.maxWidth))
        val plan = geometry.placement(toolbarItem.height, mode)
        val expansion = children.getOrNull(1)?.measure(
            Constraints.fixed(constraints.maxWidth, (plan.height - toolbarItem.height).coerceAtLeast(0)),
        )
        layout(constraints.maxWidth, plan.height) {
            toolbarItem.place(0, 0)
            expansion?.place(0, toolbarItem.height)
        }
    }
}

@Composable
internal fun rememberSelectionPanelGeometry(anchor: IntRect, moreHeight: Dp = 48.dp): SelectionPanelGeometry {
    val density = LocalDensity.current
    val safe = WindowInsets.safeDrawing
    val window = LocalWindowInfo.current.containerSize
    val orientation = LocalConfiguration.current.orientation
    val view = LocalView.current
    val safeInsets = IntRect(
        safe.getLeft(density, LayoutDirection.Ltr),
        safe.getTop(density),
        safe.getRight(density, LayoutDirection.Ltr),
        safe.getBottom(density),
    )
    return remember(anchor, window, orientation, density, safeInsets, view, moreHeight) {
        val visibleFrame = android.graphics.Rect().also(view::getWindowVisibleDisplayFrame)
        val windowOrigin = IntArray(2).also(view.rootView::getLocationOnScreen)
        val margin = with(density) { 16.dp.roundToPx() }
        val insets = IntRect(
            maxOf(safeInsets.left, visibleFrame.left - windowOrigin[0]) + margin,
            maxOf(safeInsets.top, visibleFrame.top - windowOrigin[1]) + margin,
            maxOf(safeInsets.right, window.width - visibleFrame.right + windowOrigin[0]) + margin,
            maxOf(safeInsets.bottom, window.height - visibleFrame.bottom + windowOrigin[1]) + margin,
        )
        SelectionPanelGeometry(
            anchor,
            window,
            insets,
            gap = with(density) { 24.dp.roundToPx() },
            width = minOf(
                with(density) {
                    400.dp.roundToPx()
                },
                window.width - insets.left - insets.right,
            ).coerceAtLeast(1),
            dictionaryHeight = with(density) { DictionaryPanelHeight.roundToPx() },
            moreHeight = with(density) { moreHeight.roundToPx() },
            dividerHeight = with(density) { 1.dp.roundToPx() },
        )
    }
}
