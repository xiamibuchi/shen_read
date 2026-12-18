package io.shenread.core.designsystem.component

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.window.SeparatingFold
import io.shenread.core.designsystem.window.ShenWindowWidth
import io.shenread.core.designsystem.window.currentSeparatingFolds
import io.shenread.core.designsystem.window.currentShenWindowSize
import io.shenread.core.designsystem.window.paneForAnchor
import kotlin.math.roundToInt

private val FilterOptionPadding = 16.dp
private val FilterOptionGap = 12.dp
private val FilterOptionRadioSize = 24.dp

@Composable
fun FilterMenu(groups: List<FilterGroup>, modifier: Modifier = Modifier, onClear: (() -> Unit)? = null) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val active = groups.count { it.selected > 0 }
    val single = groups.size == 1
    val folds = currentSeparatingFolds()
    var anchor by remember { mutableStateOf<IntOffset?>(null) }
    val dismiss = { expanded = false }
    Box(
        modifier.onGloballyPositioned {
            val center = it.boundsInWindow().center
            anchor = IntOffset(center.x.roundToInt(), center.y.roundToInt())
        },
    ) {
        FilterTrigger(active) { expanded = !expanded }
        if (expanded && anchor != null && groups.isNotEmpty()) {
            val viewport = filterViewport(checkNotNull(anchor), folds)
            val sheet = !single && viewport.pane == null && currentShenWindowSize().width == ShenWindowWidth.Compact
            FilterSurface(sheet, viewport, dismiss) {
                FilterOptions(groups, active, dismiss, onClear)
            }
        }
    }
}

@Composable
private fun FilterTrigger(active: Int, toggle: () -> Unit) {
    val semantics = Modifier.semantics {
        contentDescription = "筛选"
        stateDescription = if (active == 0) "未筛选" else "已启用 $active 组筛选"
    }
    ShenIconButton(toggle, semantics.size(48.dp)) {
        BadgedBox(badge = {
            if (active > 0) Badge { Text(active.toString()) }
        }, modifier = Modifier.clearAndSetSemantics {}) {
            ShenIcon(ShenIcon.FILTER, null, Modifier.size(20.dp))
        }
    }
}

private data class FilterViewport(val pane: IntRect?, val width: Dp, val height: Dp)

@Composable
private fun filterViewport(anchor: IntOffset, folds: List<SeparatingFold>): FilterViewport {
    val density = LocalDensity.current
    val directions = LocalLayoutDirection.current
    val size = LocalWindowInfo.current.containerSize
    val window = IntRect(0, 0, size.width, size.height)
    val pane = paneForAnchor(window, anchor, folds)
    val safe = WindowInsets.safeDrawing
    val width = minOf(pane.right, window.right - safe.getRight(density, directions)) -
        maxOf(pane.left, safe.getLeft(density, directions))
    val height = minOf(pane.bottom, window.bottom - safe.getBottom(density)) -
        maxOf(pane.top, safe.getTop(density))
    return with(density) {
        FilterViewport(pane.takeUnless { it == window }, width.coerceAtLeast(0).toDp(), height.coerceAtLeast(0).toDp())
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun FilterSurface(
    sheet: Boolean,
    viewport: FilterViewport,
    dismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (sheet) {
        EdgeToEdgeSheet(onDismissRequest = dismiss) {
            Box(
                Modifier.fillMaxWidth().heightIn(max = (viewport.height - 40.dp).coerceAtLeast(0.dp))
                    .testTag("filter-sheet"),
            ) { content() }
        }
    } else {
        AnchoredPanel(anchor = null, onDismiss = dismiss, alignEnd = true, gap = 4.dp, paneBounds = viewport.pane) {
            Box(
                Modifier.width(minOf(320.dp, viewport.width))
                    .heightIn(max = (viewport.height - 16.dp).coerceAtLeast(0.dp))
                    .testTag("filter-popup"),
            ) { content() }
        }
    }
}

@Composable
private fun FilterOptions(groups: List<FilterGroup>, active: Int, dismiss: () -> Unit, onClear: (() -> Unit)?) {
    val single = groups.size == 1
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        if (!single) FilterHeader(active, onClear, dismiss)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            groups.forEachIndexed { index, group ->
                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                FilterOptionGroup(group, showTitle = !single) { selected ->
                    group.onSelect(selected)
                    if (single) dismiss()
                }
            }
        }
    }
}

@Composable
private fun FilterHeader(active: Int, onClear: (() -> Unit)?, dismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("筛选", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (onClear != null) TextButton(onClick = onClear, enabled = active > 0) { Text("清除筛选") }
        ShenIconButton(dismiss) { ShenIcon(ShenIcon.CLOSE, "关闭筛选", Modifier.size(18.dp)) }
    }
}

@Composable
private fun FilterOptionGroup(group: FilterGroup, showTitle: Boolean, select: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        if (showTitle) {
            Text(
                group.title,
                Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FilterOptionRows(group, select)
    }
}

@Composable
private fun FilterOptionRows(group: FilterGroup, select: (Int) -> Unit) {
    val style = MaterialTheme.typography.bodyMedium
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val availableLabelWidth = with(LocalDensity.current) {
            constraints.maxWidth / 2 - FilterOptionPadding.roundToPx() * 2 -
                FilterOptionRadioSize.roundToPx() - FilterOptionGap.roundToPx()
        }
        val canShareRow = group.options.map { label ->
            availableLabelWidth > 0 && '\n' !in label &&
                measurer.measure(label, style, softWrap = false, maxLines = 1).size.width <= availableLabelWidth
        }
        Column {
            var index = 0
            while (index < group.options.size) {
                val first = index
                val second = first + 1
                val pair = canShareRow[first] && canShareRow.getOrElse(second) { false }
                Row(Modifier.fillMaxWidth()) {
                    FilterOption(group, first, Modifier.weight(1f)) { select(first) }
                    if (pair) FilterOption(group, second, Modifier.weight(1f)) { select(second) }
                }
                index += if (pair) 2 else 1
            }
        }
    }
}

@Composable
private fun FilterOption(group: FilterGroup, index: Int, modifier: Modifier, onClick: () -> Unit) {
    val selected = group.selected == index
    Row(
        modifier.heightIn(min = 48.dp)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = FilterOptionPadding),
        horizontalArrangement = Arrangement.spacedBy(FilterOptionGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null, Modifier.size(FilterOptionRadioSize))
        Text(group.options[index], style = MaterialTheme.typography.bodyMedium)
    }
}
